#!/usr/bin/env bash
# E2E на подключённом телефоне или эмуляторе против этого мака. Сопряжение в приложении сохраняется.
# На эмуляторе PIN экрана блокировки берётся из AGDROID_E2E_PIN: им скрипт снимает блокировку экрана
# и отвечает на запрос блокировки приложения, который приходит при каждом запуске теста.
set -euo pipefail
cd "$(dirname "$0")/.."
cleanup=()
trap 'st=$?; set +e; for c in ${cleanup[@]+"${cleanup[@]}"}; do eval "$c"; done; exit $st' EXIT
emu=false
[[ "$(adb shell getprop ro.boot.qemu | tr -d '\r')$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == *1* ]] && emu=true
if $emu; then
  # эмулятор ходит к маку через сеть мака: свой VPN ему не нужен
  pin="${AGDROID_E2E_PIN:-}"
  if [[ -n "$pin" ]] && adb shell dumpsys window | grep -q "isKeyguardShowing=true"; then
    adb shell input keyevent 82; adb shell wm dismiss-keyguard; sleep 1
    adb shell input text "$pin"; adb shell input keyevent 66; sleep 2
  fi
  if [[ -n "$pin" ]]; then
    # отвечает только системному запросу подтверждения личности, другие окна не трогает
    ( while true; do
        if adb shell dumpsys window | grep -q "mCurrentFocus.*BiometricPrompt"; then
          adb shell input text "$pin"; adb shell input keyevent 66; sleep 3
        fi
        sleep 1
      done ) &
    cleanup+=("kill $! 2>/dev/null; wait $! 2>/dev/null || true")
  else
    echo "AGDROID_E2E_PIN не задан: если в приложении включена блокировка, тесты упрутся в запрос PIN"
  fi
else
  # без Tailscale на телефоне мак недоступен — падать сразу с понятной причиной
  adb shell dumpsys connectivity | grep -q "Transports: VPN" || { echo "На телефоне выключен Tailscale (нет VPN)"; exit 2; }
fi
# на экране блокировки тесты UI не пройдут: разблокировать может только человек
adb shell dumpsys window | grep -q "isKeyguardShowing=true" && { echo "Устройство заблокировано: разблокируйте экран"; exit 2; }
./gradlew --quiet :app:assembleDebug :app:assembleDebugAndroidTest
adb install -r app/build/outputs/apk/debug/app-debug.apk >/dev/null
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk >/dev/null
# имена живых сессий с мака (первые 20 символов, без статусных значков), до 5 штук
sessions="$(/Applications/agterm.app/Contents/MacOS/agtermctl zmx tree --json \
  | jq -r '[.result.remote.sessions[] | .name | sub("^[^A-Za-zА-Яа-я0-9]+ *"; "") | .[0:20]] | .[0:5] | join("|")')"
echo "ожидаю сессии: $sessions"
# am instrument выходит с 0 и когда тест упал, и когда упал процесс: проверяем итог по тексту, как ниже
out="$(adb shell am instrument -w -e sessions "'$sessions'" -e class dev.agdroid.e2e.SessionsE2ETest \
  dev.agdroid.test/androidx.test.runner.AndroidJUnitRunner)"
grep -m1 -A3 "^Error in\|AssertionError\|Process crashed" <<<"$out" || true
echo "$out" | tail -3
grep -q "OK (1 test)" <<<"$out" || exit 1

# терминал: тестовая сессия agdroid-test (создаётся, если нет), маркер печатаем с телефона, ищем на маке
CTL=/Applications/agterm.app/Contents/MacOS/agtermctl
TREE="$($CTL zmx tree --json)"
daemon="$(jq -r '.result.remote.sessions[] | select(.name=="agdroid-test") | .panes[0].daemon' <<<"$TREE")"
if [[ -z "$daemon" ]]; then
  $CTL session new --workspace-name "Личные проекты" --name agdroid-test --no-select --json >/dev/null
  sleep 3; TREE="$($CTL zmx tree --json)"
  daemon="$(jq -r '.result.remote.sessions[] | select(.name=="agdroid-test") | .panes[0].daemon' <<<"$TREE")"
fi
zdir="$(jq -r '.result.remote.endpoint.socketDirectory' <<<"$TREE")"
fg="$(jq -r '.result.remote.sessions[] | select(.name=="agdroid-test") | .panes[0].foreground // [] | .[0] // ""' <<<"$TREE")"
if [[ -n "$fg" && "$fg" != *sh ]]; then
  echo "в agdroid-test запущен $fg, а нужен шелл: закройте программу и повторите"; exit 1
fi
size_before="$(ZMX_DIR="$zdir" /Applications/agterm.app/Contents/MacOS/zmx screen "$daemon" | head -1 | cut -d' ' -f2-3)"
marker="e2e-$RANDOM$RANDOM"
out="$(adb shell am instrument -w -e session agdroid-test -e marker "$marker" -e class dev.agdroid.e2e.TerminalE2ETest \
  dev.agdroid.test/androidx.test.runner.AndroidJUnitRunner)"
echo "$out" | tail -3
grep -q "OK (1 test)" <<<"$out" || exit 1
sleep 3
screen="$(ZMX_DIR="$zdir" /Applications/agterm.app/Contents/MacOS/zmx screen "$daemon")"
grep -q "^$marker" <<<"$screen" && echo "маркер $marker выполнен на маке" || { echo "маркера нет на экране мака"; exit 1; }
size_after="$(head -1 <<<"$screen" | cut -d' ' -f2-3)"
[[ "$size_after" == "$size_before" ]] && echo "размер мака восстановлен: $size_after" || { echo "размер мака $size_after, был $size_before"; exit 1; }

# страницы: HTML-файл (стиль из той же папки) и markdown с маркером; строки создаём рядом с agdroid-test и закрываем после
pdir="$(mktemp -d /tmp/agdroid-pages.XXXXXX)"
pm="page-$RANDOM$RANDOM"
printf '<!doctype html><html><head><link rel="stylesheet" href="s.css"></head><body><h1>%s</h1><p id="s" style="display:none">styled-%s</p></body></html>' "$pm" "$pm" > "$pdir/agdroid-e2e.html"
printf '#s{display:block !important}' > "$pdir/s.css"
printf '# agdroid e2e\n\nмаркер **%s**\n' "$pm" > "$pdir/agdroid-e2e.md"
psid="$(jq -r '.result.remote.sessions[] | select(.name=="agdroid-test") | .id' <<<"$TREE")"
r1="$($CTL session overlay open --page --target "$psid" --html "$pdir/agdroid-e2e.html" --cwd "$pdir" --js --json | jq -r .result.id)"
r2="$($CTL session overlay open --page --target "$psid" --markdown "$pdir/agdroid-e2e.md" --json | jq -r .result.id)"
out="$(adb shell am instrument -w -e pages "'agdroid-e2e.html|agdroid-e2e.md'" -e marker "$pm" -e class dev.agdroid.e2e.PagesE2ETest \
  dev.agdroid.test/androidx.test.runner.AndroidJUnitRunner)"
$CTL session close --target "$r1" --target "$r2" >/dev/null; rm -rf "$pdir"
grep -m1 -A1 "^Error in\|AssertionError" <<<"$out" || true
echo "$out" | tail -3
grep -q "OK (1 test)" <<<"$out" || exit 1

# страница панели и вопрос: телефон ведёт agdroid-test; как только мак это видит (lead follower), шлём текстовую
# страницу с маркером в панель, после её закрытия на телефоне — вопрос; ответ «keep» проверяем на маке
lead() { $CTL tree --json | jq -r --arg s "$psid" '.. | objects | select(.id? == $s) | .surfaces[0] | "\(.lead) \(.paneID)"' | head -1; }
qm="pane-$RANDOM$RANDOM"
qdir="$(mktemp -d /tmp/agdroid-pane.XXXXXX)"
seq 1 30 | sed "s/^/строка /" > "$qdir/agdroid-e2e.log"; echo "маркер $qm" >> "$qdir/agdroid-e2e.log"
adb shell am instrument -w -e session agdroid-test -e marker "$qm" -e class dev.agdroid.e2e.PanePagesE2ETest \
  dev.agdroid.test/androidx.test.runner.AndroidJUnitRunner > "$qdir/out" &
ipid=$!
for _ in $(seq 60); do read -r role pid <<<"$(lead)"; [[ "$role" == follower ]] && break; sleep 1; done
[[ "$role" == follower ]] || { echo "мак не увидел телефон ведущим"; wait $ipid; cat "$qdir/out" | tail -3; exit 1; }
$CTL session overlay close --target "$psid" >/dev/null 2>&1 || true # хвост прерванного прогона
opened="$($CTL session overlay open --target "$psid" --text "$qdir/agdroid-e2e.log" --line 31 --json || true)"
grep -q '"ok":true' <<<"$opened" || { echo "мак не открыл страницу: $opened"; wait $ipid || true; exit 1; }
for _ in $(seq 40); do [[ "$($CTL tree --json | jq -r --arg s "$psid" '.. | objects | select(.id? == $s) | .overlay' | head -1)" == false ]] && break; sleep 1; done
answer="$($CTL ask open "agdroid e2e?" --button keep=Оставить --button drop=Удалить --target "$psid" --pane-id "$pid" --json --timeout 60 2>&1)"
choice="$($CTL ask open "agdroid e2e: база?" --choice a=Postgres --choice b=SQLite --other "Свой" --button agent="В Claude" --button next=Дальше \
  --cancel agent --default next --target "$psid" --pane-id "$pid" --json --timeout 60 2>&1)"
wait $ipid
out="$(cat "$qdir/out")"; rm -rf "$qdir"
$CTL session overlay close --target "$psid" >/dev/null 2>&1 || true
grep -m1 -A1 "^Error in\|AssertionError" <<<"$out" || true
echo "$out" | tail -3
grep -q "OK (1 test)" <<<"$out" || exit 1
grep -q '"id":"keep"' <<<"$answer" && echo "ответ на вопрос дошёл до мака: keep" || { echo "ответа нет: $answer"; exit 1; }
grep -q '"selected":\["b"\]' <<<"$choice" && echo "выбор из списка дошёл до мака: b" || { echo "выбора нет: $choice"; exit 1; }

# уведомление: тестовой сессии статус blocked, служба замечает и показывает уведомление, нажатие открывает сессию
sid="$(jq -r '.result.remote.sessions[] | select(.name=="agdroid-test") | .id' <<<"$TREE")"
$CTL session status blocked --target "$sid" >/dev/null
# в конце: статус сессии обратно и служба уведомлений в обычный режим (тест включал «мак свободен»)
cleanup+=('$CTL session status idle --target "$sid" >/dev/null; adb shell am start -n dev.agdroid/.ui.MainActivity --ez assumeAway false >/dev/null 2>&1; sleep 2; adb shell input keyevent KEYCODE_HOME')
out="$(adb shell am instrument -w -e blocked agdroid-test -e class dev.agdroid.e2e.NotificationE2ETest \
  dev.agdroid.test/androidx.test.runner.AndroidJUnitRunner)"
echo "$out" | tail -3
grep -q "OK (1 test)" <<<"$out" || exit 1
