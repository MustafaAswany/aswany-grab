#!/bin/bash
# Bundles the latest stable yt-dlp in the APK, so a fresh install works even before its first engine update.
set -e
cd "$(dirname "$0")/.."
mkdir -p app/src/main/assets/engine
curl -fsSL --retry 4 -o app/src/main/assets/engine/yt-dlp https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp
python3 app/src/main/assets/engine/yt-dlp --version | tr -d '\n' > app/src/main/assets/engine/version.txt
echo "bundled engine $(cat app/src/main/assets/engine/version.txt)"
