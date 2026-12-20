#!/usr/bin/env python3
"""Render agent badges: each AI appears under its own name, in its colours.

No vendor logos are used. Each badge is a colour disc with the product name set
in Inter, plus animated state effects (rings, dots, waveform...). Product names
are used only to identify the service the user connected (nominative use).
Requires Pillow.

    python3 characters/tools/generate.py            # all agents
    python3 characters/tools/generate.py claude     # just these

Outputs per agent (characters/<id>/):
    sprites.png   8 columns x 8 rows of 128x128 frames, one row per state
    headshot.png  192x192 round badge
    icon.png      96x96 white disc with the initial cut out (notification small icon)
"""
from __future__ import annotations

import math
import os
import sys
from dataclasses import dataclass

from PIL import Image, ImageDraw, ImageFilter, ImageFont

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
FONT_BOLD = "/usr/share/fonts/opentype/inter/Inter-Bold.otf"

FRAME = 128
SS = 4
COLS = 8
EMOTIONS = ["idle", "listening", "thinking", "talking", "happy", "sad", "surprised", "focused"]
R = 44            # badge radius in a 128 frame, leaves room for rim effects
WHITE = (255, 255, 255, 255)
ALERT = (255, 92, 92, 255)


def hexc(h: str, a: int = 255):
    h = h.lstrip("#")
    return (int(h[0:2], 16), int(h[2:4], 16), int(h[4:6], 16), a)


@dataclass
class Badge:
    id: str
    name: str
    colors: tuple              # one colour, or two for a diagonal gradient
    text: str = "#FFFFFF"
    ring: str | None = None    # outline for dark badges so they read on black screens
    label: str | None = None   # text on the badge if different from name


BADGES = {
    "claude": Badge("claude", "Claude", ("#D97757",)),
    "chatgpt": Badge("chatgpt", "ChatGPT", ("#10A37F",)),
    "codex": Badge("codex", "Codex", ("#2E3440",), ring="#8C96A8"),
    "gemini": Badge("gemini", "Gemini", ("#4285F4", "#A66CFF")),
    "grok": Badge("grok", "Grok", ("#1C1C1E",), ring="#E5E5EA"),
    "openrouter": Badge("openrouter", "OpenRouter", ("#6467F2",)),
    "openclaw": Badge("openclaw", "OpenClaw", ("#E5484D",)),
    "hermes": Badge("hermes", "Hermes", ("#A8875A",)),
    "copilot": Badge("copilot", "Copilot", ("#0FA3B1", "#7B61FF")),
    "agent": Badge("agent", "Agent", ("#5B6472",)),
}


def font(px: float):
    return ImageFont.truetype(FONT_BOLD, max(6, int(px)))


class Canvas:
    def __init__(self, size: int):
        self.size = size
        self.k = size * SS / FRAME
        self.img = Image.new("RGBA", (size * SS, size * SS), (0, 0, 0, 0))

    def s(self, v):
        return v * self.k

    def layer(self):
        return Image.new("RGBA", self.img.size, (0, 0, 0, 0))

    def add(self, layer):
        self.img = Image.alpha_composite(self.img, layer)

    def circle(self, cx, cy, r, fill=None, outline=None, width=0):
        lay = self.layer()
        ImageDraw.Draw(lay).ellipse([self.s(cx - r), self.s(cy - r), self.s(cx + r), self.s(cy + r)], fill=fill,
                                    outline=outline, width=int(self.s(width)) if width else 0)
        self.add(lay)

    def arc(self, cx, cy, r, a0, a1, fill, width):
        lay = self.layer()
        ImageDraw.Draw(lay).arc([self.s(cx - r), self.s(cy - r), self.s(cx + r), self.s(cy + r)], a0, a1, fill=fill,
                                width=int(self.s(width)))
        self.add(lay)

    def rrect(self, x0, y0, x1, y1, fill):
        lay = self.layer()
        rad = self.s(min(x1 - x0, y1 - y0) / 2)
        ImageDraw.Draw(lay).rounded_rectangle([self.s(x0), self.s(y0), self.s(x1), self.s(y1)], rad, fill=fill)
        self.add(lay)

    def text(self, x, y, txt, px, fill):
        lay = self.layer()
        ImageDraw.Draw(lay).text((self.s(x), self.s(y)), txt, font=font(self.s(px)), fill=fill, anchor="mm")
        self.add(lay)

    def glow(self, cx, cy, r, color, alpha, blur):
        lay = self.layer()
        ImageDraw.Draw(lay).ellipse([self.s(cx - r), self.s(cy - r), self.s(cx + r), self.s(cy + r)],
                                    fill=color[:3] + (alpha,))
        self.add(lay.filter(ImageFilter.GaussianBlur(self.s(blur))))


def disc(c: Canvas, b: Badge, cx, cy, r, dim=0.0):
    """Badge disc: flat or gradient fill, soft top sheen, optional ring."""
    size = c.img.size
    mask = Image.new("L", size, 0)
    ImageDraw.Draw(mask).ellipse([c.s(cx - r), c.s(cy - r), c.s(cx + r), c.s(cy + r)], fill=255)
    if len(b.colors) == 1:
        fill = Image.new("RGBA", size, hexc(b.colors[0]))
    else:
        c0, c1 = hexc(b.colors[0]), hexc(b.colors[1])
        grad = Image.linear_gradient("L").rotate(45, expand=False, fillcolor=128).resize(size)
        fill = Image.composite(Image.new("RGBA", size, c1), Image.new("RGBA", size, c0), grad)
    if dim:
        grey = fill.convert("L").convert("RGBA")
        fill = Image.blend(fill, grey, dim)
        fill = Image.blend(fill, Image.new("RGBA", size, (0, 0, 0, 255)), dim * 0.35)
    sheen = Image.new("L", size, 0)
    ImageDraw.Draw(sheen).ellipse([c.s(cx - r * 0.8), c.s(cy - r * 1.05), c.s(cx + r * 0.8), c.s(cy - r * 0.05)],
                                  fill=38)
    sheen = sheen.filter(ImageFilter.GaussianBlur(c.s(4)))
    fill = Image.composite(Image.new("RGBA", size, (255, 255, 255, 255)), fill, sheen)
    fill.putalpha(mask)
    c.add(fill)
    if b.ring:
        c.circle(cx, cy, r - 0.9, outline=hexc(b.ring, 200 if not dim else 120), width=1.8)


def label_px(b: Badge, r):
    """Largest font size that fits the label inside the disc."""
    txt = b.label or b.name
    px = r * 0.5
    while px > 6:
        if font(px * 10).getlength(txt) / 10 <= r * 1.62:
            return px
        px -= 0.5
    return px


def draw_frame(b: Badge, emo: str, i: int, size: int = FRAME) -> Image.Image:
    c = Canvas(size)
    t = i / COLS
    s = math.sin(2 * math.pi * t)
    cx, cy, r = 64.0, 64.0, R
    scale, dim, ty = 1.0, 0.0, -1.0
    accent = hexc(b.ring or b.colors[-1])
    txt = b.label or b.name

    if emo == "idle":
        scale = 1 + 0.012 * s
    elif emo == "surprised":
        scale = [1.0, 1.12, 1.08, 1.03, 1.0, 1.0, 1.0, 1.0][i]
    elif emo == "happy":
        scale = 1 + 0.03 * abs(math.sin(2 * math.pi * t))
    elif emo == "sad":
        dim = 0.55
    elif emo == "talking":
        scale = 1 + 0.01 * s
    rr = r * scale

    # effects behind the disc
    if emo == "idle":
        c.glow(cx, cy, rr + 2, accent, int(70 + 40 * s), 6)
    elif emo == "listening":
        for j in range(3):
            ph = (t + j / 3) % 1
            c.circle(cx, cy, rr + 2 + ph * 16, outline=(255, 255, 255, int(220 * (1 - ph))), width=2)
    elif emo == "happy":
        c.glow(cx, cy, rr + 4, accent, 150, 7)
        for j in range(4):
            ph = (2 * t + j / 4) % 1
            ang = math.radians(-135 + j * 90 + 20)
            sparkle(c, cx + (rr + 10) * math.cos(ang), cy + (rr + 10) * math.sin(ang), 5.5 * math.sin(math.pi * ph))
    elif emo == "surprised" and i < 5:
        c.circle(cx, cy, rr + 3 + i * 3, outline=(255, 255, 255, 220 - i * 44), width=2.5)
    elif emo == "focused":
        for j in range(12):
            a0 = j * 30 + t * 90
            c.arc(cx, cy, rr + 6, a0, a0 + 14, accent[:3] + (230,), 3)
    elif emo == "thinking":
        a0 = t * 360 - 90
        c.arc(cx, cy, rr + 6, a0, a0 + 90, (255, 255, 255, 230), 3)

    disc(c, b, cx, cy, rr, dim)
    if emo in ("thinking", "talking"):
        ty = -7
    c.text(cx, cy + ty, txt, label_px(b, rr), hexc(b.text, 255 if not dim else 170))

    # effects on the disc
    if emo == "thinking":
        for j in range(3):
            ph = (t * 2 - j * 0.18) % 1
            bounce = math.sin(math.pi * ph * 2) if ph < 0.5 else 0
            c.circle(cx - 8 + j * 8, cy + 14 - 3.5 * bounce, 2.6, fill=(255, 255, 255, 170 + int(85 * bounce)))
    elif emo == "talking":
        heights = [[3, 7, 11, 7, 3], [6, 11, 6, 9, 4], [9, 5, 9, 12, 6], [4, 9, 13, 5, 8],
                   [7, 12, 8, 6, 3], [3, 6, 12, 10, 5], [8, 10, 5, 11, 7], [5, 8, 10, 8, 4]][i]
        for j, hgt in enumerate(heights):
            x = cx - 12 + j * 6
            c.rrect(x - 1.6, cy + 13 - hgt / 2, x + 1.6, cy + 13 + hgt / 2, WHITE)
    if emo == "sad" or (emo == "surprised" and i >= 1):
        bx, by = cx + rr * 0.72, cy - rr * 0.72
        c.circle(bx, by, 9, fill=ALERT if emo == "sad" else WHITE)
        c.text(bx, by - 0.5, "!", 13, WHITE if emo == "sad" else ALERT)

    return c.img.resize((size, size), Image.LANCZOS)


def sparkle(c: Canvas, x, y, r):
    if r <= 0.3:
        return
    pts = []
    for j in range(8):
        a = math.pi / 4 * j - math.pi / 2
        rr = r if j % 2 == 0 else r * 0.35
        pts.append((c.s(x + rr * math.cos(a)), c.s(y + rr * math.sin(a))))
    lay = c.layer()
    ImageDraw.Draw(lay).polygon(pts, fill=WHITE)
    c.add(lay)


def build(bid: str):
    b = BADGES[bid]
    out = os.path.join(ROOT, bid)
    os.makedirs(out, exist_ok=True)
    sheet = Image.new("RGBA", (FRAME * COLS, FRAME * len(EMOTIONS)), (0, 0, 0, 0))
    for row, emo in enumerate(EMOTIONS):
        for i in range(COLS):
            sheet.paste(draw_frame(b, emo, i), (i * FRAME, row * FRAME))
    sheet.save(os.path.join(out, "sprites.png"), optimize=True)

    # headshot: the disc alone, edge to edge
    hs = 192
    c = Canvas(hs)
    disc(c, b, 64, 64, 63)
    c.text(64, 63, b.label or b.name, label_px(b, 63), hexc(b.text))
    c.img.resize((hs, hs), Image.LANCZOS).save(os.path.join(out, "headshot.png"), optimize=True)

    # notification small icon: white disc with the initial punched out (Android uses alpha only)
    n = 96 * SS
    mask = Image.new("L", (n, n), 0)
    d = ImageDraw.Draw(mask)
    d.ellipse([0, 0, n - 1, n - 1], fill=255)
    d.text((n / 2, n / 2), b.name[0], font=font(n * 0.58), fill=0, anchor="mm")
    white = Image.new("RGBA", (n, n), (255, 255, 255, 255))
    white.putalpha(mask)
    white.resize((96, 96), Image.LANCZOS).save(os.path.join(out, "icon.png"), optimize=True)
    print("built", bid)


if __name__ == "__main__":
    for bid in sys.argv[1:] or list(BADGES):
        build(bid)
