#!/bin/bash
# Every kind of link, on the emulator, against the real sites; then the same through the screens a person uses.
# A branch with "logins" in its name looks at the login pages instead, and one with "walk" goes straight to the screens.
set -x
P=com.aswany.grab
RUN=$P.test/androidx.test.runner.AndroidJUnitRunner
mkdir -p shots
adb logcat -G 16M; adb logcat -c
adb install -r -g app/build/outputs/apk/debug/app-x86_64-debug.apk
adb install -r -g app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk

login() { # name of the picture, site, other options
  local name=$1 site=$2; shift 2
  timeout 80 adb shell am instrument -w -e class $P.LoginTest -e site "$site" "$@" $RUN &
  sleep 26; adb exec-out screencap -p > "shots/$name.png"; wait $!
}

case "$GITHUB_REF_NAME" in
  *logins*)
    n=0; for s in Facebook Instagram YouTube Pinterest TikTok X Reddit; do login "$n-$s" $s; n=$((n + 1)); done
    login 7-fb-php Facebook -e page https://m.facebook.com/login.php
    login 8-fb-desktop Facebook -e page https://www.facebook.com/login/ -e agent "Mozilla/5.0_(X11;_Linux_x86_64)_AppleWebKit/537.36_(KHTML,_like_Gecko)_Chrome/143.0.0.0_Safari/537.36"
    ;;
  *walk*) python3 scripts/walk-links.py;;
  *) adb shell am instrument -w -e class $P.LinksTest $RUN; python3 scripts/walk-links.py;;
esac
echo "=====RESULTS====="
adb logcat -d -s GRABTEST:I AndroidRuntime:E
echo "=====END====="
