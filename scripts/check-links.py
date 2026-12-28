#!/usr/bin/env python3
"""Shows what the engine, with the app's add-on, finds behind links. For when someone reports a link that fails:

    bash scripts/fetch-engine.sh
    python3 scripts/check-links.py https://... https://...

Without links it goes through app/src/androidTest/assets/links.txt.
"""
import json
import os
import re
import shutil
import struct
import subprocess
import sys
import tempfile
import threading
import time
import urllib.parse
import urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ENGINE = os.path.join(ROOT, 'app/src/main/assets/engine')


def look(url, plugins):
    cmd = [sys.executable, os.path.join(ENGINE, 'yt-dlp'), '-J', '-v', '--no-playlist', '--ignore-no-formats-error',
           '--extractor-retries', '1', '--retries', '2', '--socket-timeout', '15', '--playlist-items', '1:80',
           '--plugin-dirs', plugins, url]
    last = time.time()
    p = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
    out = []
    reader = threading.Thread(target=lambda: out.append(p.stdout.read()))
    reader.start()
    log, steps = [], []
    for line in p.stderr:
        now = time.time()
        steps.append((now - last, log[-1] if log else 'start'))
        last = now
        log.append(line.rstrip('\n'))
    p.wait(200)
    reader.join()
    steps.append((time.time() - last, log[-1] if log else 'start'))
    slow = ', '.join(f'{s:.1f}s after "{l[:60]}"' for s, l in sorted(steps, reverse=True)[:3])
    log.append(f'SLOW {slow}')
    if p.returncode or not out[0].strip().startswith('{'):
        errors = [l for l in log if l.startswith('ERROR')]
        return None, (errors or log or ['?'])[-1], '\n'.join(log)
    return json.loads(out[0]), None, '\n'.join(log)


def size_of(data):
    """Real width and height of a jpg, png or webp."""
    if data[:8] == b'\x89PNG\r\n\x1a\n':
        return struct.unpack('>II', data[16:24])
    if data[8:12] == b'WEBP':
        if data[12:16] == b'VP8X':
            return tuple(1 + int.from_bytes(data[a:a + 3], 'little') for a in (24, 27))
        if data[12:16] == b'VP8 ':
            return tuple(v & 0x3FFF for v in struct.unpack('<HH', data[26:30]))
        bits = int.from_bytes(data[21:25], 'little')
        return (bits & 0x3FFF) + 1, (bits >> 14 & 0x3FFF) + 1
    at = 2
    while at < len(data) - 9 and data[at] == 0xFF:
        if data[at + 1] in range(0xC0, 0xD0) and data[at + 1] not in (0xC4, 0xC8, 0xCC):
            return struct.unpack('>HH', data[at + 5:at + 9])[::-1]
        at += 2 + int.from_bytes(data[at + 2:at + 4], 'big')
    return data[:4]


def describe(info):
    out = []
    for item in info.get('entries') or [info]:
        formats = [f for f in item.get('formats') or [] if f.get('ext') != 'mhtml']
        if any(f.get('vcodec') != 'none' for f in formats):
            out.append('video:%s' % max((min(f.get('width') or 9999, f.get('height') or 0) for f in formats if f.get('vcodec') != 'none'), default=0))
        elif formats:
            out.append('audio')
        elif item.get('thumbnails'):
            failed = 0
            for t in item['thumbnails'][::-1]:
                try:
                    with urllib.request.urlopen(urllib.request.Request(t['url'], headers={'User-Agent': 'Mozilla/5.0'}), timeout=20) as p:
                        data = p.read()
                        real = '%sx%s:%dKB' % (*size_of(data)[:2], len(data) // 1024) + (f' (copy {failed + 1})' if failed else '')
                    break
                except Exception as e:
                    failed += 1
                    real = f"{e} {urllib.parse.urlparse(t['url']).hostname}/{urllib.parse.urlparse(t['url']).path.split('/')[1]}"
            out.append(f"photo{'' if item.get('media_type') == 'photo' else '?'}:{t.get('width')}x{t.get('height')}={real}")
            if not t.get('width') and len(out) < 3:  # how the site scaled it, from the address
                q = urllib.parse.urlparse(t['url'])
                out.append(f"({q.hostname.split('.')[0].split('-')[0]} {sorted(k for k, _ in urllib.parse.parse_qsl(q.query))} {''.join(re.findall(r'[?&](stp=[^&]*)', t['url']))})")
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
            notes += [l for l in log.splitlines() if l.startswith('SLOW') and time.time() - t > 4]
            if 'Error while importing' in log:
                notes.append('ADD-ON FAILED TO LOAD')
            if info:
                notes.append('title:%s user:%s of:%s' % (len(info.get('title') or ''), len(info.get('uploader') or ''), info.get('playlist_count')))
            print('LINK', 'OK  ' if info else 'FAIL', f'[{name}]', f'{time.time() - t:.1f}s',
                  (describe(info) if info else error[:330]), *notes, flush=True)


main()
