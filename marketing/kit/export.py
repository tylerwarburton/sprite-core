"""Writes the devices of kit.py to models/*.glb for kit.js: python3 export.py"""
import json
import os
import sys
import bpy
import hand
import kit
from PIL import Image

FONT = '/usr/share/fonts/opentype/inter/Inter-Medium.otf'
HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(HERE, 'models')
os.makedirs(OUT, exist_ok=True)
BLANK = '/tmp/kit-blank.png'
Image.new('RGB', (8, 8)).save(BLANK)


def export(name, make):
    if ONLY and name not in ONLY:
        return
    bpy.ops.wm.read_factory_settings(use_empty=True)
    make()
    for o in list(bpy.data.objects):
        if o.type == 'FONT':  # words become plain shapes
            bpy.ops.object.select_all(action='DESELECT')
            o.select_set(True)
            bpy.context.view_layer.objects.active = o
            bpy.ops.object.convert(target='MESH')
    # One mesh for all parts of a kind that move together: far fewer to draw.
    sets = {}
    for o in bpy.data.objects:
        if o.type == 'MESH' and o.name.split('.')[0] != 'display':
            sets.setdefault((o.parent, o.data.materials[0].name), []).append(o)
    for (_, m), parts in sets.items():
        bpy.ops.object.select_all(action='DESELECT')
        for o in parts:
            o.select_set(True)
        bpy.context.view_layer.objects.active = parts[0]
        if len(parts) > 1:
            bpy.ops.object.join()
        bpy.context.view_layer.objects.active.name = 'part-' + m
    for m in bpy.data.materials:
        for n in [n for n in m.node_tree.nodes if n.type in ('TEX_NOISE', 'BUMP', 'TEX_IMAGE')]:
            m.node_tree.nodes.remove(n)
    bpy.ops.object.select_all(action='SELECT')
    path = os.path.join(OUT, name + '.glb')
    bpy.ops.export_scene.gltf(filepath=path, export_format='GLB', export_yup=True, export_apply=True, export_texcoords=True, export_animations=False)
    print(name, os.path.getsize(path) // 1024, 'KB')


if __name__ == '__main__':
    ONLY = sys.argv[1:]  # names, or everything
    export('classic', lambda: kit.classic(BLANK, font=FONT))
    export('slim', lambda: kit.slim(BLANK))
    export('pebble', lambda: kit.pebble(BLANK))
    export('slab', lambda: kit.phone(BLANK, aspect=2340 / 1080))
    export('flip', lambda: kit.flip(BLANK))
    hand.build(kit.mat('skin', '#FFFFFF'), draw=True)
    export('finger', lambda: kit.finger(pose=None))
    json.dump({'pads': hand.pads(), 'poses': hand.POSES}, open(os.path.join(OUT, 'hand.json'), 'w'))
