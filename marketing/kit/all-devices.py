# python3 all-devices.py [--letters]: the four device shapes in one picture, with the screens from ../store/screens (see ../store/README.md). Writes ../store/out/logos/ or out/letters/.
import os, sys
here = os.path.dirname(os.path.abspath(__file__)); sys.path.insert(0, here)
import kit, screens
kind = 'letters' if '--letters' in sys.argv else 'store'
shots, out = os.path.join(here, '../store/screens/'), os.path.join(here, '../store/out', 'letters' if kind == 'letters' else 'logos')
os.makedirs(out, exist_ok=True)
from PIL import Image

phone = os.path.join(out, '_phone.png')
screens.status_bar(Image.open(f'{shots}{kind}-phone-chat.png')).save(phone)
kit.studio(1920, 1080, samples=48)
kit.backdrop('#5CC3F5', floor=-6)


def put(o, x, y, z, turn, size):
    o.location, o.rotation_euler, o.scale = (x, y, z), (.1, 0, turn), (size,) * 3


put(kit.classic(f'{shots}{kind}-watch-face-claude.png'), -7, 0, 1.5, .4, .84)
put(kit.slim(f'{shots}{kind}-watch-face-chatgpt.png'), -2.7, -1, -1.3, .35, .84)
put(kit.pebble(f'{shots}{kind}-watch-messages.png'), 1.6, 0, 1.5, .25, .84)
put(kit.flip(phone, fold=-.3), 6.5, 0, 0, -.35, .52)
kit.save(os.path.join(out, 'all-devices.png'))
os.remove(phone)
