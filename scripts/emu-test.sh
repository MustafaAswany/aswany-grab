#!/bin/bash
# Installs the app on the emulator the way a user updates it (new version over the published one),
# runs the instrumented tests against real sites, takes screenshots and prints the results.
set -x
P=com.aswany.grab
mkdir -p shots
adb logcat -G 16M; adb logcat -c
shot() { adb exec-out screencap -p > "shots/$1.png"; }

OLD=${OLD_APK:-https://github.com/MustafaAswany/aswany-grab/releases/download/v1.2.0/AswanyDownloader-1.2.0-x86_64.apk}
curl -fsSL -o old.apk "$OLD" && adb install -g old.apk && adb shell am start -W -n $P/.MainActivity && sleep 45
adb install -r -g app/build/outputs/apk/debug/app-x86_64-debug.apk
adb install -r -g app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk

adb shell am start -W -n $P/.MainActivity --es url "https://www.dailymotion.com/video/x5kesuj"
sleep 2; shot 1-loading; sleep 25; shot 2-ready
adb shell am instrument -w $P.test/androidx.test.runner.AndroidJUnitRunner
adb shell am start -W -n $P/.MainActivity --ei tab 1; sleep 4; shot 3-downloads
adb shell am start -W -n $P/.MainActivity --ei tab 2; sleep 2; shot 4-settings
adb shell input keyevent HOME; sleep 1
adb shell "am start -W -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT 'شوف ده https://www.dailymotion.com/video/x5kesuj' -n $P/.ShareActivity"
sleep 15; shot 5-share
echo "=====RESULTS====="
adb logcat -d -s GRABTEST:I AndroidRuntime:E ActivityManager:E
echo "=====END====="
