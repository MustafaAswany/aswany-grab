#!/bin/bash
# Runs only the links test: every kind of link, on the emulator, against the real sites.
set -x
P=com.aswany.grab
mkdir -p shots
adb logcat -G 16M; adb logcat -c
adb install -r -g app/build/outputs/apk/debug/app-x86_64-debug.apk
adb install -r -g app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -e class $P.LinksTest $P.test/androidx.test.runner.AndroidJUnitRunner
adb exec-out screencap -p > shots/end.png
echo "=====RESULTS====="
adb logcat -d -s GRABTEST:I AndroidRuntime:E
echo "=====END====="
