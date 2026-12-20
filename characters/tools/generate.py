#!/usr/bin/env python3
"""Render the OpenComs starter cast into sprite sheets, headshots and icons.

Every character is drawn procedurally (no external art), so the cast is
original, reproducible and easy to tweak. Requires Pillow.

    python3 characters/tools/generate.py            # all characters
    python3 characters/tools/generate.py spark pip  # just these

Outputs per character (characters/<id>/):
    sprites.png   8 columns x 8 rows of 128x128 frames, one row per emotion
    headshot.png  192x192, character on its accent disc (round-screen ready)
    icon.png      96x96 white silhouette for Android notification small icons
"""
from __future__ import annotations

import math
import os
import sys
from dataclasses import dataclass, field
from typing import Callable

from PIL import Image, ImageChops, ImageDraw, ImageFilter

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)

FRAME = 128          # frame size in px (and the design coordinate space)
SS = 4               # supersampling factor
COLS = 8             # frames per row
EMOTIONS = ["idle", "listening", "thinking", "talking", "happy", "sad", "surprised", "focused"]
FPS = {"idle": 6, "listening": 8, "thinking": 8, "talking": 10, "happy": 10, "sad": 6, "surprised": 10, "focused": 8}

INK = (30, 27, 46, 255)        # eyes / mouth
WHITE = (255, 255, 255, 255)
TONGUE = (240, 110, 130, 255)
BLUSH = (255, 120, 140, 110)
TEAR = (110, 190, 255, 255)
FX = (255, 255, 255, 235)


def hexc(h: str, a: int = 255):
    h = h.lstrip("#")
    return (int(h[0:2], 16), int(h[2:4], 16), int(h[4:6], 16), a)


def mix(c1, c2, t):
    return tuple(int(c1[i] + (c2[i] - c1[i]) * t) for i in range(3)) + (c1[3],)


# --------------------------------------------------------------------------
# Pose: everything that changes per frame
# --------------------------------------------------------------------------
@dataclass
class Pose:
    dy: float = 0.0            # vertical offset (negative = up)
    dx: float = 0.0
    sx: float = 1.0            # squash / stretch
    sy: float = 1.0
    tilt: float = 0.0          # degrees, positive = counter-clockwise
    eye: str = "normal"        # normal|happy|sad|wide|focused|closed|blink|wink
    eye_open: float = 1.0
    look: tuple = (0.0, 0.0)   # pupil offset in px
    mouth: str = "smile"       # smile|open|o|flat|frown|grin|smirk|wobble
    mouth_open: float = 0.0
    brows: str = ""            # ""|sad|focused|surprised|raised|angry
    blush: bool = False
    fx: list = field(default_factory=list)   # (name, phase)
    t: float = 0.0             # 0..1 phase within the loop
    emotion: str = "idle"


def ease(t):
    return 0.5 - 0.5 * math.cos(2 * math.pi * t)


def pose_for(emotion: str, i: int, n: int = COLS) -> Pose:
    t = i / n
    s = math.sin(2 * math.pi * t)
    p = Pose(t=t, emotion=emotion)
    if emotion == "idle":
        p.sy = 1 + 0.025 * s
        p.sx = 1 - 0.02 * s
        p.dy = -1.5 * s
        p.look = [(0, 0), (0, 0), (2, 0), (2, 0), (0, 0), (0, 0), (-2, 0), (0, 0)][i]
        if i == 4:
            p.eye = "blink"
    elif emotion == "listening":
        p.tilt = 6 + 2 * s
        p.eye = "wide"
        p.eye_open = 0.95
        p.look = (-1.5, -1)
        p.mouth = "o"
        p.mouth_open = 0.25
        p.brows = "raised"
        p.dy = -1 * s
        p.fx = [("waves", t)]
    elif emotion == "thinking":
        p.tilt = -5
        p.look = (3, -3)
        p.mouth = "flat"
        p.brows = "raised_one"
        p.dy = -1.5 * math.sin(4 * math.pi * t) * 0.6
        p.fx = [("dots", t)]
    elif emotion == "talking":
        opens = [0.25, 0.9, 0.5, 1.0, 0.2, 0.75, 0.4, 0.85]
        p.mouth = "open"
        p.mouth_open = opens[i]
        p.sy = 1 + 0.03 * opens[i]
        p.sx = 1 - 0.02 * opens[i]
        p.dy = -1.5 * opens[i]
        p.look = (0, 0)
        if i == 6:
            p.eye = "blink"
    elif emotion == "happy":
        b = abs(math.sin(math.pi * t * 2))
        p.dy = -9 * b
        squash = 1 - b
        p.sy = 1 - 0.08 * squash + 0.05 * b
        p.sx = 1 + 0.08 * squash - 0.03 * b
        p.eye = "happy"
        p.mouth = "grin"
        p.mouth_open = 0.8
        p.blush = True
        p.fx = [("sparkles", t)]
    elif emotion == "sad":
        p.sy = 0.95 + 0.01 * s
        p.sx = 1.04
        p.dy = 3 + 0.8 * s
        p.eye = "sad"
        p.look = (0, 2)
        p.mouth = "frown"
        p.brows = "sad"
        p.fx = [("tear", t)]
    elif emotion == "surprised":
        jump = [0, 1, 0.75, 0.45, 0.25, 0.1, 0.05, 0][i]
        p.dy = -8 * jump
        p.sy = 1 + 0.1 * jump
        p.sx = 1 - 0.07 * jump
        p.dx = [0, 0, 1.5, -1.5, 1, -1, 0.5, 0][i]
        p.eye = "wide"
        p.mouth = "o"
        p.mouth_open = 0.8
        p.brows = "surprised"
        p.fx = [("bang", t)]
    elif emotion == "focused":
        p.eye = "focused"
        p.look = (0, 1.5)
        p.mouth = "flat"
        p.brows = "focused"
        p.dy = 0.6 * s
        p.sy = 1 - 0.01 * s
        p.fx = [("spinner", t), ("sweat", t)]
    return p


# --------------------------------------------------------------------------
# Character design
# --------------------------------------------------------------------------
@dataclass
class Design:
    id: str
    base: str
    shade: str
    accent: str
    shape: str = "round"         # round|squircle|pebble|wide
    w: float = 40                # half width
    h: float = 36                # half height
    cy: float = 72               # body centre y
    eye_dx: float = 13
    eye_dy: float = -4
    eye_scale: float = 1.15
    mouth_dy: float = 11
    always_blush: bool = False
    back: Callable | None = None     # draws behind body
    front: Callable | None = None    # draws over body, before face
    top: Callable | None = None      # draws over face
    eyes_on_stalks: bool = False
    idle_mouth: str = "smile"


class Ctx:
    """Drawing helpers in design coordinates, scaled for supersampling."""

    def __init__(self, size: int):
        self.k = size * SS / FRAME
        self.img = Image.new("RGBA", (size * SS, size * SS), (0, 0, 0, 0))
        self.d = ImageDraw.Draw(self.img)

    def s(self, v):
        return v * self.k

    def pts(self, pts):
        return [(x * self.k, y * self.k) for x, y in pts]

    def _paint(self, fill, d, fn):
        """Opaque shapes draw straight in; translucent ones are composited."""
        if d is not None or len(fill) < 4 or fill[3] == 255:
            fn(d or self.d)
            return
        layer = Image.new("RGBA", self.img.size, (0, 0, 0, 0))
        fn(ImageDraw.Draw(layer))
        self.img = Image.alpha_composite(self.img, layer)
        self.d = ImageDraw.Draw(self.img)

    def ellipse(self, cx, cy, rx, ry, fill, d=None):
        box = [self.s(cx - rx), self.s(cy - ry), self.s(cx + rx), self.s(cy + ry)]
        self._paint(fill, d, lambda dd: dd.ellipse(box, fill=fill))

    def line(self, pts, fill, width, d=None):
        def fn(dd):
            dd.line(self.pts(pts), fill=fill, width=max(1, int(self.s(width))), joint="curve")
            r = width / 2
            for x, y in (pts[0], pts[-1]):
                dd.ellipse([self.s(x - r), self.s(y - r), self.s(x + r), self.s(y + r)], fill=fill)
        self._paint(fill, d, fn)

    def poly(self, pts, fill, d=None):
        self._paint(fill, d, lambda dd: dd.polygon(self.pts(pts), fill=fill))

    def arc(self, cx, cy, rx, ry, a0, a1, fill, width, d=None, steps=24):
        pts = [(cx + rx * math.cos(math.radians(a0 + (a1 - a0) * j / steps)),
                cy + ry * math.sin(math.radians(a0 + (a1 - a0) * j / steps))) for j in range(steps + 1)]
        self.line(pts, fill, width, d)


def shape_points(design: Design, cx, cy, w, h, n=120):
    pts = []
    for j in range(n):
        a = 2 * math.pi * j / n
        ca, sa = math.cos(a), math.sin(a)
        if design.shape == "squircle":
            e = 2 / 3.2
            x = w * math.copysign(abs(ca) ** e, ca)
            y = h * math.copysign(abs(sa) ** e, sa)
        elif design.shape == "pebble":
            # wider at the bottom, softly domed on top
            x = w * ca * (1 + 0.10 * sa)
            y = h * sa
        elif design.shape == "wide":
            e = 2 / 2.4
            x = w * math.copysign(abs(ca) ** e, ca)
            y = h * math.copysign(abs(sa) ** e, sa) * (0.92 if sa < 0 else 1)
        else:
            x, y = w * ca, h * sa
        pts.append((cx + x, cy + y))
    return pts


# --------------------------------------------------------------------------
# Face
# --------------------------------------------------------------------------
def draw_eye(c: Ctx, x, y, p: Pose, sc: float, side: int, base):
    lx, ly = p.look
    x += lx * sc
    y += ly * sc
    kind = p.eye
    if kind == "wink" and side > 0:
        kind = "happy"
    rx, ry = 5.2 * sc, 7.2 * sc * p.eye_open
    if kind in ("normal", "sad", "focused", "wink"):
        c.ellipse(x, y, rx, ry, INK)
        if kind == "focused":
            c.poly([(x - rx - 2, y - ry - 2), (x + rx + 2, y - ry - 2), (x + rx + 2, y - ry * 0.05 + side * 0),
                    (x - rx - 2, y - ry * 0.05)], base)
            c.ellipse(x + 1.6 * sc, y + 1.8 * sc, 1.4 * sc, 1.4 * sc, WHITE)
        else:
            c.ellipse(x + 1.7 * sc, y - 2.6 * sc, 1.9 * sc, 1.9 * sc, WHITE)
            c.ellipse(x - 1.6 * sc, y + 2.6 * sc, 0.9 * sc, 0.9 * sc, WHITE)
        if kind == "sad":
            # droopy outer lid
            o = -side
            c.poly([(x + o * (rx + 2), y - ry - 2), (x - o * (rx + 2), y - ry - 2), (x + o * (rx + 2), y - ry * 0.15)], base)
    elif kind == "wide":
        c.ellipse(x, y, rx * 1.15, ry * 1.2, INK)
        c.ellipse(x + 2 * sc, y - 3.2 * sc, 2.4 * sc, 2.4 * sc, WHITE)
        c.ellipse(x - 1.8 * sc, y + 3.0 * sc, 1.1 * sc, 1.1 * sc, WHITE)
    elif kind == "happy":
        c.arc(x, y + 2.5 * sc, 5 * sc, 5 * sc, 200, 340, INK, 2.8 * sc)
    elif kind in ("closed", "blink"):
        c.arc(x, y - 1 * sc, 5 * sc, 3.5 * sc, 20, 160, INK, 2.6 * sc)


def draw_brows(c: Ctx, x, y, p: Pose, sc: float, side: int):
    if not p.brows:
        return
    by = y - 11 * sc
    w = 4.5 * sc
    inner = -side  # direction towards the face centre
    if p.brows == "sad":
        a, b = (x - inner * w, by + 1.5), (x + inner * w, by - 2.5)
    elif p.brows == "focused":
        a, b = (x - inner * w, by - 1), (x + inner * w, by + 2.5)
    elif p.brows == "surprised":
        a, b = (x - w, by - 4), (x + w, by - 4)
    elif p.brows == "raised":
        a, b = (x - w, by - 2), (x + w, by - 2.5)
    elif p.brows == "raised_one":
        if side > 0:
            a, b = (x - w, by - 4.5), (x + w, by - 3)
        else:
            a, b = (x - w, by + 0.5), (x + w, by + 0.5)
    else:
        return
    c.line([a, b], INK, 2.2 * sc)


def draw_mouth(c: Ctx, x, y, p: Pose, sc: float, base, idle_mouth: str):
    m = p.mouth
    if m == "smile" and idle_mouth != "smile":
        m = idle_mouth
    if m == "smile":
        c.arc(x, y - 3 * sc, 5.5 * sc, 4.5 * sc, 25, 155, INK, 2.6 * sc)
    elif m == "smirk":
        pts = []
        for j in range(17):
            a = math.radians(30 + 120 * j / 16)
            px = x + 1 + 6 * sc * math.cos(a)
            pts.append((px, y - 3 * sc + 4.2 * sc * math.sin(a) + (px - x) * 0.28))
        c.line(pts, INK, 2.6 * sc)
    elif m == "flat":
        c.line([(x - 4 * sc, y), (x + 4 * sc, y)], INK, 2.6 * sc)
    elif m == "frown":
        c.arc(x, y + 4 * sc, 5 * sc, 4 * sc, 205, 335, INK, 2.6 * sc)
    elif m == "o":
        r = (2.2 + 2.2 * p.mouth_open) * sc
        c.ellipse(x, y + 1 * sc, r * 0.85, r, INK)
    elif m == "open":
        ry = (1.5 + 5 * p.mouth_open) * sc
        rx = (4.6 + 0.6 * p.mouth_open) * sc
        c.ellipse(x, y + ry * 0.5, rx, ry, INK)
        if p.mouth_open > 0.45:
            c.ellipse(x, y + ry * 1.05, rx * 0.6, ry * 0.45, TONGUE)
    elif m == "grin":
        rx, ry = 7 * sc, 6.5 * sc
        top = y - 1.5 * sc
        pts = [(x - rx, top)] + [(x + rx * math.cos(math.radians(a)), top + ry * math.sin(math.radians(a)))
                                 for a in range(180, -1, -10)][::-1] + [(x + rx, top)]
        pts = [(x - rx, top)] + [(x - rx * math.cos(math.radians(a)), top + ry * math.sin(math.radians(a))) for a in range(0, 181, 10)]
        c.poly(pts, INK)
        c.ellipse(x, top + ry * 0.72, rx * 0.55, ry * 0.3, TONGUE)


# --------------------------------------------------------------------------
# Effects
# --------------------------------------------------------------------------
def draw_fx(c: Ctx, name, t, cx, cy, d: Design, accent):
    top = cy - d.h
    if name == "dots":
        for j in range(3):
            ph = (t + j / 3) % 1
            a = int(255 * min(1, 3 * (1 - ph)) * min(1, ph * 5))
            r = 2.5 + j * 1.3
            c.ellipse(cx + d.w * 0.7 + j * 7, top - 2 - j * 7 - ph * 2, r, r, (255, 255, 255, a))
    elif name == "waves":
        for j in range(3):
            ph = (t + j / 3) % 1
            a = int(230 * (1 - ph))
            r = 6 + ph * 14
            c.arc(cx - d.w - 2, cy - 2, r, r * 1.1, 140, 220, (255, 255, 255, a), 2.4)
    elif name == "sparkles":
        spots = [(cx - d.w - 7, cy - 4), (cx + d.w + 8, top + 4), (cx - d.w * 0.55, top - 9)]
        for j, (sx, sy) in enumerate(spots):
            ph = (t * 2 + j / 3) % 1
            sz = 6.5 * math.sin(math.pi * ph)
            star(c, sx, sy, sz, accent if j == 1 else FX)
    elif name == "tear":
        ex = cx - d.eye_dx * d.eye_scale + 2
        ey = cy + d.eye_dy + 5
        ph = t
        ty = ey + ph * 26
        a = int(255 * (1 - ph ** 3))
        col = TEAR[:3] + (a,)
        c.ellipse(ex, ty, 2.2, 2.8, col)
        c.poly([(ex - 2.0, ty - 0.8), (ex + 2.0, ty - 0.8), (ex, ty - 5)], col)
    elif name == "bang":
        a = 255 if t < 0.75 else int(255 * (1 - (t - 0.75) * 4))
        col = (255, 255, 255, a)
        x, y = cx + d.w + 6, top - 4
        c.poly([(x - 2.5, y - 10), (x + 2.5, y - 10), (x + 1.2, y + 2), (x - 1.2, y + 2)], col)
        c.ellipse(x, y + 6, 2, 2, col)
        for k, ang in enumerate((-150, -115, -65, -30)):
            r0, r1 = d.w + 4, d.w + 10
            if t < 0.5:
                aa = math.radians(ang)
                c.line([(cx + r0 * math.cos(aa), cy - 6 + r0 * math.sin(aa) * 0.9),
                        (cx + r1 * math.cos(aa), cy - 6 + r1 * math.sin(aa) * 0.9)], col, 2)
    elif name == "spinner":
        x, y, r = cx + d.w + 4, top - 2, 6
        for j in range(8):
            ang = 2 * math.pi * (j / 8 + t)
            a = int(60 + 195 * (j / 7))
            col = accent[:3] + (a,)
            c.ellipse(x + r * math.cos(ang), y + r * math.sin(ang), 1.5, 1.5, col)
    elif name == "sweat":
        x = cx - d.w * 0.78
        y = cy - d.h * 0.55 + 2 * math.sin(2 * math.pi * t)
        col = (170, 220, 255, 230)
        c.ellipse(x, y, 2.4, 3.0, col)
        c.poly([(x - 2.2, y - 1), (x + 2.2, y - 1), (x, y - 6)], col)


def star(c: Ctx, x, y, r, col):
    if r <= 0.2:
        return
    pts = []
    for j in range(8):
        ang = math.pi / 4 * j - math.pi / 2
        rr = r if j % 2 == 0 else r * 0.35
        pts.append((x + rr * math.cos(ang), y + rr * math.sin(ang)))
    c.poly(pts, col)


# --------------------------------------------------------------------------
# Render one frame
# --------------------------------------------------------------------------
def render(d: Design, p: Pose, size: int = FRAME) -> Image.Image:
    c = Ctx(size)
    base, shade, accent = hexc(d.base), hexc(d.shade), hexc(d.accent)
    cx = 64 + p.dx
    cy = d.cy + p.dy + d.h * (1 - p.sy)       # keep feet planted while squashing
    w, h = d.w * p.sx, d.h * p.sy
    geo = dict(cx=cx, cy=cy, w=w, h=h, base=base, shade=shade, accent=accent)

    if d.back:
        d.back(c, p, geo)

    # body with soft bottom-right shading and a top-left highlight
    mask = Image.new("L", c.img.size, 0)
    md = ImageDraw.Draw(mask)
    md.polygon(c.pts(shape_points(d, cx, cy, w, h)), fill=255)
    inner = Image.new("L", c.img.size, 0)
    ImageDraw.Draw(inner).polygon(c.pts(shape_points(d, cx - 3, cy - 4, w * 0.97, h * 0.93)), fill=255)
    inner = inner.filter(ImageFilter.GaussianBlur(c.s(1.5)))
    inner = ImageChops.multiply(inner, mask)
    body = Image.new("RGBA", c.img.size, shade)
    body.putalpha(mask)
    lit = Image.new("RGBA", c.img.size, base)
    lit.putalpha(inner)
    body = Image.alpha_composite(body, lit)
    hl = Image.new("RGBA", c.img.size, (0, 0, 0, 0))
    Ctx_h = ImageDraw.Draw(hl)
    Ctx_h.ellipse([c.s(cx - w * 0.62), c.s(cy - h * 0.82), c.s(cx - w * 0.22), c.s(cy - h * 0.52)],
                  fill=(255, 255, 255, 95))
    hl = hl.filter(ImageFilter.GaussianBlur(c.s(2)))
    hl.putalpha(ImageChops.multiply(hl.getchannel("A"), mask))
    body = Image.alpha_composite(body, hl)
    c.img = Image.alpha_composite(c.img, body)
    c.d = ImageDraw.Draw(c.img)

    if d.front:
        d.front(c, p, geo)

    # face
    sc = d.eye_scale
    ey = cy + d.eye_dy * p.sy
    if d.eyes_on_stalks:
        ey = cy - h - 8
    for side in (-1, 1):
        ex = cx + side * d.eye_dx * sc
        if d.eyes_on_stalks:
            c.line([(cx + side * d.eye_dx * 0.7, cy - h + 6), (ex, ey)], shade, 4)
            c.ellipse(ex, ey, 8.5, 8.5, base)
            c.ellipse(ex - 2.5, ey - 3, 2.2, 1.6, (255, 255, 255, 90))
        draw_eye(c, ex, ey, p, sc * (0.82 if d.eyes_on_stalks else 1), side, base)
        draw_brows(c, ex, ey, p, sc * (0.82 if d.eyes_on_stalks else 1), side)
    face_y = cy + (d.eye_dy if not d.eyes_on_stalks else -8) * p.sy
    if p.blush or d.always_blush:
        for side in (-1, 1):
            c.ellipse(cx + side * (d.eye_dx * sc + 6), face_y + 8, 5, 3, BLUSH)
    draw_mouth(c, cx, cy + d.mouth_dy * p.sy + (d.eye_dy + 4 if d.eyes_on_stalks else 0), p, sc, base, d.idle_mouth)

    if d.top:
        d.top(c, p, geo)

    img = c.img
    if p.tilt:
        img = img.rotate(p.tilt, resample=Image.BICUBIC, center=(c.s(cx), c.s(cy + h)))
    fxc = Ctx(size)
    for name, ph in p.fx:
        draw_fx(fxc, name, ph, cx, cy, d, accent)
    img = Image.alpha_composite(img, fxc.img)
    return img.resize((size, size), Image.LANCZOS)


# --------------------------------------------------------------------------
# Accessories (each character's signature details)
# --------------------------------------------------------------------------
def pip_top(c: Ctx, p: Pose, g):
    # a single curl of hair that bounces
    cx, top = g["cx"], g["cy"] - g["h"]
    sway = 3 * math.sin(2 * math.pi * p.t) if p.emotion in ("idle", "happy", "talking") else 0
    if p.emotion == "sad":
        sway = -4
    c.arc(cx + 6 + sway, top + 1, 7, 10, 180, 290, g["shade"], 3.4)
    c.arc(cx + 2 + sway * 1.3, top - 8.5, 3.5, 3, 290, 420, g["shade"], 3.0)


def sage_back(c: Ctx, p: Pose, g):
    cx, top = g["cx"], g["cy"] - g["h"]
    sway = {"idle": 6, "happy": 12, "talking": 5, "listening": 3}.get(p.emotion, 2) * math.sin(2 * math.pi * p.t)
    droop = 10 if p.emotion == "sad" else 0
    leaf = hexc("#7BC47F")
    leaf_d = hexc("#5BA562")
    stem_top = (cx + sway * 0.35, top - 12 + droop * 0.4)
    c.line([(cx, top + 4), stem_top], leaf_d, 2.6)
    for side, col in ((-1, leaf_d), (1, leaf)):
        a = math.radians(-90 + side * (55 + droop * 3) + sway * 1.5)
        lx = stem_top[0] + 9 * math.cos(a)
        ly = stem_top[1] + 9 * math.sin(a) + 2
        mx, my = (stem_top[0] + lx) / 2, (stem_top[1] + ly) / 2
        nx, ny = -(ly - stem_top[1]) * 0.35, (lx - stem_top[0]) * 0.35
        c.poly([stem_top, (mx + nx, my + ny), (lx, ly), (mx - nx, my - ny)], col)


def spark_back(c: Ctx, p: Pose, g):
    cx, top = g["cx"], g["cy"] - g["h"]
    sway = 2.5 * math.sin(2 * math.pi * p.t) + (6 if p.emotion == "listening" else 0)
    tipx, tipy = cx + 6 + sway, top - 16 + (6 if p.emotion == "sad" else 0)
    c.line([(cx + 2, top + 6), (cx + 4 + sway * 0.4, top - 6), (tipx, tipy)], g["shade"], 2.6)
    glow = {"happy": 1.4, "surprised": 1.5, "thinking": 1.1 + 0.4 * math.sin(4 * math.pi * p.t),
            "focused": 1.2, "sad": 0.6}.get(p.emotion, 1.0 + 0.15 * math.sin(2 * math.pi * p.t))
    c.ellipse(tipx, tipy, 6 * glow, 6 * glow, g["accent"][:3] + (60,))
    star(c, tipx, tipy, 6 * glow, hexc("#FFF6B0"))


def jinx_back(c: Ctx, p: Pose, g):
    cx, cy, w, h = g["cx"], g["cy"], g["w"], g["h"]
    perk = {"listening": -6, "surprised": -7, "happy": -3, "sad": 9, "focused": -2}.get(p.emotion, 0)
    twitch = 3 if (p.emotion == "idle" and 5 <= round(p.t * 8) <= 6) else 0
    for side in (-1, 1):
        bx = cx + side * w * 0.55
        by = cy - h * 0.7
        tip = (cx + side * (w * 0.78 + (perk if perk > 0 else 0) * 0.8),
               cy - h - 16 - (perk if perk < 0 else -perk * 0.6) * (-1 if perk < 0 else 1) * -1 + (twitch if side > 0 else 0))
        if perk < 0:
            tip = (tip[0], cy - h - 16 + perk)
        elif perk > 0:
            tip = (cx + side * (w + 3), cy - h - 3)
        c.poly([(bx - side * 13, by + 4), tip, (bx + side * 9, by + 8)], g["shade"])
        inner_tip = (tip[0] * 0.75 + bx * 0.25, tip[1] * 0.75 + by * 0.25 + 2)
        c.poly([(bx - side * 7, by + 4), inner_tip, (bx + side * 4, by + 6)], hexc("#FF8FD8"))
    # tail flick
    sway = 5 * math.sin(2 * math.pi * p.t)
    tail = [(cx + w * 0.7, cy + h * 0.6), (cx + w + 6, cy + h * 0.3), (cx + w + 10 + sway * 0.4, cy - 4),
            (cx + w + 6 + sway, cy - 14)]
    c.line(tail, g["shade"], 4.5)
    star(c, tail[-1][0], tail[-1][1] - 2, 4, g["accent"])


def atlas_back(c: Ctx, p: Pose, g):
    _orbit(c, p, g, behind=True)


def atlas_top(c: Ctx, p: Pose, g):
    _orbit(c, p, g, behind=False)
    # explorer's scarf knot
    cx, cy, h = g["cx"], g["cy"], g["h"]


def _orbit(c: Ctx, p: Pose, g, behind: bool):
    cx, cy, w, h = g["cx"], g["cy"], g["w"], g["h"]
    rx, ry = w + 12, 9
    oy = cy + 4
    speed = {"happy": 2, "focused": 2, "thinking": 1, "sad": 0.5}.get(p.emotion, 1)
    ring = g["accent"][:3] + (130,)
    a0, a1 = (180, 360) if behind else (0, 180)
    c.arc(cx, oy, rx, ry, a0, a1, ring, 1.6)
    for k, off in enumerate((0.0, 0.5)):
        ang = 2 * math.pi * ((p.t * speed + off) % 1)
        mx, my = cx + rx * math.cos(ang), oy + ry * math.sin(ang)
        is_behind = math.sin(ang) < 0
        if is_behind == behind:
            r = 4.2 if k == 0 else 3
            col = hexc("#FFFFFF") if k == 0 else g["accent"]
            c.ellipse(mx, my, r, r, col)


def pinch_back(c: Ctx, p: Pose, g):
    cx, cy, w, h = g["cx"], g["cy"], g["w"], g["h"]
    # little legs
    for side in (-1, 1):
        for k in range(2):
            x0 = cx + side * (w * 0.45 + k * 8)
            c.line([(x0, cy + h * 0.6), (x0 + side * 6, cy + h + 4)], g["shade"], 3)


def pinch_front(c: Ctx, p: Pose, g):
    cx, cy, w, h = g["cx"], g["cy"], g["w"], g["h"]
    raise_ = {"happy": 14, "surprised": 18, "listening": 4, "talking": 5, "sad": -8, "focused": 2}.get(p.emotion, 0)
    raise_ += 3 * math.sin(2 * math.pi * p.t)
    snap_open = {"happy": 0.5 + 0.5 * math.sin(4 * math.pi * p.t), "talking": 0.5 + 0.5 * math.sin(2 * math.pi * p.t * 2),
                 "surprised": 1, "focused": 0.3 + 0.3 * math.sin(4 * math.pi * p.t)}.get(p.emotion, 0.35)
    for side in (-1, 1):
        sx, sy = cx + side * (w - 4), cy + 2
        ex, ey = cx + side * (w + 10), cy - 8 - raise_
        c.line([(sx, sy), (cx + side * (w + 8), cy - 2 - raise_ * 0.4), (ex, ey)], g["shade"], 5)
        # claw: two thick pincers in a V
        ang = -90 + side * 12
        gap = 14 + 30 * snap_open
        for k, delta in enumerate((-gap / 2, gap / 2)):
            a = math.radians(ang + delta)
            bend = math.radians(ang + delta * 0.3)
            mid = (ex + 7 * math.cos(a), ey + 7 * math.sin(a))
            tip = (mid[0] + 5 * math.cos(bend), mid[1] + 5 * math.sin(bend))
            c.line([(ex, ey), mid, tip], g["base"], 6.5 if k == (0 if side < 0 else 1) else 5)
        c.ellipse(ex, ey, 6.5, 6.5, g["base"])
        c.ellipse(ex - 2, ey - 2, 2, 1.4, (255, 255, 255, 90))


DESIGNS = {
    "pip": Design("pip", base="#F4EEE4", shade="#CFC3B4", accent="#7DD3FC", shape="round", w=38, h=36,
                  always_blush=True, top=pip_top),
    "sage": Design("sage", base="#E39A6E", shade="#B86B45", accent="#F2C9A0", shape="pebble", w=40, h=35, cy=76,
                   eye_dx=12.5, back=sage_back, idle_mouth="smile"),
    "spark": Design("spark", base="#4FD1C5", shade="#2C9F95", accent="#FFE66D", shape="squircle", w=37, h=34, cy=75,
                    back=spark_back),
    "jinx": Design("jinx", base="#9B6BFF", shade="#6C42D1", accent="#FF8FD8", shape="round", w=37, h=34, cy=76,
                   back=jinx_back, idle_mouth="smirk"),
    "atlas": Design("atlas", base="#F6C453", shade="#CC9530", accent="#7FB2FF", shape="round", w=34, h=33, cy=72,
                    back=atlas_back, top=atlas_top),
    "pinch": Design("pinch", base="#FF6F61", shade="#CC4538", accent="#FFD3A8", shape="wide", w=34, h=25, cy=82,
                    eye_dx=10, eyes_on_stalks=True, mouth_dy=3, back=pinch_back, front=pinch_front),
}


# --------------------------------------------------------------------------
# Export
# --------------------------------------------------------------------------
def build(cid: str):
    d = DESIGNS[cid]
    out = os.path.join(ROOT, cid)
    os.makedirs(out, exist_ok=True)
    sheet = Image.new("RGBA", (FRAME * COLS, FRAME * len(EMOTIONS)), (0, 0, 0, 0))
    for r, emo in enumerate(EMOTIONS):
        for i in range(COLS):
            sheet.paste(render(d, pose_for(emo, i)), (i * FRAME, r * FRAME))
    save_png(sheet, os.path.join(out, "sprites.png"))

    # headshot: idle frame on the accent disc, sized for round screens
    hs = 192
    disc = Image.new("RGBA", (hs * SS, hs * SS), (0, 0, 0, 0))
    ImageDraw.Draw(disc).ellipse([0, 0, hs * SS - 1, hs * SS - 1], fill=hexc(d.accent, 255))
    disc = disc.resize((hs, hs), Image.LANCZOS)
    face = render(d, pose_for("idle", 0), size=hs)
    face = face.resize((int(hs * 0.92), int(hs * 0.92)), Image.LANCZOS)
    disc.alpha_composite(face, ((hs - face.width) // 2, (hs - face.height) // 2 + 4))
    save_png(disc, os.path.join(out, "headshot.png"))

    # notification icon: white silhouette with the eyes punched out
    big = render(d, pose_for("idle", 0), size=192)
    px = big.load()
    sil = Image.new("RGBA", big.size, (0, 0, 0, 0))
    sp = sil.load()
    for y in range(big.height):
        for x in range(big.width):
            r, g, b, a = px[x, y]
            dark = abs(r - INK[0]) + abs(g - INK[1]) + abs(b - INK[2]) < 60
            if a > 40 and not dark:
                sp[x, y] = (255, 255, 255, a)
    sil = sil.resize((96, 96), Image.LANCZOS)
    save_png(sil, os.path.join(out, "icon.png"))
    print(f"built {cid}")


def save_png(img: Image.Image, path: str):
    img.save(path, optimize=True)


if __name__ == "__main__":
    ids = sys.argv[1:] or list(DESIGNS)
    for cid in ids:
        build(cid)
