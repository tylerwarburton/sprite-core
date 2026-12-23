#!/usr/bin/env python3
"""Builds the pronunciation list for the Kokoro voice (apps/android/phone/src/main/assets/kokoro/us.txt).

    git clone https://github.com/hexgrad/misaki && python3 scripts/kokoro-dictionary.py misaki

Source: hexgrad/misaki, Apache-2.0, the dictionaries Kokoro was trained with. One "word<TAB>sounds" per
line, sorted by UTF-8 bytes, so the app can search the file without unpacking it into memory.
"""
import json
import pathlib
import sys

data = pathlib.Path(sys.argv[1]) / "misaki" / "data"
out = pathlib.Path(__file__).parent.parent / "apps/android/phone/src/main/assets/kokoro/us.txt"

words = {}
for name in ("us_silver.json", "us_gold.json"):  # gold is the checked one, so it wins
    for word, sounds in json.loads((data / name).read_text(encoding="utf-8")).items():
        if isinstance(sounds, dict):
            # Same spelling, different word ("read", "live"): the usual reading.
            sounds = sounds["DEFAULT"]
        if sounds and "\t" not in word and "\n" not in word:
            words[word] = sounds

out.parent.mkdir(parents=True, exist_ok=True)
lines = sorted(f"{w}\t{s}".encode() for w, s in words.items())
out.write_bytes(b"\n".join(lines) + b"\n")
print(len(lines), "words,", out.stat().st_size, "bytes")
