#!/usr/bin/env bash
# Собрать и поставить на телефон; любая ошибка сборки останавливает (не ставим старый APK).
set -euo pipefail
cd "$(dirname "$0")/.."
./gradlew --quiet :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
