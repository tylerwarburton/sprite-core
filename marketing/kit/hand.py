"""A right hand for kit.py and kit.js. hand.npz is the right hand and forearm of the MakeHuman base mesh, which its
makers gave away (CC0): https://static.makehumancommunity.org/oldsite/faq/what_changed_regarding_the_license_in_2020.html

In centimetres. At rest the wrist is at 0, the fingers point to +Z and the back of the hand faces -Y. Every bone bends
towards the palm around its own X.
"""
import math
import os
import numpy as np
import bpy
from mathutils import Matrix, Vector
from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))
SKIN, BUMP = (os.path.join(HERE, 'models', f) for f in ('hand-skin.jpg', 'hand-bump.jpg'))

# Degrees per finger: at the knuckle, the middle joint, the last joint, and sideways.
POSES = {
    'point': {'finger2': (-2, 11, 4, 0), 'finger3': (52, 72, 34, 0), 'finger4': (60, 78, 38, -4), 'finger5': (62, 74, 36, -10), 'finger1': (14, 16, 22, 0)},
    'flat': {'finger2': (0, 0, 0, 0), 'finger3': (0, 0, 0, 0), 'finger4': (0, 0, 0, 0), 'finger5': (0, 0, 0, 0), 'finger1': (0, 0, 0, 0)},
}
# Nails: middle and half width in centimetres, where they start along the last bone.
NAILS = {1: (.08, .53, .52), 2: (.03, .43, .41), 3: (-.08, .48, .43), 4: (-.03, .38, .50), 5: (-.03, .32, .60)}


def data():
    d = dict(np.load(os.path.join(HERE, 'hand.npz')))
    d['names'] = [str(n) for n in d['names']]
    return d


def unit(v):
    return v / np.linalg.norm(v)


def palm(d, name):
    """Which way the palm side of a bone looks."""
    j = d['names'].index(name)
    z = unit(d['tail'][j] - d['head'][j])
    p = np.array([.89, .1, .4] if name.startswith('finger1') or name == 'metacarpal1' else [.3, .95, 0] if name.startswith('finger2') else [0, 1., 0])
    return z, unit(p - z * (p @ z))


def smooth(x, a, b):
    t = np.clip((x - a) / (b - a), 0, 1)
    return t * t * (3 - 2 * t)


def textures(v, faces, uv, w, d, size=2048):
    """Draws the skin and its relief: folds at the joints, pores, redder knuckles and tips, nails."""
    P, N, best = np.zeros((size, size, 3), 'f4'), np.zeros((size, size, 3), 'f4'), np.full((size, size), -1, 'i2')
    vn = np.zeros_like(v)
    fn = np.cross(v[faces[:, 2]] - v[faces[:, 0]], v[faces[:, 3]] - v[faces[:, 1]])
    for c in range(4):
        np.add.at(vn, faces[:, c], fn)
    vn /= np.maximum(np.linalg.norm(vn, axis=1, keepdims=True), 1e-9)
    main = w.argmax(1)
    px = uv * [size, -size] + [0, size]
    for f, q in zip(faces, px):
        for t in ((0, 1, 2), (0, 2, 3)):
            a, b, c = q[list(t)]
            lo, hi = np.floor(np.minimum(np.minimum(a, b), c)).astype(int) - 2, np.ceil(np.maximum(np.maximum(a, b), c)).astype(int) + 3
            lo, hi = np.maximum(lo, 0), np.minimum(hi, size)
            det = (b[0] - a[0]) * (c[1] - a[1]) - (c[0] - a[0]) * (b[1] - a[1])
            if (hi <= lo).any() or abs(det) < 1e-9:
                continue
            Y, X = np.mgrid[lo[1]:hi[1], lo[0]:hi[0]] + .5
            r = ((X - a[0]) * (c[1] - a[1]) - (c[0] - a[0]) * (Y - a[1])) / det
            s = ((b[0] - a[0]) * (Y - a[1]) - (X - a[0]) * (b[1] - a[1])) / det
            m = (r > -.35) & (s > -.35) & (r + s < 1.35)
            inside = (r >= 0) & (s >= 0) & (r + s <= 1)
            m &= inside | (best[lo[1]:hi[1], lo[0]:hi[0]] < 0)
            k = [f[i] for i in t]
            box = np.s_[lo[1]:hi[1], lo[0]:hi[0]]
            P[box][m] = (v[k[0]] + r[..., None] * (v[k[1]] - v[k[0]]) + s[..., None] * (v[k[2]] - v[k[0]]))[m]
            N[box][m] = (vn[k[0]] + r[..., None] * (vn[k[1]] - vn[k[0]]) + s[..., None] * (vn[k[2]] - vn[k[0]]))[m]
            best[box][m] = main[k[0]]
    on = best >= 0
    p, n, bone = P[on], N[on], best[on]
    rng = np.random.default_rng(4)

    def noise(q, scale):  # soft value noise in space
        q = q * scale + 100
        i = np.floor(q).astype(int)
        f = q - i
        f = f * f * (3 - 2 * f)
        table = rng.random((64, 64, 64), 'f4')
        out = 0
        for x in (0, 1):
            for y in (0, 1):
                for z in (0, 1):
                    k = np.where(x, f[:, 0], 1 - f[:, 0]) * np.where(y, f[:, 1], 1 - f[:, 1]) * np.where(z, f[:, 2], 1 - f[:, 2])
                    out = out + k * table[(i[:, 0] + x) % 64, (i[:, 1] + y) % 64, (i[:, 2] + z) % 64]
        return out

    # Little cells, as skin has them.
    cell, near, second = 1 / .05, np.full(len(p), 9., 'f4'), np.full(len(p), 9., 'f4')
    q = p * cell + 500
    base = np.floor(q).astype(int)
    pts = rng.random((32, 32, 32, 3), 'f4')
    for x in (-1, 0, 1):
        for y in (-1, 0, 1):
            for z in (-1, 0, 1):
                c = base + [x, y, z]
                dist = np.linalg.norm(q - c - pts[c[:, 0] % 32, c[:, 1] % 32, c[:, 2] % 32], axis=1)
                second = np.minimum(second, np.maximum(dist, near))
                near = np.minimum(near, dist)
    height = .5 + .10 * np.clip((second - near) * 2.2, 0, 1) + .08 * noise(p, 9)
    folds = np.zeros(len(p))
    red, nail, edge, moon, rim = (np.zeros(len(p)) for _ in range(5))
    wob = (noise(p, 2.2) - .5) * .16 + (noise(p, 7) - .5) * .06
    for k in range(1, 6):
        for c in (1, 2, 3):
            j = d['names'].index(f'finger{k}-{c}')
            z, y = palm(d, f'finger{k}-{c}')
            rel = p - d['head'][j]
            a, side, back = rel @ z, rel @ np.cross(y, z), -(n @ y)
            finger = np.isin(bone, [d['names'].index(f'finger{k}-{i}') for i in ((c - 1, c) if c > 1 else (1,))])
            if c == 1:
                red += np.exp(-(np.linalg.norm(rel, axis=1) / 1.0) ** 2) * smooth(back, .1, .7) * .55
                continue
            here = finger * smooth(back, .15, .6)
            red += here * np.exp(-(a / .55) ** 2) * .8
            bow = a + wob + .10 * side ** 2
            for off, deep in ((-.34, .5), (-.19, .8), (-.05, 1), (.09, .9), (.24, .6), (.38, .35)):
                line = np.exp(-((bow - off * (1 if c == 2 else .7)) / .028) ** 2)
                folds += here * line * deep * (.24 if c == 2 else .16) * (.3 + 1.2 * noise(p, 5))
            inner = finger * smooth(-back, .15, .6)
            for off in (-.05, .06):
                folds += inner * np.exp(-((a + wob * .5 - off) / .035) ** 2) * .35
        L = np.linalg.norm(d['tail'][j] - d['head'][j])
        mid, half, t0 = NAILS[k]
        s, t = (side - mid) / half, a / L
        start = t0 + .13 * np.clip(np.abs(s), 0, 1) ** 2.6
        # signed distance to the nail's outline, in centimetres
        out = np.maximum((np.abs(s) - 1) * half, (start - t) * L)
        inside = finger * (back > -.2) * (np.abs(s) < 1.6)
        mine = inside * (1 - smooth(out, -.015, .015))
        nail = np.maximum(nail, mine)
        rim = np.maximum(rim, inside * np.exp(-(out / .05) ** 2))
        edge = np.maximum(edge, mine * smooth(t + .05 * s ** 2, .985, 1.01))
        moon = np.maximum(moon, mine * (1 - smooth(((s * .75) ** 2 + ((t - t0) * L / .28) ** 2) ** .5, .8, 1.1)))
        red += finger * smooth(t, .55, 1) * .45
    height = (height - folds) * (1 - nail) + nail * (.62 + .02 * noise(p * [1, 1, .05], 30)) - .35 * rim * (1 - nail)
    skin = np.array([.86, .82, .80]) * (1 + (.06 * (noise(p, 1.1) - .5) + .05 * (noise(p, 4) - .5) + .04 * (noise(p, 14) - .5))[:, None])
    skin *= 1 - np.clip(red, 0, 1)[:, None] * np.array([-.01, .13, .13])
    inner = smooth(n[:, 1], .2, .8)[:, None]  # the palm is lighter and pinker
    skin = skin * (1 - inner) + skin * inner * [1.10, 1.02, 1.0]
    skin *= 1 - (np.clip(folds, 0, 1) * .75 * (1 - nail))[:, None] * [.7, 1, 1]
    skin *= 1 - (rim * (1 - nail) * .10)[:, None] * [.6, 1, 1]
    plate = np.array([.93, .89, .90]) * (1 - moon[:, None]) + moon[:, None] * np.array([.97, .94, .95])
    plate = plate * (1 - edge[:, None]) + edge[:, None] * np.array([1., 1., 1.])
    skin = skin * (1 - nail[:, None]) + plate * nail[:, None]
    pic, relief = np.full((size, size, 3), .8), np.full((size, size), .5)
    pic[on], relief[on] = np.clip(skin, 0, 1), np.clip(height * .8 + .2, 0, 1)
    os.makedirs(os.path.dirname(SKIN), exist_ok=True)
    Image.fromarray((pic * 255).astype('u1')).resize((1536, 1536), Image.LANCZOS).save(SKIN, quality=90)
    Image.fromarray((relief * 255).astype('u1')).save(BUMP, quality=82)


def build(material, parent=None, draw=False, level=2):
    """The skin on its bones, at rest. draw makes the two pictures again."""
    d = data()
    uv = d['uv'].copy()
    c = uv.mean(1)
    hand = c[:, 1] < .21
    lo, hi = uv[hand].min((0, 1)), uv[hand].max((0, 1))
    uv = (uv - lo) / (hi - lo) * .98 + .01
    uv[~hand] = .002  # the forearm is plain
    me = bpy.data.meshes.new('skin')
    me.from_pydata(d['v'].tolist(), [], d['f'].tolist())
    layer = me.uv_layers.new(name='UVMap')
    layer.data.foreach_set('uv', uv.reshape(-1).astype('f4'))
    o = bpy.data.objects.new('skin', me)
    bpy.context.scene.collection.objects.link(o)
    me.materials.append(material)
    for k, n in enumerate(d['names']):
        g = o.vertex_groups.new(name=n)
        for i in np.nonzero(d['w'][:, k] > .001)[0]:
            g.add([int(i)], float(d['w'][i, k]), 'REPLACE')
    m = o.modifiers.new('round', 'SUBSURF')
    m.levels = m.render_levels = level
    bpy.context.view_layer.objects.active = o
    o.select_set(True)
    bpy.ops.object.modifier_apply(modifier='round')
    me = o.data
    me.shade_smooth()
    if draw:
        v = np.array([x.co for x in me.vertices])
        f = np.array([list(p.vertices) for p in me.polygons])
        u = np.array([x.uv for x in me.uv_layers[0].data]).reshape(-1, 4, 2)
        w = np.zeros((len(v), len(d['names'])))
        for x in me.vertices:
            for g in x.groups:
                w[x.index, g.group] = g.weight
        keep = ~(u.reshape(len(u), -1) == u[:, :1, :1].reshape(-1, 1)).all(1)
        keep &= u.max((1, 2)) > .004
        textures(v, f[keep], u[keep], w, d)
    arm = bpy.data.armatures.new('bones')
    a = bpy.data.objects.new('bones', arm)
    bpy.context.scene.collection.objects.link(a)
    bpy.context.view_layer.objects.active = a
    bpy.ops.object.mode_set(mode='EDIT')
    up = {'lowerarm01': None, 'lowerarm02': 'lowerarm01', 'wrist': 'lowerarm02', **{f'metacarpal{i}': 'wrist' for i in range(1, 5)}, 'finger1-1': 'wrist', **{f'finger{i}-1': f'metacarpal{i - 1}' for i in range(2, 6)}}
    for k, n in enumerate(d['names']):
        b = arm.edit_bones.new(n)
        b.head, b.tail = d['head'][k].tolist(), d['tail'][k].tolist()
        b.align_roll(Vector(palm(d, n)[1]))
        q = up.get(n, n[:-1] + str(int(n[-1]) - 1) if n.startswith('finger') else None)
        if q:
            b.parent = arm.edit_bones[q]
    bpy.ops.object.mode_set(mode='OBJECT')
    m = o.modifiers.new('bones', 'ARMATURE')
    m.object = a
    o.parent = a
    a.parent = parent
    return a, o


def pads(d=None):
    """Where the index finger and the thumb touch, at rest."""
    d = d or data()
    out = {}
    for k in (1, 2):
        z, y = palm(d, f'finger{k}-3')
        v = d['v'][d['w'][:, d['names'].index(f'finger{k}-3')] > .9]
        out[f'finger{k}'] = v[(v @ unit(z * .75 + y)).argmax()].tolist()
    return out


def pose(a, name='point'):
    for f, (k1, k2, k3, side) in POSES[name].items():
        for i, x in enumerate((k1, k2, k3)):
            b = a.pose.bones[f'{f}-{i + 1}']
            b.rotation_mode = 'XYZ'
            b.rotation_euler = (math.radians(x), 0, math.radians(side) if not i else 0)
    bpy.context.view_layer.update()
