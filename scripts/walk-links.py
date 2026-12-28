"""Shares links with the app like a person would, and takes pictures: photos of a post, and a post that needs a login."""
import re, subprocess, time

P = 'com.aswany.grab'
def adb(*a): return subprocess.run(['adb', *a], capture_output=True).stdout
def sh(c): return adb('shell', c).decode(errors='replace')
n = 0
def shot(name):
    global n; n += 1
    open(f'shots/{n:02d}-{name}.png', 'wb').write(adb('exec-out', 'screencap', '-p'))
def texts():
    for _ in range(4):
        sh('uiautomator dump /sdcard/ui.xml')
        x = sh('cat /sdcard/ui.xml')
        if '<node' in x: return re.findall(r'<node[^>]*?text="([^"]*)"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', x)
        time.sleep(1)
    return []
def find(label): return next((((int(a) + int(c)) // 2, (int(b) + int(d)) // 2) for t, a, b, c, d in texts() if t.startswith(label)), None)
def wait(*labels, s=60):
    end = time.time() + s
    while time.time() < end:
        for l in labels:
            p = find(l)
            if p: return p
    print('NOT FOUND', labels, [t[0] for t in texts() if t[0]][:20], flush=True)
def tap(label, s=30, after=1.5):
    p = wait(label, s=s)
    print('TAP', label, p, flush=True)
    if p: sh(f'input tap {p[0]} {p[1]}'); time.sleep(after)
def share(url):
    sh('input keyevent HOME'); time.sleep(1)
    sh(f"am start -W -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT '{url}' -n {P}/.ShareActivity")

def says(*starts): print('SAYS', [t[0] for t in texts() if t[0].strip('\u2068\u2069').startswith(starts)], flush=True)

# Posts of Facebook: only what the app says about them
for url in ('https://www.facebook.com/share/1EaycZr1yC/', 'https://www.facebook.com/joho.press.jp/posts/pfbid02mfFRpVkErLQxQ8cpD2f1hwXEVsFzK8kfNBKdK2Jndnx6AkmMQZuXhovwDgwvoDNil'):
    share(url); t = time.time(); wait('كل الصور', 'حصلت مشكلة'); print(f'SHEET READY in {time.time() - t:.0f}s')
    says('كل الصور', 'دول', 'سجّل دخول', 'حصلت'); tap('حمّل', after=9)
    sh(f'am start -W -n {P}/.MainActivity --ei tab 1'); time.sleep(3)
    print('LIST', [t[0] for t in texts() if 'صور' in t[0]][:3], flush=True)

share('https://twitter.com/perrypumas/status/894001459754180609')
wait('كل الصور'); shot('photos'); tap('حمّل', after=8)
sh(f'am start -W -n {P}/.MainActivity --ei tab 1'); time.sleep(4); shot('downloads')
share('https://www.facebook.com/photo/?fbid=10160743390456729')
wait('سجّل دخول'); shot('login-card'); tap('سجّل دخول', after=25); shot('login-page')
sh('input keyevent 4'); time.sleep(2); shot('after-back')
tap('انسخ تفاصيل', after=1)
sh(f'am start -W -n {P}/.MainActivity --ei tab 2'); time.sleep(3)
for _ in range(2): sh('input swipe 500 1700 500 500 300'); time.sleep(1.2)
shot('settings')
