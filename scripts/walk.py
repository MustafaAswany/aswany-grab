"""Walks through the editor like a person would: finds buttons by their text, taps them and takes pictures."""
import re, subprocess, sys, time

P = 'com.aswany.grab'
def adb(*a): return subprocess.run(['adb', *a], capture_output=True).stdout
def sh(c): return adb('shell', c).decode(errors='replace')
n = 0
def shot(name):
    global n; n += 1
    open(f'shots/{n:02d}-{name}.png', 'wb').write(adb('exec-out', 'screencap', '-p'))
def nodes():
    for _ in range(4):
        sh('uiautomator dump /sdcard/ui.xml')
        x = sh('cat /sdcard/ui.xml')
        if '<node' in x: return re.findall(r'<node[^>]*?text="([^"]*)"[^>]*?content-desc="([^"]*)"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', x)
        time.sleep(1)
    return []
def find(label):
    for t, d, a, b, c, e in nodes():
        if label in (t, d): return (int(a) + int(c)) // 2, (int(b) + int(e)) // 2
def like(start):
    for t, d, a, b, c, e in nodes():
        if t.startswith(start) or d.startswith(start): return (int(a) + int(c)) // 2, (int(b) + int(e)) // 2
def tap(label, wait=1.2):
    p = find(label)
    print('TAP', label, p, flush=True)
    if p: sh(f'input tap {p[0]} {p[1]}'); time.sleep(wait)
    return p

w, h = map(int, re.findall(r'(\d+)x(\d+)', sh('wm size'))[-1])
print('SCREEN', w, h, sh('wm density'))
sh(f'am start -W -n {P}/.editor.EditorActivity --es project demo'); time.sleep(6)
shot('open')
tap('شغّل', 2.5); shot('playing'); tap('وقّف')
add = find('ضيف فيديو أو صورة')          # its height is the height of the clips in the timeline
row = add[1] if add else h * 3 // 4
D = 420 / 160
def drag(x1, y1, x2, y2, ms=700): sh(f'input swipe {int(x1)} {int(y1)} {int(x2)} {int(y2)} {ms}'); time.sleep(1.5)
empty = row + int(170 * D / 2.6)
drag(w * .8, row + 60 * D, w * .1, row + 60 * D); shot('scrubbed')
sh(f'input tap {w//2+60} {row}'); time.sleep(1.2); shot('clip-selected')
tap('فلاتر'); shot('filters'); tap('سينما'); tap('تمام'); shot('filtered')
tap('قص'); shot('split')
tap('ارجع للأدوات')
tap('نص', 2.5); sh('input text Hello'); time.sleep(1.5); shot('text')
sh('input keyevent 4'); time.sleep(1); tap('تشانجا'); shot('text-font'); tap('تمام'); shot('text-done')
drag(w / 2, h * .25, w * .62, h * .16); shot('text-moved')
tap('حركة'); shot('motion'); tap('تمام')
tap('ارجع للأدوات'); tap('أغنية'); shot('audio'); tap('تمام')
tap('المقاس'); tap('مربع'); shot('square'); tap('تمام')
tap('ارجع خطوة'); shot('undo')
drag(w * .1, row + 60 * D, w * .9, row + 60 * D); drag(w * .1, row + 60 * D, w * .9, row + 60 * D); shot('start')
sh(f'input tap {w//2+100} {row}'); time.sleep(1); shot('first-selected')
sh(f'input motionevent DOWN {w//2-20} {row}'); [sh(f'input motionevent MOVE {w//2-20+k*20} {row}') for k in range(1, 9)]; time.sleep(1); shot('trimming')
sh(f'input motionevent UP {w//2+140} {row}'); time.sleep(1.5); shot('trimmed')
tap('تصدير'); shot('export-panel'); tap('صدّر الفيديو', 2); shot('exporting')
for _ in range(60):
    if find('الفيديو جاهز') or find('التصدير ماكملش'): break
    time.sleep(2)
shot('export-done')
tap('ارجع للتعديل', 3); shot('back')
sh(f'am start -W -n {P}/.MainActivity --ei tab 3'); time.sleep(3); shot('tab')
sh(f'am start -W -n {P}/.MainActivity --ei tab 1'); time.sleep(3); shot('downloads')

# From the list of downloads straight into the editor
tap('عدّل', 5); shot('from-downloads'); sh('input keyevent 4'); time.sleep(2)
# A new project from the phone's gallery
sh(f'am start -W -n {P}/.MainActivity --ei tab 3'); time.sleep(2)
tap('مشروع جديد', 5); shot('picker')
for start in ('Video taken', 'Video', 'Photo taken'):
    p = like(start)
    if p: sh(f'input tap {p[0]} {p[1]}'); time.sleep(1.5); break
print('PICK', p, [x[:2] for x in nodes()][:30])
p = like('Add'); print('ADD', p)
if p: sh(f'input tap {p[0]} {p[1]}'); time.sleep(7)
shot('new-project')
tap('أغنية', 2)
