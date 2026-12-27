#!/bin/bash
# Tests the video editor on the emulator: real exports, then a walk through the screens by tapping them.
set -x
P=com.aswany.grab
mkdir -p shots
adb logcat -G 16M; adb logcat -c
adb install -r -g app/build/outputs/apk/debug/app-x86_64-debug.apk
adb install -r -g app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
# A common phone screen; the emulator's own is tiny
adb shell wm size 1080x2340; adb shell wm density 420; sleep 2
adb shell am instrument -w -e class $P.EditorTest $P.test/androidx.test.runner.AndroidJUnitRunner
adb pull /sdcard/Android/data/$P/files/out out || adb exec-out run-as $P true
python3 scripts/walk.py
echo "=====RESULTS====="
adb logcat -d -s GRABTEST:I AndroidRuntime:E
adb logcat -d | grep -iE "ExoPlayerImplInternal|TransformerInternal|EditorActivity" | grep -E " [EW] " | tail -40
echo "=====END====="
