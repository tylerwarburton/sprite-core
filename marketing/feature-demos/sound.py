"""The sound of one demo: music.m4a, and over it a sound for each thing that happens, made here from nothing.

The music is 34 seconds of "Favorite" by Alexander Nakarada (creatorchords.com), CC BY 4.0: posting a video needs the credit in README.md. Its beat comes in with the first thing that happens.
"""
import json
import os
import subprocess
import sys
import wave

import numpy as np

SR = 44100
demo = json.load(open(sys.argv[1]))
length = int(demo["duration"] * SR)
out = np.zeros((2, length + SR * 3))
rng = np.random.default_rng(7)


def time(d):
    return np.arange(int(d * SR)) / SR


def hz(note):
    return 440 * 2 ** ((note - 69) / 12)


def add(at, x, gain, pan=0.0):
    i = max(0, int(at * SR))
    out[0, i:i + len(x)] += x[: out.shape[1] - i] * gain * np.sqrt((1 - pan) / 2) * 1.41
    out[1, i:i + len(x)] += x[: out.shape[1] - i] * gain * np.sqrt((1 + pan) / 2) * 1.41


def noise(d, low, high):
    x = np.fft.rfft(rng.standard_normal(int(d * SR)))
    f = np.fft.rfftfreq(int(d * SR), 1 / SR)
    x *= 1 / np.sqrt(1 + (low / np.maximum(f, 1)) ** 4) / np.sqrt(1 + (f / high) ** 4)
    return np.fft.irfft(x, int(d * SR))


def bell(note, d=1.4, fall=4.0):
    t, f = time(d), hz(note)
    return (np.sin(2 * np.pi * f * t) + 0.3 * np.sin(4 * np.pi * f * t) * np.exp(-6 * t)) * np.exp(-fall * t) * np.minimum(1, t / 0.004) * np.minimum(1, (d - t) / 0.05)


def pad(notes, d):
    t = time(d)
    x = sum(np.sin(2 * np.pi * hz(n) * k * (1 + e) * t + n) / k ** 2 for n in notes for e in (-0.0018, 0.0018) for k in (1, 2, 3))
    return x * np.minimum(1, t / 0.5) * np.minimum(1, (d - t) / 0.6)


def tick(at):
    t = time(0.05)
    add(at, noise(0.05, 1800, 7000) * np.exp(-150 * t), 0.5, 0.2)
    add(at, np.sin(2 * np.pi * 1900 * t) * np.exp(-130 * t), 0.09, 0.2)


def tap(at):
    t = time(0.12)
    add(at, np.sin(2 * np.pi * (190 * t + 60 * np.exp(-60 * t) / 60)) * np.exp(-38 * t), 0.42)
    add(at, noise(0.12, 900, 4000) * np.exp(-110 * t), 0.3)


def buzz(at):
    t = time(0.17)
    x = np.tanh(2.5 * np.sin(2 * np.pi * 158 * t)) * np.minimum(1, t / 0.012) * np.minimum(1, (0.17 - t) / 0.03)
    add(at, x, 0.12)
    add(at + 0.25, x, 0.12)


def bells(at, notes, step, gain):
    for i, n in enumerate(notes):
        add(at + i * step, bell(n), gain, -0.25 + 0.5 * i / max(1, len(notes) - 1))


def whoosh(at):
    t = time(0.7)
    add(at, noise(0.7, 350, 2600) * np.sin(np.pi * t / 0.7) ** 2, 0.42)


SOUNDS = {
    "tick": tick, "tap": tap, "buzz": buzz, "whoosh": whoosh,
    "press": lambda at: (tap(at), bells(at + 0.16, [76], 0, 0.13)),
    "release": lambda at: bells(at, [81, 76], 0.07, 0.1),
    "answer": lambda at: bells(at, [72, 79, 84], 0.09, 0.14),
    "star": lambda at: (tap(at), bells(at + 0.05, [84, 91], 0.07, 0.1)),
    "done": lambda at: bells(at, [72, 76, 79, 84], 0.075, 0.13),
    "message": lambda at: bells(at, [79, 86], 0.1, 0.13),
    "key": lambda at: add(at, noise(0.04, 1200, 5000) * np.exp(-170 * time(0.04)), 0.32, 0.1),
}

end = demo["end"]
for when, what in demo["sounds"]:
    SOUNDS[what](when)
whoosh(end - 0.25)
add(end + 0.3, pad([48, 55, 60, 64, 67], demo["duration"] - end + 0.4), 0.02)
bells(end + 0.35, [72, 76, 79, 84], 0.09, 0.12)

x = out[:, :length]
echo = np.zeros_like(x)
for k, (delay, gain) in enumerate(((0.19, 0.14), (0.31, 0.09))):
    n = int(delay * SR)
    echo[k, n:] += x[1 - k, :-n] * gain
effects = np.tanh((x + echo) * 1.3)
effects *= 0.72 / np.abs(effects).max()

BEAT = 4.0  # seconds into music.m4a where the drums start
MUSIC = 0.085  # how loud, as RMS; the effects peak at 0.72
start = BEAT - demo["sounds"][0][0]
raw = subprocess.run(
    ["ffmpeg", "-v", "error", "-i", os.path.join(os.path.dirname(os.path.abspath(__file__)), "music.m4a"), "-f", "f32le", "-ac", "2", "-ar", str(SR), "-"],
    check=True, capture_output=True).stdout
song = np.frombuffer(raw, "<f4").reshape(-1, 2).T
strong = song[:, int(BEAT * SR):]
i = int(start * SR)
music = song[:, i:i + length] * (MUSIC / np.sqrt((strong**2).mean()))
assert start >= 0 and music.shape[1] == length, "music.m4a is too short for this demo"
# the music makes a little room for each effect
loud = np.abs(effects).max(0)
step = SR // 100
peaks = np.array([loud[k:k + step].max() for k in range(0, length, step)])
for k in range(1, len(peaks)):
    peaks[k] = max(peaks[k], peaks[k - 1] * 0.94)
room = np.interp(np.arange(length), np.arange(len(peaks)) * step, 1 - 0.45 * np.minimum(1, peaks / 0.25))
music = music * room * demo.get("music", 1)  # 0 = only the effects
music[:, : int(0.25 * SR)] *= np.linspace(0, 1, int(0.25 * SR))

x = effects + music
fade = int(1.3 * SR)
x[:, -fade:] *= np.cos(np.linspace(0, np.pi / 2, fade)) ** 2
x = np.where(np.abs(x) > 0.7, np.sign(x) * (0.7 + 0.2 * np.tanh((np.abs(x) - 0.7) / 0.2)), x)
with wave.open(sys.argv[2], "wb") as f:
    f.setnchannels(2)
    f.setsampwidth(2)
    f.setframerate(SR)
    f.writeframes((x.T * 32767).astype("<i2").tobytes())
