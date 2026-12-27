"""Music and sounds for one short video, made from its own list of sounds. Nothing is sampled, so there is no license to clear.

python3 music.py film.json out.wav                 (film.json: {"id", "dur", "end", "loop", "sounds": [[time, name, value]]})
python3 music.py film.json out.wav track.mp3 12.5  the same sounds over a real track, from its second 12.5
python3 music.py film.json out.wav none            only the sounds, as loud as they are over a track
"""
import json, subprocess, sys, wave
import numpy as np

film = json.load(open(sys.argv[1])); sr = 48000; D = film['dur']; end = film.get('end') or D; N = int(sr * D)
track, start = (sys.argv[3:] + [None, 0])[0], float((sys.argv[4:] + [0])[0])
rng = np.random.default_rng(sum(map(ord, film['id']))); band, effects = np.zeros((2, 2, N + sr * 4)); mix = band

def add(t, s, v=1, pan=0):
    i = int(t * sr); n = min(len(s), mix.shape[1] - i)
    if i < 0 or n <= 0: return
    mix[0, i:i + n] += s[:n] * v * np.sqrt((1 - pan) / 2) * 1.4; mix[1, i:i + n] += s[:n] * v * np.sqrt((1 + pan) / 2) * 1.4

T = lambda d: np.arange(int(d * sr)) / sr
hz = lambda m: 440 * 2 ** ((m - 69) / 12)
def low(x, f0): f = np.fft.rfftfreq(len(x), 1 / sr); return np.fft.irfft(np.fft.rfft(x) / (1 + (f / f0) ** 4) ** .5, len(x))
def high(x, f0): f = np.fft.rfftfreq(len(x), 1 / sr); f[0] = 1; return np.fft.irfft(np.fft.rfft(x) / (1 + (f0 / f) ** 4) ** .5, len(x))
def noise(d): return rng.standard_normal(int(d * sr))
def fade(t, d, a=.004, z=.03): return np.minimum(1, t / a) * np.minimum(1, (d - t) / z)

# ---- instruments
def kick(): t = T(.35); return np.sin(2 * np.pi * (47 * t + 150 / 28 * (1 - np.exp(-28 * t)))) * np.exp(-9 * t)
def clap():
    t = T(.25); e = np.exp(-22 * t)
    for d in (.011, .022): e += np.where(t > d, np.exp(-70 * (t - d)), 0) * .7
    return low(high(noise(.25), 1100) * e, 8500) * .35
def hat(d=.05): t = T(d * 2.5); return high(noise(d * 2.5), 7500) * np.exp(-t / d * 2.2) * .25
def pluck(m, d=.45, b=3000): t = T(d); f = hz(m); return sum(np.sin(2 * np.pi * f * k * t) / k * np.exp(-t * (5 + 3.2 * k)) for k in range(1, 9) if f * k < b * 4) * np.minimum(1, t / .003)
def bass(m, d=.24): t = T(d); return np.tanh(1.5 * low(sum(np.sin(2 * np.pi * hz(m) * k * t) / k for k in range(1, 7)), 650)) * fade(t, d)
def pad(ms, d): t = T(d); return sum(np.sin(2 * np.pi * hz(m) * k * (1 + e) * t + m) / k ** 1.5 for m in ms for e in (-.002, .0025) for k in (1, 2, 3)) * fade(t, d, .08, .14)
def bell(m, d=1.4): t = T(d); f = hz(m); return (np.sin(2 * np.pi * f * t) + .45 * np.sin(2 * np.pi * 2.76 * f * t) * np.exp(-5 * t) + .25 * np.sin(2 * np.pi * 5.4 * f * t) * np.exp(-9 * t)) * np.exp(-3.6 * t)
def whoosh(d=.45): t = T(d); e = np.sin(np.pi * t / d) ** 2 * (t / d); return high(low(noise(d) * e, 5200), 500) * .8
def buzz(d=.26): t = T(d); return np.tanh(3 * np.sin(2 * np.pi * 165 * t) * (.6 + .4 * np.sin(2 * np.pi * 26 * t))) * fade(t, d, .01, .02) * .4
def click(i=0): t = T(.07); return (np.sin(2 * np.pi * (1500 + 90 * i) * t) * np.exp(-95 * t) + .5 * np.sin(2 * np.pi * 310 * t) * np.exp(-60 * t)) + high(noise(.07), 3000) * np.exp(-260 * t) * .35
def pop(f=520): t = T(.12); return np.sin(2 * np.pi * (f * t + f * 3 * t * t)) * np.exp(-32 * t)
def voice(d):  # a friendly hum that rises and falls like a sentence, not words
    t = T(d); f = 165 + 22 * np.sin(2 * np.pi * .9 * t) + 14 * np.sin(2 * np.pi * 2.3 * t); ph = 2 * np.pi * np.cumsum(f) / sr
    syl = np.clip(np.sin(2 * np.pi * 2.35 * t + 1.5 * np.sin(2 * np.pi * .7 * t)) * 1.4 + .5, 0, 1)
    return low(sum(np.sin(ph * k) / k * (1.6 if k in (3, 4) else 1) for k in range(1, 9)), 1500) * low(syl, 14) * fade(t, d, .05, .15) * .3

def play(t, name, v=None):
    if name == 'whoosh': add(max(0, t - .1), whoosh(), .6)
    elif name == 'click': add(t, click(v or 0), .55, .25)
    elif name == 'press': add(t, pop(300), .5); add(t, click(), .25)
    elif name == 'release': add(t, pop(560), .45)
    elif name == 'pop': add(t, pop(430), .5)
    elif name == 'buzz': add(t, buzz(), .55)
    elif name == 'bell': add(t, bell(84), .16, -.2); add(t + .09, bell(88), .14, .2)
    elif name == 'tone': add(t, bell(79, .5), .16); add(t + .1, bell(86, .6), .16)
    elif name == 'chord': [add(t + i * .06, bell(m), .14, (-.4, .4)[i % 2]) for i, m in enumerate((72, 76, 79, 84))]
    elif name == 'rise': add(t, high(low(noise(v), 3000), 300) * np.linspace(0, 1, int(v * sr)) ** 2, .22)
    elif name == 'scroll': [add(t + i * .11, click(i), .28) for i in range(7)]
    elif name == 'keys': [add(t + i * v / 12, high(noise(.03), 1800) * np.exp(-T(.03) * 170), .24 + .08 * (i % 3)) for i in range(12)]
    elif name == 'voice': add(t, voice(v), .5)
    else: raise SystemExit(f'no sound called {name}')

# ---- the band: 120 beats a minute, so one second is two beats, as in the pictures
SETS = {'dial': ([(48, (60, 64, 67, 71)), (45, (60, 64, 67, 69)), (41, (60, 65, 69, 72)), (43, (59, 62, 67, 71))], (0, None, 2, 1, None, 3, 2, None)),
        'talk': ([(45, (60, 64, 69, 71)), (41, (60, 65, 69, 72)), (48, (60, 64, 67, 72)), (43, (59, 62, 67, 74))], (0, None, None, 2, None, 1, None, 3)),
        'allow': ([(50, (62, 65, 69, 72)), (43, (62, 65, 67, 71)), (48, (60, 64, 67, 71)), (48, (60, 64, 67, 72))], (0, 2, None, 1, None, 3, None, 2)),
        'inbox': ([(41, (60, 65, 69, 76)), (43, (59, 62, 67, 74)), (45, (60, 64, 69, 72)), (48, (60, 64, 67, 71))], (0, 1, 2, 3, 2, 1, None, 3)),
        'record': ([(45, (57, 60, 64, 69)), (45, (57, 60, 64, 71)), (41, (57, 60, 65, 69)), (43, (59, 62, 67, 71))], (0, None, 0, None, 3, None, 1, 2)),
        'setup': ([(48, (60, 64, 67, 72)), (41, (60, 65, 69, 72)), (43, (59, 62, 67, 74)), (48, (60, 64, 67, 76))], (0, 2, 3, None, 1, None, 3, 2)),
        'spin': ([(48, (60, 64, 67, 71)), (45, (60, 64, 67, 69)), (43, (59, 62, 67, 71))], (0, None, 2, 1, 3, None, 2, 3))}
chords, riff = SETS[film['id']]; K, C, H, O = kick(), clap(), hat(), hat(.16); loop = film.get('loop')
beats = int(D * 2) if loop else int(end * 2)
for b in range(beats):
    t = b * .5; root, ch = chords[b // 4 % len(chords)]; soft = not loop and b < 2
    for e in range(4):
        n = riff[(b * 4 + e) % 8]
        if n is not None: add(t + e * .125 + (.016 if e % 2 else 0), pluck(ch[n] + (12 if (b * 4 + e) % 7 == 3 else 0)), .1, (-.5, .5)[e % 2])
        if not soft: add(t + e * .125, H, .3 if e % 2 else .18, .25)
    add(t, K, .4 if soft else .62)
    if b % 2: add(t, C, .45)
    if not soft:
        add(t + .25, O, .2, -.25); add(t, bass(root - 12), .3); add(t + .25, bass(root + (0 if b % 4 != 3 else 7)), .24)
    if b % 4 == 0: add(t, pad([m - 12 for m in ch], min(2, beats * .5 - t)), .02)
if not loop:  # the closing card
    add(end, K, .7); add(end, C, .4); add(end, pad((36, 48, 55, 60, 64, 67), D - end), .06)
    mix = effects; add(end - .35, whoosh(), .6)
    for i, m in enumerate((72, 76, 79, 84, 88)): add(end + i * .06, bell(m, 1.8), .09, (-.4, .4)[i % 2])
mix = effects
for s in film['sounds']: play(*s)

if loop: band[:, :sr * 2] += band[:, N:N + sr * 2]; effects[:, :sr * 2] += effects[:, N:N + sr * 2]  # what rings on after the end is heard at the start
band = band[:, :N]; x = effects[:, :N] + (0 if track else band); echo = np.zeros_like(x)
for k, (d, a) in enumerate(((.187, .15), (.251, .11), (.375, .08))):
    n = int(d * sr); echo[k % 2] += np.roll(x[1 - k % 2], n) * a * (1 if loop else (np.arange(N) >= n))
x = x + echo
power = (x ** 2).mean() + (.72 ** 2 * (band ** 2).mean() if track else 0)
if track and track != 'none':  # a little under the band it replaces, as a real track is fuller and would cover the soft sounds
    seam = int(.25 * sr) if loop and start >= .25 else 0
    raw = subprocess.run(['ffmpeg', '-v', 'error', '-ss', str(start - seam / sr), '-t', str(D + seam / sr), '-i', track, '-ac', '2', '-ar', str(sr), '-f', 'f32le', '-'], check=True, capture_output=True).stdout
    song = np.frombuffer(raw, '<f4').reshape(-1, 2).T.astype(float)
    if song.shape[1] < N + seam - sr // 100: raise SystemExit(f'{track} ends before the video does')
    song = np.pad(song, ((0, 0), (0, max(0, N + seam - song.shape[1])))); lead, song = song[:, :seam], song[:, seam:seam + N].copy()
    if seam: k = np.linspace(0, 1, seam); song[:, -seam:] = song[:, -seam:] * np.sqrt(1 - k) + lead * np.sqrt(k)  # the end runs into the start
    if not loop: song[:, :sr // 50] *= np.linspace(0, 1, sr // 50); song[:, int(end * sr):] *= np.linspace(1, 0, N - int(end * sr)) ** .7
    x += .72 * song * np.sqrt((band ** 2).mean() / (song ** 2).mean())
x /= np.sqrt(power if track == 'none' else (x ** 2).mean()) * 6; x = np.tanh(x)
if not loop: x[:, -int(.4 * sr):] *= np.linspace(1, 0, int(.4 * sr))
x *= .82 if track == 'none' else .82 / np.abs(x).max()
with wave.open(sys.argv[2], 'wb') as o: o.setnchannels(2); o.setsampwidth(2); o.setframerate(sr); o.writeframes((x.T * 32767).astype('<i2').tobytes())
