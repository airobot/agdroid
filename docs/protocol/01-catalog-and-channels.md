# 01. Список сессий (catalog) и ssh-каналы

Источник: checkout agterm `5ae6af0` (= agterm 0.47.2). Пути в ссылках относительны корню checkout:
`ios/App/...` — iPhone-клиент, `agtermCore/Sources/agtermCore/...` сокращено до `core/...`,
`agterm/Control/...` — серверная сторона Mac. `rules` = `.claude/rules/control-api.md`.

JSON-примеры помечены так:
- **[enc]** — вывод настоящего `CatalogCodec.encode` / `RemoteSession.*` из этого checkout. Собрал маленький
  исполняемый файл против `agtermCore` (scratch-пакет `catdump`), значения полей выдуманы, байты и порядок
  ключей настоящие. Кодек пишет `sortedKeys` + `withoutEscapingSlashes` (`core/CatalogFrames.swift:505-511`).
- **[test]** — дословно из тестов.

Отметка **НЕ ТОЧНО** — вывод, который я не проверил в коде напрямую.

---

## 1. SSH-слой

### 1.1 Одно соединение на хост

- На каждый спаренный хост одно ssh-соединение (`HostLink`), а каждая команда идёт отдельным `session`-каналом
  поверх него (`ios/App/Connection/HostLink.swift:28-29`, `ios/App/Connection/SSHParent.swift:22`).
  ControlMaster и процесса `ssh` нет: клиент встроенный (SwiftNIO SSH).
- Аутентификация: только ключ телефона, предлагается один раз. Если сервер спрашивает повторно, это отказ →
  `LinkError.keyRefused` (`SSHParent.swift:264-289`). Пароль и keyboard-interactive не используются.
- Ключ хоста закреплён: `.pinned(key)`. Если ключ другой — `hostKeyChanged(presented: "SHA256:…")`, и редайла
  не будет (`SSHParent.swift:248-259`, `HostLink.swift:260-262`, `LinkError.swift:23-28`).
  Отпечаток считается как у `ssh-keygen`: `SHA256:` + base64 без `=` (`LinkError.swift:32-38`).
- Тайминги `LinkTiming` (`HostLink.swift:19-26`):

| поле | с | что ограничивает |
|---|---|---|
| `connect` | 10 | TCP + handshake + auth вместе (`SSHParent.swift:34-35,46,55`) |
| `open` | 10 | от открытия канала до успешного `exec` («started»). Просрочка → канал падает, и **всё соединение считается потерянным** и редайлится (`HostLink.swift:151-157, 185-190`) |
| `run` | 15 | one-shot целиком: ожидание слота + open + ответ (`HostLink.swift:102-127`) |
| `confirm` | 150 | только pairing |

- Редайл (`HostLink.swift:289-312`): после потери соединения или неудачного дозвона ждём
  `RemoteRetryBackoff.delay(afterFailures: n)` = `min(2^(n-1), cap)`. `cap` = 30 с, пока n ≤ 8, дальше 300 с
  (`core/RemoteReconnect.swift:6-17`). То есть 1, 2, 4, 8, 16, 30, 30, 30, а с 9-й неудачи до 300.
  После успешного соединения счётчик обнуляется (`HostLink.swift:279`).
  Ошибки `hostKeyChanged`, `hostKeyNotInCode`, `keyRefused`, `presenceNeeded` останавливают редайл до действия
  пользователя (`LinkError.swift:23-28`, `HostLink.swift:304-307`).
- При каждом новом соединении: свежий `ChannelBudget` (`HostLink.swift:278`), затем `onConnected()`
  (`HostLink.swift:283`). Он запускает `HostSessions.connected()` → `version` → открытие catalog-стрима
  (§2.1, `ios/App/Sessions/HostSessions.swift:168-172, 403-442`).
- `DialRetry` (бюджет 30 с, пауза 1 с, повтор только при `EHOSTUNREACH`/`ENETUNREACH`) используется только в
  pairing, это обход iOS Local Network prompt (`ios/App/Connection/DialRetry.swift:45-67`,
  `ios/App/Hosts/Pairing.swift:136`). На Android обычному соединению он не нужен.

### 1.2 Бюджет каналов (MaxSessions)

`ChannelBudget.limits = [.catalog: 3, .presentation: 1, .attach: 1, .oneShot: 2, .page: 2]`, всего 9, что меньше
`MaxSessions 10` у стокового sshd (`ios/App/Connection/ChannelBudget.swift:8-13`).
- `catalog`, `presentation`, `attach` берутся через `take`: нет слота — канал сразу падает с
  `.channelLimit(kind)` (`HostLink.swift:131-135, 165-169`).
- `oneShot` и `page` ждут свободный слот в FIFO своего вида (`ChannelBudget.swift:37-52`). Ожидание `oneShot`
  входит в его дедлайн 15 с (`HostLink.swift:112-113`).
- Слот освобождается, когда канал закрыт или остановлен (`StreamLink.swift:162-168,180-186`,
  `AttachLink.swift:169-175,205-211`).
- На практике телефон держит одновременно: 1 catalog (один стрим на хост, Mac или server; §2), 1 presentation +
  1 attach для открытой панели, плюс one-shot-ы (`version`, `question answer`, presence…).

### 1.3 Как выполняется каждый канал (pty vs exec)

`ChildHandler` (`ios/App/Connection/ChildHandler.swift:25-133`):
1. Открывает `session`-канал. `env` и `shell` запросы не шлёт вообще: переменные окружения передаются
   только внутри строки команды через `/usr/bin/env` (§3.2).
2. Если нужен pty: `pty-req` с `want_reply=true`, `TERM="xterm-256color"`, `cols×rows` из `PtyGrid`, пиксели
   `0×0`, `terminal modes` пустые (`ChildHandler.swift:67-72`). По умолчанию `PtyGrid.standard = 80×24`
   (`:22`), для attach — фактическая сетка (§3.3).
3. `exec` с `want_reply=true` отправляется **только после success на pty-req** (`:83-84, 125-132`).
4. Success на `exec` = «started» (`:85-93`). Только после этого уходят байты stdin: стрим копит строки и
   отправляет их по порядку (`ios/App/Connection/StreamLink.swift:153-160,190-194`). У one-shot с `stdin`
   данные пишутся одним куском, затем EOF (`close(mode: .output)`) (`ChildHandler.swift:88-92`).
5. Failure на pty-req или exec → «host refused the pty/exec request», канал закрывается (`:94-96`).
6. Код выхода берётся из `exit-status` (`:81-82`). Если его не было: у one-shot status = `-1`
   (`ios/App/Connection/OneShotOutput.swift:45-47`), у attach `AttachEnd.lost` (`AttachLink.swift:133`).
7. Ресайз: `window-change` (`ChildHandler.swift:144-148`). Отправляется только когда сетка реально
   изменилась (`AttachLink.swift:177-181`).
8. `allowRemoteHalfClosure = true` (`ChildHandler.swift:54-60`).

Что делает каждый вид канала с выводом:
- **catalog / presentation stream** (`StreamLink`): stdout режется по `\n`, каждая строка — один кадр JSON.
  Строка длиннее `PresentationCodec.maxFrameBytes` = **256 KiB** (`core/PresentationFrames.swift:808`) или
  больше **256** необработанных строк в очереди закрывают канал (`StreamLink.swift:17-58`). Последняя строка
  без `\n` всё равно доставляется перед закрытием (`:67-77`). stderr только логируется (`:125-128`).
- **one-shot** (`OneShotOutput`): stdout копится до конца, не больше **1 MiB** (иначе `overflow`). stderr
  отбрасывается (`OneShotOutput.swift:7, 24-49`).
- **attach** (`AttachLink`/`ByteFeed`): поток сырых байтов pty. Обратное давление: выше 1 MiB непрочитанного
  выключается autoRead, ниже 256 KiB включается обратно (`AttachLink.swift:23-25, 54-77`). Ввод
  отправляется только после started и до end, заранее ничего не копится (`:157-161`).

### 1.4 argv и RemoteCommand

Все команды строит `RemoteSession` (`core/RemoteSession.swift`) в виде argv для OpenSSH. Телефон оттуда
берёт только две вещи (`RemoteCommand`, `core/RemoteSession.swift:4-17`):
- `argv[0] == "ssh"`, `argv[1]` = `-T` (без pty) или `-tt` (pty), `argc > 3`, иначе nil;
- **строка exec = `argv.last`**. Остальное (`-o BatchMode=yes`, `-o ConnectTimeout=5`, `-o LogLevel=ERROR`,
  имя хоста) встроенному клиенту не нужно.

Общий префикс argv (`core/RemoteSession.swift:286-294`): `ssh <-T|-tt> -o BatchMode=yes -o ConnectTimeout=5 <host>`.
`attachCommand` вставляет ещё `-o LogLevel=ERROR` перед хостом (`:211`). `host` проверяется: непустой, без
пробелов и управляющих символов, не начинается с `-` (`:297-312`).

PATH-префикс (`core/RemoteSession.swift:171-173`, `core/CommandPath.swift:11`, `core/CLIInstall.swift:10`):
`PATH="$PATH:/usr/local/bin:/opt/homebrew/bin:$HOME/.local/bin"`.

Кавычки (`core/CommandRestore.swift:261-282`):
- `shellQuotedLine(argv)` — каждое слово в `'…'`, внутренний `'` → `'\''`, слова через пробел;
- `accountShellQuoted` — то же, плюс `\` → `'\\'` (для fish/tcsh). Используется во внешнем слое
  `controlCommand` и phone-команд (`core/RemoteSession.swift:120-125,160-167`).

Строки exec для каждого вида канала, **[enc]** (последний элемент argv):

| канал | флаг | exec-строка |
|---|---|---|
| catalog stream (`catalogCommand`, `:62-67`) | `-T` | `'/bin/sh' '-c' 'PATH="$PATH:/usr/local/bin:/opt/homebrew/bin:$HOME/.local/bin" && exec agtermctl catalog subscribe'` |
| presentation stream (`presentCommand`, `:52-58`) | `-T` | `'/bin/sh' '-c' 'PATH="…" && exec agtermctl zmx present '\''<SESSION-UUID>'\'''` |
| one-shot control (`controlCommand(arguments:["version"])`, `:160-167`) | `-T` | `'/bin/sh' '-c' 'PATH="…" && agtermctl '\''version'\'' '\''--json'\'''` |
| pane attach (`attachCommand`, `:191-213`) | `-tt` | см. §3.2 |

`controlCommand` всегда добавляет `--json`, операнды идут после `--` (`:157-167`). Ответ — одна строка
`ControlResponse` JSON, а iPhone читает последнюю строку stdout (`HostSessions.swift:267-273`). Другие one-shot,
которые шлёт телефон: `question answer --pane-id <UUID>` с JSON ответа на stdin (`HostSessions.swift:256-265`),
`phone upgrade --key <line>` (`HostLink.swift:213-225`, `core/RemoteSession.swift:116-118`). Presence и прочие
см. в спеках других областей.

Справка по ключу телефона: в `authorized_keys` он стоит строкой с опциями `restrict,pty`, а `phone upgrade`
обновляет опции. Подробнее `rules:2685-2688`. **НЕ ТОЧНО**: полный набор опций лежит в `AuthorizedPhones.options`,
я его не читал.

---

## 2. Catalog stream

### 2.1 Что сначала: `version`

На каждое соединение `HostSessions.loadServed` (`ios/App/Sessions/HostSessions.swift:403-442`):
1. one-shot `agtermctl version --json` (§1.4);
2. `Host.Kind.probe` (`ios/App/Hosts/HostStore.swift:97-104`):
   - status != 0, не JSON или `ok != true` → `.noAnswer`;
   - есть `result.versions` → **agterm-server** (один каталог);
   - есть `result.macCatalog` → **Mac** (каталог на каждое окно);
   - иначе `.cannotServe` → «<host> cannot serve its sessions; update agterm there or run agterm-server».
3. Для Mac нужно ещё `result.macCatalog.windows == true` (`HostStore.swift:106-109`). Иначе показывается
   «Update agterm on <name> to see its sessions here» (`HostSessions.swift:433-436`).
4. `.noAnswer` при уже открытом фиде не трогает стрим: считается, что `everyWindow = true` (`:419-424`).
   Если фида ещё нет, состояние `.unanswered`.
5. server → `CatalogFeed(window: nil)`, Mac → `MacFeed`. Оба на `link.transport(.catalog)` (`:444-454`).

**[test]** ответ `version`:
- Mac: `{"ok":true,"result":{"macCatalog":{"server":"1","protocol":1,"catalog":1,"windows":true}}}`
  (`ios/Tests/HostSessionsTests.swift:16`)
- server: `{"ok":true,"result":{"versions":{"server":"1","protocol":1,"catalog":1}}}`
  (`ios/Tests/HostsModelTests.swift:69`)

Настоящий Mac отдаёт `macCatalog = {server: <версия app>, protocol: PresentationCodec.version (1),
catalog: CatalogCodec.version (1), live: originLiveActive(), statusSince: true, windows: true}`
(`agterm/Control/ControlServer+MacCatalog.swift:49-52`).

### 2.2 Транспорт и кадрирование

- Exec: `… exec agtermctl catalog subscribe`, без pty (§1.4). CLI шлёт `catalog.subscribe` в сокет и дальше
  просто мостит stdin/stdout ↔ сокет. Если хост отказал до старта стрима, CLI выходит с ненулевым кодом,
  причина в stderr (`agtermCore/Sources/agtermctlKit/CatalogCommands.swift:113-132`). Mac перед ответом читает
  инвентарь zmx и при ошибке отвечает `ok:false` «<host> could not list its sessions»
  (`ControlServer+MacCatalog.swift:58-64`). Телефон видит это как закрытие канала → backoff.
- NDJSON: один кадр = одна строка UTF-8 JSON + `\n`, в обе стороны. Лимит кадра 256 KiB (`<` при кодировании,
  `<=` при декодировании) (`core/CatalogFrames.swift:499-517`).
- Клиент говорит первым: hello уходит сразу после open (в очередь до started). Сервер закрывает стрим, если
  hello нет **10 с** (`ControlServer.swift:113` `presentationHelloDeadline = 10`;
  `core/CatalogStream.swift:290-297`). Первый кадр, который не hello, тоже закрывает стрим (`:107-111`).
  Нераспознанный кадр от клиента закрывает стрим (`:92-97`).
- Очередь на запись у сервера: 256 строк, write timeout 5 с (`core/CatalogStream.swift:42-43`). Если не
  влезает, подписчик «stalled» и стрим закрывается (`core/CatalogHub.swift:181-193`).

### 2.3 Типы кадров (`CatalogFrame`, `core/CatalogFrames.swift:328-344`, декодер `:357-418`, энкодер `:420-496`)

Дискриминатор — поле `"kind"`.

| `kind` | направление | поля |
|---|---|---|
| `hello` | ↔ | `hello: CatalogHello` |
| `snapshot` | S→C | `snapshot: CatalogSnapshot` |
| `snapshot.chunk` | S→C | `index: Int`, `data: String` (base64 куска JSON снапшота) |
| `snapshot.commit` | S→C | `epoch: String`, `rev: Int`, `chunks: Int` |
| `ping` / `ack` | ↔ | — |
| `refused` | S→C | `reason: String`, `final: Bool` |
| `catalog.windows` | S→C | `windows: [CatalogWindowEntry]` |
| `catalog.window` | ↔ | `window: UUID`, `frame: CatalogFrame` (вложенный кадр целиком) |
| дельты (§2.6) | S→C | `epoch`, `rev` + поля изменения |
| любой другой | S→C | → `.unknown(kind, epoch?, rev?)`, это **не ошибка** (`:375-379`) |

`catalog.skip` — известный неизвестный вид (`CatalogFrame.skipKind`, `:348`): ревизия без изменений для этого
зрителя. Сдвигает курсор (§2.7).

UUID кодируются как `uuidString` Foundation, то есть **ВЕРХНИЙ регистр** с дефисами. Decoder принимает и
нижний регистр.

### 2.4 `CatalogHello` (`core/CatalogFrames.swift:300-324`)

| поле | тип | кто ставит |
|---|---|---|
| `version` | Int | обе стороны. Клиент шлёт `CatalogCodec.version = 1` (`:500`). Сервер отвечает `min(клиент, свой)`. `< 1` → сервер отклоняет (`core/CatalogHub.swift:125`) |
| `epoch` | String? | только ответ сервера на подписку каталога |
| `versions` | `CatalogVersions`? | только ответ сервера |
| `pageRows` | Bool? | клиент: «показываю page-строки». Без него сервер вырезает page-строки (§2.9) |
| `window` | String? (UUID) | клиент: окно Mac для одиночной подписки. iPhone ставит только в `CatalogFeed` (а для server там `nil`) |
| `activity` | Bool? | клиент: присылать `context`, `status`, `statusSince`, `question`. Подписывает на **отдельный hub с epoch `<epoch>.activity`** (§2.8) |
| `windows` | Bool? | клиент: режим «все окна Mac» в одном стриме (§2.5) |

`CatalogVersions` (`:5-29`; ключ `protocolVersion` в JSON называется `"protocol"`):
`server: String`, `protocol: Int`, `catalog: Int`, `live: Bool?` (только Mac), `statusSince: Bool?`, `windows: Bool?`.

Что шлёт iPhone, **[enc]**:
- agterm-server (`ios/App/Sessions/CatalogFeed.swift:56`, `window = nil`):
  `{"hello":{"activity":true,"pageRows":true,"version":1},"kind":"hello"}`
- Mac, внешний hello (`ios/App/Sessions/MacFeed.swift:74`):
  `{"hello":{"activity":true,"version":1,"windows":true},"kind":"hello"}`
- Mac, запрос одного окна (`MacFeed.swift:233`):
  `{"frame":{"hello":{"activity":true,"pageRows":true,"version":1},"kind":"hello"},"kind":"catalog.window","window":"55555555-5555-5555-5555-555555555555"}`

### 2.5 Подписка на окна Mac (all-windows)

Сервер (`core/CatalogStream.swift:163-248`, `rules:2936-2943`):
1. Внешний hello с `windows:true` → `catalogWindows`. Если на Mac выключены Live sessions:
   `refused(final:true)` «<host> does not run Live sessions, which a remote window needs»
   (`ControlServer+MacCatalog.swift:15-19`, `core/WindowLibrary+OriginCatalog.swift:17-24`).
   agterm-server на `windows` всегда отвечает `refused(final:true)` «this host serves one catalog, not windows»
   (`core/CatalogStream.swift:276-278`).
2. Иначе сервер отправляет hello **без epoch** (`version`, `versions`) и затем `catalog.windows` (`:167-171`).
   Список окон: только локальные открытые окна Mac в их порядке (`core/WindowLibrary+OriginCatalog.swift:30-32`).
   При открытии, закрытии или переименовании окна приходит новый `catalog.windows` целиком (`:143-147`,
   `ControlServer+MacCatalog.swift:23-32`). Окна, которых больше нет в списке, сервер отписывает сам.
3. Клиент просит окно: `catalog.window{window, frame: hello{…}}`. Сервер подставляет `window` и снимает
   `windows`, затем подписывает обычным путём (`:204-224`). Повторный wrapped hello для уже подписанного окна =
   **переподписка заново** (новый hello + полный снапшот). Так делается refresh одного окна (`:202-205`,
   `rules:2939-2940`).
4. Все кадры окна идут обёрнутыми в `catalog.window`, включая ping/ack, refused и chunk-и (`:236-248`).
   Если снапшот в обёртке не влезает в 256 KiB, он идёт chunk-ами, **каждый chunk тоже обёрнут** (`:241-245`).
5. Отказ по окну: `catalog.window{refused}`. Если окно закрыто — `final:false`, «window <name> is closed on <host>»
   (`ControlServer+MacCatalog.swift:231-232`). Если нет окна, окно remote и т.п. — `final:true`
   (`core/WindowLibrary+OriginCatalog.swift:5-26`).
6. Если любое окно застряло (очередь полна), закрывается **весь** стрим (`core/CatalogStream.swift:251-270`).

Клиент `MacFeed` (`ios/App/Sessions/MacFeed.swift`):
- Окна запрашиваются **по одному**: следующее — только после полного снапшота или отказа по текущему
  (`askNext`/`advance`, `:236-247`; при `catalog.windows` новые окна встают в очередь, `:211-227`).
- `unanswered[window]` считает отправленные wrapped hello. Пока не пришёл ответ на **последний** из них, все
  кадры окна, кроме `hello` и `refused`, отбрасываются (`:142-149`). Это защита от хвоста старой подписки.
- Wrapped `ping` → wrapped `ack` всегда, даже для окна, от которого отказались (иначе Mac закроет весь стрим)
  (`:137-141`). Но только для окон из текущего списка (`:136`).
- Если кадры окна не удаётся отследить (gap, чужой epoch, нечитаемый или слишком большой снапшот): окно
  запрашивается заново до `rereads = 2` раз, потом от него отказываются с текстом «<host> sent <name>'s sessions
  in a form this iPhone cannot read». Остальные окна не трогаются (`:21, 182-192`).
- `refused(final:false)` по окну, которое ещё есть в списке: повтор через backoff
  `RemoteRetryBackoff.delay(n)` (`:196-208`).
- Внешний кадр, который не удалось декодировать, или внешний `refused(final:false)` → весь стрим заново через
  backoff (`:116, 128-129, 255-266`). Внешний `refused(final:true)` → отказ хоста, повтор только при следующем
  `connected()` (`:126-127, 249-252, 100-104`).

**[enc]** пример обмена с Mac (одно окно):
```
C> {"hello":{"activity":true,"version":1,"windows":true},"kind":"hello"}
S> {"hello":{"version":1,"versions":{"catalog":1,"live":true,"protocol":1,"server":"0.47.2","statusSince":true,"windows":true}},"kind":"hello"}
S> {"kind":"catalog.windows","windows":[{"id":"55555555-5555-5555-5555-555555555555","name":"Main"}]}
C> {"frame":{"hello":{"activity":true,"pageRows":true,"version":1},"kind":"hello"},"kind":"catalog.window","window":"55555555-5555-5555-5555-555555555555"}
S> {"frame":{"hello":{"epoch":"E1.activity","version":1,"versions":{…}},"kind":"hello"},"kind":"catalog.window","window":"55555555-…"}
S> {"frame":{"kind":"snapshot","snapshot":{…см. §2.6…}},"kind":"catalog.window","window":"55555555-…"}
S> {"frame":{"kind":"ping"},"kind":"catalog.window","window":"55555555-…"}
C> {"frame":{"kind":"ack"},"kind":"catalog.window","window":"55555555-…"}
S> {"kind":"ping"}
C> {"kind":"ack"}
S> {"frame":{"final":false,"kind":"refused","reason":"window Main is closed on Mac"},"kind":"catalog.window","window":"55555555-…"}
```
`<epoch>` у Mac — это `ControlServer.originEpoch`, у activity-hub с суффиксом `.activity`
(`core/OriginCatalog.swift:11-18`). Формат строки epoch непрозрачный, сравнивать только на равенство.

### 2.6 Снапшот и модель данных

`CatalogSnapshot` (`core/CatalogFrames.swift:242-260`): `epoch: String`, `rev: Int`, `catalogID: UUID` (у Mac =
id окна, `core/OriginCatalog.swift:88`), `versions: CatalogVersions`, `workspaces: [CatalogWorkspace]`,
`recent: [ControlRecentItem]?`.

`CatalogWorkspace` (`:210-230`): `id: UUID`, `name: String`, `tint: String?` (`""` = нет; nil — старый сервер),
`tintOn: [String]?` (`icon`, `name`), `root: Bool?` (true — корневой контейнер, показывается без заголовка и
первым, `ios/App/Sessions/SessionList.swift:113-115`), `sessions: [CatalogSession]`.

`CatalogSession` = поля `CatalogSessionFields` **на одном уровне** + `panes: [CatalogPane]`. Primary-панель
нормализуется в начало (`:175-208`).

`CatalogSessionFields` (`:69-126`):

| поле | тип | смысл |
|---|---|---|
| `id` | UUID | id сессии на origin |
| `name` | String | итоговая метка (с учётом заголовка терминала) |
| `customName` | String? | ручное имя, `""` если нет. nil — старый сервер, тогда ручным считается `name` (`rules:2896-2899`) |
| `parent` | UUID? | companion: родительская сессия |
| `cwd` | String | |
| `primary` | UUID | identity левой панели. У page-строки = собственный `id` |
| `axis` | String? | только при наличии сплита: `"vertical"` (left/right) или `"horizontal"` (top/bottom) (`core/SplitAxis.swift:3-6`) |
| `shown` | Bool | показан ли сплит |
| `lifecycle` | `"live"` \| `"ended"` | `ended` — все панели исчезли без выхода shell, либо все `held` (`core/CatalogProjection.swift:176-179`) |
| `scratch` | `CatalogScratch`? | `{pane: CatalogPane, shown: Bool}` |
| `page` | `CatalogPage`? | page-строка: `{kind: "file"\|"url", identity: String, endpoint}`; панелей нет |
| `flagged` | Bool? | |
| `tint` / `tintOn` | String? / [String]? | имя цвета (`red orange yellow green blue purple gray teal pink brown indigo mint`) или `#rrggbb` (`core/SidebarTint.swift:5-6,13-32`) |
| `context` | String? | **только при `activity`**: строка контекста агента |
| `status` | `CatalogStatus`? | **только при `activity`**. nil = idle |
| `statusSince` | Double? | **только при `activity`**: epoch-секунды, когда статус принял текущее значение (idle тоже). nil = не менялся с запуска origin (`rules:2692-2697`) |
| `question` | `CatalogQuestion`? | **только при `activity`**: удержанный вопрос агента |

Поля `foreground`, имени процесса и т.п. в каталоге **нет**. `foreground` есть только в `zmx tree`
(`ControlRemotePane`, `core/ControlPayloads.swift:125-138`). Имя workspace у строки берётся из родительского
`CatalogWorkspace`.

`CatalogStatus` (`:130-147`): `state: "active"|"completed"|"blocked"` (`idle` по проводу не приходит, вместо
него status = nil, `core/CatalogProjection.swift:72-80`); `pane: "<UUID>"|"scratch"`
(`core/PresentationFrames.swift:5-37`); `color: String?` (`#rrggbb`); `shape: String?` (`circle square triangle
triangle-down play diamond capsule seal star bolt bell checkmark`, неизвестную форму надо терпеть,
`core/AgentStatus.swift:116-119`); `blink: Bool?` (только true или отсутствует).
Ранг внимания: blocked 0 < active 1 < completed 2 < idle 3 (`core/AgentStatus.swift:57-63`).

`CatalogPane` (`:49-66`): `identity: UUID`, `daemon: String` (`"agterm-" + 32 hex в нижнем регистре, без
дефисов`, `core/ZmxSupport.swift:5,320-322,363-365`; у scratch на agterm-server `"agterm-scratch-…"`, `:346`),
`endpoint: {executable: String, socketDirectory: String}` (`core/ControlPayloads.swift:114-125`),
`pendingMessages: Int?`, `held: Bool?` (только Mac: демон не запущен, панель **не аттачить**).

`CatalogQuestion` (`core/HeldQuestions.swift:17-48`): `ask: PresentationAsk` (структура описана в спеке
presentation), `pane: UUID`, `expires: Double?` (epoch-сек), `context: String?`. Если строка не влезает в кадр,
сервер сначала выкидывает `context`, потом весь `question` (`core/CatalogProjection.swift:57-70`).

`ControlRecentItem` (`core/ControlRecent.swift:7-17`): `id, kind, title, subtitle?, closedAt: Double,
workspaceID, sessionIDs: [String], host?`.

**[enc]** снапшот (развёрнут для чтения; по проводу одна строка):
```json
{"frame":{"kind":"snapshot","snapshot":{"catalogID":"55555555-5555-5555-5555-555555555555","epoch":"E1.activity",
 "recent":[],"rev":0,
 "versions":{"catalog":1,"live":true,"protocol":1,"server":"0.47.2","statusSince":true,"windows":true},
 "workspaces":[{"id":"44444444-4444-4444-4444-444444444444","name":"Default","root":true,"tint":"",
  "sessions":[{"axis":"vertical","context":"Running tests","customName":"","cwd":"/Users/me/src/api","flagged":false,
   "id":"33333333-3333-3333-3333-333333333333","lifecycle":"live","name":"api",
   "panes":[
    {"daemon":"agterm-11111111111111111111111111111111",
     "endpoint":{"executable":"/Applications/agterm.app/Contents/MacOS/zmx","socketDirectory":"/Users/me/Library/Application Support/agterm/zmx-1a2b3c"},
     "identity":"11111111-1111-1111-1111-111111111111"},
    {"daemon":"agterm-22222222222222222222222222222222","endpoint":{…},"held":true,
     "identity":"22222222-2222-2222-2222-222222222222"}],
   "primary":"11111111-1111-1111-1111-111111111111","shown":true,
   "status":{"blink":true,"color":"#ff5f57","pane":"11111111-1111-1111-1111-111111111111","shape":"circle","state":"blocked"},
   "statusSince":1765900000.5,"tint":""}]}]}},
 "kind":"catalog.window","window":"55555555-5555-5555-5555-555555555555"}
```

### 2.7 Снапшот, дельты, epoch и rev

Сервер (`core/CatalogHub.swift`):
- `subscribe`: сначала публикует накопленные изменения остальным, потом шлёт новому подписчику `hello{epoch,
  versions}` и снапшот на текущем `rev`. Снапшот целиком или chunk-ами (`:124-143`).
- `refresh`: каждое изменение = своя ревизия `rev+1` и свой кадр-дельта (`:69-92`). Порядок изменений задаёт
  `changes(to:)` (`core/CatalogDiff.swift:56-110`): удаления сессий → новые/изменённые workspace → добавления и
  перемещения сессий → pane-изменения и `session.changed` → `session.order` → удаление workspace →
  `workspace.order` → `recent.changed`.
- Новый процесс = новый epoch, ревизии начинаются заново и между epoch-ами не сравниваются (`:240-241` в
  `CatalogFrames.swift`).
- Chunk-и: снапшот кодируется в JSON (sortedKeys), режется по **128 KiB сырых байт**, каждый кусок в base64.
  Индексы с 0 подряд, затем `snapshot.commit{epoch, rev, chunks=N}` (`core/CatalogFrames.swift:502-540`). При
  сборке epoch/rev из commit должны совпасть с epoch/rev внутри снапшота (`:565-571`).

Клиент `CatalogCursor` (`ios/App/Sessions/CatalogCursor.swift`):
- `hello` → проверка версий (§4) и запоминание `helloEpoch` (`:52-55`).
- Снапшот (целый или собранный) принимается, только если его epoch == `helloEpoch`, иначе resubscribe
  (`:100-104`). Целый `snapshot` сбрасывает недособранные chunk-и (`:56-58`).
- Chunk-и: суммарно ≤ **8 MiB** base64-текста, индекс строго следующий, иначе resubscribe (`:21, 59-65`).
- Дельта `{epoch, rev}` (`:70-75, 93-98`):
  - снапшота ещё нет → игнор;
  - epoch ≠ epoch снапшота → **gap** → resubscribe;
  - `rev <= current` → дубль, игнор;
  - `rev == current+1` → `apply` и `rev = current+1`;
  - иначе → gap → resubscribe.
- `.unknown` с epoch и rev (включая `catalog.skip`) сдвигает rev по тем же правилам, но ничего не меняет
  (`:76-81`). `.unknown` без epoch/rev, а также `ack`, `windows`, `window` внутри курсора игнорируются (`:82-83`).
- Нечитаемая строка → resubscribe (`:44-46`).

**[test]** `ios/Tests/CatalogCursorTests.swift:16-31`: после снапшота с rev 1 `catalog.skip` rev 2 → `.none`,
затем `session.changed` rev 3 → `.changed`. Дельта `(e1, 4)` или `(e2, 2)` после rev 1 → `.resubscribe`.

**[test]** неизвестный вид декодируется как `.unknown`: `{"kind":"session.teleported","epoch":"e1","rev":3,"id":"x"}`
(`agtermCore/Tests/agtermCoreTests/CatalogFramesTests.swift:27`). Старые `versions` без новых полей:
`{"server":"1.0.0","protocol":1,"catalog":1}` (`:34`).

`CatalogFeed` (server-режим, `ios/App/Sessions/CatalogFeed.swift`):
- resubscribe или закрытие канала → `ended`: закрыть, `failures += 1`, через
  `RemoteRetryBackoff.delay(failures)` открыть заново (`:112-123`). Полный снапшот обнуляет `failures` (`:92`).
- `refused(final:true)` → `refusal`, повтор только на `connected()`. `refused(final:false)` →
  `events.windowClosed` (`:102-107, 76-80`).
- Последний снапшот хранится между переподписками и помечается `fresh=false` (`:22-25, 61-72`).

### 2.8 Дельты (`CatalogChange`, `core/CatalogFrames.swift:263-298`; применение — `core/CatalogDiff.swift:6-52`)

У каждого кадра есть `kind`, `epoch`, `rev`, плюс поля:

| `kind` | поля | apply |
|---|---|---|
| `workspace.added` | `workspace: CatalogWorkspace` (сессий нет, они придут следом), `index` | удалить с тем же id, вставить по `clamp(index)` |
| `workspace.changed` | `id`, `name`, `tint?`, `tintOn?` | **заменить** name/tint/tintOn (отсутствующий tint → nil) |
| `workspace.removed` | `id` | |
| `workspace.order` | `ids: [UUID]` | перечисленные вперёд в этом порядке, остальные следом в прежнем |
| `session.added` | `session: CatalogSession`, `workspace`, `index` | удалить везде по id, вставить в workspace по `clamp(index)` |
| `session.changed` | `session: CatalogSessionFields` (**без `panes`**) | заменить поля целиком, панели оставить |
| `session.removed` | `id` | |
| `session.moved` | `id`, `workspace`, `index` | перенести строку |
| `session.order` | `ids`, `workspace` | как `workspace.order` |
| `pane.added` / `pane.changed` | `pane: CatalogPane`, `session` | upsert по identity, потом нормализовать primary |
| `pane.removed` | `identity`, `session` | |
| `recent.changed` | `recent: [ControlRecentItem]` | заменить |

Изменение, которое ссылается на отсутствующий объект, ничего не делает (`CatalogDiff.swift:4-5`).

Поскольку `session.changed` заменяет поля целиком, при `activity` смена статуса = `session.changed` со всеми
полями. Статус → idle выглядит как отсутствие ключа `status`.

**[enc]**:
```
{"frame":{"epoch":"E1.activity","kind":"session.changed","rev":1,"session":{"axis":"vertical","context":"idle","customName":"","cwd":"/Users/me/src/api","flagged":false,"id":"33333333-3333-3333-3333-333333333333","lifecycle":"live","name":"api","primary":"11111111-1111-1111-1111-111111111111","shown":true,"statusSince":1765900000.5,"tint":""}},"kind":"catalog.window","window":"55555555-…"}
{"frame":{"epoch":"E1.activity","identity":"22222222-2222-2222-2222-222222222222","kind":"pane.removed","rev":2,"session":"33333333-3333-3333-3333-333333333333"},"kind":"catalog.window","window":"55555555-…"}
{"frame":{"epoch":"E1.activity","ids":["33333333-3333-3333-3333-333333333333"],"kind":"session.order","rev":3,"workspace":"44444444-4444-4444-4444-444444444444"},"kind":"catalog.window","window":"55555555-…"}
{"data":"eyJlcG9jaCI6","index":0,"kind":"snapshot.chunk"}
{"chunks":3,"epoch":"E1","kind":"snapshot.commit","rev":7}
{"epoch":"E1","kind":"catalog.skip","rev":8}
```

### 2.9 activity и pageRows

- `activity:true` → сервер подписывает на `activityHub` (epoch `<originEpoch>.activity`). Это отдельная
  нумерация ревизий: смена статуса не двигает rev обычного каталога (`ControlServer+MacCatalog.swift:39`,
  `agtermCore/Sources/AgtermServerKit/ServerStreams.swift:49-61`, `core/OriginCatalog.swift:13-18`, `rules:2692-2693`).
  Без `activity` полей `context`/`status`/`statusSince`/`question` не будет (`core/CatalogProjection.swift:47-49`).
  iPhone **всегда** шлёт `activity:true` (§2.4).
- Без `pageRows:true` сервер вырезает page-строки, а их companion-ы получают `parent=nil`. Ревизии те же:
  сначала дельты отфильтрованного каталога, потом `catalog.skip` на каждую оставшуюся. Если отфильтрованный
  diff длиннее полного, вместо него шлётся отфильтрованный снапшот на `rev` (`core/CatalogHub.swift:94-119`,
  `rules:2908-2912`). iPhone шлёт `pageRows:true` (на внешнем all-windows hello флаг не нужен).

### 2.10 Heartbeat

- Сервер раз в **10 с** (`core/CatalogStream.swift:44, 326-339`) делает два прохода:
  - каждый hub пингует своих подписчиков. На all-windows это **обёрнутый** ping окна. Если первый
    неотвеченный ping старше **30 с** (`staleTimeout: 30`, `ControlServer+MacCatalog.swift:208`;
    `agtermCore/Sources/AgtermServerKit/ServerStreams.swift:49`), подписчик сбрасывается: `close(.stale)` закрывает весь стрим
    (`core/CatalogHub.swift:159-169`, `core/CatalogStream.swift:267-270`);
  - all-windows-стрим пингует сам себя внешним `ping`. Правило то же: 30 с без `ack` → закрыть
    (`core/CatalogStream.swift:151-161, 282`).
- На любой `ack` сервер снимает метку ожидания. На `ping` от клиента отвечает `ack` (`core/CatalogHub.swift:149-156`,
  `core/CatalogStream.swift:182-185`). iPhone сам ping не шлёт, только отвечает: `ack` на внешний, обёрнутый
  `ack` на обёрнутый (`CatalogCursor.swift:84-85`, `MacFeed.swift:124-125, 137-141`).
- Клиентский watchdog: **35 с** тишины (любая строка сбрасывает таймер) → переоткрыть стрим без backoff
  (`CatalogFeed.swift:11, 125-132`; `MacFeed.swift:268-275`).

### 2.11 Как из каталога строится список (для UI, `ios/App/Sessions/SessionList.swift`)

- Порядок: сначала workspace с `root:true`, потом остальные (`:113-115`). Внутри workspace companion идёт сразу
  под родителем с отступом 1. Companion, чей родитель не в этом workspace, выводится сверху (`:124-138`).
- «Needs you»: live-сессии, где `question != nil` или `status.state == blocked` (`:119-122`).
- Худший статус хоста: минимальный `attentionRank` среди не-idle по свежим каталогам (`:108-111`,
  `HostSessions.swift:120-127`).
- Строка открываема как панель, если: `lifecycle == live`, `panes` непуст и есть панель с `held != true`
  (`HostSessions.swift:213-216`). Page-строки (`page != nil`) открываются как page-сессия (`:179-197`).

---

## 3. Attach к панели

### 3.1 Какая панель

`PaneSession.init` (`ios/App/Terminal/PaneSession.swift:148-157`): берётся явно указанная панель; если её нет,
то `status.pane`; среди панелей без `held` — первая подходящая, иначе первая не-held, иначе `panes[0]`.
Endpoint и имя демона берутся **из той же `CatalogPane`**: `pane.endpoint`, `pane.daemon` (`:563`).

Перед attach запускается presentation-стрим `zmx present <session-uuid>` (`:197-217`). Attach стартует только
после «agreement» хоста по presentation (§4, `:532-542, 559-560`).

### 3.2 argv attach (`core/RemoteSession.swift:191-213`)

```
ssh -tt -o BatchMode=yes -o ConnectTimeout=5 -o LogLevel=ERROR <host> <LINE>
LINE = shellQuotedLine([
  "/usr/bin/env", "ZMX_SESSION=", "ZMX_SESSION_PREFIX=", "ZMX_NO_DETACH_KEY=1",
  "ZMX_DIR=" + pane.endpoint.socketDirectory,
  <lead.assignments: отсортированы по имени переменной>,
  pane.endpoint.executable, "attach", pane.daemon,
  "/bin/sh", "-c", "printf '%s\\n' 'agterm: remote session is gone'; exit 1"
])
```
- `-tt` → pty обязателен. Без pty телефон attach не запустит: «not a pty command» (`HostLink.swift:172-175`).
- Хвост `/bin/sh -c …` — защита от создания: если демон пропал, стоковый `zmx attach` создал бы новый shell, а
  здесь выйдет с кодом 1 и текстом (`core/RemoteSession.swift:180-183`).
- Проверки: `daemon` = `agterm-<32 hex>` или `agterm-scratch-<32 hex>`. Пути `executable` и `socketDirectory` без
  управляющих символов, пробелы разрешены (`:195-198, 317-320`).
- Lead-переменные (`core/ZmxLead.swift:16-51`): `ZMX_MANAGED=<nonce>` всегда; `ZMX_MANAGED_CLAIM=1` если
  `claim`; `ZMX_MANAGED_RECLAIM=<старый nonce>` если `reclaim`. Nonce = UUID без дефисов, в нижнем регистре
  (32 hex) (`:37-39`). Демон принимает только `[A-Za-z0-9-]` длиной 1…64 (`0001-explicit-leadership.patch:862,
  874-889`).

**[enc]** exec-строка, открытие с захватом лидерства:
```
'/usr/bin/env' 'ZMX_SESSION=' 'ZMX_SESSION_PREFIX=' 'ZMX_NO_DETACH_KEY=1' 'ZMX_DIR=/Users/me/Library/Application Support/agterm/zmx-1a2b3c' 'ZMX_MANAGED=0123456789abcdef0123456789abcdef' 'ZMX_MANAGED_CLAIM=1' '/Applications/agterm.app/Contents/MacOS/zmx' 'attach' 'agterm-11111111111111111111111111111111' '/bin/sh' '-c' 'printf '\''%s\n'\'' '\''agterm: remote session is gone'\''; exit 1'
```
**[enc]** переподключение с возвратом лидерства (новый nonce, CLAIM нет):
```
'/usr/bin/env' 'ZMX_SESSION=' 'ZMX_SESSION_PREFIX=' 'ZMX_NO_DETACH_KEY=1' 'ZMX_DIR=…' 'ZMX_MANAGED=fedcba9876543210fedcba9876543210' 'ZMX_MANAGED_RECLAIM=0123456789abcdef0123456789abcdef' '/Applications/agterm.app/Contents/MacOS/zmx' 'attach' 'agterm-11111111111111111111111111111111' '/bin/sh' '-c' 'printf '\''%s\n'\'' '\''agterm: remote session is gone'\''; exit 1'
```

Обёртку `attachPaneCommand` с `$ka`, `RemoteLinkNotice` (`agterm-remote;<nonce>:lost`) и сбросом режимов
использует только Mac-вьюер, iPhone её **не** использует (`core/RemoteSession.swift:229-254` против
`PaneSession.swift:563`).

### 3.3 Размер pty

- Первый размер = сетка, которая влезает в разложенную панель (`PaneSession.grid(cols:rows:)`, `:238-242`).
  Attach не стартует, пока сетки нет (`:560`). `pty-req` уходит с этими cols/rows (`HostLink.swift:163-180`).
- Дальше при каждом изменении шлётся `window-change` (`AttachLink.resize`, `AttachLink.swift:163-181`). zmx
  применяет размер только от лидера (`core/ZmxLead.swift:4-6`). Телефон считает панель resizable, только когда
  лидирует сам и поверх нет ask (`PaneSession.swift:184-185`).

### 3.4 Когда claim, когда reclaim (`PaneSession.swift`)

- `claiming = true` при открытии из списка, Take back, переключении сплита, Retry (`:116-118, 188-195`).
  Переподключение никогда не делает claim, только reclaim.
- `ZmxLeadAttachment(claim: claiming && reclaim == nil, reclaim: reclaim)`, nonce каждый раз новый (`:561`).
- Что делать после конца attach (`:697-714`):
  - `.refused` → ошибка;
  - `.exit(code)` → «judge»: свежий снапшот каталога (`lookup(fresh:)`, ждём до 5 с,
    `HostSessions.swift:38, 308-322`). Сессии нет → `gone`. Сессия `ended`, или панель с тем же identity
    сменила `daemon`, или стала `held` → `gone`. Панели нет → переключиться на sibling без claim. Иначе
    повторный attach с reclaim (`:739-768, 770-780`);
  - `.lost` → повтор attach через backoff, пока соединение живо, с `reclaim = reclaimAfterDrop` (`:709-727`).
- `reclaimAfterDrop` (`core/ZmxLead.swift:99-103`): если был лидером, свой nonce. Если отчёта не было: свой
  nonce при claim, иначе тот `reclaim`, с которым пришёл. Follower/unowned → nil.
- Ещё один случай: attach открылся на alternate screen и потом вернулся на основной. Тогда один раз без
  claim, с `reclaim = свой nonce` (`PaneSession.swift:647-654`).
- Дедлайн открытия: **10 с** до первого отчёта о роли, иначе ошибка «did not open … in time»
  (`PaneSession.swift:71, 219-236`).

### 3.5 Отчёты о роли (зарезервированный заголовок)

zmx-клиент с `ZMX_MANAGED` вставляет в поток pty OSC 2 (`0001-explicit-leadership.patch:773-778, 958-964`):
```
ESC ] 2 ; zmx-role;<nonce>:<unowned|leader|follower>:<generation> ESC \
```
- Вставляется только на границе, где не режется escape-последовательность или UTF-8. Если программа «застряла»
  внутри escape дольше 250 мс, перед отчётом шлётся `CAN` (0x18) (`DEADLINE_MS = 250`, `:860, 912-955`).
  Устаревший неотправленный отчёт заменяется новым.
- Парсинг (`core/ZmxLead.swift:57-75`): заголовок начинается с `zmx-role;`, ровно 3 поля через `:`, nonce
  непустой, role из enum, generation — `UInt32`.
- Принимать только при `nonce == nonce текущего attach`. Более старую generation отбрасывать. Смена роли —
  событие (`core/ZmxLead.swift:107-116`). `LeadTracker` вдобавок ловит `regained`: снова leader с большей
  generation без промежуточного отчёта о потере (`ios/App/Terminal/LeadTracker.swift:25-34`,
  `PaneSession.swift:590-611`).
- `leader` → ввод открыт, `phase = .live`, через 0,5 с тишины готов к печати (`PaneSession.swift:69, 613-628`).
  `follower`/`unowned` → ввод закрыт, `phase = .takenBack` (`:630-639`). Managed-клиент становится лидером
  **только** через claim или reclaim, печатью и ресайзом лидерство не берётся. Ввод follower-а демон
  отбрасывает (`rules:2955-2960`, `0001…patch:224, 327-328`).
- 0008: клиент шлёт демону `Identity` (tag 27) с nonce и, при `ZMX_MANAGED_RECLAIM`, `\n<старый nonce>`. Демон
  отдаёт лидерство, если лидер — этот старый attach, либо лидер взял свободную сессию без claim и с тех пор не
  получал ни клавиш, ни paste, ни нажатий мыши. Иначе attach как обычно (`scripts/zmx-patches/README.md:61-66`,
  `0008-reclaim-dropped-lead.patch:5-15, 248-257`).
- Демон убирает `ZMX_MANAGED*` из окружения shell, чтобы вложенный `zmx attach` не перехватил токен
  (`0001…patch:9-12`).
- Отчёты приходят в обычном выводе. Терминальный эмулятор Android должен перехватить OSC 2 с этим префиксом и
  **не показывать** его как заголовок. iPhone забирает заголовки через `screen.titles` (`PaneSession.swift:573`).

---

## 4. Проверки версий и совместимости

| где | условие | что видит пользователь |
|---|---|---|
| `version` (`HostStore.swift:97-104`) | нет ни `versions`, ни `macCatalog` | «<host> cannot serve its sessions; update agterm there or run agterm-server» (`HostSessions.swift:415-417`) |
| `version` | Mac без `macCatalog.windows == true` | «Update agterm on <name> to see its sessions here» (`HostSessions.swift:433-436`) |
| catalog hello (`CatalogCursor.refusal`, `CatalogCursor.swift:29-38`) | `versions == nil` | как в первой строке |
| | `versions.catalog` не в `1…CatalogCodec.version (1)` | «<host> speaks catalog N, this iPhone speaks catalog 1» |
| | `versions.protocol < 1` | «<host> speaks presentation N, this iPhone speaks presentation 1» |
| Mac: hello при выключенном Live | `refused(final:true)` | «<host> does not run Live sessions, which a remote window needs» |
| presentation (`PaneSession.swift:532-549`) | origin не поддерживает `PresentationHub.asksOnlyKind`, либо соединение `.unsupported` | `phase = .needsUpdate` (подробно в спеке presentation) |
| `reportsChangeTimes` (`HostSessions.swift:111-115`) | все снапшоты с `versions.statusSince == true` | без этого фильтр «recent» выключен |

`versions.live` iPhone не проверяет: Mac без Live сам отказывает при hello.

---

## Открытые вопросы

1. `CatalogQuestion.ask` (`PresentationAsk`): структура и обработка ответа — в спеке presentation/asks. Здесь
   только оболочка.
2. Scratch (`CatalogScratch.pane`, демон `agterm-scratch-…` на agterm-server): открывает ли iPhone его как
   панель? В `PaneSession`/`HostSessions` я этого пути не нашёл. **НЕ ТОЧНО**, похоже, что нет.
3. Тип ключа телефона и опции `authorized_keys` (`restrict,pty`, `AuthorizedPhones.options`), а также как
   pairing кладёт ключ — вне этой спеки. Нужно, чтобы Android-ключ проходил те же опции (exec + pty-req
   разрешены, `env`/port-forward нет).
4. Строгий порядок «pty-req, success, exec» (§1.3): нужно убедиться, что выбранная Android SSH-библиотека
   (sshj/JSch/Apache MINA) даёт дождаться reply на pty-req до exec. Иначе возможна гонка, которой iPhone
   избегает намеренно.
5. Точная форма `stderr`/exit-кода `agtermctl catalog subscribe` при отказе до старта стрима (Mac `ok:false`):
   телефон видит только закрытие канала. Нужно ли показывать stderr? iPhone его только логирует.
6. `macCatalog.live == false`: iPhone всё равно открывает стрим и получает `refused(final:true)`. Можно отказывать
   заранее по `version`, но iPhone так не делает.
7. Поведение iPhone при `catalog.windows` с пустым списком: состояние `noOpenWindows`
   (`HostSessions.swift:84-91`). Отдельного кадра нет.
