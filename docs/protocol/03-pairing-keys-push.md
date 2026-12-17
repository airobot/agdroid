# 03. Сопряжение, ключи устройства, пиннинг host key, управление телефонами, push

Источник: agterm @ `5ae6af0` (= установленный 0.47.2), checkout `/private/tmp/claude-503/s/517948301693/scratchpad/agterm`.
Сокращения путей:
- `Core/` = `agtermCore/Sources/agtermCore/`
- `Kit/` = `agtermCore/Sources/agtermctlKit/`
- `iOS/` = `ios/App/`
- `Mac/` = `agterm/`
- `Relay/` = `push-relay/src/`

Пометки: **[факт]** взято прямо из кода; **[вывод]** следует из кода, но в нём не написано; **[?]** не проверено, нужна проверка на живом хосте.

---

## 0. Коротко

- Сопряжение идёт по обычному OpenSSH и `~/.ssh/authorized_keys` пользователя. Своего сервера сопряжения у agterm нет. QR несёт адрес, порт, user, SHA-256 отпечатки host key и **seed одноразового ed25519-ключа**. Этим ключом телефон один раз логинится, и sshd принудительно запускает `agtermctl phone redeem <id>`. Телефон шлёт в stdin JSON `{key,name}`, хост заменяет строку приглашения строкой телефона.
- Ключ телефона: **только `ecdsa-sha2-nistp256`** (`Core/AuthorizedPhones.swift:5,46-51`). Android Keystore EC P-256 подходит, нужен свой SSH-signer: DER → mpint r,s.
- Push работает только через `https://push.agterm.com/push`. URL зашит в код (`Core/PhonePushRelay.swift:8`), регистрацию выдают только после Apple App Attest (`Relay/index.js:6-9,127-147`). **Android на этот путь не попадёт без форка agterm.** Готовые точки для своего триггера: `hooks.conf` (`on status`) на Mac и foreground-соединение с catalog-стримом (см. §4.6).

---

## 1. Сопряжение

### 1.1 Формат кода (QR = текст URL)

[факт] `Core/PairingCode.swift:3-34`:

```
agterm://host?h=<addr>[&p=<port>]&u=<user>&fp=<SHA256:...>[,<SHA256:...>]*[&k=<base64 seed>][&c=1]
```

| Параметр | Смысл | Правила разбора |
|---|---|---|
| `h` | адрес, который набирает телефон | один IPv4/IPv6 или DNS-имя (`isDialable`, `:57-66`: метки 1–63, ASCII буквы/цифры/`-`, всего ≤253) |
| `p` | порт ssh | опускается, если 22 (`:29`); при разборе 1…65535, по умолчанию 22 (`:47-48`) |
| `u` | ssh-user | непустой, без пробелов и управляющих символов (`:44-45`) |
| `fp` | отпечатки host key через запятую | каждый `SHA256:` + base64 **без паддинга** SHA-256 (32 байта) (`:43,69-73`); пустой элемент → код невалиден |
| `k` | seed одноразового ключа | **стандартный** base64 (не url-safe) ровно 32 байт = seed ed25519 (`:13,31,49-50`) |
| `c` | `1` = хост подтверждает каждый телефон | допустимо только `1` (`:51`); флаг лишь говорит телефону, что показывать, решает строка приглашения на хосте (`:5-6`) |

- Каждый параметр встречается максимум один раз, дубликат делает код невалидным (`:42`).
- Схема должна быть `agterm`, host = `host` (`:40`).
- Значения percent-кодируются: всё, кроме `A-Za-z0-9-._~` (`:76-79`), поэтому `+ / : =` идут как `%2B %2F %3A %3D`.
- Пример из теста: `agterm://host?h=fd7a%3A%3A1&u=me&fp=SHA256%3AdTEKDfmJZpthrLChtXnKhYI%2B2SfZtOdsqHwooHJMoTk` (`agtermCore/Tests/agtermCoreTests/PairingCodeTests.swift:11`).
- iOS отвергает код без `k` с сообщением «код от старого agterm» (`iOS/Views/AddHostView.swift:98-104`). Android должен делать так же.
- Для Android без камеры текст кода можно получить кнопкой **Copy Code** в Mac UI (`Mac/Views/PhonesSettingsView.swift:538`) или через `agtermctl phone pair --show-code` (`Kit/PhoneCommands.swift:33-34,112`).

### 1.2 Как хост строит код (`HostIdentity.invite`)

[факт] `Core/PairingInvite.swift:64-94`, `Core/HostIdentity.swift`:
1. `matchedConfig(address:port:)` выполняет `sshd -G -T -C user=…,addr=…,port=…`. Для этого нужен OpenSSH ≥ 9.3 (`HostIdentity.swift:119-123`). Если sshd не отдал конфиг, код не выдаётся (`PairingInvite.swift:67-70`).
2. Отказ, если для пользователя действует `ForceCommand` (`:71-73`), `PermitTunnel` ≠ `no` (`:74-76`) или файл ключей не читается этим sshd (`keysFileRefusal`, `:77`).
3. `pairing(...)` (`HostIdentity.swift:142-154`) сначала делает `ssh-keyscan -T 3 -p <port> <addr>` (`:192-200`). Затем читает `*.pub` host-ключей: из `HostKey` в конфиге или `ssh_host_*_key.pub` в каталоге ключей (`:174-190`). В код попадают **только отпечатки ключей, которые реально предъявил listener**. Отпечаток считает `ssh-keygen -l -E sha256 -f <file>` (`:218-222`). Поддерживаемые типы: ed25519 и ecdsa-p256/384/521 (`:60`), RSA-only хост код не получит.
4. `makeInvite`: `ssh-keygen -q -t ed25519 -N "" -C "" -f <tmp>`, из `openssh-key-v1` берётся 32-байтный seed, временный каталог удаляется (`PairingInvite.swift:41-52,16-29`). Срок жизни `PairingInvite.lifetime = 300` с (`:6`).
5. `store.addInvite(...)` пишет строку приглашения (§1.4), затем в код кладутся `k=seed` и `c` (`:85-92`).

Адрес по умолчанию: первый из `addresses()`. Порядок: Tailscale DNSName (`tailscale status --json` → `Self.DNSName`), затем hostname, затем адреса интерфейсов без loopback/link-local (`HostIdentity.swift:158-170,224-231`). Порт по умолчанию: первый порт из конфига sshd, иначе 22 (`Kit/PhoneCommands.swift:70-71`).

### 1.3 Два способа показать код

**A. Mac: Settings ▸ Phones ▸ Add Phone…** (`Mac/Views/PhonesSettingsView.swift`)
- Вызывает `identity.invite(..., redeemer: <bundled agtermctl>)` **без `confirm`**, по умолчанию `false` (`:116-121`). Шестизначного подтверждения нет, первый, кто отсканирует, добавлен.
- UI показывает:
  - «Open agterm on your iPhone, tap **+**, and point the camera at this code.» (`:562`);
  - QR 200×200 (`:577-595`);
  - «Connects to [Picker адресов] port N as <user>» (`:566-574`);
  - «Code expires in m:ss and works once.» и «Anyone who scans it before then can add a phone to your account.» (`:604-609`);
  - кнопки Copy Code / Cancel / Done (`:535-541`).
- Пока окно открыто, состояние опрашивается (`watch`, `:475-500`). `.added` → «добавлено» и обновление списка, `.gone` → «This code can no longer be used…», истёк → «This code expired.» и кнопка Show New Code (`:615-630`).
- Отдельная секция «Use a non-standard ssh server» (`:260-290`, модель `Core/PairingSshd.swift`): свой sshd, свой config, свой порт.

**B. CLI: `agtermctl phone pair`** (`Kit/PhoneCommands.swift:14-224`)
- Опции: `--address`, `--port`, `--sshd <abs>`, `--sshd-config <abs>`, `--show-code` (`:29-34`).
- Нужен TTY, иначе ошибка «phone pair asks you to confirm the phone, so it needs a terminal» (`:67`).
- **Всегда `confirm: true`** (`:72-73`).
- Вывод: QR в ANSI-блоках (`terminalQR`, `:187-203`); при `--show-code` URL; текст (`:113-118`):
  ```
  Scan this with the agterm app on your iPhone: tap Add a host.
  It connects to <host> port <port> as <user>.
  The first phone to scan it before <HH:MM> uses it up and waits for you to confirm it here. Ctrl-C cancels it.
  ```
- Раз в секунду читается `inviteState` (`:122-142`). Когда приходит `.confirming(pending)` (`:145-162`):
  ```
  <name> asks to pair. Check that the phone shows 123 456.
  Add it? Type y and Return to add it; any other answer declines (until HH:MM):
  ```
  `y`/`yes` вызывает `store.confirm` и печатает `added <name>`. Любой другой ответ, EOF или таймаут вызывают `decline` и печатают `declined: …` / `no answer: …`.
- Ctrl-C/SIGTERM/SIGHUP удаляют приглашение и pending (`:79-86,210-221`).

### 1.4 Строки в `~/.ssh/authorized_keys`

Файл: `HostIdentity.defaultKeysFile` = `<home из passwd>/.ssh/authorized_keys` (`Core/HostIdentity.swift:107`). Запись атомарная: временный файл, `fsync`, `rename` (`Core/AuthorizedPhones.swift:493-518`), под `flock` на `<file>.agterm-lock` (`:467-477`). Строки, которые agterm не писал, сохраняются байт в байт (`:98-102`).

[факт] Три вида строк:

1. **Приглашение** (`addInvite`, `:217-233`; `inviteOptions` `:401-403`; `expiryText` `:406-412`):
   ```
   restrict,command="'/abs/agtermctl' phone redeem <uuid-lower>",expiry-time="YYYYMMDDHHMMSSZ" ssh-ed25519 <b64> agterm-pairing:<uuid>:<unix-expires>[:confirm]
   ```
   Строку срезает и `expiry-time` sshd, и agterm при каждом redeem/addInvite (`:225-226,283`).
2. **Ожидающий запрос** (только при `confirm`, `requestLine`, `:390-393`). Строка начинается с `#`, поэтому sshd её игнорирует:
   ```
   #agterm-confirm:<uuid>:<unix-expires>:<6 digits> ecdsa-sha2-nistp256 <b64> <name>
   ```
3. **Телефон** (`entryLine` `:395-397`, `comment` `:423-425`, `options` `:108-110`):
   ```
   restrict,pty,port-forwarding,permitopen="localhost:*",permitopen="127.0.0.1:*",permitopen="[::1]:*",permitlisten="localhost:*",permitlisten="127.0.0.1:*",permitlisten="[::1]:*" ecdsa-sha2-nistp256 <b64> agterm-phone:<uuid-lower>:<yyyy-mm-dd>:<name>
   ```
   Старый формат опций: `restrict,pty` (`:111`). Его обновляет `agtermctl phone upgrade --key` (`Kit/PhoneCommands.swift:418-441`; iOS вызывает в `iOS/Connection/HostLink.swift:213-227`, после `changed` переподключается).
   - Телефоном считается только строка точно такой формы (`:704-714`).
   - `name` проходит `cleanName`: удаляются управляющие символы, пробелы и кавычки `"'\`‘’“”`, длина ≤64 (`:416-421`).
   - Дата `paired` берётся по локальному календарю хоста (`:427-430`).
   - UUID телефона = UUID приглашения (`:310-311`).

### 1.5 `agtermctl phone redeem <invite-id>` (вызывается только как forced command)

[факт] `Kit/PhoneCommands.swift:226-303`:
- **stdin**: один JSON ≤ 8192 байт (`:238,256`), затем EOF. На чтение `alarm(15)` с (`:242`):
  ```json
  {"key":"ecdsa-sha2-nistp256 AAAA... [comment]","name":"Pixel8"}
  ```
  `key` разбирает `PhoneKey.parse`: одна строка из 2–3 полей, тип строго `ecdsa-sha2-nistp256`, blob = string("ecdsa-sha2-nistp256") ‖ string("nistp256") ‖ string(65 байт, `0x04‖X‖Y`) без хвоста (`Core/AuthorizedPhones.swift:29-51`). Комментарий отбрасывается, в файл попадает перекодированный blob (`:43-44`).
- **stdout**: JSON-строки (`JSONSerialization`, `sortedKeys`), каждая с `\n`:
  - без confirm: `{"added":true,"phone":{"id":"…","name":"…","paired":"yyyy-mm-dd"}}` (`:263`) или `{"added":false,"phone":{…}}`, если ключ уже был добавлен agterm (`:264`);
  - с confirm: сначала `{"confirm":"123456","expires":<unix>}` (`:266`); затем каждые 0.5 с опрос `confirmation()` (`:277-298`), окно `confirmWindow = 120` с (`Core/AuthorizedPhones.swift:379`) + 2 с запаса; итог `{"added":true,"phone":…}` / `{"added":false,"phone":…}` / `{"added":false,"confirmed":false}` и **exit 1** (`:294-295`).
- Ошибки (stderr, exit ≠ 0): `noInvite` «already used or cancelled», `inviteExpired`, `keyAddedElsewhere` (ключ уже есть в строке, которую agterm не писал; приглашение всё равно удаляется), `emptyName`, ошибка разбора ключа (`Core/AuthorizedPhones.swift:115-143,274-315`).
- Цифры генерирует хост: `%06d` случайное (`:382-384`). Телефон их только показывает.

### 1.6 Клиентский поток (что повторить на Android) — по `iOS/Hosts/Pairing.swift`

1. Код уже есть в HostStore (совпали host+port+user без учёта регистра host) → `duplicate`, повторное сопряжение запрещено (`:75-78`; `iOS/Hosts/HostStore.swift:21-23,56-66`).
2. **Сначала разблокировать ключ устройства** (биометрия): отказ оставляет код неистраченным (`:69-72,87`).
3. Подключение по ssh к `h:p` как `u` с ed25519-ключом из `k` (`Curve25519.Signing.PrivateKey(rawRepresentation: seed)`, `:79,89,140`). Проверка host key: SHA-256 отпечаток предъявленного ключа должен входить в `fp` (`HostCheck.fingerprints`, `iOS/Connection/SSHParent.swift:248-259`). Иначе жёсткая остановка `hostKeyNotInCode`, обойти нельзя (`Pairing.swift:33-34`). Предъявленный ключ запоминается как `verifiedHostKey` (`:153`), и все следующие попытки пиннятся уже на него (`:92,133`).
4. Exec-канал. Строка команды `agtermctl phone redeem` (`:154`) произвольная: её подменяет forced command. stdin = `{"key": <publicKeyLine>, "name": <deviceName>}` (`:158`), затем EOF. Строки stdout разбирает `RedeemReplies` (`:296-318`): первая `confirm` с 6 цифрами переводит в состояние «Confirm on <host>: 123 456» (`iOS/Views/AddHostView.swift:194-198`), `confirmed:false` значит «отклонено».
5. Итог redeem (`:173-177`): exit 0 → `landed`; `declined` → «не подтвердили»; канал закрыт без exit-status (-1), ответ потерян или цифры уже были → `unconfirmed`/`landed`. Решение принимает следующий шаг.
6. Второе подключение **уже своим P-256 ключом** с пиннингом на `verifiedHostKey` (`:92-101`). `keyRefused` после `refused` означает, что код не принят. Затем `pin()`: в HostStore сохраняется `hostKey` в OpenSSH-форме `"<type> <b64>"` (`:239-248`). После этого выполняется `agtermctl version --json` (через `RemoteSession.controlCommand`) для `kind` (`mac`/`server`, `:251-260`; `HostStore.swift:96-103`).
7. Ключ телефон предлагает **ровно один раз**, только publickey (`OfferKey`, `SSHParent.swift:264-288`). Комментарий в коде предупреждает: несколько отказов подряд и OpenSSH (MaxAuthTries/penalty) блокирует телефон на минуты (`Pairing.swift:27-29,144-146`). Для sshj/JSch/Apache MINA это значит: отключить перебор ключей и agent, `password`/`keyboard-interactive` не пробовать.
8. Таймауты из `LinkTiming`: `connect`, `run`, `confirm` (`Pairing.swift:136,188`). [?] конкретные значения не выписаны, см. `iOS/Connection/*`.

Обычные подключения после сопряжения: `HostCheck.pinned(NIOSSHPublicKey(openSSHPublicKey: host.hostKey))`, точное сравнение ключа (`iOS/Connection/HostLink.swift:260-262`; `SSHParent.swift:251-252`). Несовпадение → `hostKeyChanged` → экран «The host's identity changed» с обоими отпечатками, без «подключиться всё равно», только Remove host (`iOS/Views/HostKeyMismatchView.swift:17`; `docs/plans/completed/20261201-ios-app.md:267`).

Формат отпечатка на клиенте: `"SHA256:" + base64(SHA256(wire blob)).replace("=", "")` (`iOS/Connection/LinkError.swift:32-39`). Совпадает с `ssh-keygen -l -E sha256`.

Имя устройства на iOS: `@AppStorage("pairingName")`, по умолчанию `"iPhone"`, подсказка «No spaces or quotes.» (`iOS/Views/AddHostView.swift:11-12,53-55`). Хост всё равно чистит имя через `cleanName`.

---

## 2. Ключ устройства

### 2.1 Требования (что принимает хост)

- [факт] Тип `ecdsa-sha2-nistp256`, точка несжатая (65 байт, префикс `0x04`) (`Core/AuthorizedPhones.swift:46-51`). Ed25519, RSA и P-384 отвергаются (`unsupportedType`, `:21`).
- Публичный ключ передаётся строкой `ecdsa-sha2-nistp256 <base64(blob)> agterm-phone`: так её формирует iOS (`iOS/Keys/DeviceKey.swift:10,16`). Комментарий хост выбросит.
- Blob (RFC 5656 §3.1): `string "ecdsa-sha2-nistp256"` ‖ `string "nistp256"` ‖ `string Q`, string = uint32 BE длина + байты.
- Тот же `publicKeyLine` нужен как `--key` в `phone push` и `phone upgrade` (`iOS/Hosts/HostsModel.swift:105-106`; `HostLink.swift:214`). Хост ищет телефон по base64 blob.

### 2.2 Подпись для SSH (своя реализация signer на Android Keystore)

[вывод] NIOSSH с SecureEnclave-ключом подписывает по RFC 5656/RFC 4252, на Android надо так же:
- Алгоритм `ecdsa-sha2-nistp256`, хеш SHA-256 от данных userauth (session id ‖ SSH_MSG_USERAUTH_REQUEST …).
- Keystore: `KeyPairGenerator("EC", "AndroidKeyStore")`, `KeyGenParameterSpec`: `setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))`, `PURPOSE_SIGN`, `setDigests(DIGEST_SHA256)`. `Signature("SHA256withECDSA")` вернёт **DER** `SEQUENCE{INTEGER r, INTEGER s}`.
- В SSH нужна обёртка: `string "ecdsa-sha2-nistp256"` ‖ `string( mpint r ‖ mpint s )`. mpint = uint32 длина + big-endian, ведущий `0x00`, если старший бит установлен, ведущие нули иначе срезаются.
- Публичный ключ из `ECPublicKey.getW()`: X, Y дополнить до 32 байт и собрать `0x04‖X‖Y`.
- Для одноразового invite-ключа ed25519 нужна **программная** реализация из seed: BouncyCastle `Ed25519PrivateKeyParameters(seed)` / net.i2p eddsa / Tink. Keystore до API 33 ed25519 не умеет, и ключ всё равно одноразовый. Seed после сопряжения затирать.

### 2.3 Политика биометрии (iOS-эталон)

- [факт] Ключ в Secure Enclave, `SecAccessControl` с флагами `.privateKeyUsage | .userPresence` и `kSecAttrAccessibleWhenUnlockedThisDeviceOnly` (`iOS/Keys/DeviceKey.swift:48-55,67-73`). `.userPresence` = Face ID **или пароль устройства**.
- `PresenceGate`: одно подтверждение действует **300 с** (`iOS/Keys/PresenceGate.swift:11,26`). Параллельные dial ждут общий prompt (`:27`). После успеха `interactionNotAllowed = true`, подпись на сетевом потоке не вызовет повторный prompt (`:36`). Отказ Secure Enclave сбрасывает кеш (`forget`, `:51-53`; `Pairing.swift:275-278`). Текст prompt: «Unlock this iPhone's key to connect to your host» (`:57`).
- При сопряжении биометрия запрашивается **до** использования кода (`Pairing.swift:87`).
- Android-аналог: `setUserAuthenticationRequired(true)` + `setUserAuthenticationParameters(300, AUTH_BIOMETRIC_STRONG or AUTH_DEVICE_CREDENTIAL)` (API 30+), `setUnlockedDeviceRequired(true)`, по возможности `setIsStrongBoxBacked(true)` с fallback. Ключ невозможно экспортировать, сбросить его можно только переустановкой приложения: на iOS его так же нельзя перенести, ключ в keychain `ThisDeviceOnly` (`DeviceKey.swift:81-82`).
- **Важное следствие для push-варианта B (§4.6)**: с таймаутом 300 с фоновое переподключение через 5 минут без разблокировки не подпишет. Держать соединение открытым можно, переподключаться нельзя.

---

## 3. Список и удаление телефонов на хосте

| Команда | Вывод | Код |
|---|---|---|
| `agtermctl phone list` | строки `<name>  paired <yyyy-mm-dd>  <uuid>` или `no phones` | `Kit/PhoneCommands.swift:305-331` |
| `agtermctl phone list --json` | `[{"id","name","paired","push":bool}]` (sortedKeys); `push` = в `phone-push.json` есть регистрация для ключа | `:321-325,333-342` |
| `agtermctl phone remove <uuid\|name>` | `removed <name>`; если тот же ключ есть в чужой строке, предупреждение «…can still log in» | `:345-374`; `Core/AuthorizedPhones.swift:183-192` |
| `agtermctl phone push --key "<line>"` (stdin = регистрация) / `--clear` | `{"push":true}` / `{"push":false}` | `:378-415` |
| `agtermctl phone upgrade --key "<line>"` (скрыта) | `changed` / `current` | `:418-441` |

- Имя для `remove` подходит, только если оно уникально. Иначе ошибка со списком uuid (`:361-364`).
- Remove удаляет только строку. «New logins with that key stop; a connection already open ends when the phone closes it.» (`:348`; Mac UI `PhonesSettingsView.swift:219`).
- Регистрация push для удалённого телефона стирается лениво, при следующей отправке (`reconciled`, `Core/PhonePush.swift:68-76,341`).
- `list()` работает без блокировки: запись идёт через rename, поэтому чтение всегда видит целую версию файла (`Core/AuthorizedPhones.swift:161-166`).
- Mac UI: строка с именем, «paired <дата>» и кнопкой Remove, плюс Add Phone… (`PhonesSettingsView.swift:191-210`).
- Эти команды phone не ходят через control-сокет, они правят файл напрямую (`Kit/PhoneCommands.swift:6-7`). Запускаются через ssh-строку `PATH="$PATH:/usr/local/bin:/opt/homebrew/bin:$HOME/.local/bin" && exec agtermctl <args>`, обёрнутую в `'/bin/sh' '-c' '…'` с quoting под shell аккаунта (`Core/RemoteSession.swift:120-125,171-173`; `CommandPath.swift:11`; `CLIInstall.swift:10`; `CommandRestore.swift:267-277`). Android должен формировать exec-строку **байт в байт так же**.
- Удаление хоста на телефоне (iOS): сначала через ещё открытый линк `phone push --clear`, сам ключ на хосте остаётся (`iOS/Hosts/HostsModel.swift:186-210`).

---

## 4. Push и оповещения о вопросах

### 4.1 Откуда берётся триггер

[факт] Два входа в `PhonePush.waiting(session, blocked:, target:)` (`Core/PhonePush.swift:219-231`):
1. **Удержанный вопрос агента.** Хук `agtermctl agent-question` (PreToolUse Claude Code, `Kit/AgentQuestion.swift:257-293`; нужны `AGTERM_SESSION_ID`, `AGTERM_PANE_ID` и хотя бы один сопряжённый телефон) отправляет `ask.agent` → `AppStore.holdAgentAsk` → `HeldQuestions.hold` → `notePhoneWaiting(..., blocked:false)` (`Core/AppStore+AgentAsk.swift:33-40`). Вопрос удерживается, только если `mayHoldQuestion` = телефон сопряжён ∧ `macsAway()` ∧ окно сессии обслуживается каталогом ∧ панель никто не смотрит (`Mac/Control/ControlServer+HeldQuestions.swift:84-86`; `ControlServer.swift:93`).
2. **Переход в `blocked`.** `applyControlStatus` при `indicator.status == .blocked` → `notePhoneWaiting(..., blocked:true)` (`Core/AppStore+Status.swift:44-46`). Выход из blocked → `phonePush.unblocked` (`:124`).

Фильтр `pushes`: только своя (origin) живая терминальная сессия, primary или split-панель. Scratch, удалённые и зеркальные сессии не учитываются (`AppStore+AgentAsk.swift:68-71`).

Target строится заново при каждой попытке (`:49-56`):
- `session`, `pane` (панель вопроса или blocked-панель);
- `sessionName` = displayName;
- `question` = id вопроса;
- `expires` = deadline вопроса.

Target = nil, если вопрос истёк, у сессии нет панели или телефон уже открыл эту панель (`phoneOpen`).

### 4.2 Правила решения (`PhonePush`, `Core/PhonePush.swift:118-370`)

- **Эпизод**: от первого hold или первого blocked до момента, когда нет ни hold, ни blocked (`:118-121,280-285,307-310`). Внутри эпизода уходит одно оповещение.
- **«Mac в использовании»**: `away()` = `!macInUse() && presentationHub.viewerInUse() != true` (`Mac/Control/ControlServer+HeldQuestions.swift:88-90`).
  - `macInUse`: дисплей не спит ∧ экран не заблокирован ∧ (таймер выключен ∨ idle < N мин) (`Core/MacActivity.swift:21-25`; `ControlServer+HeldQuestions.swift:114-125`). N из Settings ▸ Phones ▸ Alerts ▸ Inactivity timer: Off/2/5/10/30 (`MacActivity.swift:7`; `PhonesSettingsView.swift:234-246`).
  - `viewerInUse`: подключённый Mac смотрит сессии этого хоста.
  - Пока не away, оповещение **откладывается**. Повторная проверка идёт каждые 5 с (`awayCheck`, `:166,258-278`), и оповещение уходит, если эпизод ещё жив.
- **Панель никто не смотрит**: `paneQuiet` = панель не видна на Mac/viewer ∧ `mayHoldQuestion` (`ControlServer+HeldQuestions.swift:76-80`). Target проверяется до и после `paneQuiet` и должен указывать на ту же панель (`:241-243`).
- **10 минут тишины**: `repeatQuiet = 600` с. Если в течение 600 с после принятого relay оповещения по сессии приходит новый эпизод, он молчит (`muted`). Исключение: в нём есть **новый** вопрос, тогда пробуем ещё раз (`:160,222-225,249-252,294-299`).
- Ограничения: `inFlightLimit = 8`, сверх этого эпизод не оповещается (`:164,236`); имена обрезаются до 64 UTF-16 единиц, управляющие символы заменяются пробелами, пустое имя превращается в «agterm» (`:162,360-369`).
- `expiresIn`: до deadline вопроса, иначе `blockedLife = 600` с; ограничение 1…3600 (`:157,317,321`).
- Доставка: регистрации из `book.reconciled(phones:)` по очереди. Ответ `unregistered` (HTTP 410 или 403 `{"error":"bad registration"}`) стирает **именно эту** регистрацию, `failed` ничего не меняет (`:339-356`; `Core/PhonePushRelay.swift:37-45`).
- agterm-server (Linux) использует тот же `PhonePush`, `hostName = catalog.name`, ошибки пишет в stderr (`agtermCore/Sources/AgtermServerKit/AgtermServer.swift:38-41`). У Mac `hostName = UpdateCheck.hostName` (`Mac/Control/ControlServer+HeldQuestions.swift:64-67`).

### 4.3 Что хост шлёт relay

[факт] `POST https://push.agterm.com/push`, `Content-Type: application/json`, таймаут 15 с (`Core/PhonePushRelay.swift:8-9,21-32`). Тело (`PhonePush.Alert`, `Core/PhonePush.swift:136-145`):
```json
{"registration":"<opaque>","hostName":"studio","sessionName":"api","window":"<uuid-lower>",
 "session":"<uuid-lower>","pane":"<uuid-lower>","question":"<ask id>|отсутствует","expiresIn":600}
```
Relay (`Relay/index.js:149-171`):
- проверяет поля: `question` `^[A-Za-z0-9_-]{1,64}$`, имена ≤64 без управляющих символов;
- шлёт APNs `{"aps":{"alert":{"body":"<hostName>: <sessionName> needs you"},"sound":"default","thread-id":session},"host":<phone-local host uuid из печати>,window,session,pane[,question]}`, `apns-collapse-id = session`;
- лимит 30/мин на токен.

Текст вопроса, ответы и содержимое терминала через relay не идут (`docs/plans/completed/20261204-phone-push.md:8-10`).

### 4.4 Хранение регистрации на хосте

- Файл `phone-push.json` в state-каталоге agterm. На macOS это `~/Library/Application Support/agterm/phone-push.json`, на Linux `$XDG_STATE_HOME/agterm` или `~/.local/state/agterm` (`Core/PhonePush.swift:29-37`; `Core/ControlResolve.swift:74-82`).
- Формат: JSON-объект `{ "<base64 blob ключа телефона>": "<registration>" }` (`:39-46`), права 0600, запись через rename под `phone-push.json.lock` (`:91-115`).
- Регистрация принимается, если это непустая строка ≤2048 символов из `[A-Za-z0-9_-]` (`isRegistration`, `:78-81`) и ключ принадлежит сопряжённому телефону (`:49-55`).
- Запись: `agtermctl phone push --key "<publicKeyLine>"`, в stdin регистрация (≤4096 байт), ответ должен быть ровно `{"push":true}` (`Kit/PhoneCommands.swift:389-407`; клиент `iOS/Hosts/HostsModel.swift:103-112`).
- На телефоне (iOS) для каждого хоста хранится «желаемое состояние» с версией (`set(registration, token)` | `clear`). Оно лежит в keychain и доставляется при следующем подключении (`iOS/Hosts/PushRegistration.swift:245-375`). Регистрация живёт 30 дней и продлевается, когда ей больше суток (`:268-269,343-346`).
- Регистрацию выдаёт relay только приложению iPhone, прошедшему App Attest: `GET /challenge` → `POST /attest` → `POST /register` (`iOS/Hosts/PushRegistration.swift:104-208`; `Relay/index.js:113-147`).
  - appId `H7K73622CK.com.umputun.agterm.iphone`, категории сборок 2/4/5 (`Relay/index.js:6-9`);
  - device token `^[0-9a-f]{64,200}$` (`:13`);
  - регистрация = AES-GCM печать `{token, host, exp}` (`:146`).

### 4.5 Есть ли точка расширения без Apple relay

| Кандидат | Вердикт | Обоснование |
|---|---|---|
| Настраиваемый URL relay | **нет** | `PhonePushRelay.url` — `static let`, env/настройки не читаются (`Core/PhonePushRelay.swift:8`); grep по `push.agterm.com` даёт только константы и доки |
| Подложить свою «регистрацию» через `phone push` | **бесполезно** | хост примет любую `[A-Za-z0-9_-]` строку (`PhonePush.swift:78-81`), но отправит её на push.agterm.com; relay ответит 403 `bad registration` (`Relay/index.js:150-151`), хост посчитает это `unregistered` и **сотрёт** регистрацию (`PhonePushRelay.swift:41-42`; `PhonePush.swift:351`) |
| Подменить `Sender` | только в форке | `PhonePush.init(..., send: Sender)` внедряется (`PhonePush.swift:154,206-213`), но конструируется жёстко в `ControlServer+HeldQuestions.swift:64-67` и `AgtermServer.swift:38-41` |
| **`hooks.conf` на Mac** | **да, без изменений agterm** | `~/.config/agterm/hooks.conf`, строка `on status <shell>`. Скрипт получает JSON события в stdin и `AGT_EVENT_KIND`, `AGT_EVENT_STATUS`, `AGT_EVENT_HOST`, `AGT_SESSION_ID`, `AGT_WINDOW_ID`, `AGT_SOCKET` (`Core/ConfigPaths.swift:12-17,62-95`; виды событий `Core/ControlEvents.swift:4-20`). Событие `status` эмитится только при смене индикатора (`AppStore+Status.swift:126-127`). Ограничения: hooks есть только в Mac-приложении (`Mac/Commands/HookController.swift`; в `AgtermServerKit` их нет [?]); правил away и 10-минутной тишины нет, их надо повторить в скрипте; отдельного события на удержанный вопрос **нет** [?]. Хук вопроса обычно ставит `blocked` сразу после hold (`20261204-phone-push.md:108-109`), но это зависит от хуков агента |
| `agtermctl events` | частично | непрерывный стрим control-событий с курсором `--run/--after` (`Kit/EventCommands.swift:131-175`). Можно держать по ssh в foreground-сервисе, разового «poll and exit» режима нет [?] |
| Catalog-стрим (как iOS в foreground) | да, без изменений agterm | ряды сессий несут `question: CatalogQuestion?` и статус (`Core/CatalogFrames.swift:99-124`; `Core/HeldQuestions.swift:17-48`). Протокол описан в соседнем документе |

### 4.6 Варианты уведомлений для Android (от меньших усилий к большим)

**A. Хук `on status` на Mac → ntfy / UnifiedPush / свой FCM-шлюз (минимум усилий, agterm не меняется).**
- Mac: строка в `~/.config/agterm/hooks.conf`:
  `on status [ "$AGT_EVENT_STATUS" = blocked ] || exit 0; ~/.config/agterm/hooks/android-push.sh`
- Скрипт повторяет правила хоста:
  - away: проверка lock/display через `ioreg`/`python -c Quartz.CGSessionCopyCurrentDictionary`;
  - idle через `ioreg -c IOHIDSystem HIDIdleTime`;
  - тишина 600 с на сессию через файл-штамп;
  - POST в ntfy-топик с **только** идентификаторами `AGT_SESSION_ID`/`AGT_WINDOW_ID` и коротким текстом.
- Android: подписка ntfy или UnifiedPush distributor. Тап открывает приложение, оно подключается по ssh (биометрия) и показывает сессию.
- Минусы:
  - нет события именно «вопрос удержан» [?];
  - нет проверки «панель открыта на телефоне»;
  - работает только на Mac, на agterm-server нет;
  - топик ntfy — это секрет.
- Плюс: работает с закрытым приложением.

**B. Foreground-сервис с постоянным ssh и catalog-стримом (средние усилия, agterm не меняется).**
- Пока пользователь «на связи», приложение держит соединение (`foregroundServiceType="dataSync"`/`specialUse`) и показывает локальное уведомление, когда в ряду появляется `question` или статус `blocked`.
- Повторить на телефоне эпизод и 10-минутную тишину по `PhonePush`.
- Ограничения:
  - батарея;
  - Doze;
  - после обрыва переподключиться без биометрии нельзя (ключ с таймаутом 300 с, §2.3). Нужно уведомление «переподключитесь» или отдельный ключ без auth для фона, что слабее модели iOS (решение за владельцем);
  - хост не знает про такого «наблюдателя». Если телефон не открыл панель через `question presence`, `mayHoldQuestion` его не учитывает, и это корректно.

**C. Форк или upstream-PR в agterm: настраиваемый relay или второй `Sender` (максимум усилий).**
- Минимальная правка:
  - `PhonePushRelay.url` читать из env/настроек;
  - или в `makePhonePush`/`AgtermServer.init` комбинировать `PhonePushRelay.sender()` с `NtfySender`/`UnifiedPushSender`, который принимает «регистрацию» = endpoint-id в алфавите `[A-Za-z0-9_-]`. `isRegistration` и формат `phone-push.json` при этом не меняются.
- Плюсы: полная семантика хоста (away, paneQuiet, эпизоды, тишина), регистрация через тот же `agtermctl phone push --key`.
- Минусы:
  - пересборка и подпись Mac-приложения, поддержка форка;
  - нужен свой relay: FCM требует серверный ключ, UnifiedPush/ntfy его не требуют;
  - без upstream ломается при каждом обновлении agterm.
- [?] Upstream может согласиться на настраиваемый relay, вопрос к автору.

Рекомендация: начать с **A** (день работы, проверка на Mac пользователя), параллельно сделать **B** для режима «приложение открыто». **C** только если нужна точная семантика hold-вопросов.

---

## 5. Что Android переиспользует, а что заменяет

| Часть | Переиспользуем как есть | Заменяем |
|---|---|---|
| Хост (Mac/agterm-server): `phone pair/redeem/list/remove/upgrade`, формат `authorized_keys` | всё, без изменений | — |
| Формат кода `agterm://host?...` | парсер портировать 1:1 (`PairingCode.swift:38-73`) | — |
| ssh-стек | — | NIOSSH → sshj / Apache MINA SSHD / JSch + свой `KeyProvider`/signer на Keystore; Ed25519 программно для invite |
| Host key pinning | алгоритм отпечатка и правила (`SSHParent.swift:248-259`) | `HostKeyVerifier` в выбранной библиотеке |
| Secure Enclave + LAContext | политика (userPresence, 300 с, один prompt) | Android Keystore + BiometricPrompt |
| HostStore (`hosts.json`) | схема `Host` (`HostStore.swift:6-30`) | хранилище: DataStore/EncryptedFile |
| Push: `PushEnrollment`/App Attest/APNs/relay | **ничего** (Apple-only) | вариант A/B/C из §4.6 |
| `PushAlert` (маршрут по id, очистка доставленных) | логика `target`/`settled` (`PushAlert.swift:39-60`) | NotificationManager |
| `phone push --key` | можно использовать только в варианте C | — |

---

## 6. Открытые вопросы

1. Значения `LinkTiming` (connect/run/confirm) и `DialRetry` в `iOS/Connection/*` не выписаны. Нужны для совместимого поведения при ожидании подтверждения (120 с + 2 с).
2. Есть ли control-событие или хук на **удержание вопроса** (а не только `status`)? В `ControlEventKind` его нет (`ControlEvents.swift:4-20`). Проверить, всегда ли Claude-хук статуса ставит `blocked` вместе с hold на этом Mac.
3. Поддерживает ли agterm-server `hooks.conf`? Найден только `Mac/Commands/HookController.swift`.
4. Даёт ли `agtermctl events` разовый режим (`--limit` без бесконечного цикла)? Код: `while true { try poll(...) }` (`EventCommands.swift:172`), значит, скорее нет.
5. Где хранить ключ для фонового переподключения в варианте B: отдельный ключ без auth (второй телефон в `authorized_keys`) или только «живое» соединение? Это политика, решает владелец.
6. Mac UI выдаёт коды **без** подтверждения цифрами (`PhonesSettingsView.swift:119`), CLI — **с** подтверждением. Android должен поддержать оба (`c=1` → ждать `{"confirm":…}`).
7. Версия OpenSSH на Mac пользователя: нужны ≥ 9.3 для invite (`sshd -G -T -C`) и поддержка `expiry-time` с `Z`. [?] На macOS 27 должно быть, проверить `ssh -V`.
8. Обязательно ли, чтобы строка exec-команды для `phone push/upgrade` совпадала байт в байт с iOS? Для `sh -c` достаточно эквивалентного quoting. Совпадение нужно для `redeem`: там forced command, строка игнорируется.
