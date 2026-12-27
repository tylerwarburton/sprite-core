"""Puts the app's screens on the kit's phones and watches: python3 devices.py [picture] [--letters].
Reads pictures.json, writes layers/logos/, or layers/letters/ with letters instead of company logos."""
import json
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, '..', 'kit'))
import kit  # noqa: E402
from screens import status_bar  # noqa: E402
from PIL import Image  # noqa: E402

LETTERS = '--letters' in sys.argv
ONLY = [a for a in sys.argv[1:] if a != '--letters']
LAYERS = os.path.join(HERE, 'layers', 'letters' if LETTERS else 'logos')
PHONES = {'slab': kit.phone, 'flip': kit.flip}
WATCHES = {'classic': kit.classic, 'slim': kit.slim, 'pebble': kit.pebble}


def screen_file(name):
    return os.path.join(HERE, 'screens', (name.replace('store-', 'letters-', 1) if LETTERS else name) + '.png')


def place(o, d):
    """x to the right, z up, y towards the back, all in centimetres. The picture is 10.7 wide and 19 high."""
    o.location = (d.get('x', 0), d.get('y', 0), d.get('z', 0))
    o.rotation_euler = (d.get('tilt', .04), d.get('roll', 0), d.get('turn', 0))
    o.scale = (d.get('size', 1),) * 3


def render(p):
    kit.studio(1080, 1920, samples=40, clear=True)
    screen = os.path.join(LAYERS, 'screen.png')
    im = status_bar(Image.open(screen_file(p['screen'])))
    im.save(screen)
    d = p['phone']
    looks = {k: d[k] for k in ('frame', 'back') if k in d}
    place(PHONES[d.get('model', 'slab')](screen, aspect=im.height / im.width, **looks), d)
    if 'watch' in p:
        d = p['watch']
        looks = {k: d[k] for k in ('metal', 'band') if k in d}
        place(WATCHES[d['model']](screen_file(d['screen']), **looks), d)
    kit.save(os.path.join(LAYERS, p['name'] + '.png'))


os.makedirs(LAYERS, exist_ok=True)
for picture in json.load(open(os.path.join(HERE, 'pictures.json')))['phone']:
    if not ONLY or picture['name'] in ONLY:
        render(picture)
