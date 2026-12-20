# 02. Поток презентации (`zmx present`) и вопросы (asks / Claude AskUserQuestion)

Источник: чекаут agterm на коммите `5ae6af0` (= agterm 0.47.2). Ссылки `файл:строка` даны относительно корня чекаута,
с сокращениями:

- `Core/` = `agtermCore/Sources/agtermCore/`
- `Kit/` = `agtermCore/Sources/agtermctlKit/`
- `Srv/` = `agtermCore/Sources/AgtermServerKit/`
- `Mac/` = `agterm/Control/`
- `iOS/` = `ios/App/`, `iOSTests/` = `ios/Tests/`
- `rules` = `.claude/rules/control-api.md`, `plan` = `docs/plans/completed/20261201-ios-app.md`

Пометка **[проверено]** значит: JSON получен реальным кодом agtermCore (сборка пробного пакета против `agtermCore`,
`JSONEncoder` с `sortedKeys`, как в `PresentationCodec.encode`). **[неточно]** — вывод из чтения кода без прогона.

## 0. Главное за 30 секунд

1. Поток презентации = `ssh -T … agtermctl zmx present <SESSION_UUID>`, NDJSON в обе стороны, телефон говорит первым (`hello`).
2. Телефон — «активное зеркало» (`mode: "mirror"`): никогда не просит роль презентера, шлёт `lead.report`, ответы на
   asks и `status.clear`.
3. Без `asks.only` в ответном `hello` хоста телефон **не атакует панель** (не делает claim) и показывает «нужно обновить agterm».
4. **Вопрос Claude (AskUserQuestion) НЕ приходит по потоку презентации.** В 0.47.2 он «удерживается» (hold) для
   **списка сессий на телефоне** (каталог, `CatalogQuestion`), только пока никто не за Маком и телефон эту панель **не
   открыл**. Отвечают отдельной ssh-командой `agtermctl question answer --pane-id … --json` с JSON на stdin.
   Если телефон панель открыл — вопрос остаётся в терминале Claude (пользователь отвечает клавишами). План
   `plan:149-196` (ask.agent по потоку, 180 с) **устарел** — см. §3.0.
5. По потоку презентации приходят только обычные asks (`agtermctl ask …`) для панели, которую телефон ведёт (lead).
6. `device: "android"` хост **принимает** (hello декодируется), но молча превращает в «нет устройства» = «как Мак».
   Побочки — §5. Безопаснее слать `"iphone"` (открытый вопрос).

---

## 1. Открытие потока

### 1.1 Удалённая команда (argv)

`RemoteSession.presentCommand` (`Core/RemoteSession.swift:52-58`), вызывается телефоном с
`session: sessionID.uuidString` (`iOS/Terminal/PaneSession.swift:205`):

```
ssh -T -o BatchMode=yes -o ConnectTimeout=5 <host> '/bin/sh' '-c' 'PATH="$PATH:/usr/local/bin:/opt/homebrew/bin:$HOME/.local/bin" && exec agtermctl zmx present '<SESSION_UUID>''
```

- `-T` — без pty (pty испортил бы кадры), без дедлайна жизни (`Core/RemoteSession.swift:47-51`).
- PATH дописывается в конец (`Core/RemoteSession.swift:171-173`; `/usr/local/bin` = `CLIInstall.installDirectory`,
  `Core/CLIInstall.swift:10`; `/opt/homebrew/bin` — `Core/CommandPath.swift:11`).
- Последний аргумент — одна строка, экранированная `CommandRestore.shellQuotedLine(["/bin/sh","-c",chain])`;
  у телефона на Android свой ssh-клиент, ему нужна именно эта строка как remote command (см. `RemoteCommand(argv:)`,
  `Core/RemoteSession.swift:12-16`: `line` = последний элемент argv, `pty` = `-tt`). Точное экранирование
  `shellQuotedLine` не разбиралось **[неточно]** — повторить байт-в-байт или проверить на хосте.
- Сессия должна быть «plain» (`RemoteSession.isPlain`), иначе `invalidSession` (`Core/RemoteSession.swift:54`,
  хост: `Core/ControlDispatcher+Zmx.swift:36-43`, ошибки `"zmx.present requires a session"`, `"invalid session"`).

### 1.2 Что делает `agtermctl zmx present`

`Kit/ZmxCommands.swift:21-44` + `Kit/StreamBridge.swift`:

1. Подключается к unix-сокету приложения, шлёт `ControlRequest{cmd: zmx.present, target: <session>}`.
2. Читает **одну** строку ответа побайтно; при `ok:false` пишет причину в stderr и выходит ненулевым кодом,
   в stdout **ничего не пишет** (`Kit/StreamBridge.swift:14-28`, `:58-71`).
3. При `ok` — прозрачно копирует stdin→сокет и сокет→stdout (`Kit/StreamBridge.swift:30-56`). Конец stdin =
   shutdown сокета = хост видит уход зрителя.

Вывод для Android: stdout канала = только кадры; ненулевой exit-status + stderr = отказ (сессии нет, старый agterm и т.п.).

### 1.3 Фрейминг

`PresentationCodec` (`Core/PresentationFrames.swift:799-849`):

- NDJSON: один JSON-объект на строку, `\n` в конце (`:812-820`). Кодирование хоста: `sortedKeys`, `withoutEscapingSlashes`.
- Лимит строки `maxFrameBytes = 262144` (256 KiB) (`:808`); длиннее — ошибка `oversize`.
- `version = 1` (`:806`); согласование `min(ours, theirs)`, версия < 1 → отказ (`:835-838`, хост
  `Core/PresentationHub.swift:244-247`).
- Конверт каждого кадра: `{"kind": String, "gen": Int, "rev": Int, <ключ тела>: …}` (`Core/PresentationFrame+Codable.swift:3-13`).
  Ключ тела зависит от kind (таблица в §2).
- Неизвестный `kind` декодируется как `.unknown` и игнорируется (`Core/PresentationFrame+Codable.swift:74`,
  клиент: `Core/RemotePresentationClient.swift:504-508`). **Но известный kind с битым телом = ошибка декодирования
  всего кадра**: клиент рвёт линк и переподключается (`Core/RemotePresentationClient.swift:391-393`), хост закрывает
  поток (`Core/PresentationStream.swift:94-99`). Примеры [проверено]: `status.status:"thinking"` →
  `malformed("status.status: Cannot initialize AgentStatus …")`; `shape:"hexagon"` → то же для `StatusShape`;
  `hello.mode:"watcher"` → то же для `PresentationMode`.

**`gen` / `rev`:**

- Хост: `gen` = номер подписчика (поколение соединения, монотонный счётчик на хосте), `rev` = 0,1,2… внутри
  соединения (`Core/PresentationHub.swift:248-252`, `:590-597`).
- Клиент принимает первый `hello` как источник `gen`; дальше берёт кадр только если `gen` совпадает и `rev` строго
  растёт, иначе молча отбрасывает (`Core/RemotePresentationClient.swift:408-418`).
- Клиент шлёт **все** свои кадры с `gen` = полученный от хоста (до hello — 0) и `rev: 0` всегда
  (`Core/RemotePresentationClient.swift:587-590`). Хост проверяет только `gen` и отбрасывает кадр с чужим `gen`
  (`Core/PresentationHub.swift:439-440`). [проверено]: `lead.report` с `gen:0` после hello хостом проигнорирован.
  `rev` от клиента хост не смотрит.

### 1.4 Hello телефона

Строится в `RemotePresentationClient.launch` (`Core/RemotePresentationClient.swift:557-559`) с параметрами iPhone
`kinds: PresentationHub.phoneKinds, activeMirror: true, device: .iphone` (`iOS/Terminal/PaneSession.swift:206-208`).
Отправляется сразу после запуска ssh, до любых кадров хоста. [проверено]:

```json
{"gen":0,"hello":{"device":"iphone","kinds":["status","status.clear","context","layout","ask.form","ask.other","pending.snapshot","lead.report","offer.id","ended","asks.only","page.content","page.document","page.pdf","page.links","page.text","page.files","page.expand","page.forward","page.accept","appearance","page.request","page.rejected","page.close","page.closed","page.command","page.state"],"mode":"mirror","version":1},"kind":"hello","rev":0}
```

Поля `PresentationHello` (`Core/PresentationFrames.swift:45-58`): `version:Int`, `kinds:[String]`,
`mode:"mirror"|"presenter"`, `device:String?` (у Мака отсутствует).

Список kinds = `PresentationHub.phoneKinds` (`Core/PresentationHub.swift:108-111`). Зачем каждый:

| kind | зачем телефону | ссылка |
|---|---|---|
| `status` | статус агента сессии (`status` кадры) | `:91` |
| `status.clear` | хост принимает от телефона `status.clear`/`status.seen` | `:147-148` |
| `context`, `layout` | строка контекста; раскладка панелей (split) | `:91` |
| `ask.form` | умеет поле ввода, список выбора и cancel-роль; без него ask с формой/`cancelID` телефону не отдают | `:153-155`, `Core/AppStore+RemoteAsk.swift:139-147` |
| `ask.other` | умеет строку «Other» (свободный ответ) в списке; без него ask с `other` не отдают | `:156-158` |
| `pending.snapshot` | **и на маке**: без него уже открытые вопросы и страницы (заданные до входа телефона в панель, возвращённые при уходе) телефону не передаются — `takesHeldAsk` (`Core/ZmxLead.swift:340`) закрывает `offerAsk`, `moveRemoteAsk`, `offerPageCandidate`. Headless-хост (agterm-server) вдобавок отдаёт их пачкой `pending.chunk`/`pending.commit` (`{"pending":{"index","data"}}`, data — base64 куска JSON-массива кадров с gen/rev 0) | `:149-150` |
| `status`, `status.clear` | статус агента сессии (кадр `status`, поле снапшота) и сброс метки с телефона: `{"kind":"status.clear","status":{"reason":"select"}}` на готовности панели, затем `key`/`submit`/`interrupt` с `pane` на ввод; мак решает по своему правилу сброса (iOS `PaneSession.swift:749-780`; хаб принимает от зрителя с непустым `lead.report`, `PresentationHub.swift:490-492`). Android с 20.12; [проверено] на 0.48.0: метки «готово» и «ждёт» гаснут | `PresentationHub.swift:113` |
| `lead.report` | телефон сообщает, какие панели ведёт; работа маршрутизируется ему | `:130-131` |
| `offer.id` | эхо `offer` в каждом ответе, отличает повторное предложение той же работы | `:141-144` |
| `ended` | хост пришлёт `ended` вместо молчаливого закрытия при удалении сессии | `:120-121` |
| `asks.only` | «мне не слать overlay и pick»; только asks, звуки и страницы, которые умею | `:114-115`, `Core/ZmxLead.swift:245-254` |
| `page.*`, `appearance` | страницы (кратко §2.9) и цвета терминала хоста | `:112-113`, `:122-124`, `:161-182` |

Телефон **не** перечисляет: `hud`, `notify`, `message`, `mail`, `info`, `sound`, `question.held`, `lead.device`,
`view.report`, `presenter.vacant`, `name`, `progress`, `companions`, `pick.*`, `overlay.points`, `status.shapes`,
`status.checkmark`, `link.*`, `job.*`. Последствия:

- `status.shape` вне исходного набора `circle|square|triangle|diamond|capsule|star` хост стирает (поле пропадает)
  (`Core/PresentationHub.swift:68-87`, `:188-194`; `Core/AgentStatus.swift:116-124`). [проверено]: `shape:"bell"` не дошёл.
- `sound` хост телефону не шлёт (`send(_:toOwner:)` режет kind из `supportedKinds`, не указанный в hello,
  `Core/PresentationHub.swift:326-335`). [проверено]
- **Но** `notify`, `message`, `mail`, `hud`, `info`, `pane.respawn` идут через `publish`/`publishMail`, где фильтр по
  kinds только для `companions/progress/question.held/name/appearance` (`Core/PresentationHub.swift:353-361`,
  `:376-385`, `:428-436`). [проверено]: телефон, не перечисливший их, получил `notify`, `mail`, `message`; снапшот
  содержит `mail`. Android обязан терпеть эти kinds и поля снапшота (декодировать или игнорировать, но не падать).

### 1.5 Ответ хоста

`PresentationHub.subscribe` (`Core/PresentationHub.swift:242-271`) шлёт по порядку: `hello` → `snapshot` → накопленные
за время снапшота дельты. Ответный hello: `version = min`, `kinds = hostKinds ∩ hello.kinds` **в порядке хоста**,
`mode` = эхо запроса, без `device` (`:258`, `:266`; `hostKinds = supportedKinds + ["asks.only","appearance"]`, `:106`).
[проверено] для hello выше:

```json
{"gen":2,"hello":{"kinds":["status","context","layout","ask.form","ask.other","page.content","page.document","page.pdf","page.links","pending.snapshot","page.forward","page.text","page.files","page.expand","page.accept","status.clear","lead.report","offer.id","ended","page.request","page.rejected","page.close","page.closed","page.command","page.state","asks.only","appearance"],"mode":"mirror","version":1},"kind":"hello","rev":0}
{"gen":2,"kind":"snapshot","rev":1,"snapshot":{"context":"ctx","layout":{"panes":["11111111-1111-1111-1111-111111111111"],"primary":"11111111-1111-1111-1111-111111111111","shown":false},"status":{"activePanes":[],"autoReset":false,"blink":true,"changedAt":1765900000,"pane":"11111111-1111-1111-1111-111111111111","status":"blocked"}}}
```

Клиент: на `hello` запоминает `originKinds`, сразу шлёт `lead.report`, если хост принял `lead.report`
(`Core/RemotePresentationClient.swift:464-468`); на `snapshot` отчитывается «connected» (`:427-430`). Активное
зеркало `presenter.acquire` не шлёт никогда (`:466`, `:471`).

Тайминги: хост закрывает поток без hello через 10 с (`Mac/ControlServer.swift:113`, `Srv/ServerStreams.swift:17`,
`Core/PresentationStream.swift:146-152`).

### 1.6 Хост без `asks.only`

`PaneSession.presentation(.connected)` (`iOS/Terminal/PaneSession.swift:532-542`): `agreed = originSupports("asks.only")`;
если нет — `endAttach()`, фаза `.needsUpdate` («agterm on HOST needs an update», `plan:146-147`), attach не
стартует (`startAttach` требует `agreed`, `:559-560`). Причина: хост без `asks.only` маршрутизировал бы телефону
overlay/pick, которые он обязан отклонить, и все overlay сессии падали бы (`plan:125-133`, `rules:2680-2684`).
Тест: `iOSTests/PaneSessionTests.swift:233-244` (`nothingAttachesBeforeTheHostAgreesAsksOnly`).

Также `presentation(.unsupported)` (клиент без версии) → `.needsUpdate` (`:543-549`).

---

## 2. Кадры

Ключ тела по kind — `Core/PresentationFrame+Codable.swift:14-74` (декод) и `:83-130` (энкод).
Направление: H→P (хост→телефон), P→H.

### 2.1 Служебные

| kind | напр. | тело | семантика |
|---|---|---|---|
| `hello` | оба | `hello: PresentationHello` | §1.4–1.5 |
| `ping` | H→P (и P→H) | — | хост пингует каждые 10 с (`Core/PresentationStream.swift:44`, `:192-205`); клиент отвечает `ack` (`Core/RemotePresentationClient.swift:462`) |
| `ack` | P→H (и H→P) | — | хост: снимает отметку ожидания (`Core/PresentationHub.swift:442`); если на `ping` нет ответа > 30 с — `drop(.stale)` (`:495-505`, `staleTimeout: 30` — `Mac/ControlServer.swift:88`, `Srv/ServerStreams.swift:10`). Телефон может сам слать `ping`, хост ответит `ack` (`:443`) |
| `ended` | H→P | — | сессия удалена навсегда; последний кадр, поток закрывается, **не переподключаться** (`Core/PresentationFrames.swift:660-661`, `Core/PresentationHub.swift:275-288`; клиент `finish()` `Core/RemotePresentationClient.swift:493`, `:529-532`; телефон → фаза `.gone` `iOS/Terminal/PaneSession.swift:785-793`) |

[проверено]: `{"gen":3,"kind":"ack","rev":2}`, `{"gen":3,"kind":"ping","rev":3}`, `{"gen":2,"kind":"ended","rev":15}`.

Зритель, приславший hello для уже удалённой сессии: если перечислил `ended` — `hello` + `ended` (`Core/PresentationHub.swift:292-307`),
иначе просто закрытие. [проверено]:
```json
{"gen":4,"hello":{"kinds":[…],"mode":"mirror","version":1},"kind":"hello","rev":0}
{"gen":4,"kind":"ended","rev":1}
```
Сессия, которой нет и которая не значится удалённой, — молчаливое закрытие (`Core/PresentationStream.swift:111-116`).

Таймер клиента: нет кадров 30 с → линк считается мёртвым, переподключение (`Core/RemotePresentationClient.swift:186`,
`:357-363`), backoff `2^(n-1)` с потолком 30 с, после 8 неудач 300 с (`Core/RemoteReconnect.swift:6-17`).
iPhone вызывает `tick()` раз в секунду (`iOS/Terminal/PaneSession.swift:211-216`).

### 2.2 `snapshot` (H→P)

`snapshot: PresentationSnapshot` (`Core/PresentationFrames.swift:459-504`), все поля опциональны:
`status`, `hud`, `context`, `layout`, `respawns`, `info`, `mail`, `companions`, `progress`, `leadDevices`, `heldPanes`,
`name`, `appearance`. Телефону реально важны: `status`, `context`, `layout`, `appearance`. `name` телефону не
приходит (нет kind `name`, `Core/PresentationHub.swift:263`), `leadDevices`/`heldPanes` — тоже (нет kind, `:261-262`).
`{"gen":1,"kind":"snapshot","rev":1,"snapshot":{}}` — валиден (`agtermCore/Tests/agtermCoreTests/PresentationFramesTests.swift:230`).

### 2.3 `status` (H→P)

Тело `status: PresentationStatus?`; **отсутствие ключа = idle** (`Core/PresentationFrames.swift:60-85`,
`Core/PresentationFrame+Codable.swift:19`).

| поле | тип | |
|---|---|---|
| `status` | `"idle"｜"active"｜"completed"｜"blocked"` | `Core/AgentStatus.swift:28-29` |
| `blink` | Bool | обязательное |
| `color` | String? | |
| `shape` | String? (для телефона только исходный набор, §1.4) | |
| `pane` | String? UUID панели или `"scratch"` | `PresentationPane`, `Core/PresentationFrames.swift:5-37` |
| `changedAt` | Double? epoch-секунды по часам хоста | |
| `autoReset` | Bool? | |
| `activePanes` | [PresentationPane]? | |

[проверено]: idle — `{"gen":2,"kind":"status","rev":12}`. Минимальный валидный объект: `{"status":"completed","blink":false}`
(`PresentationFramesTests.swift:240`).

### 2.4 `status.clear` / `status.seen` (P→H)

`status: {"reason": String?, "pane": PresentationPane?}` (`Core/PresentationStatusClear.swift:31-56`).
`reason ∈ key|submit|interrupt|select|manual|viewed` (`:3-10`). Хост решает по своим настройкам сброса
(`Mac/ControlServer+Ask.swift:211-212`). Принимается **только** от держателя роли презентера или от зрителя с непустым
последним `lead.report` (`Core/PresentationHub.swift:479-481`) — т.е. сначала `lead.report`, потом clear.
`status.seen` (`{"status":{"reason":…}}`, `:58-75`) телефон не шлёт.

Когда iPhone шлёт (`iOS/Terminal/PaneSession.swift`):
- `select` без `pane` — когда ведущий attach «готов» (первый вывод или 0,5 с тишины) (`:657-665`, `:686`).
- при вводе: `0x03` → `interrupt` (каждый раз), `0x0D` → `submit`, остальное → `key`, все с `pane` (`:667-674`, `:684-688`).
- каждая причина — один раз на открытие (кроме `interrupt`); новый статус от хоста сбрасывает набор, кроме `select` (`:429-433`).

[проверено]:
```json
{"gen":2,"kind":"status.clear","rev":0,"status":{"reason":"select"}}
{"gen":2,"kind":"status.clear","rev":0,"status":{"pane":"11111111-1111-1111-1111-111111111111","reason":"submit"}}
```
Тест порядка `[.select, .key, .submit]`: `iOSTests/PaneSessionTests.swift:246-264`.

### 2.5 `context`, `layout` (H→P)

- `context`: `{"context": String?}`; отсутствие = нет контекста (`Core/PresentationFrame+Codable.swift:20`).
  [проверено] `{"context":"Refactor auth","gen":2,"kind":"context","rev":13}`.
- `layout`: `{"layout": {panes:[UUID] (1–2), primary:UUID, axis:String?, shown:Bool, scratch:UUID?, scratchShown:Bool?}}`
  (`Core/PresentationLayout.swift:4-27`). Невалидный layout не рвёт поток (декодируется в `.invalid`,
  `Core/PresentationFrame+Codable.swift:22`), клиент его игнорирует с warn (`Core/RemotePresentationClient.swift:534-541`).
  Правило валидности: 1–2 уникальные панели, `primary ∈ panes`, при 1 панели `shown=false`, при 2 — `axis` валиден (`:24-27`).
  [проверено] `{"gen":2,"kind":"layout","layout":{"axis":"vertical","panes":["1111…","2222…"],"primary":"1111…","shown":true},"rev":14}`.

### 2.6 `lead.report` (P→H) и `lead.device` (H→зрители)

- `lead.report`: `{"lead":{"leaders":[UUID]}}` — **полный** набор панелей, которые ведёт зритель; каждый отчёт заменяет
  предыдущий (`Core/PresentationFrames.swift:369-376`). Хост принимает только если зритель перечислил `lead.report`
  (`Core/PresentationHub.swift:452-460`); затем перерасчёт маршрутизации и рассылка `lead.device`.
  Маршрут работы панели = самый свежий отчёт, называющий панель; отзыв (пустой отчёт) возвращает панель предыдущему
  заявителю (`:516-527`).
- Клиент шлёт только при изменении набора, на каждом `hello`, `layout` и `tick` (`Core/RemotePresentationClient.swift:297-305`,
  `:357-368`). iPhone: набор = `[shownPane]` только если поток согласован, attach жив, роль zmx = `leader` и не идёт уход
  (`iOS/Terminal/PaneSession.swift:435-438`); иначе `[]`.
- `lead.device` (`{"devices":{"panes":{"<UUID>":"iphone"}}}`) — рассылается **другим** зрителям, перечислившим kind
  (Маки), для обложки «In use from iPhone» (`Core/PresentationHub.swift:392-399`, `Core/PresentationDevice.swift:16-36`).
  Телефону не приходит. [проверено]:
```json
{"gen":2,"kind":"lead.report","rev":0,"lead":{"leaders":["11111111-1111-1111-1111-111111111111"]}}
→ Маку: {"devices":{"panes":{"11111111-1111-1111-1111-111111111111":"iphone"}},"gen":1,"kind":"lead.device","rev":2}
пустой отчёт → Маку: {"devices":{"panes":{}},"gen":1,"kind":"lead.device","rev":3}
```

### 2.7 Asks (обычные `agtermctl ask`) по потоку

Реальные kinds: `ask.request`, `ask.resolve`, `ask.rejected`, `ask.dismiss` — все с ключом тела `ask`
(`Core/PresentationFrame+Codable.swift:41-44`). Kinds `ask.open/offer/answer/agent/form/other` **как кадров не
существует**: `ask.form`/`ask.other` — только капабилити в hello (`Core/PresentationHub.swift:153-158`), `ask.open` и
`ask.agent` — команды control-сокета (`Core/ControlProtocol.swift:147`), `offer` — поле, `offer.id` — капабилити.

**`ask.request` (H→P)** — `PresentationAsk` (`Core/PresentationFrames.swift:181-258`):

| поле | тип | |
|---|---|---|
| `id` | String | id ask на хосте |
| `title` | String | |
| `message` | String? | до 8 строк (`Core/Ask.swift:200-201`) |
| `buttons` | `[{id, label, hotkey?}]` | ≤ 6 (`Core/ControlAsk.swift:2-18`) |
| `defaultID`, `destructiveID`, `cancelID` | String? | `cancelID` = кнопка, означающая «escaped» |
| `style` | `"terminal"｜"gui"` | |
| `align` | `"left"｜"center"｜"right"` | |
| `width` | Int? | |
| `pane` | PresentationPane? | nil = вся сессия |
| `owner` | Int | токен зрителя (= его `gen`); эхом в каждом ответе |
| `input` | `{mode:"line"｜"multiline", value:String, placeholder:String?}`? | `Core/Ask.swift:20-31` |
| `choices` | `{choices:[{id,label,subtitle?}], multiple:Bool, checked:[String], other:String?}`? | ≤ 50 пунктов (`Core/ControlAsk.swift:21-23`, `Core/Ask.swift:58-71`) |
| `offer` | Int? | номер предложения (если зритель перечислил `offer.id`, `Core/PresentationHub.swift:311-315`) |
| `remaining` | Double? | секунд до дедлайна на момент отправки; nil = ждёт бесконечно |

Хост не отдаёт ask с формой/`cancelID` без `ask.form`, ask с `other` без `ask.other`, и ask, чей запрос или
максимальный ответ не влезает в 256 KiB (`Core/AppStore+RemoteAsk.swift:139-148`, `fitsFrames` `Core/PresentationFrames.swift:241-253`).

[проверено] (вопрос в стиле Claude-карточки):
```json
{"ask":{"align":"right","buttons":[{"id":"agent","label":"In Claude"},{"id":"next","label":"Next"}],"cancelID":"agent","choices":{"checked":[],"choices":[{"id":"0","label":"Postgres","subtitle":"Relational"},{"id":"1","label":"SQLite"}],"multiple":false,"other":"Other"},"defaultID":"next","id":"A1B2","message":"Claude Code · 1 of 2","offer":5,"owner":2,"pane":"11111111-1111-1111-1111-111111111111","remaining":120,"style":"terminal","title":"Which database?"},"gen":2,"kind":"ask.request","rev":9}
{"ask":{"align":"right","buttons":[{"id":"cancel","label":"Cancel"},{"id":"ok","label":"OK"}],"cancelID":"cancel","defaultID":"ok","id":"C3","input":{"mode":"line","placeholder":"name","value":""},"offer":6,"owner":2,"style":"terminal","title":"Name?"},"gen":2,"kind":"ask.request","rev":11}
```

**Приём на телефоне** (`iOS/Terminal/PaneSession.swift:445-461`): показать, только если телефон ведёт показанную панель
(`leadsShownPane`, `:441-443`) и `pane` = nil или эта панель; иначе клиент сразу шлёт `ask.rejected`
(`Core/RemotePresentationClient.swift:472-473`). Новый `ask.request` заменяет показанную карточку (черновик не
переносится, `iOS/Asks/PaneAsk.swift:5-6`; тест `iOSTests/PaneSessionTests.swift:452-467`). При `remaining` — локальный
таймер, по истечении карточка снимается **без** отказа (`:451-459`). Ввод в терминал закрыт, пока карточка есть (`:502-507`).

**`ask.resolve` (P→H)** — `PresentationAskAnswer` (`Core/PresentationFrames.swift:263-279`):
`{id, owner, button: String?, text: String?, selected: [String]?, offer: Int?}`.
Кодирование ответа (`Core/Ask.swift:263-310`, `iOS/Asks/PaneAsk.swift:42-58`):
- кнопка = `cancelID` → `button` **отсутствует** (nil = escape), без `text`/`selected`;
- `input`-форма → `button` + `text` (≤ 65536 байт UTF-8, в `line` без управляющих символов, в `multiline` разрешены `\n`,`\t`);
- `choices` → `button` + `selected` (id в порядке хоста; радио — ровно один выбор, считая Other) + `text` только если
  выбрана строка Other и текст не пустой;
- без формы → только `button`.
Хост принимает ответ, только если совпадают `id`, `owner` и `offer` (`Core/AppStore+RemoteAsk.swift:163-175`;
хаб пропускает лишь `owner == gen отправителя`, `Core/PresentationHub.swift:469-470`). Ответа-результата нет:
карточка показывает «Response sent» и ждёт `ask.dismiss` (`iOS/Asks/AskCard.swift:92-95`; тест
`iOSTests/PaneSessionTests.swift:435-450`). После истечения `remaining` ответ не отправляется (`iOS/Asks/PaneAsk.swift:43`).

[проверено]:
```json
{"ask":{"button":"next","id":"A1B2","offer":5,"owner":2,"selected":["0"]},"gen":2,"kind":"ask.resolve","rev":0}
{"ask":{"button":"next","id":"A1B2","offer":5,"owner":2,"selected":[],"text":"MySQL"},"gen":2,"kind":"ask.resolve","rev":0}
{"ask":{"id":"A1B2","offer":5,"owner":2},"gen":2,"kind":"ask.resolve","rev":0}
```
(третий — escape через кнопку `cancelID`; тест `iOSTests/PaneSessionTests.swift:441-443`:
`PresentationAskAnswer(id:"a1", owner:2, button:"send", offer:3)`).

**`ask.rejected` (P→H)** — `{"ask":{id, owner, offer?}}` (`Core/PresentationFrames.swift:282-292`): «не могу показать /
отдаю обратно», хост забирает ask и размещает заново (`Mac/ControlServer+Ask.swift:197-198`). iPhone шлёт при уходе,
потере лида, конце attach, если ответ ещё не отправлен (`dropAsk(refuse:true)`, `iOS/Terminal/PaneSession.swift:494-500`).
[проверено] `{"ask":{"id":"A1B2","offer":5,"owner":2},"gen":2,"kind":"ask.rejected","rev":0}`.

**`ask.dismiss` (H→P)** — `{"ask":{id, owner, offer?}}`; хост обычно **без** `offer` (`Core/AppStore+RemoteAsk.swift:82`,
`:111`, `:155`). Совпадение: `id` и `owner` равны, `offer` либо nil, либо равен (`iOS/Asks/PaneAsk.swift:30-33`).
[проверено] `{"ask":{"id":"A1B2","owner":2},"gen":2,"kind":"ask.dismiss","rev":10}`.

### 2.8 `pending.chunk` / `pending.commit` (H→P, только agterm-server)

`pending: {index:Int, data:String(base64)}`; `data` — куски JSON-массива кадров (с `gen:0,rev:0` внутри), применять
только на `pending.commit`, по порядку; порядок индексов нарушен → вся пачка отбрасывается
(`Core/PresentationFrames.swift:570-625`, клиент `Core/RemotePresentationClient.swift:494-502`). Внутри обычно
`ask.request`/`page.request`. Хост шлёт так работу, пришедшую при смене владельца (`Core/PresentationHub.swift:337-349`).

### 2.9 Страницы (кратко)

`page.request/close/command` (H→P), `page.rejected/closed/state/result` (P→H), ключ тела `page`
(`Core/PresentationFrame+Codable.swift:55-61`, структуры `Core/PresentationPageFrames.swift`). iPhone отказывает
(`page.rejected` с причиной), если поток не согласован («the phone left this pane»), и молчит во время ухода
(`iOS/Terminal/PaneSession.swift:391-398`); логика — `iOS/Pages/PanePages.swift`. Детали — отдельный документ.

### 2.10 `question.held` / `question.handback`

`question.held` (`{"held":{"panes":[UUID]}}`) и `question.handback` (`{"handback":{"pane":UUID}}`) — для **Мака**,
подключённого к сессии: его первая клавиша в удерживаемой панели возвращает вопрос агенту
(`Core/PresentationFrames.swift:391-408`, `Core/PresentationHub.swift:466-468`, `rules:1631-1633`). Телефон kind
`question.held` не перечисляет и этих кадров не получает [проверено]; у телефона свой механизм — `question.presence` (§3.4).

### 2.11 Остальное, что может прийти телефону

`notify`, `message`, `mail`, `hud`, `info`, `pane.respawn`, `appearance`, `pending.*`, `page.*` — терпеть
(§1.4). Схемы: `Core/PresentationFrames.swift:87-177`, `:357-367`, `:410-422`, `:506-534`. iPhone реально использует
`hud` (показ с локальным таймером `remaining`, `iOS/Terminal/PaneSession.swift:463-479`) и `appearance` (`:388`).
Android показывает `hud` с 20.12 (`core/Hud.kt`, `ui/HudPanel.kt`). [проверено] на 0.48.0: открытие — `{"kind":"hud","hud":{"generation","spec":{…},"pane"?,"remaining"?}}`, закрытие — `{"kind":"hud"}` без поля, kind в hello не нужен.

---

## 3. Вопрос Claude (AskUserQuestion)

### 3.0 Что изменилось относительно плана

План `plan:139-196` описывал: телефон перечисляет `ask.agent`, вопрос приходит по потоку презентации, пока телефон
ведёт панель, общий дедлайн 180 с, таймаут хука 200 с. **В коде 0.47.2 это не так:**

- `phoneKinds` не содержит `ask.agent` (`Core/PresentationHub.swift:108-111`).
- Хук держит вопрос до 3500 с, таймаут хука 3600 с (`Kit/AgentQuestion.swift:81`, `Core/AgentHooksInstall.swift:376-377`,
  `rules:70-78`). 180 с в исходниках нет (поиск по `180` ничего релевантного не дал).
- Вопрос удерживается для **списка на телефоне** (каталог), а при открытой на телефоне панели — наоборот, **не**
  удерживается (`Core/HeldQuestions.swift:99-103`, `rules:1618-1633`).

### 3.1 Хук → `agtermctl agent-question`

Хук `PreToolUse` с matcher `AskUserQuestion` запускает `agterm-claude-question.sh` → `agtermctl agent-question`
(`Core/AgentHooksInstall.swift:788-799`). `AgentQuestion.run` (`Kit/AgentQuestion.swift:275-293`) сразу выходит с пустым
выводом (Claude спросит сам), если: stdin — tty; нет `AGTERM_SESSION_ID`/`AGTERM_PANE_ID`; нет ни одного спаренного
телефона (`AuthorizedPhones.anyPaired`); payload не читается за 5 с; вызов не подходит.

Вызов не подходит (`Kit/AgentQuestion.swift:25-60`): не `PreToolUse`/`AskUserQuestion`; непустой `agent_id` (сабагент);
вопросов не 1…4; дубли текста; пустой/с управляющими символами вопрос; опций не 1…50; у опции есть `preview`;
пустой label; управляющие символы в label/header/description (в header и description разрешён `\n`); multiSelect и label
содержит `", "`. Плюс каждый шаг должен влезать в кадр (`:169-174`, `:124-125`).

### 3.2 Шаги, `ask.agent`, допуск

Для каждого вопроса по очереди (`Kit/AgentQuestion.swift:121-135`, `:139-147`):
- `title` = текст вопроса; `message` = `"Claude Code"` или `"Claude Code · i of N"`;
- кнопки: `[{"id":"agent","label":"In Claude"}, {"id":"send","label":"Send"}]` (один вопрос) или `{"id":"next","label":"Next"}`
  (несколько); `defaultButton` = вторая, `cancelButton` = `"agent"` (`:82`, `:157-163`);
- `choices` = опции с id `"0"`,`"1"`,… (label, subtitle = description), `multiple` при multiSelect, `other: "Other"`;
- `timeout` = остаток общего дедлайна 3500 с; `token` = токен первого допуска (у первого — нет) (`:209-214`).

Отправка: `ControlRequest{cmd:"ask.agent", target:<AGTERM_SESSION_ID>, args}` с `paneID` (`:214`, `:160`). При
нескольких вопросах — финальный шаг-обзор без choices: title `"Send both answers?"`/`"Send all N answers?"`, message =
строки `"<header или вопрос>: <ответ>"` (`:149-155`). Пример из теста:
messages `["Claude Code · 1 of 2", "Claude Code · 2 of 2", "Build host: Linux\nDocs: README, site index"]`, кнопки
`Next, Next, Send` (`agtermCore/Tests/agtermctlKitTests/AgentQuestionTests.swift:88-100`). Шага «назад» нет.

После первого допуска хук сам ставит панели `session.status blocked` (`:218`, `:227-230`). Затем опрашивает
`ask.result` (`:232-246`); каждый ответ ≠ `answered` или любая ошибка → отмена (`ask.cancel`) и пустой вывод.
Отмена также по SIGTERM/SIGINT/SIGHUP (Esc в терминале Claude шлёт SIGTERM, `rules:77`), по смене родителя и дедлайну
(`:205-207`, `:283-290`).

**Допуск на хосте** (`Core/AppStore+AgentAsk.swift:26-40`): токен, если передан, должен быть выдан этой книгой; сессия —
локальный терминал (не удалённая строка), ask не просрочен, влезает в строку каталога, и
`HeldQuestions.admits(pane, viewed: !mayHoldQuestion)` = панель не «просматривается», **ни один телефон её не открыл**
(живая аренда `question.presence`) и на панели нет другого вопроса (`Core/HeldQuestions.swift:99-103`).
`mayHoldQuestion` на Маке: телефон спарен, Мак и подключённые Маки не используются (`macsAway`), окно обслуживается,
хаб считает панель непросмотренной (`Mac/ControlServer+HeldQuestions.swift:84-90`); на agterm-server: спарен, нет
используемого Мака-зрителя, к демону панели 0 клиентов по свежему (< 5 с) `zmx list` (`Srv/ServerActions+HeldQuestions.swift:70-84`).
Иначе ответ `{"ok":false,"error":"not presented"}` (`Core/AppStore+AgentAsk.swift:16`) → хук молчит → Claude спрашивает сам.

### 3.3 Как вопрос попадает на телефон и как отвечать

1. Удержанный вопрос появляется в каталоге: строка сессии получает `question: CatalogQuestion`
   (`Core/CatalogFrames.swift:100`), это `{ask: PresentationAsk (owner:0, remaining:null), pane: UUID, expires: Double? (epoch), context: String?}`
   (`Core/HeldQuestions.swift:17-37`). Плюс push-уведомление (см. `03-pairing-keys-push.md`).
2. iPhone показывает `QuestionSheet` с той же `AskCard`, обратный отсчёт до `expires` (`iOS/Views/QuestionSheet.swift:125-130`).
3. Ответ — **не по потоку**, а отдельной ssh-командой (`iOS/Sessions/HostSessions.swift:255-265`):
   `RemoteSession.controlCommand(host, ["question","answer","--pane-id",<PANE_UUID>])` →
   `… agtermctl question answer --pane-id <PANE> --json` (`Core/RemoteSession.swift:160-167`), на stdin — JSON
   `PresentationAskAnswer` (тот же формат, что `ask.resolve`, без конверта). `button` обязателен: escape карточки
   подменяется на `cancelID` (`"agent"`) (`iOS/Views/QuestionSheet.swift:98-101`, `Kit/QuestionCommands.swift:34-45`).
   Пример stdin: `{"id":"q1","owner":0,"button":"send","selected":["0","2"],"text":"it's \"mine\""}`
   (`agtermCore/Tests/agtermctlKitTests/QuestionCommandsTests.swift:20-29`); только Other:
   `{"id":"q1","owner":0,"button":"send","selected":[],"text":"other"}` (`:31-40`). Лимит stdin 256 KiB, 15 с (`Kit/QuestionCommands.swift:16-18`).
4. Ответ хоста — последняя строка stdout, `ControlResponse` JSON: `{"ok":true}` → принято; `"question ended"` →
   вопрос уже не ждёт (ответили в терминале, вернули, истёк); `"answer does not fit the question"`; нет ответа и
   статус < 0 → «не знаем, дошло ли» (`Core/ControlDispatcher+Question.swift:13-23`, `iOS/Sessions/HostSessions.swift:267-273`).
   Проверка ответа — `PendingAsk.validatedAnswer` (`Core/Ask.swift:283-310`).

### 3.4 `question.presence` — аренда «панель открыта на телефоне»

`QuestionPresence` (`iOS/Terminal/QuestionPresence.swift`): при показе панели — новый токен-viewer (UUID) и
`agtermctl question presence --pane-id <P> --viewer <TOKEN> --json`, повтор каждые 10 с (при неудаче — через 2 с), закрытие —
то же с `--close` (`:9-12`, `:33-76`). Аренда хоста 30 с (`Core/HeldQuestions.swift:67`); открытие возвращает
(hand back) удержанный на этой панели вопрос агенту (`:174-184`); закрытый токен 30 с нельзя оживить (`:186-192`).
«Принято» = `ok:true` либо ошибка старого хоста `"question.presence is not served by this agterm"` / `invalid request … question.presence`
(`iOS/Terminal/QuestionPresence.swift:81-88`). **Ввод в терминал телефона открыт только после подтверждения
presence** для этой панели (`iOS/Terminal/PaneSession.swift:141-143`, `:502-517`; тест `iOSTests/PaneSessionTests.swift:410-422`):
иначе Esc мог бы попасть агенту, чей вопрос хост ещё держит для списка.

### 3.5 Кодирование ответа → `updatedInput`

`AgentQuestionRunner.answer` (`Kit/AgentQuestion.swift:178-195`): `selected` id → индексы опций → labels, затем `text`
(Other) последним; соединение `", "`; радио — ровно одно значение. Для multiSelect пустой выбор → тот же шаг ещё раз с
припиской `"\nPick at least one, or choose In Claude."` (`:180-186`). `decision` (`:63-69`):

```json
{"hookSpecificOutput":{"hookEventName":"PreToolUse","permissionDecision":"allow","updatedInput":{"questions":[…исходные…],"answers":{"Where should the build run?":"Linux","Which docs need updates?":"README, site\nindex"}}}}
```
(ответы из `AgentQuestionTests.swift:88-92`; ключи — текст вопроса).

### 3.6 Отмена / возврат вопроса

Удержанный вопрос заканчивается (хук молчит, Claude спрашивает сам), когда: Мак начал использоваться; на agterm-server
к панели подключился терминал; первая клавиша Мака в панели; телефон открыл панель (presence); сессия закрыта;
удалён последний телефон; дедлайн; хук перестал опрашивать > 10 с (`pollGrace`) (`rules:1626-1633`,
`Core/HeldQuestions.swift:65`, `:194-201`). Проверка повторяется каждые 2 с (`Mac/ControlServer+HeldQuestions.swift:6`,
`:54-62`). Кнопка «In Claude» (`cancelID`) → `escaped` → хук молчит. «Open Session» в листе = открыть панель → presence → hand back
(`iOS/Views/QuestionSheet.swift:64-71`).

Для обычных asks по потоку (§2.7): потеря лида / уход / фон / закрытие → `ask.rejected` (если не отвечено), хост
размещает ask заново (Мак — рисует у себя) (`Core/AppStore+OpenWork.swift:94-115`); потеря потока → `onOwnerLost`
(`Core/PresentationHub.swift:213-215`, `:618-624`); дедлайн — по `remaining` на телефоне и `timed` на хосте
(`Mac/ControlServer+Ask.swift:30-38`).

---

## 4. Правила порядка для телефона

1. **Сначала presence, потом поток, потом attach.** `PaneSession.start()`: `show(pane)` (presence) → запуск клиента →
   `hello` (`iOS/Terminal/PaneSession.swift:197-210`). Attach (и claim лида) — только после `snapshot` с согласованным
   `asks.only` и известного размера сетки (`:532-542`, `:559-576`). Ввод — только после роли `leader`, готовности и
   подтверждённого presence (`:502-507`).
2. **`lead.report [pane]` — после того как zmx сообщил роль `leader`** (через title-уведомление, `LeadTracker`,
   `iOS/Terminal/LeadTracker.swift:24-34`; `iOS/Terminal/PaneSession.swift:590-628`). До этого отчёт пустой.
   Отчёт «потерял и вернул лид» (`regained`) → сначала отзыв (`[]`), отказ от ask, снова `[pane]` (`:598-605`).
3. **Отозвать лид до возврата работы.** При уходе: `withdrawing = true` → `lead.report []` → `ask.rejected` (если не
   отвечено) → закрыть attach → остановить поток (`iOS/Terminal/PaneSession.swift:362-380`). Тест проверяет индекс
   отзыва < индекса отказа (`iOSTests/PaneSessionTests.swift:505-516`). Так же при потере лида (`:631-639`) и конце
   attach (`:579-588`). Иначе хост тут же отдал бы ask обратно этому же телефону.
4. **Presence снимать при уходе**, а перед закрытием ssh-соединения дождаться ответа на `--close`
   (`iOS/Terminal/PaneSession.swift:347-360`, `iOS/Terminal/QuestionPresence.swift:51-68`).
5. **`status.clear`**: `select` когда панель стала готова к вводу; `key/submit/interrupt` при вводе (§2.4). Только когда
   уже отправлен непустой `lead.report` — иначе хост проигнорирует (`Core/PresentationHub.swift:479-481`).
6. Ответ на ask — один раз, только пока ведём панель и карточка та же (`iOS/Terminal/PaneSession.swift:487-492`);
   карточку снимает только `ask.dismiss`, истечение `remaining`, уход или новый `ask.request`.
7. Свои кадры — всегда с `gen` из hello хоста (§1.3).
8. Фон: `leaveForBackground` = полный уход (отзыв лида, presence close, стоп потока); возврат — `resume` с reclaim того же
   attach (`iOS/Terminal/PaneSession.swift:315-342`).

---

## 5. `PresentationDevice` и `device: "android"`

- Enum один: `case iphone` (`Core/PresentationDevice.swift:6-14`). В `PresentationHello` поле `device` — **String?**, не
  enum (`Core/PresentationFrames.swift:50`), поэтому hello с `"android"` **декодируется без ошибки** [проверено:
  `hello(… device: Optional("android"))`]. Поток не рвётся.
- Хост превращает строку в enum: `hello.device.flatMap(PresentationDevice.init(rawValue:))` → для `"android"` = `nil`
  (`Core/PresentationHub.swift:251`). Дальше такой зритель **неотличим от Мака**:
  - `lead.device` для его панелей не публикуется (claimant.device == nil → панель не попадает в словарь,
    `Core/PresentationHub.swift:387-390`); [проверено]: после `lead.report` от «android» Маку не ушло ни одного кадра.
    Обложка на Маке покажет текст «как для Мака», а не «In use from iPhone» (`agterm/Views/PaneLeadCover.swift:31`,
    `:62`); в `tree` нет `surfaces[].device` (`Core/AppStore+ControlTree.swift:60`).
  - `viewed(session, pane)` = **true**, пока «android» ведёт панель: лидер без device и без `view.report` считается Маком,
    который «смотрит» (`Core/PresentationHub.swift:546-557`); [проверено]: `viewed: true` для android, `false` для iphone.
    Следствие на Mac-хосте: `mayHoldQuestion = false` и push `paneQuiet = false` для этой панели
    (`Mac/ControlServer+HeldQuestions.swift:76-86`). Пока панель открыта, это совпадает с эффектом presence, но
    устаревший lead (поток не отвалился) блокирует удержание/пуши дольше.
  - `view.report`: `inUse` засчитывается только при `device == nil` (`Core/PresentationHub.swift:464`) — Android его не
    шлёт (не в phoneKinds), так что «Мак в использовании» не наступает.
  - `asks.only` работает по kinds, не по device: «android» с phoneKinds маршрутизируется как телефон [проверено:
    `supports(asks.only) == true`, route → android].
  - На клиентской стороне неизвестные устройства в `lead.device` отбрасываются (`Core/PresentationDevice.swift:29-35`).
- Итог: `"android"` безопасен для протокола, но теряет UX-метки и даёт `viewed=true`. Варианты: (а) слать `"iphone"`
  (полная совместимость, Мак напишет «In use from iPhone»); (б) слать `"android"` и принять побочки; (в) PR в agterm с
  `case android`. Решение — открытый вопрос.

---

## 6. Минимальный сценарий (для реализации)

```
P: ssh -T … 'exec agtermctl zmx present <S>'        # + параллельно: question presence --pane-id <P> --viewer <T> (каждые 10 с)
P→ {"gen":0,"hello":{"device":"iphone","kinds":[…phoneKinds…],"mode":"mirror","version":1},"kind":"hello","rev":0}
H→ hello(gen=G, kinds∩) ; snapshot ; …            # проверить "asks.only" ∈ kinds, иначе needsUpdate
P: attach панели с claim (документ 01) → title-уведомление role=leader
P→ {"gen":G,"kind":"lead.report","lead":{"leaders":["<P>"]},"rev":0}
P→ {"gen":G,"kind":"status.clear","rev":0,"status":{"reason":"select"}}   # когда attach готов
H→ ping  →  P→ {"gen":G,"kind":"ack","rev":0}
H→ ask.request(owner=G, offer=N) → карточка → P→ ask.resolve{id,owner:G,button,…,offer:N} → H→ ask.dismiss
уход: P→ lead.report [] ; P→ ask.rejected (если не отвечено) ; закрыть attach ; закрыть stdin ; presence --close
```

---

## Открытые вопросы

1. `device`: слать `"iphone"` или `"android"` (§5)? Если `"android"` — принять `viewed=true` и потерю «In use from …», или
   предложить апстриму `case android` + `displayName`.
2. Точное экранирование remote command (`CommandRestore.shellQuotedLine`, `accountShellQuoted`) не разобрано — нужно
   для Android ssh-клиента; проверить на реальном хосте или портировать функцию.
3. ~~Нужна ли Android-версии `pending.snapshot`?~~ Нужна, проверено 17.12 на планшете: без неё мак не передаёт уже
   открытые вопросы и страницы (см. таблицу выше). Объявлено, пачки разбираются (`Presentation.PendingBatch`).
4. Страницы (`page.*`, `appearance`): объявлять ли их в первой версии? Если объявить и не уметь — хост будет слать
   `page.request`, на которые нужно отвечать `page.rejected`; безопаснее не объявлять `page.*`, пока нет рендера.
   Проверить, что без page-kinds хост не перестаёт отдавать asks (по коду `takes(.ask)` от page-kinds не зависит,
   `Core/ZmxLead.swift:247-253`).
5. Поле `context` у `CatalogQuestion`: хук `agent-question` его не передаёт (в `Kit/AgentQuestion.swift` нет `args.context`),
   задаётся только через `ask open --agent-question --context` (`Core/ControlDispatcher+Ask.swift:164`)
   **[неточно: другие источники не искали]**.
6. План (`plan:141-196`) расходится с кодом (ask.agent по потоку, 180 с). Если апстрим вернёт ту модель, понадобится
   kind `ask.agent` в hello — следить за changelog agterm.
7. Сколько `notify`/`mail`/`message`/`hud` реально приходит телефону и стоит ли их показывать (iPhone `notify`
   игнорирует, `iOS/Terminal/PaneSession.swift:386`).
