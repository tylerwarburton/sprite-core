#!/usr/bin/env python3
"""Make preview images of the cast: a contact sheet and per-character watch GIFs.

    python3 characters/tools/preview.py [outdir]   # default characters/previews
"""
import json
import os
import sys

from PIL import Image, ImageDraw, ImageFont

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
FONT = "/usr/share/fonts/opentype/inter/Inter-SemiBold.otf"


def font(size):
    try:
        return ImageFont.truetype(FONT, size)
    except OSError:
        return ImageFont.load_default()


def frames(cid):
    c = json.load(open(os.path.join(ROOT, cid, "character.json")))
    sheet = Image.open(os.path.join(ROOT, cid, c["sprites"]["sheet"])).convert("RGBA")
    fw, fh = c["sprites"]["frame"]
    out = {}
    for emo, s in c["sprites"]["states"].items():
        out[emo] = [sheet.crop((i * fw, s["row"] * fh, (i + 1) * fw, (s["row"] + 1) * fh)) for i in range(s["frames"])]
    return c, out


def watch_face(c, frame, label, size=360):
    """A round watch screen mock: black, character centred, name + state."""
    img = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    d.ellipse([0, 0, size - 1, size - 1], fill=(8, 8, 12, 255), outline=(60, 60, 70, 255), width=6)
    spr = frame.resize((int(size * 0.62), int(size * 0.62)), Image.LANCZOS)
    img.alpha_composite(spr, ((size - spr.width) // 2, int(size * 0.13)))
    f1, f2 = font(int(size * 0.075)), font(int(size * 0.05))
    accent = tuple(int(c["accent"][i:i + 2], 16) for i in (1, 3, 5))
    d.text((size / 2, size * 0.84), label, fill=(200, 200, 210), font=f1, anchor="mm")
    return img


def main():
    outdir = sys.argv[1] if len(sys.argv) > 1 else os.path.join(ROOT, "previews")
    os.makedirs(outdir, exist_ok=True)
    index = json.load(open(os.path.join(ROOT, "index.json")))
    ids = index["characters"]
    emos = ["idle", "listening", "thinking", "talking", "happy", "sad", "surprised", "focused"]
    pick = {"idle": 0, "listening": 2, "thinking": 2, "talking": 3, "happy": 2, "sad": 3, "surprised": 2, "focused": 2}

    # contact sheet
    cell, pad_l, pad_t = 150, 150, 60
    sheet = Image.new("RGB", (pad_l + cell * len(emos), pad_t + cell * len(ids)), (12, 12, 18))
    d = ImageDraw.Draw(sheet)
    for j, e in enumerate(emos):
        d.text((pad_l + j * cell + cell / 2, pad_t / 2), e, fill=(200, 200, 210), font=font(18), anchor="mm")
    for r, cid in enumerate(ids):
        c, fr = frames(cid)
        d.text((16, pad_t + r * cell + cell / 2 - 12), c["name"], fill=(255, 255, 255), font=font(22), anchor="lm")
        d.text((16, pad_t + r * cell + cell / 2 + 16), c.get("vendor") or "any agent", fill=(140, 140, 155), font=font(15), anchor="lm")
        for j, e in enumerate(emos):
            f = fr[e][pick[e]].resize((cell, cell), Image.LANCZOS)
            sheet.paste(f, (pad_l + j * cell, pad_t + r * cell), f)
    sheet.save(os.path.join(outdir, "cast.png"), optimize=True)

    # lineup on watch faces (idle)
    faces = [watch_face(frames(cid)[0], frames(cid)[1]["idle"][0], frames(cid)[0].get("vendor") or "any agent", 300) for cid in ids]
    per = 5
    rows = (len(faces) + per - 1) // per
    line = Image.new("RGB", (per * 310 + 10, rows * 310 + 10), (12, 12, 18))
    for k, f in enumerate(faces):
        line.paste(f, (10 + (k % per) * 310, 10 + (k // per) * 310), f)
    line.save(os.path.join(outdir, "lineup.png"), optimize=True)

    # per-character animated GIF on a watch face, cycling every emotion
    for cid in ids:
        c, fr = frames(cid)
        seq, durs = [], []
        for e in emos:
            fps = c["sprites"]["states"][e].get("fps", c["sprites"]["fps"])
            loops = 2
            for _ in range(loops):
                for f in fr[e]:
                    face = watch_face(c, f, e, 300)
                    bg = Image.new("RGBA", face.size, (12, 12, 18, 255))
                    bg.alpha_composite(face)
                    seq.append(bg.convert("RGB").quantize(colors=128, method=Image.Quantize.MEDIANCUT))
                    durs.append(int(1000 / fps))
        seq[0].save(os.path.join(outdir, f"{cid}.gif"), save_all=True, append_images=seq[1:], duration=durs, loop=0,
                    optimize=True, disposal=1)
    print("previews in", outdir)


if __name__ == "__main__":
    main()
