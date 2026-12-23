#!/bin/bash
# Installs the app on the emulator, runs the instrumented tests and prints the results.
set -x
adb logcat -G 16M; adb logcat -c
adb install -r -g app/build/outputs/apk/debug/app-x86_64-debug.apk
adb install -r -g app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w com.aswany.grab.test/androidx.test.runner.AndroidJUnitRunner
echo "=====RESULTS====="
adb logcat -d -s GRABTEST:I AndroidRuntime:E
echo "=====END====="
