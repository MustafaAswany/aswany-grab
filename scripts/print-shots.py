"""Prints the emulator screenshots into the log as small JPEGs (base64), one side-by-side picture."""
import base64, glob, io, textwrap
from PIL import Image

ims = [Image.open(f).convert('RGB') for f in sorted(glob.glob('shots/*.png'))]
ims = [i.resize((400, i.height * 400 // i.width)) for i in ims]
sheet = Image.new('RGB', (410 * len(ims), max(i.height for i in ims)), 'white')
for k, i in enumerate(ims):
    sheet.paste(i, (410 * k, 0))
b = io.BytesIO(); sheet.save(b, 'JPEG', quality=80)
for line in textwrap.wrap(base64.b64encode(b.getvalue()).decode(), 4000):
    print('SHOT ' + line)
