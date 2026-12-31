#!/usr/bin/env python3
"""Fills the videos page (ads/) from the campaign folder: small videos, their stills, and ads/list.json.
    python3 tools/ads.py <campaign folder> [out folder, default ads/]
The campaign folder is the one with plan/videos.py and masters/. The videos show logos whose owners haven't all
said yes, so ads/media/ and ads/list.json stay out of this repository (see .gitignore)."""
import hashlib, json, os, subprocess, sys
camp = os.path.abspath(sys.argv[1]); out = os.path.abspath(sys.argv[2] if len(sys.argv) > 2 else os.path.join(os.path.dirname(__file__), "../ads"))
sys.path.insert(0, os.path.join(camp, "plan")); os.chdir(os.path.join(camp, "plan"))
from build import find, ordered, seconds  # the campaign's own list and its way of finding each file
GROUPS = {"launch": "Start here", "feature": "What it does", "ai": "Your AI", "people": "Made for you", "quick": "Quick ones", "long": "Sit down and watch"}
CREDIT = "OpenComs, opencoms.app. Music: Favorite by Alexander Nakarada (creatorchords.com), CC BY 4.0, shortened, volume changed. Product names and logos belong to their owners."  # travels inside each downloaded file
os.makedirs(os.path.join(out, "media"), exist_ok=True)
ads = []
for kind in GROUPS:
    for v in ordered:
        if v["maker"] != kind: continue
        src = None if kind in ("launch", "long") else find(v["slug"], "tall")
        wide = not src
        src = src or find(v["slug"], "wide")
        if not src: continue
        mp4, still = (os.path.join(out, "media", v["slug"] + e) for e in (".mp4", ".webp"))
        if not os.path.exists(mp4) or os.path.getmtime(mp4) < os.path.getmtime(src):
            size = "scale=1280:-2" if wide else "scale=540:-2"
            subprocess.check_call(["ffmpeg", "-v", "error", "-y", "-i", src, "-vf", size, "-r", "30", "-crf", "27", "-preset", "slow", "-pix_fmt", "yuv420p", "-c:a", "aac", "-b:a", "80k", "-movflags", "+faststart", "-metadata", "title=" + v["title"], "-metadata", "comment=" + CREDIT, "-metadata", "copyright=" + CREDIT, mp4])
            at = str(min(2.5, seconds(src) * .3))
            subprocess.check_call(["ffmpeg", "-v", "error", "-y", "-ss", at, "-i", src, "-frames:v", "1", "-vf", "scale=640:-2" if wide else "scale=360:-2", "-quality", "80", still])
        mark = hashlib.sha256(open(mp4, "rb").read()).hexdigest()[:8]  # a new video under the same link gets a new address, so no browser shows the old one
        ads.append(dict(id=v["slug"], title=v["title"], line=v["caption"], group=GROUPS[kind], secs=seconds(src), wide=wide, v=mark))
        print(v["slug"], flush=True)
json.dump(ads, open(os.path.join(out, "list.json"), "w"), indent=1)
print(len(ads), "videos,", round(sum(os.path.getsize(os.path.join(out, "media", f)) for f in os.listdir(os.path.join(out, "media"))) / 1e6), "MB")
