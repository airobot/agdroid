#!/usr/bin/env bash
# Релизный APK, подписанный своим ключом: прогон JVM-тестов, сборка, проверка подписи.
# Ключ: ~/.config/agdroid/release.jks, пароль — в связке ключей macOS (служба agdroid-release).
# Внимание: подпись отличается от отладочной, поверх отладочной сборки на телефоне APK не встанет
# (нужно удалить приложение, а с ним — ключ телефона и сопряжение с маками).
set -euo pipefail
cd "$(dirname "$0")/.."
AGDROID_KS_PASS="$(security find-generic-password -s agdroid-release -a keystore -w)"
export AGDROID_KS_PASS
./gradlew --quiet :app:testDebugUnitTest :app:assembleRelease
apk=app/build/outputs/apk/release/app-release.apk
sdk="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
apksigner="$(ls -d "$sdk"/build-tools/*/apksigner | sort -V | tail -1)"
"$apksigner" verify --print-certs "$apk" | grep -E "Signer #1 certificate (DN|SHA-256)"
version="$(grep -m1 versionName app/build.gradle.kts | grep -o '"[^"]*"' | tr -d '"')"
mkdir -p dist
cp "$apk" "dist/agdroid-$version.apk"
echo "готово: dist/agdroid-$version.apk ($(du -h "dist/agdroid-$version.apk" | cut -f1))"
