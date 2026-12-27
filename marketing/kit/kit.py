"""3D watches and phones with the app on their screens. Sizes are in centimetres. Needs `pip install bpy`.

    import kit
    s = kit.studio(1920, 1080)
    w = kit.classic(screen='watch.png')
    w.rotation_euler = (0, 0, 0.4)
    kit.save('out.png')

Front faces -Y, up is +Z, so a device stands facing the camera.
"""
import math
import os
import bpy  # before bmesh, which it brings along
import bmesh
from mathutils import Matrix, Vector

TAU = 2 * math.pi


# ---------- materials

def rgb(h):
    h = h.lstrip('#')
    lin = lambda c: c / 12.92 if c <= .04045 else ((c + .055) / 1.055) ** 2.4
    return tuple(lin(int(h[i:i + 2], 16) / 255) for i in (0, 2, 4)) + (1,)


def mat(name, color, metal=0., rough=.5, coat=0., bump=None, emit=0., sheen=0.):
    m = bpy.data.materials.new(name)
    m.use_nodes = True
    b = m.node_tree.nodes['Principled BSDF']
    b.inputs['Base Color'].default_value = rgb(color)
    b.inputs['Metallic'].default_value = metal
    b.inputs['Roughness'].default_value = rough
    b.inputs['Coat Weight'].default_value = coat
    b.inputs['Coat Roughness'].default_value = .04
    b.inputs['Sheen Weight'].default_value = sheen
    if emit:
        b.inputs['Emission Color'].default_value = rgb(color)
        b.inputs['Emission Strength'].default_value = emit
    if bump:
        scale, strength = bump
        n, k = m.node_tree.nodes, m.node_tree.links
        noise, bp = n.new('ShaderNodeTexNoise'), n.new('ShaderNodeBump')
        co = n.new('ShaderNodeTexCoord')
        noise.inputs['Scale'].default_value = scale
        noise.inputs['Detail'].default_value = 4
        bp.inputs['Strength'].default_value = strength
        bp.inputs['Distance'].default_value = .01
        k.new(co.outputs['Object'], noise.inputs['Vector'])
        k.new(noise.outputs['Fac'], bp.inputs['Height'])
        k.new(bp.outputs['Normal'], b.inputs['Normal'])
    return m


def screen_mat(source, frames=0, start=1):
    """The app, shining by itself under glass. source: a picture, or the first one of a numbered row of [frames] pictures."""
    m = bpy.data.materials.new('screen')
    m.use_nodes = True
    n, k = m.node_tree.nodes, m.node_tree.links
    b = n['Principled BSDF']
    b.inputs['Base Color'].default_value = (0, 0, 0, 1)
    b.inputs['Roughness'].default_value = .5
    b.inputs['Specular IOR Level'].default_value = 0
    b.inputs['Coat Weight'].default_value = .4
    b.inputs['Coat Roughness'].default_value = .015
    t = n.new('ShaderNodeTexImage')
    t.image = bpy.data.images.load(source, check_existing=False)
    t.extension = 'EXTEND'
    if frames:
        t.image.source = 'SEQUENCE'
        t.image_user.frame_duration = frames
        t.image_user.frame_start = start
        t.image_user.use_auto_refresh = True
    k.new(t.outputs['Color'], b.inputs['Emission Color'])
    b.inputs['Emission Strength'].default_value = 1
    return m


# ---------- shapes

def mesh(name, verts, faces, material, smooth=True, parent=None):
    me = bpy.data.meshes.new(name)
    me.from_pydata(verts, [], faces)
    me.validate()
    bm = bmesh.new()
    bm.from_mesh(me)
    bmesh.ops.recalc_face_normals(bm, faces=bm.faces)
    bm.to_mesh(me)
    bm.free()
    o = bpy.data.objects.new(name, me)
    bpy.context.scene.collection.objects.link(o)
    me.materials.append(material)
    if smooth:
        me.shade_smooth()
        me.set_sharp_from_angle(angle=math.radians(38))
    o.parent = parent
    return o


def loft(name, rings, material, cap=True, parent=None, smooth=True):
    """Skin over closed rings of equally many points."""
    n = len(rings[0])
    v = [p for r in rings for p in r]
    f = [(i * n + j, i * n + (j + 1) % n, (i + 1) * n + (j + 1) % n, (i + 1) * n + j) for i in range(len(rings) - 1) for j in range(n)]
    if cap:
        f += [tuple(range(n)), tuple((len(rings) - 1) * n + j for j in range(n))]
    return mesh(name, v, f, material, smooth, parent)


def superellipse(rx, rz, e, n=192):
    out = []
    for i in range(n):
        a = i / n * TAU
        c, s = math.cos(a), math.sin(a)
        r = (abs(c / rx) ** e + abs(s / rz) ** e) ** (-1 / e)
        out.append((r * c, r * s))
    return out


def body(name, profile, material, e=2., n=192, parent=None, sx=1., sz=1., mod=None, cap=True):
    """profile: (radius, depth) from front (-Y) to back. e: 2 is round, 4 a cushion. mod: radius change by angle."""
    rings = []
    for r, y in profile:
        ring = []
        for i, (x, z) in enumerate(superellipse(1, 1, e, n)):
            q = r + (mod(i / n * TAU) if mod else 0)
            ring.append((x * q * sx, y, z * q * sz))
        rings.append(ring)
    return loft(name, rings, material, cap, parent)


def rounded(w, h, r, seg=20):
    """A rectangle with corners that ease in and out, like today's phones."""
    pts = []
    for cx, cz, a0 in ((w / 2 - r, h / 2 - r, 0), (-w / 2 + r, h / 2 - r, 1), (-w / 2 + r, -h / 2 + r, 2), (w / 2 - r, -h / 2 + r, 3)):
        for i in range(seg + 1):
            a = (a0 + i / seg) * math.pi / 2
            c, s = math.cos(a), math.sin(a)
            q = (abs(c) ** 2.35 + abs(s) ** 2.35) ** (-1 / 2.35)
            pts.append((cx + r * q * c, cz + r * q * s))
    return pts


def slab(name, w, h, r, y0, y1, edge, material, parent=None, at=(0, 0), steps=6):
    """A plate from y0 (front) to y1 (back) with softened edges."""
    rings = []
    d = y1 - y0
    prof = [(edge * (1 - math.sin(i / steps * math.pi / 2)), edge * (1 - math.cos(i / steps * math.pi / 2))) for i in range(steps + 1)]
    for inset, y in prof:
        rings.append([(x + at[0], y0 + y, z + at[1]) for x, z in rounded(w - 2 * inset, h - 2 * inset, max(.001, r - inset))])
    for inset, y in reversed(prof):
        rings.append([(x + at[0], y0 + d - y, z + at[1]) for x, z in rounded(w - 2 * inset, h - 2 * inset, max(.001, r - inset))])
    return loft(name, rings, material, True, parent)


def flat(name, outline, y, material, w, h, parent=None):
    """A flat face with the picture laid over its whole w x h."""
    o = mesh(name, [(x, y, z) for x, z in outline], [tuple(range(len(outline)))], material, False, parent)
    uv = o.data.uv_layers.new()
    for l in o.data.loops:
        x, _, z = o.data.vertices[l.vertex_index].co
        uv.data[l.index].uv = (x / w + .5, z / h + .5)
    if o.data.polygons[0].normal.y > 0:
        o.data.flip_normals()
    return o


def text(s, size, material, at, turn=0, parent=None, font=None, depth=.004):
    c = bpy.data.curves.new('text', 'FONT')
    c.body, c.size, c.align_x, c.align_y, c.extrude = s, size, 'CENTER', 'CENTER', depth
    if font:
        c.font = bpy.data.fonts.load(font, check_existing=True)
    c.materials.append(material)
    o = bpy.data.objects.new('text', c)
    bpy.context.scene.collection.objects.link(o)
    o.matrix_local = Matrix.Translation(at) @ Matrix.Rotation(turn, 4, 'Y') @ Matrix.Rotation(math.pi / 2, 4, 'X')
    o.parent = parent
    return o


def group(name):
    o = bpy.data.objects.new(name, None)
    bpy.context.scene.collection.objects.link(o)
    return o


# ---------- straps

def strap(parent, material, width, end, thick, z0, y0, reach=(2.5, 3.0), ridge=0., flare=0.):
    """One closed loop behind the watch, as if worn. It leaves the case at height z0 and depth y0, both above and below."""
    ry, rz = reach
    cy = y0 + ry * .93
    a0 = math.asin(min(.999, z0 / rz))
    n, m, rings = 120, 28, []
    for i in range(n + 1):
        t = i / n
        a = a0 + (TAU / 2 - a0) * 2 * t if t <= .5 else TAU / 2 + (TAU / 2 - a0) * (t - .5) * 2
        # a runs from just above the case, round the back, to just below it
        z, y = rz * math.sin(a), cy - ry * math.cos(a)
        f = min(1, min(t, 1 - t) / .22)
        f = f * f * (3 - 2 * f)
        w = width + (end - width) * f + flare * max(0, 1 - min(t, 1 - t) / .03) ** 2
        th = thick * (1 - .12 * f)
        nz, ny = math.sin(a) / rz, -math.cos(a) / ry
        ln = math.hypot(ny, nz)
        ny, nz = ny / ln, nz / ln
        ring = []
        for j in range(m):
            q = j / m * TAU
            c, s = math.cos(q), math.sin(q)
            u = math.copysign(abs(c) ** .32, c) * w / 2
            v = math.copysign(abs(s) ** .62, s) * th / 2
            if ridge and s > 0:
                v += ridge * max(0, 1 - (u / (w * .33)) ** 4)
            ring.append((u, y + ny * v, z + nz * v))
        rings.append(ring)
    return loft('strap', rings, material, True, parent)


def button(parent, material, angle, r, y, length, thick, out, accent=None):
    """A pill on the side of the case, at [angle] above (or below) three o'clock."""
    g = group('button')
    g.parent = parent
    p = []
    k = 8
    for i in range(k + 1):
        a = i / k * math.pi / 2
        p.append((out * math.sin(a) if i else 0, 1 - .28 * (1 - math.cos(a))))
    rings = []
    for x, s in [(-.12, 1)] + [(out - .05 + .05 * math.sin(a), 1 - .22 * (1 - math.cos(a))) for a in [i / k * math.pi / 2 for i in range(k + 1)]]:
        rings.append([(x, v, u) for u, v in rounded(length * (1 - (1 - s) * thick / length), thick * s, thick * s * .499, 10)])
    loft('pill', rings, material, True, g)
    if accent:
        loft('mark', [[(out + .001 + dx, v, u) for u, v in rounded(length * .72, thick * .32, thick * .15, 6)] for dx in (0, .004)], accent, True, g)
    g.location = (r * math.cos(angle), y, r * math.sin(angle))
    g.rotation_euler = (0, -angle, 0)
    return g


def dial(material, r, y, parent, name='display'):
    pts = [(r * math.cos(i / 256 * TAU), r * math.sin(i / 256 * TAU)) for i in range(256)]
    return flat(name, pts, y, material, 2 * r, 2 * r, parent)


# ---------- watches

METAL = {'silver': '#C9CCD1', 'graphite': '#4A4D52', 'black': '#17181A', 'gold': '#D8BE9A'}


def classic(screen, frames=0, start=1, metal='silver', band='#1B1D21', font=None):
    """Cushion case, a turning ring with teeth, 46 mm. Its ring is `w['ring']`: turn it round Y."""
    g = group('classic')
    steel = mat('steel', METAL[metal], 1, .24, bump=(180, .02))
    satin = mat('satin', METAL[metal], 1, .38, bump=(260, .05))
    black = mat('insert', '#0B0C0E', .2, .32, coat=.4)
    ink = mat('ink', '#C4C8CE', .3, .45)
    # The case: soft cushion, broad flat top, tucked in at the back.
    body('case', [(1.55, -.13), (2.10, -.13), (2.2, -.115), (2.26, -.07), (2.295, 0), (2.3, .08), (2.29, .2), (2.24, .32), (2.12, .42), (1.9, .48)], satin, e=3.6, n=256, parent=g)
    body('step', [(1.90, -.24), (1.98, -.22), (2.0, -.18), (2.0, -.05)], steel, n=256, parent=g)
    body('sensor', [(1.55, .46), (1.5, .52), (1.2, .58), (.6, .6)], mat('sensor', '#0A0A0C', 0, .1, coat=1), parent=g)
    ring = group('ring')
    ring.parent = g
    teeth = 90
    n = teeth * 12

    def tooth(a):
        k = (math.cos(a * teeth) + 1) / 2
        return -.034 * (k ** 2.2)
    rings = []
    for r, y, t in [(1.932, -.36, 0), (1.936, -.392, 0), (1.965, -.394, 0), (2.02, -.37, .5), (2.05, -.33, 1), (2.055, -.25, 1), (2.03, -.215, .8), (1.95, -.2, 0)]:
        rings.append([((r + tooth(a) * t) * math.cos(a), y, (r + tooth(a) * t) * math.sin(a)) for a in (i / n * TAU for i in range(n))])
    loft('teeth', rings, steel, False, ring)
    # The dark insert slopes down to the glass.
    body('insert', [(1.935, -.386), (1.92, -.392), (1.755, -.372), (1.735, -.355)], black, n=256, parent=ring, cap=False)
    slope = lambda r: -.392 + (1.92 - r) / (1.92 - 1.755) * .02 - .002
    for i in range(60):
        a = i / 60 * TAU
        if i % 5 == 0 and i:
            text(str(i), .105, ink, (1.838 * math.sin(a), slope(1.838), 1.838 * math.cos(a)), a, ring, font, .001)
            continue
        l, w = (.055, .011)
        if i == 0:
            v = [(-.05, 0, .05), (.05, 0, .05), (0, 0, -.05)]
            o = mesh('mark', [(x, 0, z) for x, _, z in v], [(0, 1, 2)], ink, False, ring)
        else:
            o = mesh('tick', [(-w, 0, -l), (w, 0, -l), (w, 0, l), (-w, 0, l)], [(0, 1, 2, 3)], ink, False, ring)
        o.location = (1.838 * math.sin(a), slope(1.838) - .001, 1.838 * math.cos(a))
        o.rotation_euler = (0, a, 0)
    body('rim', [(1.75, -.345), (1.745, -.352), (1.735, -.35), (1.73, -.33)], black, n=256, parent=g, cap=False)
    dial(mat('glass', '#030303', 0, .08, coat=1), 1.74, -.335, g, 'glass')
    dial(screen_mat(screen, frames, start), 1.68, -.3365, g)
    button(g, steel, .40, 2.43, .13, .66, .26, .15)
    button(g, steel, 0, 2.27, .13, .66, .28, .15, accent=mat('orange', '#E4572E', 0, .4))
    button(g, steel, -.40, 2.43, .13, .66, .26, .15)
    strap(g, mat('band', band, 0, .62, bump=(420, .12), sheen=.15), 2.34, 1.9, .3, 2.12, .2, reach=(2.62, 2.95), ridge=.05, flare=.12)
    return g


def slim(screen, frames=0, start=1, metal='graphite', band='#EC7F62', **_):
    """Thin and round with short lugs and two flat buttons, 44 mm. No dial."""
    g = group('slim')
    steel = mat('steel', METAL[metal], 1, .26, bump=(180, .02))
    satin = mat('satin', METAL[metal], 1, .4, bump=(260, .05))
    black = mat('insert', '#0B0C0E', .1, .12, coat=1)
    body('case', [(1.5, .42), (1.92, .40), (2.10, .30), (2.18, .16), (2.2, .0), (2.17, -.14), (2.08, -.25), (1.99, -.292), (1.95, -.296), (1.935, -.27)][::-1], satin, n=256, parent=g, cap=False)
    body('under', [(1.55, .40), (1.5, .47), (1.2, .53), (.6, .55)], mat('sensor', '#0A0A0C', 0, .1, coat=1), parent=g)
    body('edge', [(2.0, -.291), (1.985, -.304), (1.955, -.306), (1.94, -.296)], steel, n=256, parent=g, cap=False)
    body('rim', [(1.945, -.29), (1.9, -.300), (1.72, -.302), (1.7, -.29)], black, n=256, parent=g, cap=False)
    dial(mat('glass', '#030303', 0, .08, coat=1), 1.8, -.2985, g, 'glass')
    dial(screen_mat(screen, frames, start), 1.72, -.3025, g)
    for sz in (1, -1):  # a bridge between case and strap
        rings = []
        for i in range(9):
            t = i / 8
            w, z, y, th = 2.62 - .16 * t, 1.55 + .78 * t, -.02 + .26 * t * t, .40 - .08 * t
            rings.append([(x, y + v, sz * z) for x, v in rounded(w, th, th * .45, 8)])
        loft('bridge', rings, satin, True, g)
    button(g, steel, .42, 2.17, .03, .62, .2, .1)
    button(g, steel, -.42, 2.17, .03, .62, .2, .1)
    strap(g, mat('band', band, 0, .62, bump=(420, .12), sheen=.15), 2.26, 1.9, .28, 2.2, .26, reach=(2.55, 2.95), ridge=.04)
    return g


def pebble(screen, frames=0, start=1, metal='silver', band='#E9E4DA', **_):
    """A drop of glass on a round case, with a crown and one flat button, 45 mm. The crown is `crown`."""
    g = group('pebble')
    steel = mat('steel', METAL[metal], 1, .22, bump=(180, .02))
    satin = mat('satin', METAL[metal], 1, .34, bump=(260, .04))
    glass = mat('glass', '#030304', 0, .05, coat=1)
    body('case', [(2.235, -.02), (2.25, .04), (2.24, .16), (2.16, .32), (1.95, .46), (1.6, .54), (.8, .57)], satin, n=256, parent=g, cap=False)
    # The glass bends down to the case all around; its middle is nearly flat.
    dome = []
    for i in range(22):
        t = i / 21
        dome.append((1.66 + (2.235 - 1.66) * math.sin(t * math.pi / 2), -.44 + .42 * (1 - math.cos(t * math.pi / 2))))
    body('dome', dome, glass, n=256, parent=g, cap=False)
    dial(glass, 1.665, -.44, g, 'under')
    dial(screen_mat(screen, frames, start), 1.66, -.4425, g)
    c = group('crown')
    c.parent = g
    rings = []
    for x, r in ((-.1, .3), (.02, .3), (.05, .33), (.2, .33), (.24, .30), (.255, .2)):
        rings.append([(x, (r - (.012 if .04 < x < .21 and j % 4 < 2 else 0)) * math.cos(a), (r - (.012 if .04 < x < .21 and j % 4 < 2 else 0)) * math.sin(a)) for j, a in enumerate(k / 160 * TAU for k in range(160))])
    loft('knob', rings, steel, True, c)
    c.location = (2.23, .13, 0)
    button(g, steel, .5, 2.2, .14, .66, .2, .06)
    strap(g, mat('band', band, 0, .66, bump=(420, .1), sheen=.2), 2.3, 1.9, .3, 2.0, .2, reach=(2.6, 2.95), ridge=.05, flare=.1)
    return g


# ---------- phones

def phone(screen, frames=0, start=1, frame='#8E8B86', back='#3A3C40', w=7.16, h=None, aspect=2340 / 1080):
    """A flat phone with a thin dark edge and one camera hole."""
    g = group('phone')
    lip = .15
    sw = w - 2 * lip - .1
    sh = sw * aspect
    h = h or sh + 2 * lip + .1
    r = .98
    titan = mat('frame', frame, 1, .33, bump=(300, .04))
    slab('frame', w, h, r, -.39, .39, .09, titan, g, steps=8)
    slab('back', w - .12, h - .12, r - .06, .36, .41, .03, mat('back', back, .1, .42, coat=.15), g)
    slab('front', w - .10, h - .10, r - .05, -.412, -.36, .02, mat('front', '#020203', 0, .06, coat=1), g)
    flat('display', rounded(sw, sh, r - .05 - lip), -.4135, screen_mat(screen, frames, start), sw, sh, g)
    hole = mat('hole', '#010102', 0, .05, coat=1)
    lens = mat('lens', '#10182A', .4, .08, coat=1)
    z = sh / 2 - .34
    for r0, y, m in ((.17, -.4145, hole), (.075, -.4150, lens)):
        o = dial(m, r0, y, g, 'hole')
        o.location.z = z
    dark = mat('line', '#5D5B57', .2, .5)
    for sz in (1, -1):
        for sx in (1, -1):
            slab('line', .02, .06, .009, -.30, .30, .005, dark, g, at=(sx * (w / 2 - .003), sz * (h / 2 - 1.55)))
    for z0, l in ((2.6, 1.6), (.55, .95)):
        b = slab('key', .1, l, .045, -.13, .13, .04, titan, g, at=(w / 2 + .005, z0))
    return g


def flip(screen, frames=0, start=1, frame='#B9C4D6', back='#8FA3C4', w=7.2, aspect=2340 / 1080, fold=0.):
    """A phone that folds in the middle. The upper half is `top`: turn it round X to close it."""
    g = group('flip')
    lip = .16
    sw = w - 2 * lip - .08
    sh = sw * aspect
    h = sh + 2 * lip + .08
    r = .85
    metal, shell = mat('frame', frame, 1, .28, bump=(300, .03)), mat('back', back, .1, .3, coat=.6)
    front, shine = mat('front', '#020203', 0, .06, coat=1), screen_mat(screen, frames, start)
    top = group('top')
    top.parent = g
    dark = mat('line', '#3A3F4A', .6, .4)
    for sz, parent in ((1, top), (-1, g)):
        def half(outline, cut=.012):
            """The upper or lower half of an outline, cut straight at the hinge."""
            pts = [(x, z) for x, z in outline if z * sz > cut]
            xs = max(x for x, _ in pts)
            pts.sort(key=lambda p: math.atan2(p[1] * sz - cut, p[0]))
            return [(xs, sz * cut)] + pts + [(-xs, sz * cut)]
        steps = 6
        prof = [(.08 * (1 - math.sin(i / steps * math.pi / 2)), .08 * (1 - math.cos(i / steps * math.pi / 2))) for i in range(steps + 1)]
        y0, y1 = -.33, .33
        rings = [[(x, y0 + y, z) for x, z in half(rounded(w - 2 * q, h - 2 * q, r - q))] for q, y in prof]
        rings += [[(x, y1 - y, z) for x, z in half(rounded(w - 2 * q, h - 2 * q, r - q))] for q, y in reversed(prof)]
        loft('frame', rings, metal, True, parent)
        loft('back', [[(x, y, z) for x, z in half(rounded(w - .14, h - .14, r - .07), .2)] for y in (.3, .345)], shell, True, parent)
        loft('front', [[(x, y, z) for x, z in half(rounded(w - .06, h - .06, r - .03), .0)] for y in (-.30, -.345)], front, True, parent)
        flat('display', half(rounded(sw, sh, r - .03 - lip), 0), -.3465, shine, sw, sh, parent)
        loft('cap', [[(x + sx * (w / 2 - .02), y, z + sz * .3) for y, z in rounded(.62, .52, .1, 6)] for sx in (1,) for x in (-.02, .045)], dark, True, parent)
        loft('cap', [[(x - (w / 2 - .02), y, z + sz * .3) for y, z in rounded(.62, .52, .1, 6)] for x in (-.045, .02)], dark, True, parent)
    hole = mat('hole', '#010102', 0, .05, coat=1)
    lens = mat('lens', '#10182A', .4, .08, coat=1)
    for r0, y, m in ((.16, -.3475, hole), (.07, -.3480, lens)):
        o = dial(m, r0, y, top, 'hole')
        o.location.z = sh / 2 - .34
    for z0, l in ((4.6, 1.5), (2.6, .95)):
        slab('key', .1, l, .045, -.12, .12, .04, metal, top, at=(w / 2 + .005, z0))
    top.rotation_euler = (fold, 0, 0)
    return g


# ---------- the room

def look_at(o, p):
    o.rotation_euler = (Vector(p) - o.location).to_track_quat('-Z', 'Y').to_euler()


def softbox(at, to, size, power, color='#FFFFFF'):
    l = bpy.data.lights.new('softbox', 'AREA')
    l.shape, l.size, l.size_y, l.energy = 'RECTANGLE', size[0], size[1], power
    l.color = rgb(color)[:3]
    o = bpy.data.objects.new('softbox', l)
    bpy.context.scene.collection.objects.link(o)
    o.location = at
    look_at(o, to)
    o.visible_camera = False
    return o


def studio(w=1920, h=1080, back='#FFCA25', samples=64, lens=85, distance=45, clear=False):
    bpy.ops.wm.read_factory_settings(use_empty=True)
    s = bpy.context.scene
    s.render.engine = 'CYCLES'
    s.cycles.samples = samples
    s.cycles.use_adaptive_sampling = True
    s.cycles.adaptive_threshold = .03
    s.cycles.use_denoising = True
    s.cycles.max_bounces = 6
    s.cycles.caustics_reflective = s.cycles.caustics_refractive = False
    s.render.resolution_x, s.render.resolution_y = w, h
    s.render.film_transparent = clear
    s.render.image_settings.file_format = 'PNG'
    s.render.image_settings.color_mode = 'RGBA' if clear else 'RGB'
    s.view_settings.view_transform = 'Standard'
    s.world = bpy.data.worlds.new('room')
    s.world.use_nodes = True
    n, k = s.world.node_tree.nodes, s.world.node_tree.links
    # The camera sees a plain color; metal and glass see a room that is bright above and dark below.
    bg = n['Background']
    seen, path, mix = n.new('ShaderNodeBackground'), n.new('ShaderNodeLightPath'), n.new('ShaderNodeMixShader')
    co, sep, ramp = n.new('ShaderNodeTexCoord'), n.new('ShaderNodeSeparateXYZ'), n.new('ShaderNodeValToRGB')
    e = ramp.color_ramp.elements
    e[0].position, e[0].color = .30, (.03, .032, .036, 1)
    e[1].position, e[1].color = .95, (.95, .97, 1, 1)
    e.new(.48).color = (.16, .165, .18, 1)
    e.new(.56).color = (.42, .43, .45, 1)
    tilt = n.new('ShaderNodeMath')
    tilt.operation, tilt.inputs[1].default_value, tilt.inputs[2].default_value = 'MULTIPLY_ADD', .5, .5
    k.new(co.outputs['Generated'], sep.inputs[0])
    k.new(sep.outputs['Z'], tilt.inputs[0])
    k.new(tilt.outputs[0], ramp.inputs[0])
    k.new(ramp.outputs[0], bg.inputs[0])
    bg.inputs[1].default_value = .8
    seen.inputs[0].default_value = rgb(back)
    k.new(path.outputs['Is Camera Ray'], mix.inputs[0])
    k.new(bg.outputs[0], mix.inputs[1])
    k.new(seen.outputs[0], mix.inputs[2])
    k.new(mix.outputs[0], n['World Output'].inputs[0])
    c = bpy.data.objects.new('camera', bpy.data.cameras.new('camera'))
    s.collection.objects.link(c)
    c.data.lens = lens
    c.location = (0, -distance, 0)
    look_at(c, (0, 0, 0))
    s.camera = c
    softbox((-9, -9, 10), (0, 0, 0), (7, 9), 1300)
    softbox((12, -3, 4), (0, 0, 0), (3, 12), 700)
    softbox((-13, -1, 3), (0, 0, 0), (3, 12), 500)
    softbox((0, 0, 14), (0, 0, 0), (14, 4), 800)
    return s


def backdrop(color, floor=-4., behind=7., curve=5.):
    """A sheet of paper that runs up behind the devices, so they stand somewhere and cast a shadow."""
    line = [(-60, floor), (behind - curve, floor)]
    line += [(behind - curve + curve * math.sin(a), floor + curve * (1 - math.cos(a))) for a in [i / 24 * math.pi / 2 for i in range(1, 25)]] + [(behind, 60)]
    v = [(x, y, z) for y, z in line for x in (-80, 80)]
    o = mesh('backdrop', v, [(2 * i, 2 * i + 1, 2 * i + 3, 2 * i + 2) for i in range(len(line) - 1)], mat('paper', color, 0, .9))
    o.visible_glossy = False  # or metal and dark screens take on its color
    return o


def finger(skin='#D9A583', sleeve='#1B2028', pose='point'):
    """A right hand, see hand.py. pose=None leaves it at rest. The tip of the index finger touches (0, 0, 0) from the front, the hand is below and nearer to the viewer."""
    import hand
    g = group('finger')
    m = mat('skin', skin, 0, .5)
    n, k = m.node_tree.nodes, m.node_tree.links
    b = n['Principled BSDF']
    b.inputs['Subsurface Weight'].default_value = .15
    b.inputs['Subsurface Radius'].default_value = (.4, .15, .08)
    draw = not os.path.exists(hand.SKIN)
    a, o = hand.build(m, g, draw=draw)
    pic, tint, relief, bump = n.new('ShaderNodeTexImage'), n.new('ShaderNodeMix'), n.new('ShaderNodeTexImage'), n.new('ShaderNodeBump')
    pic.image, relief.image = bpy.data.images.load(hand.SKIN), bpy.data.images.load(hand.BUMP)
    relief.image.colorspace_settings.name = 'Non-Color'
    tint.data_type, tint.blend_type = 'RGBA', 'MULTIPLY'
    tint.inputs[0].default_value, tint.inputs[6].default_value = 1, [c * 1.25 for c in rgb(skin)[:3]] + [1]
    bump.inputs['Strength'].default_value, bump.inputs['Distance'].default_value = .6, .05
    k.new(pic.outputs['Color'], tint.inputs[7])
    k.new(tint.outputs[2], b.inputs['Base Color'])
    k.new(relief.outputs['Color'], bump.inputs['Height'])
    k.new(bump.outputs['Normal'], b.inputs['Normal'])
    cloth = mat('sleeve', sleeve, 0, .85, bump=(60, .2), sheen=.4)
    d = hand.data()
    along = Vector(d['head'][1].tolist()).normalized()  # from the wrist down the arm
    turn = Vector((0, 0, -1)).rotation_difference(along)
    rings = []
    for r, z in ((3.0, -1.15), (3.25, -1), (3.37, -1.25), (3.4, -3), (3.7, -11), (4.5, -26), (5, -46)):
        rings.append([tuple(turn @ Vector((r * 1.04 * math.cos(q), r * .84 * math.sin(q), z))) for q in (i / 64 * TAU for i in range(64))])
    loft('sleeve', rings, cloth, True, g)
    if pose:
        hand.pose(a, pose)
        lean = math.radians(-38)
        bone = a.pose.bones['finger2-3']
        tip = bone.matrix @ bone.bone.matrix_local.inverted() @ Vector(hand.pads(d)['finger2'])
        tip.rotate(Matrix.Rotation(lean, 3, 'X'))
        for c in (a, bpy.context.scene.objects['sleeve']):
            c.rotation_euler = (lean, 0, 0)
            c.location = -tip
    return g


def save(path, scale=100):
    s = bpy.context.scene
    s.render.resolution_percentage = scale
    s.render.filepath = path
    bpy.ops.render.render(write_still=True)
