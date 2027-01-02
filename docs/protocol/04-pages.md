# 04. Страницы (pages): page-строки каталога и `page.*` в потоке презентации

Источник: чекаут agterm на коммите `5ae6af0` (= agterm 0.47.2). Ссылки `файл:строка` даны относительно корня чекаута,
с сокращениями как в 02:

- `Core/` = `agtermCore/Sources/agtermCore/`
- `Kit/` = `agtermCore/Sources/agtermctlKit/`
- `Mac/` = `agterm/Control/`
- `Views/` = `agterm/Views/`: код страниц, **общий для Mac и iPhone** (подключён к iOS-цели в `ios/project.yml:33-51`)
- `iOS/` = `ios/App/`

Пометка **[проверено]** значит: JSON или командная строка получены реальным кодом agtermCore (пробный пакет против
`agtermCore`, `PresentationCodec.encode` / `PageServeCodec.encode` / `RemoteSession.*Command`). **[неточно]** — вывод из
чтения кода без прогона. **Не выяснено** — по коду установить не удалось.

## 0. Главное за 30 секунд

1. Страница = веб-вью на телефоне, файлы которой лежат **на маке**. Мак ничего не рендерит и не проксирует HTML целиком:
   телефон сам просит каждый файл по отдельному ssh-каналу `agtermctl session overlay page-serve <token>` (NDJSON,
   байты в base64-чанках по 64 KiB). Исключение — URL-страницы: их телефон грузит сам из интернета, канала нет.
2. Два вида страниц:
   - **page-строка каталога** (`CatalogSession.page != nil`): самостоятельная «сессия-страница» на маке. Телефон
     получает её одной командой `agtermctl session overlay page-attach --accept-files --target <id> --json`
     (ответ — `PresentationPage` с одноразовым токеном), потом открывает `page-serve`. Потока презентации нет.
   - **страница поверх панели**: агент на маке делает `agtermctl session overlay open --html|--url|--markdown|…`, а панель
     ведёт телефон. Тогда мак шлёт по потоку `zmx present` кадр `page.request`, телефон отвечает `page.state` /
     `page.rejected` / `page.closed`, получает `page.close` и `page.command`.
3. **Кадров `page.content`, `page.document`, `page.pdf`, `page.links`, `page.text`, `page.files`, `page.expand`,
   `page.forward`, `page.accept` не существует.** Это слова-возможности в `hello.kinds`. Настоящие кадры: `page.request`,
   `page.rejected`, `page.close`, `page.closed`, `page.command`, `page.state` и `page.result`
   (`Core/PresentationFrame+Codable.swift:55-61`). Отдельного кадра «accept» тоже нет: принятие = первый `page.state`.
4. Без всех шести `pageKinds` в hello мак Android-у страницы **не отдаёт** и показывает их у себя (`Core/ZmxLead.swift:258-259`,
   `Core/AppStore+RemotePage.swift:69-73`). Это безопасный режим для первой версии.
5. iPhone рендерит **всё** через `WKWebView`: HTML-файл, URL, markdown (markdown-it в веб-вью), картинку, текст/лог,
   PDF (встроенный PDF-просмотр WebKit). PDFKit не используется. На Android WebView сам PDF не показывает — нужен
   свой путь (§5.6).
6. Dev-сервер на маке (`http://localhost:5173`) приходит как источник `forwarded`: телефон слушает свободный порт на
   своём loopback и на каждое TCP-соединение веб-вью открывает ssh-канал `direct-tcpip` к `localhost:5173` мака (§6).
7. Бюджет: 2 канала `page` на соединение, ждут свободного слота в очереди; `direct-tcpip` в бюджет не входят.

---

## 1. Два вида страниц: чем различаются

| | page-строка каталога | страница поверх панели |
|---|---|---|
| Откуда берётся | `agtermctl session overlay open --html/--url/--markdown … --page` (верхний уровень) или `--companion` (компаньон сессии) | `agtermctl session overlay open --html/--url/--image/--markdown/--text/--pdf …` на сессии, панель которой ведёт телефон |
| Как телефон узнаёт | строка в каталоге с `page: {kind, identity, endpoint}` (нужен `pageRows:true` в hello каталога, 01 §2.9) | кадр `page.request` в потоке `zmx present` |
| Как получает страницу | one-shot `page-attach` → `ControlResponse.result.companionPage` | тело `page.request` |
| Канал файлов | `page-serve <token>` (§4) | тот же `page-serve <token>` |
| Обратная связь мак ← телефон | нет (страница остаётся у мака, телефон только смотрит) | `page.state`, `page.closed`, `page.rejected`, `page.result` |
| Команды мак → телефон | нет | `page.command`, `page.close` |
| Какие источники | только `file` (HTML-файл), `url` (не loopback), `markdown` (`Core/PageAttachmentBook.swift:57-64`) | все 8 (`file`, `url`, `image`, `markdown`, `text`, `document`, `pdf`, `forwarded`) по объявленным kinds |
| Закрытие на телефоне | только уход с экрана; на маке страница живёт дальше (`iOS/Views/PageView.swift:4`) | кнопка «×» → `page.closed` → мак закрывает страницу у себя |
| Код iPhone | `iOS/Pages/PageSession.swift`, `iOS/Views/PageView.swift` | `iOS/Pages/PanePages.swift`, `iOS/Pages/PageLayer.swift`, `iOS/Terminal/PaneSession.swift:391-400` |

Общее у обоих видов: модель `PanePages`/`PhonePage`, рендер `HtmlOverlayPage` (`Views/HtmlPageWebView.swift`), канал
`PageServeClient`, тема `HtmlOverlayTheme.phone`.

---

## 2. Page-строки каталога

### 2.1 Что в каталоге

`CatalogPage` (`Core/CatalogFrames.swift:149-161`): `kind: String`, `identity: String`, `endpoint: ControlZmxEndpoint`.
Строится в `Core/CatalogProjection.swift:33-37`:

- `kind` = `"url"`, если источник страницы URL, иначе `"file"` (markdown-страница тоже `"file"`);
- `identity` — подпись (имя файла или адрес), только для показа;
- `primary` = собственный `id` строки, `panes: []` (`:38-49`).

iPhone показывает такую строку значком `list.bullet.rectangle` (`iOS/Views/SessionsView.swift:416`). Сейчас в Android
строка с `page != null` считается неоткрываемой (`app/.../core/CatalogModel.kt:75`), при этом `MacFeed.kt:127` уже
шлёт `pageRows:true`, так что строки в списке есть.

### 2.2 Открытие: `page-attach` (one-shot)

`HostSessions.open` → если у строки `fields.page != nil` и `lifecycle == live`, создаётся `PageSession`
(`iOS/Sessions/HostSessions.swift:179-197`). Одна page-сессия на хост: открытие другой закрывает прежнюю (`:188-195`).

`PageSession.attach` (`iOS/Pages/PageSession.swift:134-149`) выполняет one-shot (бюджет `oneShot`, дедлайн 15 с,
`iOS/Connection/HostLink.swift:100-126`, `LinkTiming.run = 15`):

argv = `["session","overlay","page-attach","--accept-files","--target",<SESSION_UUID>]` + `--json`
(`RemoteSession.controlCommand`, `Core/RemoteSession.swift:160-167`). Remote command для session-канала без pty
**[проверено]**:

```
'/bin/sh' '-c' 'PATH="$PATH:/usr/local/bin:/opt/homebrew/bin:$HOME/.local/bin" && agtermctl '\''session'\'' '\''overlay'\'' '\''page-attach'\'' '\''--accept-files'\'' '\''--target'\'' '\''<SESSION_UUID>'\'' '\''--json'\'''
```

`--accept-files` iPhone шлёт всегда, хотя файлы в страницу не пускает (скрипт-заглушка, §5.8): без флага мак отказал бы
странице с `acceptFiles` (`Core/PageAttachmentBook.swift:41-50`).

Ответ: последняя строка stdout = `ControlResponse` (`iOS/Pages/PageSession.swift:141`). Успех **[проверено]**:

```json
{"ok":true,"result":{"companionPage":{"browse":true,"chromeless":false,"follow":false,"identity":"https://example.com/","javascript":true,"navigation":true,"page":"AAAAAAAA-0000-0000-0000-000000000001","persistent":false,"source":{"url":{"_0":"https://example.com/"}},"token":"BBBBBBBB-0000-0000-0000-000000000002"},"id":"CCCCCCCC-0000-0000-0000-000000000003"}}
```

`companionPage` — та же структура `PresentationPage`, что в `page.request` (§3.3.1), с `pane: null`, без `offer`.
Токен живёт **30 с** (`AppStore.pageClaimWindow`, `Core/AppStore+RemotePage.swift:51`; `Core/PageAttachmentBook.swift:66-69`)
и годится на один `page-serve`.

Отказы (`ok:false`, `error`):

| `error` | когда | ссылка |
|---|---|---|
| `"not a page session"` | строка не страница | `Core/PageAttachmentBook.swift:47-49`, `Mac/ControlServer+CompanionPage.swift:12` |
| `"this page takes dropped files, which needs a newer agterm on the Mac showing it"` | `acceptFiles` без `--accept-files` | `Core/PageAttachmentBook.swift:42,50` |
| `"an unreadable saved page cannot be shown on another Mac"` | | `:51-53` |
| `"a text or document page cannot be shown on another Mac"` (`contentRefusal`) | image/text/document/pdf (markdown можно) | `:9,57-60` |
| `"a page on this Mac's loopback cannot be shown on another Mac"` (`loopbackRefusal`) | URL на `localhost`/`127.0.0.1`/`::1`/`*.localhost` | `:10,61-64` |

Реакция iPhone (`iOS/Pages/PageSession.swift:88-105, 140-148`):

- нет ответа / `status < 0` (мак недоступен, agterm перезапускается) → фаза `reconnecting`, повтор через
  `RemoteRetryBackoff` 1, 2, 4 … 30 с (после 8 неудач потолок 300 с, `Core/RemoteReconnect.swift:6-17`);
- `loopbackRefusal` → своя фраза «… is a page on <host>'s localhost, which opens only there»;
- любой другой отказ → фаза `failed(reason)`, карточка с «Retry»/«Back» (`iOS/Views/PageView.swift:48-53`).

Важно: для page-строк проброс loopback **не делается** (мак отказывает сам). `forwarded` бывает только у страниц
поверх панели (§6).

### 2.3 После ответа

`PageSession.show` (`iOS/Pages/PageSession.swift:107-118`):

1. если на экране уже та же страница (сравнивается источник, не id: у перезапущенного мака id новый) — `rejoin`:
   новый `page-serve` под старый веб-вью, перезагрузка только если прошлая загрузка не закончилась
   (`iOS/Pages/PanePages.swift:204-215`);
2. иначе `PanePages.request(page, shownPane: sessionID)` (тот же путь, что у страниц панели, §3.5). `pane` у page-attach
   всегда `nil` → слот «вся сессия»;
3. фаза `live`, применение темы.

Канал файлов — §4. Для URL-страницы канала нет вообще (`usesChannel == false`, `Core/PresentationPageFrames.swift:24-29`).

### 2.4 Жизненный цикл и обрывы

- Потока презентации у page-сессии нет: `answer` слушает только `pageClosed` (`iOS/Pages/PageSession.swift:168-174`),
  `page.state` никуда не уходит.
- Обрыв канала `page-serve` (`lose`, `iOS/Pages/PanePages.swift:372-380`): страница **остаётся на экране**, в
  `answered` приходит `pageClosed(reason:"channel-lost")` → фаза `reconnecting` → новый `page-attach` через 1 с.
- Закрыть страницу с телефона нельзя: у экрана нет кнопки «×», уход с экрана = `closePage` → снять каналы, на маке
  ничего не меняется (`iOS/Views/PageView.swift:4,40`; `iOS/Pages/PanePages.swift:287-294`).
- Строка пропала из каталога → фаза `gone` («<name> ended on <host>», `iOS/Pages/PageSession.swift:65-69`).
- Перезагрузку и навигацию самой страницы (`session.overlay.reload` / `session.overlay.navigate` без явной цели)
  телефон выполняет у себя, на мак не шлёт (`ownSession`, `iOS/Pages/PanePages.swift:152-158, 182-200`;
  `Views/HtmlReplicaLink.swift:14-16`).
- После возврата из фона: упавшие загрузки перезагружаются (`iOS/Pages/PageSession.swift:59-63`).

### 2.5 UI (`iOS/Views/PageView.swift`)

Полноэкранный `PageLayer`, баннер «Reconnecting…», заголовок — имя строки и хост; для URL-страницы заголовок =
адрес показанной страницы без `https://` + `<title>` (`iOS/Pages/PageLayer.swift:37-48`). Нижняя панель
back/forward/reload, если `navigation:true` (`:91-112`). Состояния загрузки/ошибки поверх веб-вью: «Loading <identity>»,
«The page could not be loaded» + текст ошибки + «Reload» (`:115-169`).

---

## 3. Страницы поверх панели (`page.*` в потоке `zmx present`)

### 3.1 Слова-возможности в hello и что они включают

Hello телефона и согласование kinds — 02 §1.4–1.5. Слова про страницы (`Core/PresentationHub.swift:106-182`):

| слово в `hello.kinds` | что даёт | без него |
|---|---|---|
| `page.request`, `page.rejected`, `page.close`, `page.closed`, `page.command`, `page.state` (`pageKinds`, `:121-123`) | **обязательный набор**: телефону вообще отдают страницы | страниц нет совсем: на Маке-origin страница остаётся на маке, на agterm-server ждёт другого зрителя (`Core/ZmxLead.swift:289-298`) |
| `page.content` | источники `image`, `markdown`, `text` | такие страницы не отдают |
| `page.document` | источник `document` (кликнутый HTML-файл из вывода, без скриптов и сети) | не отдают |
| `page.pdf` | источник `pdf` | не отдают |
| `page.links` | markdown-страница с `markdownLinks` (переход по ссылкам на `.md` внутри папки) | отдают без `markdownLinks`, `navigation` подрезается (`Core/AppStore+RemotePage.swift:130-145`) |
| `page.text` | лог-страницы (`textLog`), текстовые действия в `page.command`, кадр `page.result`, поле `text` в `page.state` | лог-страницы не отдают; текстовые команды мак не шлёт (`Core/AppStore+RemoteTextPage.swift:91`) |
| `page.files` | действие `files` (переход к файлу в diff) | команда не шлётся (`:92`) |
| `page.expand` | действие `expand` (JSON Lines) | не шлётся (`:93`) |
| `page.forward` | источник `forwarded` (loopback мака) | такие страницы телефону не отдают, на Маке-origin они открываются на маке (`Core/ZmxLead.swift:247-253, 265`; `Core/AppStore+RemotePage.swift:70-71`). Отказ `.loopback` (`:74`) получает только зритель без `asks.only`, то есть Mac |
| `page.accept` | страница, принимающая брошенные/вставленные файлы (`acceptFiles`) | не отдают |
| `appearance` | кадр `appearance` и поле `appearance` в снапшоте: цвета терминала мака | не шлют (`Core/PresentationHub.swift:264,382`) |

Правило отбора — `presenterShows` (`Core/ZmxLead.swift:258-266`):

```
все pageKinds есть
&& (!textLog   || page.text)
&& (!acceptFiles || page.accept)
&& (!source.isContent || page.content)     // image, markdown, text, document, pdf
&& (source == document → page.document) && (source == pdf → page.pdf) && (source == forwarded → page.forward)
```

Кадр `page.result` в `pageKinds` не входит: телефон шлёт его только как ответ на текстовую команду (`page.text`).

### 3.2 Когда мак шлёт `page.request`

`AppStore.openRemotePage` (`Core/AppStore+RemotePage.swift:54-109`):

1. Есть подписчик на сессию (или хост headless), источник можно передать (`handedSource`: URL на loopback становится
   `forwarded`, `:112-115`).
2. Слот свободен: на сессию — один слот на весь экран (`pane: null`) и по одному на каждую панель.
3. Получатель = зритель, ведущий панель (`remoteRecipient`), если он `presenterShows`. Если нет — на Маке страница
   открывается локально (`.local`).
4. Кадр не больше 256 KiB, иначе `.tooLarge`.
5. Резервируется слот с токеном и дедлайном захвата 30 с, телефону уходит `page.request` с новым `offer`
   (`sendPageRequest`, `:130-145`).

Ещё один путь — **перенос**: страница, уже открытая на маке (или у другого зрителя), предлагается телефону, когда он
берёт панель (`offerPageCandidate`, `Core/AppStore+PageMove.swift:9-34`). Телефону это выглядит как обычный
`page.request`, иногда сразу за ним `page.command` `resize`/`hide`. Перенос подтверждается захватом `page-serve`, а для
URL-страницы — первым `page.state` (`Core/AppStore+PageMove.swift:126-134`). Отказ (`page.rejected`) запоминается, и ту же
страницу этому зрителю при той же раскладке лидеров снова не предлагают (`:14, 140-142`).

### 3.3 Кадры

Конверт — как в 02 §1.3: `{"kind","gen","rev","page":{…}}`, ключ тела **`page`** для всех `page.*`
(`Core/PresentationFrame+Codable.swift:55-61, 109-114`). От телефона: `gen` = gen хоста, `rev: 0`. Сериализация хоста:
`sortedKeys`, `nil`-поля опускаются. Перечисления Swift с параметром кодируются как `{"<case>":{…}}`, у безымянного
параметра ключ `_0`.

#### 3.3.1 `page.request` (H→P)

`PresentationPage` (`Core/PresentationPageFrames.swift:42-105`):

| поле | тип | смысл / что делает iPhone |
|---|---|---|
| `page` | String (UUID) | id страницы **на маке**; телефон свой id не путает с ним, отвечает всегда этим |
| `token` | String (UUID) | одноразовый токен для `page-serve` (§4); у URL не используется |
| `source` | объект | один из 8 вариантов, ниже |
| `identity` | String | подпись для заголовка, ничего не грузит |
| `chromeless` | Bool | Mac: без рамки; iPhone передаёт в модель, на вид не влияет **[неточно]** |
| `javascript` | Bool | разрешить скрипты страницы (`allowsContentJavaScript`, `Views/HtmlPageWebView.swift:94`) |
| `navigation` | Bool | панель back/forward/reload |
| `browse` | Bool | URL-странице можно уходить на другие сайты |
| `persistent` | Bool | общее постоянное хранилище cookies (`iOS/Pages/PhoneWeb.swift:93-104`), иначе временное |
| `backgroundColor` | String? `#rrggbb` | фон страницы, от него выбирается светлая/тёмная тема (§5.1) |
| `pane` | String? | UUID панели (не роль left/right) или `"scratch"`; `null` = слот всей сессии (`Core/PresentationFrames.swift:5-37`) |
| `sizePercent`, `width`, `height` | Int? | размер плавающей панели на Маке. **iPhone игнорирует**, всё во весь экран |
| `follow` | Bool | Mac: переключиться на сессию. iPhone игнорирует |
| `markdownLinks` | `{path, root}`? | только с `page.links`; разрешение ходить по `.md` внутри `root` |
| `textLog` | `{tail:Int, follow:Bool}`? | лог-страница, только с `page.text` |
| `textSeed` | `PresentationTextState`? | состояние текстовой страницы при переносе |
| `offer` | Int? | номер предложения (`offer.id`), эхо в каждом ответе об этой странице |
| `acceptFiles` | Bool? (только `true`) | страница принимает файлы, только с `page.accept` |

Варианты `source` (`Core/PresentationPageFrames.swift:8-38`) **[проверено]**:

| JSON | канал | нужен kind |
|---|---|---|
| `{"file":{"path":"/abs/index.html","grantRoot":"/abs"}}` (`grantRoot` может отсутствовать) | да | только `pageKinds` |
| `{"url":{"_0":"https://…"}}` | нет | только `pageKinds` |
| `{"image":{"path":"/tmp/a.png","width":800,"height":600}}` (пиксели с учётом ориентации) | да | `page.content` |
| `{"markdown":{"path":"/abs/README.md"}}` | да | `page.content` |
| `{"text":{"path":"/tmp/build.log","line":42}}` (`line` может отсутствовать) | да | `page.content` (+`page.text` для лога) |
| `{"document":{"path":"/tmp/out.html"}}` | да | `page.content` + `page.document` |
| `{"pdf":{"path":"/tmp/spec.pdf"}}` | да | `page.content` + `page.pdf` |
| `{"forwarded":{"_0":"http://localhost:5173/"}}` | нет, проброс §6 | `page.forward` |

Примеры **[проверено]**:

```json
{"gen":2,"kind":"page.request","page":{"browse":false,"chromeless":false,"follow":false,"identity":"index.html","javascript":true,"navigation":true,"offer":3,"page":"AAAAAAAA-0000-0000-0000-000000000001","pane":"11111111-1111-1111-1111-111111111111","persistent":false,"source":{"file":{"grantRoot":"/Users/u/proj/report","path":"/Users/u/proj/report/index.html"}},"token":"BBBBBBBB-0000-0000-0000-000000000002"},"rev":7}
{"gen":2,"kind":"page.request","page":{"backgroundColor":"#1e1e2e","browse":true,"chromeless":false,"follow":false,"identity":"https://example.com/docs","javascript":true,"navigation":true,"offer":4,"page":"AAAAAAAA-0000-0000-0000-000000000001","persistent":false,"sizePercent":60,"source":{"url":{"_0":"https://example.com/docs"}},"token":"BBBBBBBB-0000-0000-0000-000000000002"},"rev":8}
{"gen":2,"kind":"page.request","page":{"browse":true,"chromeless":false,"follow":false,"identity":"http://localhost:5173/","javascript":true,"navigation":true,"offer":5,"page":"AAAAAAAA-0000-0000-0000-000000000001","pane":"11111111-1111-1111-1111-111111111111","persistent":false,"source":{"forwarded":{"_0":"http://localhost:5173/"}},"token":"BBBBBBBB-0000-0000-0000-000000000002"},"rev":9}
{"gen":2,"kind":"page.request","page":{"browse":false,"chromeless":false,"follow":false,"identity":"README.md","javascript":false,"markdownLinks":{"path":"/Users/u/proj/README.md","root":"/Users/u/proj"},"navigation":true,"offer":6,"page":"AAAAAAAA-0000-0000-0000-000000000001","pane":"11111111-1111-1111-1111-111111111111","persistent":false,"source":{"markdown":{"path":"/Users/u/proj/README.md"}},"token":"BBBBBBBB-0000-0000-0000-000000000002"},"rev":10}
{"gen":2,"kind":"page.request","page":{"acceptFiles":true,"browse":false,"chromeless":false,"follow":true,"identity":"build.log","javascript":false,"navigation":false,"offer":7,"page":"AAAAAAAA-0000-0000-0000-000000000001","pane":"11111111-1111-1111-1111-111111111111","persistent":false,"source":{"text":{"path":"/tmp/build.log"}},"textLog":{"follow":true,"tail":500},"token":"BBBBBBBB-0000-0000-0000-000000000002"},"rev":11}
```

Битое тело известного kind (например, без `token`) = `malformed("missing token")` **[проверено]**: клиент iPhone рвёт
поток и переподключается (02 §1.3). Android должен быть терпимее: незнакомый вариант `source` → `page.rejected`, а не
обрыв.

#### 3.3.2 `page.rejected` (P→H)

`PresentationPageChange` (`Core/PresentationPageFrames.swift:109-122`): `page: String`, `reason: String?`,
`offer: Int?` (эхо). Шлётся сразу на `page.request`, если телефон не может показать страницу
(`Core/RemotePresentationClient.swift:482-485`). **[проверено]**:

```json
{"gen":2,"kind":"page.rejected","page":{"offer":3,"page":"AAAAAAAA-0000-0000-0000-000000000001","reason":"a localhost name needs a forward"},"rev":0}
```

Что делает мак (`Core/AppStore+RemotePage.swift:185-225`): принимает отказ только от владельца слота с совпавшим `offer`;
на Маке — если страница была перенесена с мака (`recovered`), он снова показывает её у себя, иначе закрывает страницу
(`endRemotePage`); headless — отдаёт следующему. Причина пишется в лог мака (`Mac/ControlServer+PageServe.swift:88-93`).
Команда `agtermctl session overlay open` к этому моменту уже ответила ok: агент об отказе не узнаёт.

Причины, которые шлёт iPhone (`iOS/Pages/PanePages.swift:95-145`, `iOS/Terminal/PaneSession.swift:391-398`):

| reason | когда |
|---|---|
| `"the phone left this pane"` | поток ещё не согласован. Потерянный лид — не причина отказа: см. ниже |
| `PaneOverlayError.paneNotVisible` | `pane` не текущая показанная панель (в т.ч. `"scratch"`) |
| `"invalid page id"` | `page` не UUID |
| `"a localhost name needs a forward"` | `url` с хостом `*.localhost` (такое должно приходить как `forwarded`) |
| `HtmlOverlayOpenFailure.alreadyOpen…` | в этом слоте (панель / вся сессия) уже есть страница |
| `"invalid url"` | не разобрался URL или `forwarded` |
| `"no free local port for the page's forward"` | `PhoneForward` не создан |
| `"the origin cannot be reached for this page"` | нет ssh-соединения для канала |
| `"pages are not shown on this Mac"` | дефолт клиента без обработчика (`Core/RemotePresentationClient.swift:188`) |

Лид ушёл к другому экрану — страницу телефон не снимает и не отказывается от неё, а держит без ввода: мак сам предлагает её новому
ведущему, у проверки сначала просит `flush`, и лишь потом шлёт прежнему `page.close` с `channel-lost` (`Core/AppStore+PageMove.swift`,
`iOS/Terminal/PaneSession.swift` `lostLead`). Снятую молча он считает показанной, и проверка не появляется ни на одном экране.

Во время ухода с панели iPhone на `page.request` **молчит** (возвращает `nil` без показа): страницу заберёт обработка
ухода владельца на маке (`iOS/Terminal/PaneSession.swift:393-396`).

#### 3.3.3 `page.state` (P→H)

`PresentationPageState` (`Core/PresentationPageFrames.swift:193-226`):

| поле | тип | |
|---|---|---|
| `page` | String | id мака |
| `title` | String? | `<title>`, обрезка 1024 |
| `address` | String? | логический адрес мака (путь файла или URL), **не** свой `agterm-page://`; обрезка 8192 |
| `load` | `"loading"` \| `"loaded"` \| `"failed"` | `Core/HtmlOverlay.swift:496-498` |
| `error` | String? | текст ошибки загрузки, обрезка 1024 |
| `canGoBack`, `canGoForward` | Bool | |
| `hidden` | Bool | страница скрыта (видно терминал) |
| `appliedSeq` | Int | последний применённый `seq` из `page.command` (0 — ни одного) |
| `text` | `PresentationTextState`? | только с `page.text` |
| `offer` | Int? | эхо `offer` |

Когда шлёт iPhone (`iOS/Pages/PanePages.swift:407-430`): после каждого изменения (загрузка, заголовок, навигация,
скрытие, применённая команда), не чаще раза за цикл главного потока, только последнее состояние. **Первый `page.state`
уходит сразу после принятия, ещё до загрузки** (`:141-142`) — для URL-страницы это и есть подтверждение переноса.
**[проверено]**:

```json
{"gen":2,"kind":"page.state","page":{"address":"/Users/u/proj/report/index.html","appliedSeq":2,"canGoBack":false,"canGoForward":false,"hidden":false,"load":"loaded","offer":3,"page":"AAAAAAAA-0000-0000-0000-000000000001","title":"Report"},"rev":0}
{"gen":2,"kind":"page.state","page":{"appliedSeq":4,"canGoBack":false,"canGoForward":false,"hidden":false,"load":"loaded","offer":7,"page":"AAAAAAAA-0000-0000-0000-000000000001","text":{"current":1,"following":true,"log":{"clipped":false,"lines":500,"unreadable":false,"waiting":false},"matches":3,"query":"error","revision":1,"wrap":false}},"rev":0}
```

Мак принимает состояние только от владельца слота с тем же `offer` и обновляет дерево (`zmx tree`, `session overlay
result --page`) (`Core/AppStore+RemotePage.swift:188-193`).

`PresentationTextState` (`:230-259`): `following: Bool?`, `log: {lines, clipped, waiting, unreadable}?`, `query: String?`,
`revision: Int`, `matches: Int?`, `current: Int?`, `wrap: Bool`, `expand: Bool?`, `changes: {count, current}?`,
`files: {count, current, path}?`.

#### 3.3.4 `page.closed` (P→H)

Тело `PresentationPageChange`. Телефон убрал страницу: пользователь нажал «×», страница сама закрылась
(`window.close`/bridge) — `reason` нет; оборвался канал `page-serve` — `reason: "channel-lost"`
(`iOS/Pages/PanePages.swift:372-390`; `Core/ReplicaPage.swift:32-35`). **[проверено]**:

```json
{"gen":2,"kind":"page.closed","page":{"offer":3,"page":"AAAAAAAA-0000-0000-0000-000000000001"},"rev":0}
{"gen":2,"kind":"page.closed","page":{"offer":3,"page":"AAAAAAAA-0000-0000-0000-000000000001","reason":"channel-lost"},"rev":0}
```

Мак: без причины → закрывает страницу. С `channel-lost` → `remotePageLost` (`Core/AppStore+OpenWork.swift:49-73`):
**для телефона** (зритель с `asks.only`) страница один раз переоткрывается тому же месту — придёт новый `page.request`
с новым токеном и `offer`; второй обрыв до `load:"loaded"` закрывает страницу.

Снятие страниц при уходе с панели (`takeDown`) **ничего не шлёт** (`iOS/Pages/PanePages.swift:287-294`): мак сам
разбирается по уходу владельца.

#### 3.3.5 `page.close` (H→P)

Тело `PresentationPageChange` без `offer`. Мак закрыл страницу (агент сделал `overlay close`, сессия ушла, страница
переехала, захват истёк). С `reason:"channel-lost"` — мак забирает страницу после обрыва/для переноса
(`Core/AppStore+PageMove.swift:96,120,202`; `Core/AppStore+RemoteOverlay.swift:135`). **[проверено]**:

```json
{"gen":2,"kind":"page.close","page":{"page":"AAAAAAAA-0000-0000-0000-000000000001"},"rev":12}
{"gen":2,"kind":"page.close","page":{"page":"AAAAAAAA-0000-0000-0000-000000000001","reason":"channel-lost"},"rev":13}
```

iPhone (`closeFromOrigin`, `iOS/Pages/PanePages.swift:247-251`): находит страницу по id мака, убирает её и **отвечает
`page.closed`** (с `channel-lost`, если так было в `page.close`).

#### 3.3.6 `page.command` (H→P)

`PresentationPageCommand` (`Core/PresentationPageFrames.swift:124-188`):

| поле | тип | |
|---|---|---|
| `page` | String | id мака |
| `seq` | Int | растёт на каждую страницу; эхо в `page.state.appliedSeq` или `page.result.seq` |
| `action` | String | `hide show reloadOriginal reloadCurrent back forward browser resize` + (только с `page.text`) `follow search wrap expand changes files` |
| `sizePercent`, `width`, `height`, `merge` | Int?/Bool? | для `resize` |
| `toggle` | `"on"`\|`"off"`\|`"toggle"`? | для `follow`, `wrap`, `expand` |
| `query` / `step` | String? / `"next"\|"prev"\|"close"`? | для `search`, `changes` |
| `file` | String? | для `files`: номер с 1 или путь |

**[проверено]**:

```json
{"gen":2,"kind":"page.command","page":{"action":"hide","page":"AAAAAAAA-0000-0000-0000-000000000001","seq":1},"rev":14}
{"gen":2,"kind":"page.command","page":{"action":"reloadCurrent","page":"AAAAAAAA-0000-0000-0000-000000000001","seq":2},"rev":15}
{"gen":2,"kind":"page.command","page":{"action":"resize","merge":true,"page":"AAAAAAAA-0000-0000-0000-000000000001","seq":3,"sizePercent":80,"width":600},"rev":16}
{"gen":2,"kind":"page.command","page":{"action":"search","page":"AAAAAAAA-0000-0000-0000-000000000001","query":"error","seq":4},"rev":17}
```

Обработка iPhone (`iOS/Pages/PanePages.swift:298-322`):

- `hide`/`show` — скрыть/показать (терминал под страницей);
- `reloadOriginal`/`reloadCurrent` — перезагрузить исходный/текущий адрес;
- `back`/`forward`/`browser` — история; `browser` открывает системный браузер после подтверждения;
- `resize` — игнор;
- после любой из них: `appliedSeq = max(appliedSeq, seq)` и `page.state`;
- текстовые действия (`answersWithResult`, `:131-137`) ставятся в очередь по одному и получают **`page.result`**, не
  `appliedSeq`. Если страницы нет — сразу `page.result{ok:false, error:"page not shown"}` (`:299-302`).

Мак ждёт `page.result` до 5 с (`PresentationPageResult.deadline`, `Core/PresentationPageFrames.swift:266`), потом
отвечает агенту без него.

#### 3.3.7 `page.result` (P→H, только с `page.text`)

`PresentationPageResult` (`Core/PresentationPageFrames.swift:263-286`): `page`, `seq`, `ok`, `text: String?`,
`error: String?` (обрезка 1024), `state: PresentationTextState?`, `offer: Int?`. **[проверено]**:

```json
{"gen":2,"kind":"page.result","page":{"offer":7,"ok":true,"page":"AAAAAAAA-0000-0000-0000-000000000001","seq":4,"state":{"current":1,"matches":3,"query":"error","revision":1,"wrap":false}},"rev":0}
{"gen":2,"kind":"page.result","page":{"error":"page not shown","ok":false,"page":"AAAAAAAA-0000-0000-0000-000000000001","seq":4},"rev":0}
```

#### 3.3.8 `appearance` (H→P, только с kind `appearance`)

Ключ тела `appearance`, `PresentationAppearance` (`Core/PresentationFrames.swift:508-536`): `foreground`, `background`
(`#rrggbb`), `cursor` (сырой цвет ghostty), `palette` (16 цветов), `cursorStyle`, `cursorBlink`. Приходит в снапшоте и
дельтой. Все поля пустые (`PresentationAppearance.empty`) = мак свои цвета не раздаёт, рисуем свои. **[проверено]**:

```json
{"appearance":{"background":"#1e1e2e","cursor":"#f5e0dc","cursorStyle":"block","foreground":"#cdd6f4","palette":["#45475a","#f38ba8","#a6e3a1","#f9e2af","#89b4fa","#f5c2e7","#94e2d5","#bac2de","#585b70","#f38ba8","#a6e3a1","#f9e2af","#89b4fa","#f5c2e7","#94e2d5","#a6adc8"]},"gen":2,"kind":"appearance","rev":20}
```

Это в первую очередь цвета **терминала** (`iOS/Terminal/TerminalScreen.swift:25-66`); страницы панели берут цвета из
терминала (§5.1).

### 3.4 Жизненный цикл одной страницы панели

```
H→ page.request {page:P, token:T, source, offer:N}
   P: не может → P→ page.rejected {page:P, reason, offer:N}          (конец)
   P: может    → показать, P→ page.state {page:P, load:"loading", appliedSeq:0, offer:N}
                 если source.usesChannel: exec page-serve T  (≤30 с от request, иначе мак закроет страницу)
                 если forwarded: слушатель на 127.0.0.1:<порт>, URL с этим портом
                 загрузка → P→ page.state {load:"loaded"|"failed", title, address, …}
H→ page.command {page:P, seq:K, action} → применить → P→ page.state {appliedSeq:K}   (текстовые → page.result)
закрытие:
   мак:     H→ page.close {page:P} → убрать → P→ page.closed {page:P, offer:N}
   телефон: «×» → P→ page.closed {page:P, offer:N}
   обрыв канала: P→ page.closed {page:P, reason:"channel-lost", offer:N} → мак переоткроет один раз (новый request)
уход с панели: убрать молча (без кадров)
```

### 3.5 Правила `PanePages.request` (`iOS/Pages/PanePages.swift:95-145`)

1. Слот: `pane == null` → «вся сессия»; `pane` == UUID показанной панели → «панель»; иначе отказ.
2. Не больше **одной страницы на слот**, то есть максимум две страницы на открытую панель (панель + вся сессия).
   Отсюда и `.page: 2` в бюджете каналов.
3. `forwarded` → `PhoneForward` (§6), веб-вью строится только после поднятия слушателя (`:221-231`).
4. `usesChannel` → команда `page-serve <token>` (§4).
5. Новая страница рисуется поверх старой; скрытая остаётся в памяти с прозрачностью 0 (`iOS/Pages/PageLayer.swift:5-27`).
6. Вводить в страницу можно только когда телефон ведёт панель и поверх нет карточки вопроса (`pageInput`,
   `iOS/Terminal/PaneSession.swift:95-96, 422-427`); иначе кнопки неактивны.
7. Кнопки на панели экрана (`PageBar`, `iOS/Pages/PageLayer.swift:29-113`): «×» (закрыть → `page.closed`), переключатель
   страница/терминал (`hide`/`show` локально, мак узнаёт через `page.state.hidden`), back/forward/reload.

---

## 4. Канал страницы: `page-serve`

Один и тот же для обоих видов страниц.

### 4.1 Команда

`RemoteSession.pageServeCommand` (`Core/RemoteSession.swift:89-96`), session-канал **без pty**, exec **[проверено]**:

```
'/bin/sh' '-c' 'PATH="$PATH:/usr/local/bin:/opt/homebrew/bin:$HOME/.local/bin" && exec agtermctl session overlay page-serve '\''<TOKEN>'\'''
```

`agtermctl session overlay page-serve` (`Kit/OverlayPageServe.swift:5-36`) шлёт приложению
`{cmd:"session.overlay.page.serve", target:<token>}`, читает **один** ответ и:

- отказ (`"page not claimable"` — токен чужой, уже использован или прошло 30 с, `Core/PageServeStream.swift:467-475`,
  `Core/PageAttachmentBook.swift:80-88`): `error: …` в stderr, exit 1, в stdout **ничего**;
- успех: строку ответа в stdout **не пишет**, дальше прозрачно гонит stdin↔сокет (`Kit/StreamBridge.swift:14-56`).

Значит, первая строка stdout уже кадр `PageServeFrame`.

iPhone открывает канал так (`iOS/Connection/HostLink.swift:194-198, 227-246`; `iOS/Pages/PageLink.swift`):

1. ждёт слот `page` в FIFO (`ChannelBudget.queue(.page)`);
2. открывает канал; если команда не стартовала за `LinkTiming.open = 10 с`, канал падает **и всё соединение считается
   потерянным** (`connectionLost`, редайл);
3. строки, отправленные до старта команды, копятся и уходят по порядку;
4. stderr только логируется; ненулевой exit-status логируется; конец канала → `onClose`.

### 4.2 Фрейминг и кадры

NDJSON, `sortedKeys`, лимит строки 256 KiB (`PageServeCodec.maxFrameBytes = PresentationCodec.maxFrameBytes`), тело
`chunk` не больше **64 KiB** до base64 (`maxChunkBytes`, `Core/PageServeFrames.swift:113-147`). Длиннее — ошибка,
iPhone закрывает канал (`iOS/Pages/PageLink.swift:58-61`). Все кадры мультиплексируются по `id` (Int, клиент нумерует
с 1, `Core/PageServeClient.swift:84`).

`PageServeFrame` (`Core/PageServeFrames.swift:5-111`) **[проверено]**:

| kind | направление | поля | смысл |
|---|---|---|---|
| `resource` | P→H | `id`, `path` | дай файл по абсолютному пути на маке |
| `head` | H→P | `id`, `mimeType` | начало ответа |
| `chunk` | H→P | `id`, `data` (base64) | кусок ≤64 KiB |
| `end` | H→P | `id` | конец ответа |
| `failure` | H→P | `id`, `error` | отказ/ошибка (терминальный кадр) |
| `cancel` | P→H | `id` | отменить; мак всё равно закончит `failure("cancelled")` |
| `bridge` | P→H | `id`, `request` (строка JSON) | control-запрос страницы (кнопки `data-agterm`, `agterm.request`) |
| `reply` | H→P | `id`, `response` (строка JSON) | ответ мака на bridge |
| `log.tail` | P→H | `id`, `stamp?` | хвост лог-файла (только с `page.text`) |
| `log.head` | H→P | `id`, `stamp`, `offset` | начало ответа на хвост, дальше `chunk`…`end` |
| `log.unchanged` | H→P | `id` | файл не менялся (тот же `stamp`) |
| `review` | P→H | `id`, `data` (base64 JSON) | запрос к проверке, только на её странице; ответ — `reply` (4.5) |
| `review.push` | H→P | `id` = 0, `data` (base64 JSON) | слово ведущего о проверке, без ответа (4.5) |

```json
{"id":1,"kind":"resource","path":"/Users/u/proj/report/index.html"}
{"id":1,"kind":"head","mimeType":"text/html"}
{"data":"PCFkb2N0eXBlIGh0bWw+PGgxPkhpPC9oMT4=","id":1,"kind":"chunk"}
{"id":1,"kind":"end"}
{"error":"file is outside the page's folder","id":2,"kind":"failure"}
{"error":"too many requests in flight","id":9,"kind":"failure"}
{"id":3,"kind":"cancel"}
{"id":4,"kind":"bridge","request":"{\"cmd\":\"session.notify\",\"args\":{\"text\":\"hi\"}}"}
{"id":4,"kind":"reply","response":"{\"ok\":true}"}
{"id":5,"kind":"log.tail"}
{"id":6,"kind":"log.unchanged"}
```

`stamp` = `{device:UInt64, inode:UInt64, size:Int, modifiedSeconds:Int, modifiedNanoseconds:Int}`
(`Core/BoundedFile.swift:14-28`).

### 4.3 Что мак отдаёт (`Core/PageServeStream.swift`)

- `file`: без `grantRoot` — только сам файл, с `grantRoot` — любой файл внутри папки (симлинки и `..` разрешаются до
  проверки). MIME по расширению (UTType), иначе `application/octet-stream` (`Core/RemotePageResources.swift:6-16`,
  `Mac/ControlServer+PageServe.swift:32-34`).
- `image`/`text`/`document`/`pdf`: только свой файл, целиком под лимит; картинка и PDF проверяются по сигнатуре
  (`:426-455`). MIME: текст `text/plain; charset=utf-8`, PDF `application/pdf`, картинка — по байтам (png/jpg/gif/webp).
- `markdown`: свой файл и картинки внутри папки; с `markdownLinks` — ещё `.md` внутри `root` (`Core/RemotePageResources.swift:31-53`).
- `bridge` работает только для `file`-страниц (HTML, написанный автором); для URL-страниц page-строк и контентных —
  `failure` (`:372-376`). `session.close.checked` через bridge запрещён (`:388-390`).

### 4.4 Лимиты и поток

| что | значение | ссылка |
|---|---|---|
| одновременных `resource`/`log.tail` на канал | 8, лишние сразу `failure("too many requests in flight")` | `Core/PageServeStream.swift:109, 186-189` |
| одновременных `bridge` | 8 | `:110` |
| клиент сам держит ≤8 в полёте, остальные ждут | | `Core/PageServeClient.swift:73-81` |
| очередь записи мака | 8 строк, таймаут записи 5 с; клиент, который не читает, теряет канал | `Core/PageServeStream.swift:107-108, 215-221` |
| приём на iPhone | пауза чтения ssh-канала при 64 необработанных строках, возобновление ниже 32 | `iOS/Pages/PageLink.swift:7-12, 62-86` |
| битый кадр или кадр, который присылает только мак, пришёл от телефона | мак закрывает страницу | `Core/PageServeStream.swift:184, 194-195, 239-246` |

### 4.5 Проверка документа или diff (#1468, `page.review`)

С agterm 0.50.0; более старый мак вид `page.review` из hello отбрасывает. Снято 27.12 с agterm-server
из master, 28.12 повторено на e6ea7ba8 (в 0.50.0 тот же код). Источник страницы `{"review":{"id","title","format"}}`, `format` — `{"markdown":{}}`, `{"diff":{}}`, `{"html":{}}` или
`{"text":{"path"}}`.

- `resource` с путями `state` (JSON `ReviewState`), `text` (документ или патч со строками вокруг правок), `whole` (патч с
  целыми файлами), `pictures` (base64 по ссылке). Сначала читают `state`: до него ведущий правок не берёт.
- Swift пишет enum объектом: `{"случай":{"_0":…,"метка":…}}`.
- `review.data`: `{"edit":{"_0":{"note":{"_0":место,"_1":текст}},"revision":N}}`, `{"edit":{"_0":{"reply":{"card":"A1","_1":ответ}},"revision":N}}`,
  `{"submit":{"revision":N}}`, `{"cancel":{}}`, `{"flushed":{"_0":токен?,"_1":{"saved":{}}}}`, `{"unsent":{"_0":true}}`, `{"refusedTextGone":{}}`.
- `reply.response`: `{"done":{"revision":N}}` или `{"failed":{"_0":{"stale":{"_0":N}}}}` (ещё `refused`, `open`, `notSaved`, `ended`, `unknown`).
- `review.push.data`: `{"refresh":{}}`, `{"flush":{"_0":токен}}`, `{"resume":{"_0":токен}}`. На `flush` отвечают `flushed` с тем же токеном,
  ввод стоит до `resume`.
- С 5ca6eeb9 (#1479): `ReviewState.away: true`, пока проверка показана над чужой сессией (`review move`), иначе поля нет. `{"later":{}}`
  возвращает её в свою сессию, набранное остаётся. `{"close":{}}` — закрытие командой, телефон его не шлёт.
- На `later`, `submit`, `cancel` ведущий убирает страницу раньше, чем до телефона дойдёт ответ: экран ждёт ответа и после него
  ничего не дошлёт.
- Проверка папки (#1497, `page.review.folder`, agterm 0.51.0): `format: {"folder":{"root":…}}`; по одному каналу идут запросы `review` и `folder`.
  К запросам папки добавлены `{"copy":{"path","_1":чтение}}` → `{"copied":{"_0":{"file":{"path","version","bytes","content","problem"?},"isCopy","refusal"?,"stamp"?}}}`
  и `{"keeps":{"_0":чтение}}` → `{"kept":{"refusal"?}}`; чтение — `{"number","kept":[версии],"pending":[версии],"editing"?}`. Мак хранит только
  названные версии, чтение с большим номером отменяет прежнее. Правка заметки несёт `version` текста на экране. Снято с 0.51.1: `fixtures/folder-review.ndjson`.
- После обрыва без закрытия сокета сервер предлагает проверку снова, только когда умрёт прежний канал: до полутора минут.

### 4.5 Конец канала

- Для страницы панели: закрытие канала со стороны телефона без `page.closed` = обрыв; мак вызывает `pageChannelLost`
  (переоткрыть один раз или закрыть, `Core/PageServeStream.swift:61-64, 223-237`).
- Для page-строки: конец канала закрывает только эту привязку, страница на маке живёт (`Core/PageAttachmentBook.swift:3-5`).

---

## 5. Рендер на iPhone и что повторить на Android

Весь рендер — один класс `HtmlOverlayPage` на `WKWebView` (`Views/HtmlPageWebView.swift`), общий с маком.
Телефон при принятии превращает `PresentationPageSource` в `HtmlSource.replica(path, content)` (`Core/AppStore+ReplicaPage.swift:44-56`):
`file→.html`, `image→.image(w,h)`, `markdown`, `text(line)`, `document`, `pdf`; `url` остаётся URL;
`forwarded` переписывается на `http://<host>:<локальный порт>/…` до этого шага.

### 5.1 Тема

`HtmlOverlayTheme` (`Core/HtmlOverlay.swift:457-492`): `background`, `foreground`, `dark`, `palette[16]`. В документ на
старте вставляется `<style id="agterm-theme">`:

```css
:where(html) { color-scheme: dark; color: <fg>; --agterm-background: <bg>; --agterm-foreground: <fg>; --agterm-color-0: …; … }
```

(`color-scheme`/`color` только у «оформленных» страниц: markdown, text, document и bridged HTML-файл, `Views/HtmlPageWebView.swift:250-252`).
Фон веб-вью и подложки = `background`; у оформленных страниц и картинок веб-вью прозрачный (`:110-118, 186-190`).

Откуда цвета:

- **page-строка**: `HtmlOverlayTheme.phone(background:, dark:)` (`iOS/Pages/PhonePageTheme.swift:23-40`): системные цвета
  iOS в варианте высокой контрастности; `background` из запроса, если есть (тогда светлая/тёмная выбирается по яркости
  этого цвета), иначе системный фон; `foreground = label`; палитра = чёрный, red, green, yellow, blue, purple, cyan, gray,
  gray, те же 6, белый. Меняется вслед за системной темой (`iOS/Views/PageView.swift:38`; файловая страница при этом
  перезагружается, `Views/HtmlPageWebView.swift:149-157`).
- **страница панели**: `TerminalScreen.pageTheme(background:)` (`iOS/Pages/PhoneWeb.swift:127-143`): цвета текущего
  терминала (то есть `appearance` мака, если он её прислал, иначе телефонные), `background` из запроса подменяет фон.
  Если мак цвета не прислал, а у страницы свой `background`, берётся `phone(...)`.
- PDF: поле вокруг страниц WebKit красит по `overrideUserInterfaceStyle` (`Views/HtmlPageWebView.swift:160-169`).

На Android: тот же `<style>` через `evaluateJavascript` на `onPageStarted` или вставкой в HTML, `WebSettings.setAlgorithmicDarkeningAllowed(false)`,
фон WebView = `background`.

### 5.2 HTML-файл (`file`)

Загрузка `agterm-page://<свой id страницы в нижнем регистре>/<абсолютный путь на маке>`
(`Views/HtmlPageSchemeHandler.swift:5-32`; `Views/HtmlPageWebView.swift:374-378`). Обработчик схемы на каждый запрос
WebKit делает `resource` по `url.path`, отдаёт `head.mimeType` как `Content-Type`, чанки по мере прихода, статус 200;
`failure` → ошибка загрузки (`:34-62`). Относительные ссылки страницы сами превращаются в абсолютные пути мака, мак
проверяет их по `grantRoot`. Скрипты — по `javascript`. Если страница «bridged» (`file`), ставится адаптер
`data-agterm` и (с `javascript`) `window.agterm.request`, запросы уходят кадром `bridge` (`Views/HtmlOverlayBridge.swift`,
`Views/HtmlPageWebView.swift:120-131, 200-205, 219-240`).

Android: `WebViewClient.shouldInterceptRequest` на выдуманном https-origin, например `https://<id>.agterm-page.invalid/<путь>`,
ответ `WebResourceResponse(mime, null, 200, "OK", headers, PipedInputStream)`. Кастомные схемы в Android WebView хуже
работают с относительными URL и fetch, поэтому https-origin надёжнее (это рекомендация, не из кода agterm).

### 5.3 URL (`url`)

Обычная загрузка `URLRequest(url)` (`Views/HtmlPageWebView.swift:364-365`), канала нет. `browse:false` держит страницу
на исходном сайте, переходы наружу — через подтверждение «Open in browser?» и системный браузер, только http/https
(`iOS/Pages/PhoneWeb.swift:52-79`). `persistent` → общее постоянное хранилище, иначе временное.

### 5.4 Markdown

Телефон сам качает `.md` через `resource` (≤4 MiB), картинки из той же папки (≤32 MiB суммарно, ≤256 файлов),
встраивает их как `data:` и строит HTML с **markdown-it 14.1.0 + highlight.js 11.11.1 + render.js + page.css** из
бандла (`Views/MarkdownPageSource.swift:46-64`; `agterm/Resources/markdown/`; лимиты `Core/MarkdownPage.swift:19-31`).
С `markdownLinks` страница грузится через `agterm-page://…` и каждый переход на `.md` строится заново
(`Views/MarkdownPageSource.swift:33-44`). Скрипты страницы выключены, рендер идёт в отдельном мире.
Android: те же JS-ассеты (лицензии MIT/BSD лежат рядом) в `assets/`, тот же HTML-каркас (`MarkdownPage.html`,
`Core/MarkdownPage.swift:154-170`).

### 5.5 Картинка

Байты (≤64 MiB, ≤100 Мпикс, проверка сигнатуры) кладутся в одноразовый адрес `agterm-page://<id>/image/<load>`, страница =
`ImagePage.html(src:)` (`Views/StagedPageSource.swift`; `Views/HtmlPageWebView+StagedPages.swift:7-21`;
`Core/ImagePage.swift:20-27,76-90`). Android: `<img>` с тем же перехватом или `data:`.

### 5.6 PDF

Байты (≤64 MiB, проверка `%PDF`) → `agterm-page://<id>/pdf/<load>` с `application/pdf` → **встроенный PDF-просмотр
WKWebView** (`Views/HtmlPageWebView+StagedPages.swift:23-36`; `Core/PdfPage.swift:9`). Сеть для страницы закрыта
правилами `DocumentRules` (`Views/HtmlPageWebView.swift:441-447`). PDFKit не используется.
Android: WebView PDF не показывает. Варианты: `android.graphics.pdf.PdfRenderer` в нативном экране или pdf.js в WebView
(выбор за нами; в коде agterm подсказки нет).

### 5.7 Текст, лог, document

- `text`: `TextPageBridge` + `text.js`/`text.css` (подсветка, поиск, перенос строк, diff, JSON Lines), файл ≤4 MiB; лог —
  хвост через `log.tail` ≤2 MiB с повтором по `stamp` (`Views/HtmlPageWebView.swift:487-520`; `Core/TextPage.swift:7,15`).
  Самый сложный тип: действия `page.command` `follow/search/wrap/expand/changes/files` и `page.result`.
- `document` (HTML-файл, кликнутый в выводе): ≤4 MiB, грузится `loadHTMLString` без скриптов, вся сеть заблокирована
  правилами контента (`Views/DocumentProbe.swift`; `Views/DocumentRules.swift:3-15`).

### 5.8 Что iPhone добавляет к любой странице (`iOS/Pages/PhoneWeb.swift:7-50`)

- `fileGuardScript`: страница не получает файлы (клик по `<input type=file>`, drop, paste файла гасятся). Поэтому
  `page.accept` iPhone объявляет, но файлы на деле не передаёт.
- `viewportScript`: авторский HTML без `<meta viewport>` получает `width=device-width`.
- Ссылки наружу — только через подтверждение и системный браузер.

---

## 6. PhoneForward: dev-сервер мака на телефоне

Источник `forwarded` приходит, когда агент открыл URL на loopback мака (`localhost`, `127.0.0.1`, `::1`, `*.localhost`)
и телефон объявил `page.forward` (`Core/AppStore+RemotePage.swift:112-115`; `Core/ZmxLead.swift:265`).

Устройство (`iOS/Pages/PhoneForward.swift`; `Core/ForwardedPage.swift`; `iOS/Connection/SSHParent.swift:136-165`):

1. `ForwardedPage(url)`: `host` = хост URL (`127.0.0.1`, `::1`) или `"localhost"` для `localhost`/`*.localhost`; `port` =
   порт URL или 80/443. **[проверено]**: `http://localhost:5173/app` → host `localhost`, port 5173.
2. Свободный порт на loopback телефона (`LoopbackPort.free`), слушатель на `127.0.0.1` и/или `::1` по хосту страницы
   (для `localhost` — оба, без IPv6 хватит IPv4).
3. URL для веб-вью = исходный с заменой **только порта**: `http://localhost:49152/app` **[проверено]**. Хост остаётся
   тем же, чтобы совпали TLS-имя и origin (cookies, CORS).
4. На каждое принятое TCP-соединение — ssh-канал **`direct-tcpip`** к `host:port` (адрес как в URL, на стороне мака),
   originator = адрес локального сокета. Байты гоняются в обе стороны с учётом writability; закрытие одной стороны
   сначала закрывает запись на другой, чтобы хвост ответа дошёл.
5. Веб-вью строится только после поднятия слушателя (`iOS/Pages/PanePages.swift:221-231`).
6. Закрытие страницы → `stop()`: закрыть слушатель и все соединения.

Безопасность и ограничения:

- Пробрасывается только loopback-назначение (`PhoneForward.binds`); слушатель только на loopback телефона.
- На маке разрешает sshd через опции ключа телефона: `restrict,pty,port-forwarding,permitopen="localhost:*",permitopen="127.0.0.1:*",permitopen="[::1]:*",permitlisten=…`
  (`Core/AuthorizedPhones.swift:105-111`). Старые ключи с `restrict,pty` (legacy) проброс не дают.
  agdroid на отказ `administratively prohibited` один раз шлёт `phone upgrade --key` и повторяет канал на новом соединении (`PanePages.tunnel`).
- Отказ sshd (`SSH_OPEN_ADMINISTRATIVELY_PROHIBITED`, код 1) → iPhone один раз делает `agtermctl phone upgrade --key <своя строка ключа>`
  (one-shot, `Core/RemoteSession.swift:116-118`; `iOS/Connection/HostLink.swift:206-225`). Ответ `changed` → переподключение
  (sshd применяет опции только при новом входе); `current`/ошибка → страница с закреплённой ошибкой «the host does not let
  this phone forward to the page» (`iOS/Pages/PanePages.swift:233-243`).
  Remote command **[проверено]**: `'/bin/sh' '-c' 'PATH="…" && exec agtermctl '\''phone'\'' '\''upgrade'\'' '\''--key'\'' '\''<key line>'\'''`.
- Не удалось поднять слушатель → закреплённая ошибка «the page's local port could not be opened» (`:222-227`).
- Порт на телефоне видят все приложения телефона, пока страница открыта (вывод из устройства; в коде agterm
  отдельной защиты нет **[неточно]**).
- Page-строки каталога не пробрасываются вообще (мак отказывает, §2.2).

Для Android (ConnectBot sshlib): нужна поддержка `direct-tcpip` (локальный проброс). У sshlib есть
`Connection.createLocalPortForwarder` — подходит, если отдаёт хост/порт назначения как есть (проверить спайком).
`*.localhost` в Chromium WebView резолвится в loopback — проверить на телефоне.

---

## 7. Лимиты, таймауты, ошибки

| что | значение | ссылка |
|---|---|---|
| каналов `page` на соединение | 2, ожидание в FIFO, слот возвращается при закрытии | `iOS/Connection/ChannelBudget.swift:8-13, 26-52` |
| `direct-tcpip` | вне бюджета (MaxSessions в OpenSSH считает session-каналы) | `PhoneForward` не трогает `ChannelBudget` |
| старт команды канала | 10 с, иначе канал падает и соединение редайлится | `iOS/Connection/HostLink.swift:21, 234-239` |
| one-shot (`page-attach`, `phone upgrade`) | 15 с вместе с ожиданием слота | `iOS/Connection/HostLink.swift:22, 105-126` |
| окно захвата токена | 30 с от `page.request` / `page-attach`; не захватил — страница закрывается (`page.close`) | `Core/AppStore+RemotePage.swift:51, 241-252` → `closeRemoteOverlay` → `page.close` (`Core/AppStore+RemoteOverlay.swift:132-135`); `Mac/ControlServer+PageServe.swift:95-102` |
| URL-страница | токен не нужен, дедлайна нет | `Core/AppStore+RemotePage.swift:241-242` |
| ответ на текстовую команду | 5 с | `Core/PresentationPageFrames.swift:266` |
| кадр потока / строка канала | 256 KiB; чанк 64 KiB | `Core/PageServeFrames.swift:116-117` |
| повторы page-сессии | 1, 2, 4 … 30 с (после 8 неудач до 300 с) | `Core/RemoteReconnect.swift:6-17` |
| переоткрытие после обрыва | один раз для телефона, второй обрыв до `loaded` закрывает | `Core/AppStore+OpenWork.swift:55-73` |

Что делать при отказе (как iPhone):

- не можем показать → `page.rejected` с понятной `reason` (не молчать: молчание держит слот занятым, для URL-страницы
  срока нет — когда мак его освободит, **не выяснено**);
- канал не открылся/оборвался → убрать страницу и послать `page.closed{reason:"channel-lost"}`; мак пришлёт новый
  `page.request`;
- `page-serve` вернул exit 1 (`page not claimable`) → то же, что обрыв;
- `failure` на отдельный `resource` → ошибка загрузки этого ресурса, канал живёт.

---

## 8. План для Android

### 8.1 Если ничего не делать

Не объявлять ни одного `page.*` и `appearance` в hello потока презентации. Мак-origin показывает страницы у себя
(`.local`), телефону ничего не приходит. Отдельно: page-строки каталога уже приходят (Android шлёт `pageRows:true`);
пока они неоткрываемые, можно либо показывать их серыми с подписью «страница, открывается на маке», либо перестать
слать `pageRows` (тогда сервер вырежет строки, а их компаньоны станут верхним уровнем, 01 §2.9).

### 8.2 Первая рабочая версия (по приоритету)

1. **Канал `page-serve`** (общий): session-канал без pty, NDJSON, мультиплекс по `id`, ≤8 запросов в полёте, cancel,
   base64-чанки, пауза чтения при отставании. Бюджет `page: 2`.
2. **Page-строки каталога, только `url` и `file`**: `page-attach` → `PresentationPage` → WebView; URL грузить напрямую,
   HTML-файл через `shouldInterceptRequest` → `resource`. Повтор при обрыве через `page-attach`. **Kinds в hello не нужны**:
   потока презентации тут нет. Это самый дешёвый видимый результат.
3. **Markdown для page-строк** (тот же `page-attach`, `kind:"file"`): markdown-it + highlight.js + render.js из бандла
   agterm, картинки через `resource`.
4. **Страницы панели, базовый набор**: объявить шесть `pageKinds` (без `page.content` и прочих) → приходят только `file`
   и `url`. Ответы: `page.state` (сразу после принятия и на изменения), `page.closed`, `page.rejected`; обработка
   `page.close`; `page.command` `hide/show/reload*/back/forward` с `appliedSeq`, `resize` игнорировать, `browser` —
   системный браузер с подтверждением.
5. Тема (`<style id="agterm-theme">`, светлая/тёмная, `backgroundColor`). `appearance` объявлять только вместе с
   применением цветов к терминалу (иначе пользы нет).

### 8.3 Можно отложить

| что | kind | почему отложить |
|---|---|---|
| картинки, markdown, простой текст поверх панели | `page.content` | объявляется одним словом на все три: объявил — уметь все три |
| кликнутый HTML без сети | `page.document` | нужна блокировка сети в WebView (`shouldInterceptRequest` → отказ всему http/ws) |
| PDF | `page.pdf` | WebView не умеет, нужен PdfRenderer/pdf.js |
| ссылки между `.md` | `page.links` | без него страница приходит без ссылок — безопасно |
| лог-страницы, поиск, diff, JSON Lines, `page.result` | `page.text`, `page.files`, `page.expand` | самый большой кусок (`text.js`, `TextPageBridge`, `TextPageActions`) |
| dev-сервер мака | `page.forward` | нужен `direct-tcpip` и `phone upgrade` для старых ключей |
| страницы, принимающие файлы | `page.accept` | iPhone объявляет, но файлы не передаёт; если объявить, повторить заглушку |
| bridge (`data-agterm`, `agterm.request`) | — | без него кнопки авторских HTML-страниц не работают, сама страница показывается. В agdroid есть: у страницы без `--js` скрипты держит CSP с nonce (`core/PageBridge.kt`) |

### 8.4 Объявил и не умеешь — что будет

| объявил | не умеешь | последствие |
|---|---|---|
| шесть `pageKinds` | вообще не показываешь | мак шлёт `page.request` вместо показа у себя; нужно отвечать `page.rejected`, иначе страница пропадает для пользователя: у канальных через 30 с закрывается, URL висит в слоте неизвестно сколько. После отказа мак покажет страницу у себя только если она была перенесена с мака (`recovered`); новая — просто закрывается (`Core/AppStore+RemotePage.swift:211-221`) |
| `page.content` | один из трёх типов | приходят и картинки, и markdown, и текст; неумеемый — `page.rejected` |
| `page.text` | текстовые действия | мак шлёт `follow/search/…` и ждёт `page.result` 5 с; без ответа агент получает ответ без результата. Хотя бы отвечать `ok:false` |
| `page.forward` | проброс | dev-сервер мака больше не открывается на маке, а уходит на телефон |
| любой kind | битый разбор тела | на iPhone битое тело известного kind рвёт весь поток; на Android делать мягкий разбор с отказом |
| `appearance` | применение цветов | безвредно: кадр просто игнорировать |

---

## Не выяснено / открытые вопросы

1. Когда мак освобождает слот URL-страницы, если телефон принял `page.request` и молчит (ни `page.state`, ни
   `page.rejected`): у URL нет дедлайна захвата; вероятно, только при уходе владельца из потока. По коду до конца не
   прослежено.
2. Влияет ли `chromeless` на вид у iPhone: передаётся в модель `HtmlOverlay`, в `PageLayer` не используется **[неточно]**.
3. Поддерживает ли ConnectBot sshlib `direct-tcpip` с произвольным `host:port` назначения и originator — проверить спайком.
4. ~~Резолвит ли Android WebView localhost?~~ Да: проверено 17.12 на эмуляторе планшета, `http://localhost:<порт телефона>/` грузится через проброс (`PhoneForward`). Нужен network security config с cleartext для localhost/127.0.0.1.
5. Нужен ли `--accept-files` Android-у в `page-attach`: без него страница с `acceptFiles` получит отказ; iPhone шлёт флаг
   всегда и гасит файлы скриптом — повторить так же.
6. Что видит агент в `agtermctl session overlay …` для текстовых действий, если телефон без `page.text` (`.local` в
   `Core/AppStore+RemoteTextPage.swift:91`) — не разбиралось.
