#!/usr/bin/env bash
# Тесты на подключённом телефоне или эмуляторе. Нужны собранные APK, сервер на :8000 с данными из seed_demo.py
# и DIALOG — номер, который напечатал seed_demo.py. Другой адрес сервера — в SERVER. Снимки экранов складывает в screens/.
#   DIALOG=3 tools/device-tests.sh [класс[#тест],…]
set -euo pipefail
cd "$(dirname "$0")/.."
P=ru.mobile.mys; APK=android/app/build/outputs/apk
TESTS="${1:-$P.ui.GesturesTest,$P.UiTest,$P.DialogNotifyTest,$P.storage.VaultTest,$P.storage.VaultCentralStoreTest,$P.storage.VaultP2PStoreTest,$P.ScreenshotTest}"
adb install -r -g "$APK/debug/app-debug.apk"
adb install -r -t "$APK/androidTest/debug/app-debug-androidTest.apk"
adb shell dumpsys deviceidle whitelist "+$P" >/dev/null   # иначе поверх экранов встанет вопрос о работе в фоне
adb logcat -c
adb shell am instrument -w -e class "$TESTS" -e screenshots 1 -e centralUrl "${SERVER:-http://10.0.2.2:8000}" \
    -e centralUser demo -e centralPassword demo -e peerUser alex -e dialogRoom "${DIALOG:?}" -e notifyText 1 \
    "$P.test/androidx.test.runner.AndroidJUnitRunner" | tee device-tests.log
mkdir -p screens
adb pull "/sdcard/Android/media/$P/." screens/ >/dev/null 2>&1 || true
adb logcat -d -v time TestRunner:I '*:W' > logcat.txt || true
grep -q "^OK (" device-tests.log && exit   # am instrument всегда возвращает 0
grep -E "ru\.mobile\.mys|AndroidRuntime|TestRunner" logcat.txt | tail -200 || true
exit 1
