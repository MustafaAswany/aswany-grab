#!/bin/bash
# Every kind of link, on the emulator, against the real sites; then the same through the screens a person uses.
set -x
P=com.aswany.grab
mkdir -p shots
adb logcat -G 16M; adb logcat -c
adb install -r -g app/build/outputs/apk/debug/app-x86_64-debug.apk
adb install -r -g app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
# A branch with "walk" in its name goes straight to the screens
case "$GITHUB_REF_NAME" in *walk*) ;; *) adb shell am instrument -w -e class $P.LinksTest $P.test/androidx.test.runner.AndroidJUnitRunner;; esac
python3 scripts/walk-links.py
echo "=====RESULTS====="
adb logcat -d -s GRABTEST:I AndroidRuntime:E
echo "=====END====="
