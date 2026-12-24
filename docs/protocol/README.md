# Протокол agterm для Android-клиента: сводка и решения

Источник: исходники agterm @ 5ae6af0 (= 0.47.2), разбор 17.12.2026. Последняя сверка: 20.12.2026, релиз 0.48.0 (e16d1f3a) установлен на мак, мак согласует все виды из `PHONE_KINDS`; master @ 0341cadc сверен (после 40adbca7 в ios/agtermCore изменений нет). 21.12: master @ 8c4bc1c2 сверен — перенесены #1301 (другой размер из меню строки) и #1303 (свайп вбок); телефон объявляет `appearance` (тема мака, PresentationAppearance); в кадре `status` и snapshot потока презентации появился необязательный `statusSince` (#1308), телефон его пока не читает; HUD переделан (#1297, #1307) — в плане сверки. Затем master @ 5761050e: в кадре страницы необязательное `esc` (close/hide, #1312) — iPhone его не читает, телефону не нужно; #1313 — показ страниц на самом маке. Затем master @ b68bfa15 (21.12, поздний вечер): протокол не менялся; #1324 — переключение панелей разделённой сессии свайпом вбок (жест на iPhone, в плане сверки); #1321 — статус blocked для запросов подтверждения agy (сторона мака, телефон получает его обычным `status`); #1320, #1323 и правки окна Add Phone (81f80e08, db596077) телефона не касаются. Затем master @ d1473d7a: только определение адреса Tailscale на маке для сопряжения (b9e1d6fc), телефону не нужно. Затем master @ 0d4db4bd (22.12): протокол не менялся (agtermCore не тронут); у iPhone новые флаг сессии из меню долгого нажатия (`session flag`, b0aa41a5), картинки kitty в терминале (#1328) и черновик «Текста» на панель (#1332) — в плане сверки; #1334 (повтор экрана с целыми строками) — патч zmx на маке. Затем master @ 62473186 (23.12): новый вид `page.table` (#1339, CSV и TSV колонками под переключателем expand, как `page.expand` у JSONL), телефон объявляет его с 23.12 (CSV и TSV открываются колонками по `textSeed.expand`, без него — колонками по умолчанию); `--file-drops` у страниц по ссылке (ffc53f6b) — только между маками, iPhone такие страницы показывает и бросание файлов отклоняет; у iPhone ссылки из меню выделения (#1327), «Hide split switch», старт на единственном хосте, свайп поверх страницы — в плане сверки. Затем master @ 58611927 (24.12): у каталога окна необязательные `info` сессии (#1378, PresentationInfo с разметкой SessionInfoMarkup) и `panel` окна с дельтой `panel.changed` по флагу `panel` в hello (#1372), захват страницы панели `sidebar panel attach --window`, команды `sidebar panel reload|close --window --page`; правила отказа запросов панели с телефона (#1395) — на стороне мака. Перенесены 24.12: флаг «только отмеченные» в «Ждут вас» (a56ea6d5), строка info, мост страниц (`bridge`/`reply`, был и раньше, у agdroid не было) и док панелей; ни одно из этого ещё не в релизе agterm (0.48.0), мак их не шлёт. Остальное после 62473186 — сторона мака (закрепления, keymap, codex blocked, remote). Из 0.48 перенесены «Текст» панелью и «Отправить» с Enter (#1291, #1295); залитый курсор (#1288) и повтор Backspace (#1292) у Android уже были; `status.restored` и `pick.search` телефону не нужны (статус из потока презентации телефон не берёт, списки выбора — сторона показа). Раньше перенесены #1266, #1267, #1268, #1272, #1273, #1275/#1277; #1281 смержен. Подробности и ссылки file:line:

- [01-catalog-and-channels.md](01-catalog-and-channels.md): SSH-каналы, список сессий (catalog), attach с захватом размера, проверки версий.
- [02-presentation-and-asks.md](02-presentation-and-asks.md): поток событий сессии (`zmx present`), вопросы Claude.
- [03-pairing-keys-push.md](03-pairing-keys-push.md): сопряжение по QR, ключ устройства, пуши.
- [fixtures/](fixtures/): настоящие ответы мака (`version --json`, подписка на каталог).

## Как телефон работает с маком

1. Одно SSH-соединение на мак, на каждую команду отдельный session-канал (pty-req → exec, переменные через `/usr/bin/env` в exec-строке). Бюджет 9 каналов при `MaxSessions 10`.
2. `agtermctl version --json` → тип хоста (Mac с `macCatalog.windows`).
3. **Список сессий:** `exec agtermctl catalog subscribe`, NDJSON. Внешний hello `{activity, windows}` → список окон → hello на каждое окно → снапшот и дельты (13 видов, epoch/rev). Ping от хоста каждые 10 с, отвечать ack. С `activity` в строках есть `status`, `statusSince`, `context` и **`question`** — удержанный вопрос Claude.
4. **Открыть панель:**
   1. presence (`question.presence`) для панели;
   2. поток событий `exec agtermctl zmx present <session>`: hello `mode:"mirror"`, `device`, список kinds → ответ хоста (нужен `asks.only`, иначе «обновите agterm»);
   3. attach по pty: `/usr/bin/env ZMX_SESSION= ZMX_SESSION_PREFIX= ZMX_NO_DETACH_KEY=1 ZMX_DIR=<socketDirectory> ZMX_MANAGED=<nonce> ZMX_MANAGED_CLAIM=1 <zmx> attach <daemon> /bin/sh -c '…'`;
   4. роль приходит в выводе: `ESC]2;zmx-role;<nonce>:<unowned|leader|follower>:<gen>ESC\`;
   5. `lead.report [pane]`, `status.clear select`.
5. **Закрыть панель:** `lead.report []` → `ask.rejected` для открытых карточек → закрыть attach и поток → presence `--close`.
6. **Вопрос Claude (AskUserQuestion):** хук держит вопрос до ~3500 с и кладёт его в каталог (`CatalogQuestion`), только если телефон спарен, за маком никого и телефон эту панель не открыл. Ответ: `agtermctl question answer --pane-id P --json` с `PresentationAskAnswer` на stdin. Если панель открыта на телефоне, Claude спрашивает в самом терминале.
7. **Сопряжение:** QR `agterm://host?h=&p=&u=&fp=&k=&c=` → вход одноразовым ed25519-ключом из `k` (живёт 300 с) → `phone redeem` с `{"key":"ecdsa-sha2-nistp256 …","name":…}` → вход ключом устройства, пиннинг ключа хоста по `SHA256:` отпечатку.

## Решения для Android

| Вопрос | Решение | Почему |
|---|---|---|
| `device` в hello | `"iphone"` | `"android"` хост принимает, но считает «как Мак»: нет шторки «In use from …», отключается удержание вопросов для панели. Позже предложить автору `android` |
| Ключ устройства | Android Keystore EC P-256; свой signer: DER → SSH `mpint r, mpint s` | Хост принимает только `ecdsa-sha2-nistp256` |
| Биометрия | Отпечаток при открытии приложения; ключ доступен фоновой службе без отпечатка | Иначе фоновое переподключение для уведомлений невозможно. Компромисс безопасности, записать в README приложения |
| Уведомления | Foreground-служба держит catalog-стрим и показывает локальные уведомления по `question` и переходу в `blocked`; правило «мак в использовании» уже применяет хост для `question` | Relay пушей зашит под Apple App Attest. Запасной вариант: хук `on status` в `~/.config/agterm/hooks.conf` → ntfy |
| Терминал | Библиотеки Termux `terminal-emulator`/`terminal-view` | Проверены на Android; libghostty-vt под NDK — позже при проблемах |
| Перерисовка Claude | `Ctrl+L` после захвата и после возврата (как в `ag take`) | Claude не перерисовывается после смены размера (проверено 17.12) |
| SSH-библиотека | Решить спайком на телефоне: Apache MINA SSHD или sshj | Нужно: pty-req с ожиданием ответа до exec, много каналов, свой signer для Keystore, пиннинг ключа хоста |

## Первая версия (MVP) без

Страниц (`page.*`), `pending.snapshot`, новых сессий с телефона, сплитов правой панели, agterm-server.
