"""Prints the emulator pictures (and the exported video, if any) into the log as base64, to look at them elsewhere."""
import base64, glob, io, os, textwrap
from PIL import Image

def show(tag, data):
    for line in textwrap.wrap(base64.b64encode(data).decode(), 4000):
        print(tag + ' ' + line)

def sheet(files, width):
    ims = [Image.open(f).convert('RGB') for f in files]
    ims = [i.resize((width, i.height * width // i.width)) for i in ims]
    s = Image.new('RGB', ((width + 10) * len(ims), max(i.height for i in ims)), 'white')
    for k, i in enumerate(ims):
        s.paste(i, ((width + 10) * k, 0))
    b = io.BytesIO(); s.save(b, 'JPEG', quality=82)
    return b.getvalue()

def readable(f):
    try:
        Image.open(f).load(); return True
    except Exception:
        return False

files = [f for f in sorted(glob.glob('shots/*.png')) if readable(f)]
for k in range(0, len(files), 5):
    print('SHEET', k // 5, [os.path.basename(f) for f in files[k:k + 5]])
    show(f'SHOT{k // 5}', sheet(files[k:k + 5], 400))
frames = sorted(glob.glob('out/frame-*.png'))
if frames: show('FRAMES', sheet(frames, 300))
if os.path.exists('out/edited.mp4'):
    import hashlib
    print('MOVIEMD5', hashlib.md5(open('out/edited.mp4', 'rb').read()).hexdigest(), os.path.getsize('out/edited.mp4'))
    show('MOVIE', open('out/edited.mp4', 'rb').read())
