"""Draws the watches on the website with the 3D kit: see-through, straight from the front, with a black screen.
The page draws the app on top. A few minutes in all. Needs `pip install bpy` and ImageMagick.

    python3 watches.py            # all four pictures
    python3 watches.py slim 30    # one of them, small, for a look
"""
import os
import subprocess
import sys
import tempfile

here = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(here, '../../kit'))
import kit  # noqa: E402
import bpy  # noqa: E402

W, H, FAR = 1200, 2200, 45
SCREEN = .636  # the screen's share of the picture's width; .screen in site.css is a touch larger
# picture: (watch, strap color, screen radius, screen depth, strap width, where the strap leaves the case)
PICTURES = {
    'dial-body': ('classic', '#24272C', 1.68, -.3365, 2.34, 2.12, .2),
    'dial-ring': ('classic', '#24272C', 1.68, -.3365, 2.34, 2.12, .2),
    'slim': ('slim', '#FFC21A', 1.72, -.3025, 2.26, 2.2, .26),
    'pebble': ('pebble', '#E9E4DA', 1.66, -.4425, 2.3, 2.0, .2),
}


def tree(o):
    yield o
    for c in o.children:
        yield from tree(c)


def draw(name, scale):
    kind, band, radius, depth, width, z, y = PICTURES[name]
    tmp = tempfile.mkdtemp()
    black = os.path.join(tmp, 'black.png')
    subprocess.run(['convert', '-size', '64x64', 'xc:black', black], check=True)
    s = kit.studio(W, H, clear=True, samples=48, distance=FAR)
    s.camera.data.lens = 36 * (FAR + depth) / (2 * radius / SCREEN * H / W)
    w = getattr(kit, kind)(black, band=band)
    # A longer strap, so that it runs off the picture.
    old = next(o for o in tree(w) if o.name.startswith('strap'))
    leather = old.data.materials[0]
    bpy.data.objects.remove(old)
    kit.strap(w, leather, width, 1.9, .3, z, y, reach=(3, 8), ridge=.05, flare=.1)
    if name.startswith('dial'):  # the ring is a picture of its own, because the page turns it
        ring = set(tree(next(o for o in tree(w) if o.name == 'ring')))
        for o in tree(w):
            o.hide_render = (o in ring) != (name == 'dial-ring')
    png = os.path.join(tmp, name + '.png')
    kit.save(png, scale)
    subprocess.run(['convert', png, '-quality', '86', '-define', 'webp:alpha-quality=95', '-define', 'webp:method=6',
                    os.path.join(here, '../img', name + '.webp')], check=True)


if __name__ == '__main__':
    for n in sys.argv[1:2] or PICTURES:
        draw(n, int(sys.argv[2]) if len(sys.argv) > 2 else 100)
