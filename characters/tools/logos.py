#!/usr/bin/env python3
"""Turn the official vendor marks in characters/logos/ into app assets.

    python3 characters/tools/logos.py          # render PNGs + write Kotlin (needs node + playwright)
    python3 characters/tools/logos.py --check  # exit 1 if anything generated is stale (no browser needed)

logos/logos.json lists each mark: the official file in logos/vendor-kits/ (kept
byte-for-byte as downloaded), the brands that use it, the disc colour it sits on
and how it fits the disc. The vendor file is rendered as-is by Chromium (no
redrawing or recolouring) onto a round badge face, 256 px, which the phone and
watch apps draw with the state rings around it. Marks with a "face" also get a
full-screen version for the watch's start screen, on the same colour edge to edge.

Writes:
    apps/android/ui/src/main/res/drawable-nodpi/logo_<id>.png        (phone and watch)
    apps/android/ui/src/main/kotlin/dev/opencoms/ui/LogoRes.kt
    apps/android/wear/src/main/res/drawable-nodpi/face_<id>.png      (watch only)
    apps/android/wear/src/main/kotlin/dev/opencoms/wear/FaceRes.kt
    apps/android/protocol/src/main/kotlin/dev/opencoms/protocol/BrandMarks.kt
    characters/logos/rendered.json   (source hashes, used by --check)
"""
from __future__ import annotations

import hashlib
import json
import os
import re
import subprocess
import sys
import tempfile
import urllib.parse

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
LOGOS = os.path.join(ROOT, "logos")
ANDROID = os.path.normpath(os.path.join(ROOT, "..", "apps", "android"))
LOGO_KT = os.path.join(ANDROID, "ui", "src", "main", "kotlin", "dev", "opencoms", "ui", "LogoRes.kt")
FACE_KT = os.path.join(ANDROID, "wear", "src", "main", "kotlin", "dev", "opencoms", "wear", "FaceRes.kt")
PROTOCOL_KT = os.path.join(ANDROID, "protocol", "src", "main", "kotlin", "dev", "opencoms", "protocol", "BrandMarks.kt")
MANIFEST = os.path.join(LOGOS, "rendered.json")
SIZE = 256
FACE = 480  # the largest round watch screen, in pixels

RENDER_JS = r"""
const { chromium } = require('playwright');
const jobs = JSON.parse(require('fs').readFileSync(process.argv[2], 'utf8'));
(async () => {
  const b = await chromium.launch();
  const p = await b.newPage({ viewport: { width: 500, height: 500 }, deviceScaleFactor: 1 });
  for (const j of jobs) {
    if (j.face) {
      const shade = j.shade ? `<div style="position:absolute;inset:0;background:linear-gradient(transparent 66%,${j.surface} 83%)"></div>` : '';
      await p.goto(j.html);
      await p.setContent(`<html><body style="margin:0">
        <div id="d" style="width:${j.size}px;height:${j.size}px;overflow:hidden;position:relative;background:${j.surface}">
          <img src="${j.src}" style="position:absolute;width:${j.box}px;height:${j.box}px;left:${(j.size - j.box) / 2}px;
            top:${j.size * j.y - j.box / 2}px;object-fit:contain">${shade}</div></body></html>`);
      await p.waitForFunction(() => document.querySelector('img').complete);
      await p.waitForTimeout(150);
      await p.locator('#d').screenshot({ path: j.out });
      continue;
    }
    const fit = j.fit === 'cover'
      ? `width:${j.box}px;height:${j.box}px;object-fit:cover`
      : `max-width:${j.box}px;max-height:${j.box}px;width:${j.box}px;height:${j.box}px;object-fit:contain`;
    await p.goto(j.html);
    await p.setContent(`<html><body style="margin:0;background:transparent">
      <div id="d" style="width:${j.size}px;height:${j.size}px;border-radius:50%;overflow:hidden;background:${j.surface};
        display:flex;align-items:center;justify-content:center">
        <img src="${j.src}" style="${fit}"></div></body></html>`);
    await p.waitForFunction(() => document.querySelector('img').complete);
    await p.waitForTimeout(150);
    await p.locator('#d').screenshot({ path: j.out, omitBackground: true });
  }
  await b.close();
})().catch(e => { console.error(e); process.exit(1); });
"""


def load():
    return json.load(open(os.path.join(LOGOS, "logos.json")))


def kt_name(key: str) -> str:
    return re.sub(r"[^a-z0-9_]", "_", key.lower())


def argb(hex_color: str) -> str:
    h = hex_color.lstrip("#")
    if len(h) != 6:
        raise ValueError(f"colour {hex_color!r}: use #RRGGBB")
    return f"0xFF{h.upper()}"


def fingerprint(m: dict) -> str:
    h = hashlib.sha256(open(os.path.join(LOGOS, m["file"]), "rb").read())
    h.update(json.dumps([m["surface"], m.get("fit", "contain"), m.get("scale", 1.0), SIZE, m.get("face"), FACE]).encode())
    return h.hexdigest()


def png_path(key: str) -> str:
    return os.path.join(ANDROID, "ui", "src", "main", "res", "drawable-nodpi", f"logo_{kt_name(key)}.png")


def face_path(key: str) -> str:
    return os.path.join(ANDROID, "wear", "src", "main", "res", "drawable-nodpi", f"face_{kt_name(key)}.png")


def face_kt(m: dict) -> str:
    f = m.get("face")
    return f", face = BrandFace({argb(f.get('surface', m['surface']))}, ink = {argb(f['ink'])})" if f else ""


def protocol_kt(spec: dict) -> str:
    lines = [
        "// GENERATED by characters/tools/logos.py from characters/logos/logos.json. Do not edit by hand.",
        "package dev.opencoms.protocol",
        "",
        "object BrandMarks {",
    ]
    by_brand = []
    for key, m in sorted(spec["marks"].items()):
        name = kt_name(key)
        lines.append(f"    /** {m['owner']}: {m['terms']} */")
        lines.append(f"    val {name} = BrandMark(\"{key}\", surface = {argb(m['surface'])}, cleared = {str(bool(m['cleared'])).lower()}{face_kt(m)})")
        by_brand += [(b, name) for b in m["brands"]]
    lines += ["", "    /** brand kind (AiBrand.kind) to its mark */", "    val byBrand: Map<String, BrandMark> = mapOf("]
    lines += [f"        \"{b}\" to {n}," for b, n in sorted(by_brand)]
    lines += ["    )", "}"]
    return "\n".join(lines) + "\n"


def res_kt(pkg: str, doc: str, fun: str, prefix: str, keys: list[str]) -> str:
    lines = [
        "// GENERATED by characters/tools/logos.py from characters/logos/logos.json. Do not edit by hand.",
        f"package {pkg}",
        "",
        f"/** {doc} */",
        f"{fun}(markId: String): Int? = when (markId) {{",
    ]
    lines += [f"    \"{k}\" -> R.drawable.{prefix}_{kt_name(k)}" for k in sorted(keys)]
    return "\n".join(lines + ["    else -> null", "}"]) + "\n"


def outputs(spec: dict) -> dict[str, str]:
    marks = spec["marks"]
    out = {
        PROTOCOL_KT: protocol_kt(spec),
        LOGO_KT: res_kt("dev.opencoms.ui", "Badge-face drawable (official mark on its disc) for a BrandMark id, or null.", "fun logoRes", "logo", list(marks)),
        FACE_KT: res_kt("dev.opencoms.wear", "The same mark filling the whole screen, or null.", "internal fun faceRes", "face", [k for k, m in marks.items() if "face" in m]),
    }
    manifest = {k: fingerprint(m) for k, m in sorted(spec["marks"].items())}
    out[MANIFEST] = json.dumps(manifest, indent=2) + "\n"
    return out


def check(spec: dict) -> int:
    bad = []
    for path, text in outputs(spec).items():
        if not os.path.exists(path) or open(path).read() != text:
            bad.append(path)
    for key in spec["marks"]:
        if not os.path.exists(png_path(key)):
            bad.append(png_path(key))
        if "face" in spec["marks"][key] and not os.path.exists(face_path(key)):
            bad.append(face_path(key))
    for b in bad:
        print(f"stale or missing: {os.path.relpath(b, os.path.join(ROOT, '..'))}", file=sys.stderr)
    if bad:
        print("run: python3 characters/tools/logos.py", file=sys.stderr)
    return 1 if bad else 0


def render(spec: dict) -> None:
    jobs = []
    for key, m in spec["marks"].items():
        src = os.path.join(LOGOS, m["file"])
        first = png_path(key)
        os.makedirs(os.path.dirname(first), exist_ok=True)
        jobs.append({
            "html": "file://" + LOGOS + "/",
            "src": "file://" + urllib.parse.quote(src),
            "surface": m["surface"], "fit": m.get("fit", "contain"),
            "box": round(SIZE * float(m.get("scale", 1.0))), "size": SIZE, "out": first,
        })
        if "face" in m:
            f = m["face"]
            jobs.append({
                "html": "file://" + LOGOS + "/", "src": "file://" + urllib.parse.quote(src), "face": True,
                "surface": f.get("surface", m["surface"]), "shade": f.get("shade", False), "y": f["y"],
                "box": round(FACE * f["size"]), "size": FACE, "out": face_path(key),
            })
    with tempfile.TemporaryDirectory() as tmp:
        jf, sf = os.path.join(tmp, "jobs.json"), os.path.join(tmp, "render.js")
        json.dump(jobs, open(jf, "w"))
        open(sf, "w").write(RENDER_JS)
        subprocess.run(["node", sf, jf], check=True, cwd=tmp)


def main() -> int:
    spec = load()
    if "--check" in sys.argv:
        return check(spec)
    render(spec)
    for path, text in outputs(spec).items():
        open(path, "w").write(text)
        print("wrote", os.path.relpath(path, os.path.join(ROOT, "..")))
    return 0


if __name__ == "__main__":
    sys.exit(main())
