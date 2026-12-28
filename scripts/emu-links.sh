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
  timeout -k 3 60 adb shell am instrument -w -e class $P.LoginTest -e site "$site" "$@" $RUN &
  sleep 36; timeout -k 3 15 adb exec-out screencap -p > "shots/$name.png"
  timeout 10 adb shell am force-stop $P; wait $!
  timeout 20 adb logcat -d -s GRABTEST:I | grep "LOGIN" | sed -E 's/.*GRABTEST: //' | cut -c1-130 | uniq -c | tail -12
  timeout 10 adb logcat -c
  date
}

case "$GITHUB_REF_NAME" in
  *logins*)
    login 0-Facebook Facebook
    login 1-fb-php Facebook -e page https://m.facebook.com/login.php
    login 2-fb-desktop Facebook -e page https://www.facebook.com/login/ -e agent "Mozilla/5.0_(X11;_Linux_x86_64)_AppleWebKit/537.36_(KHTML,_like_Gecko)_Chrome/143.0.0.0_Safari/537.36"
    n=3; for s in Instagram YouTube X Pinterest TikTok Reddit; do login "$n-$s" $s; n=$((n + 1)); done
    ;;
  *walk*) python3 scripts/walk-links.py;;
  *) adb shell am instrument -w -e class $P.LinksTest $RUN; python3 scripts/walk-links.py;;
esac
echo "=====RESULTS====="
timeout 60 adb logcat -d -s GRABTEST:I AndroidRuntime:E
echo "=====END====="
