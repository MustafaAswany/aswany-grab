#!/usr/bin/env python3
"""Shows what the engine, with the app's add-on, finds behind links. For when someone reports a link that fails:

    bash scripts/fetch-engine.sh
    python3 scripts/check-links.py https://... https://...

Without links it goes through app/src/androidTest/assets/links.txt.
"""
import json
import os
import shutil
import subprocess
import sys
import tempfile
import time
import urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ENGINE = os.path.join(ROOT, 'app/src/main/assets/engine')


def look(url, plugins):
    cmd = [sys.executable, os.path.join(ENGINE, 'yt-dlp'), '-J', '-v', '--no-playlist', '--ignore-no-formats-error',
           '--extractor-retries', '1', '--retries', '2', '--socket-timeout', '15', '--playlist-items', '1:80',
           '--plugin-dirs', plugins, url]
    r = subprocess.run(cmd, capture_output=True, text=True, timeout=200)
    if r.returncode or not r.stdout.strip().startswith('{'):
        errors = [l for l in r.stderr.splitlines() if l.startswith('ERROR')]
        return None, (errors or r.stderr.splitlines() or ['?'])[-1], r.stderr
    return json.loads(r.stdout), None, r.stderr


def describe(info):
    out = []
    for item in info.get('entries') or [info]:
        formats = [f for f in item.get('formats') or [] if f.get('ext') != 'mhtml']
        if any(f.get('vcodec') != 'none' for f in formats):
            out.append('video:%s' % max((min(f.get('width') or 9999, f.get('height') or 0) for f in formats if f.get('vcodec') != 'none'), default=0))
        elif formats:
            out.append('audio')
        elif item.get('thumbnails'):
            t = item['thumbnails'][-1]
            try:
                with urllib.request.urlopen(urllib.request.Request(t['url'], headers={'User-Agent': 'Mozilla/5.0'}), timeout=20) as p:
                    kb = len(p.read()) // 1024
            except Exception as e:
                kb = type(e).__name__
            out.append(f"photo{'' if item.get('media_type') == 'photo' else '?'}:{t.get('width')}x{t.get('height')}:{kb}KB")
        else:
            out.append('nothing')
    return out


def main():
    links = [('link', u) for u in sys.argv[1:]]
    if not links:
        with open(os.path.join(ROOT, 'app/src/androidTest/assets/links.txt')) as f:
            links = [l.rstrip('\n').split('\t') for l in f if '\t' in l]
    with tempfile.TemporaryDirectory() as plugins:
        d = os.path.join(plugins, 'aswany/yt_dlp_plugins/extractor')
        os.makedirs(d)
        shutil.copy(os.path.join(ROOT, 'app/src/main/assets/addon/aswany.py'), d)
        for name, url in links:
            t = time.time()
            try:
                info, error, log = look(url, plugins)
            except subprocess.TimeoutExpired:
                info, error, log = None, 'timeout', ''
            notes = [l.split('post: ', 1)[1] for l in log.splitlines() if 'post: {' in l or 'post: not in' in l]
            notes += [l[7:160] for l in log.splitlines() if l.startswith('[debug] photo ')][:3]
            if 'Error while importing' in log:
                notes.append('ADD-ON FAILED TO LOAD')
            print('LINK', 'OK  ' if info else 'FAIL', f'[{name}]', f'{time.time() - t:.1f}s',
                  (describe(info) if info else error[:330]), *notes, flush=True)


main()
