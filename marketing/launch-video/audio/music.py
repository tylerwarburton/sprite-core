"""Music and sounds for the launch video. The sounds are made here; the music is a recorded
track (tracks.json, credit in ../README.md).
Reads the times from ../timeline.json. Writes music.wav (48 kHz stereo).
python3 music.py [output.wav] [--track=name]
--track=none plays the first music instead, made here like the sounds."""
import json, subprocess, sys, pathlib
import numpy as np
from scipy.signal import butter, sosfilt, fftconvolve, resample_poly
from scipy.io import wavfile

HERE = pathlib.Path(__file__).parent
TL = json.loads((HERE.parent / 'timeline.json').read_text())
S, C = TL['scenes'], TL['cues']
SR, LEN = 48000, TL['length']
B = 60 / TL['bpm']
N = (LEN + 4) * SR
rng = np.random.default_rng(7)
args = [a for a in sys.argv[1:] if not a.startswith('--')]
name = next((a[8:] for a in sys.argv[1:] if a.startswith('--track=')), 'favorite')
TRACK = json.loads((HERE / 'tracks.json').read_text())[name] if name != 'none' else None
KEY = TRACK.get('soundsKey', 0) if TRACK else 0   # semitones that move the ringing sounds into the track's key

def bus(): return np.zeros((N, 2), np.float32)
drums, low, keys, pads, fx, voice, send = (bus() for _ in range(7))

def put(b, t, s, v=1.0, pan=0.0, wet=0.0):
    if TRACK and any(b is x for x in (drums, low, keys, pads)): return
    i = int(t * SR)
    s = s[:max(0, N - i)]
    if i < 0 or not len(s): return
    st = np.stack([s * np.sqrt((1 - pan) / 2), s * np.sqrt((1 + pan) / 2)], 1) * (v * 1.41)
    b[i:i + len(s)] += st
    if wet: send[i:i + len(s)] += st * wet

T = lambda d: np.arange(int(d * SR)) / SR
hz = lambda m: 440 * 2 ** ((m - 69) / 12)
def filt(x, f, kind='low', o=2): return sosfilt(butter(o, f, kind, fs=SR, output='sos'), x, axis=0)
def edge(x, a=.004, r=.02):
    n, m = int(a * SR), int(r * SR)
    x = x.copy(); x[:n] *= np.linspace(0, 1, n); x[-m:] *= np.linspace(1, 0, m); return x
noise = lambda d: rng.standard_normal(int(d * SR))

# ---- instruments
def kick():
    t = T(.42); f = 47 + 170 * np.exp(-34 * t)
    return np.tanh(1.7 * np.sin(2 * np.pi * np.cumsum(f) / SR) * np.exp(-7.5 * t)) + filt(noise(.42), 3000, 'high') * np.exp(-260 * t) * .25
def clap():
    t = T(.32); e = np.exp(-19 * t)
    for d in (.010, .021): e += np.where(t > d, np.exp(-90 * (t - d)), 0) * .8
    return filt(noise(.32), [900, 7800], 'band') * e * .5
def hat(open_=False):
    d = .26 if open_ else .07
    return edge(filt(noise(d), 7800, 'high', 4) * np.exp(-T(d) * (15 if open_ else 70)) * .4, .001, .01)
def shaker(): t = T(.09); return filt(noise(.09), [4500, 11000], 'band') * np.sin(np.pi * t / .09) ** 2 * .3
def snare(): t = T(.18); return filt(noise(.18), [500, 9000], 'band') * np.exp(-24 * t) * .5 + np.sin(2 * np.pi * 195 * t) * np.exp(-32 * t) * .4
def saw(f, t, cut):
    x = np.zeros_like(t)
    for k in range(1, 40):
        if f * k > min(cut * 3, 16000): break
        x += np.sin(2 * np.pi * f * k * t) / k / (1 + (f * k / cut) ** 2)
    return x
def bass(m, d): t = T(d); return edge(np.tanh(1.6 * (np.sin(2 * np.pi * hz(m) * t) + .55 * saw(hz(m), t, 500))) * np.exp(-1.6 * t), .005, .03)
def pluck(m, d=.6, bright=2600):
    t = T(d); f = hz(m)
    return edge(sum(np.sin(2 * np.pi * f * k * t + k) / k ** 1.1 * np.exp(-t * (4.5 + 2.6 * k)) for k in range(1, 10) if f * k < bright * 4), .002, .03)
def marimba(m, d=.7): t = T(d); f = hz(m + KEY); return edge(np.sin(2 * np.pi * f * t) * np.exp(-7 * t) + .3 * np.sin(2 * np.pi * 3.93 * f * t) * np.exp(-22 * t), .002, .05)
def bell(m, d=2.2):
    t = T(d); f = hz(m + KEY)
    return edge((np.sin(2 * np.pi * f * t) + .4 * np.sin(2 * np.pi * 2.76 * f * t) * np.exp(-5 * t) + .18 * np.sin(2 * np.pi * 5.4 * f * t) * np.exp(-10 * t)) * np.exp(-2.6 * t), .002, .1)
def pad(ms, d, cut=1400, a=.25, r=.5):
    """Two detuned layers, one per side."""
    t = T(d + r); out = []
    for side in (-1, 1):
        x = sum(saw(hz(m) * (1 + side * e), t + rng.random(), cut) for m in ms for e in (.0022, -.0009))
        out.append(edge(x, a, r))
    return np.stack(out, 1) / len(ms)
def add_pad(t, ms, d, v, **k):
    if TRACK: return
    x = pad(ms, d, **k); i = int(t * SR); x = x[:N - i]; pads[i:i + len(x)] += x * v; send[i:i + len(x)] += x * v * .35
def whoosh(d=.6, top=6000):
    t = T(d); e = (t / d) ** 2 * np.minimum(1, (d - t) / (d * .18)); x = noise(d); k = t / d
    return (filt(x, 700) * (1 - k) + filt(x, [900, top], 'band') * k) * e
def riser(d): t = T(d); f = 180 * 2 ** (3 * t / d); return (filt(noise(d), 2500, 'high') * .25 + .12 * np.sin(2 * np.pi * np.cumsum(f) / SR)) * (t / d) ** 2.2
def boom(): t = T(1.8); return np.sin(2 * np.pi * np.cumsum(38 + 60 * np.exp(-9 * t)) / SR) * np.exp(-2.6 * t)
def crash(): t = T(2.6); return filt(noise(2.6), 4200, 'high') * np.exp(-1.9 * t) * .35
def click(f=2100): t = T(.03); return (np.sin(2 * np.pi * f * t) * np.exp(-190 * t) + filt(noise(.03), 3000, 'high') * np.exp(-420 * t) * .5)
def pop(f=420): t = T(.13); return np.sin(2 * np.pi * (f * t + f * 2.6 * t * t)) * np.exp(-30 * t)
def buzz(d=.32): t = T(d); return edge(np.tanh(3 * np.sin(2 * np.pi * 158 * t) * (.65 + .35 * np.sin(2 * np.pi * 27 * t))), .01, .03) * .4

K, CL, H, HO, SH, SN = kick(), clap(), hat(), hat(True), shaker(), snare()

def chirp(t, v=.2, b=None, up=True):
    """The OpenComs sound: two quick rising notes, like a radio opening."""
    a, c = (81, 86) if up else (86, 81)
    for i, m in enumerate((a, c)): put(fx if b is None else b, t + i * .11, marimba(m, .5) + .5 * bell(m, 1.4)[:int(.5 * SR)], v, .1 * (-1) ** i, .5)

# ---- harmony: D, Bm, G, A (and the darker Bm, G, Em, A while an agent waits for an answer)
D_ = (38, [62, 66, 69, 73]); BM = (35, [59, 62, 66, 69]); G_ = (31, [59, 62, 66, 67]); A_ = (33, [57, 61, 64, 71]); EM = (40, [59, 64, 66, 67])
RIFF = [0, None, 2, 3, None, 1, 2, None, 3, None, 1, 2, 0, None, 3, 2]

def groove(t0, bars, chords, k=1., clap_=1., hats=1., bas=1., riff=1., pd=1., oct=12, cut=1500):
    for b in range(bars):
        t, (root, ch) = t0 + b * 4 * B, chords[b % len(chords)]
        for q in range(4):
            if k: put(drums, t + q * B, K, .78 * k)
            if clap_ and q % 2: put(drums, t + q * B, CL, .52 * clap_, 0, .12)
            if hats:
                put(drums, t + (q + .5) * B, HO, .5 * hats, -.2)
                for e in range(4): put(drums, t + (q + e / 4) * B + (.012 if e % 2 else 0), SH if e % 2 else H, (.5, .5, .3, .5)[e] * hats, .3)
        if bas:
            for x, o, d in ((.5, 0, .22), (.75, 0, .12), (1.5, 0, .22), (2.5, 12, .2), (2.75, 0, .12), (3.25, 7, .16), (3.5, 12, .2)): put(low, t + x * B, bass(root + o - (0 if root < 36 else 12) + 0, d), .42 * bas)
            put(low, t, bass(root if root < 36 else root - 12, .24), .42 * bas)
        if riff:
            for i, n in enumerate(RIFF):
                if n is not None: put(keys, t + i * B / 4 + (.014 if i % 2 else 0), pluck(ch[n] + oct), .13 * riff * (1 if i % 4 == 0 else .8), (-.45, .45)[i % 2], .3)
        if pd: add_pad(t, ch, 4 * B, .07 * pd, cut=cut, a=.03, r=.15)

s = S
# 1 desk: quiet, machines ticking
for b, (root, ch) in enumerate((BM, G_, A_)):
    add_pad(b * 2, ch, 2, .05 + .015 * b, cut=500 + 350 * b, a=.5, r=.6)
    put(low, b * 2, bass(root, 1.6), .26)
for i in range(22):
    t = .5 + i * B / 2
    if t < 5.5: put(keys, t, pluck([71, 74, 78, 74, 69, 74, 78, 81][i % 8], .4, 1200 + 90 * i), .05 + .003 * i, (-.5, .5)[i % 2], .5)
for i in range(4): put(fx, .6 + i * .25, pop(380 + 80 * i), .22, (i - 1.5) / 3, .3)
put(fx, 6 - 2, riser(2), .5, 0, .3)
for i in range(4): put(fx, C['leap'] + i * .1, whoosh(.45), .3, (i - 1.5) / 2)
for i in range(6): put(drums, 5.25 + i * B / 4, SN, .1 + .06 * i)
# 2 reveal
put(fx, 6, boom(), .6); put(fx, 6, crash(), .5, 0, .2)
groove(s['reveal'], 2, (D_, G_))
chirp(C['logo'], .3)
# 3 talk: make room for the voices
put(fx, s['talk'] - .5, whoosh(.55), .4); put(fx, s['talk'], boom(), .35)
for b, (root, ch) in enumerate((D_, BM, G_, A_, D_)):
    t = s['talk'] + b * 2
    add_pad(t, ch, 2, .05, cut=800, a=.12, r=.4); put(low, t, bass(root if root < 36 else root - 12, 1.7), .3)
    for q in range(4): put(drums, t + q * B, filt(K, 300), .36 if q % 2 == 0 else 0); put(drums, t + (q + .5) * B, SH, .3, .3)
    for i in (0, 3, 6, 10, 13): put(keys, t + i * B / 4, pluck(ch[i % 4] + 12, .5, 1500), .055, (-.4, .4)[i % 2], .6)
put(fx, C['hold'], pop(300), .3); chirp(C['letGo'], .17); put(fx, C['answer'] - .12, pop(560), .16)
put(fx, s['dial'] - 1, riser(1), .4, 0, .3)
# 4 dial
put(fx, s['dial'], crash(), .4)
groove(s['dial'], 3, (D_, BM, G_), riff=1.1)
for t in C['turns']:
    for i in range(7): put(fx, t - .22 + i * .045, click(1700 + 130 * i), .34, -.3 + i * .1, .05)
    put(fx, t - .02, marimba(86 + 2 * (C['turns'].index(t) % 3), .4), .13, .2, .3)
# 5 allow
a = C['allowTap']
put(fx, s['allow'] - .5, whoosh(.55), .4); put(fx, s['allow'], boom(), .45)
for i in (0, .42): put(fx, C['buzz'] + i, buzz(), .55)
for b, (root, ch) in enumerate((BM, EM)):
    t = s['allow'] + b * 2; add_pad(t, ch, 2, .06, cut=700 + 300 * b, a=.05, r=.3)
    for q in range(4): put(low, t + q * B, bass(root - (12 if root > 36 else 0), .3), .3); put(drums, t + q * B, K, .5); put(drums, t + (q + .5) * B, SH, .32, .3)
add_pad(s['allow'] + 4, A_[1], 1, .07, cut=1500, a=.03, r=.1); put(low, s['allow'] + 4, bass(33, .9), .34)
for i in range(4): put(drums, a - 1 + i * B / 2, SN, .1 + .07 * i)
put(fx, a - 1, riser(1), .55, 0, .3)
put(fx, a, boom(), .5); put(fx, a, crash(), .5, 0, .2); put(fx, a, pop(520), .35)
for i, m in enumerate((74, 78, 81, 86)): put(fx, a + i * .07, bell(m), .12, (-.3, .3)[i % 2], .5)
def half(t, c, n):  # n beats of the groove
    root, ch = c
    for q in range(n):
        put(drums, t + q * B, K, .78); put(drums, t + (q + .5) * B, HO, .3, -.2); put(low, t + (q + .5) * B, bass(root if root < 36 else root - 12, .2), .42)
        for e in range(4): put(drums, t + (q + e / 4) * B, SH, .28, .3)
        if (t + q * B) % 1 > .4: put(drums, t + q * B, CL, .5, 0, .12)
    for i in range(n * 4):
        m = RIFF[i % 16]
        if m is not None: put(keys, t + i * B / 4, pluck(ch[m] + 12), .13, (-.45, .45)[i % 2], .3)
    add_pad(t, ch, n * B, .07, a=.03, r=.15)
half(a, D_, 2); groove(a + 1, 1, (G_,))
put(fx, a + .2, whoosh(.9, 8000), .45, .4)
# 6 inbox
put(fx, s['inbox'] - .5, whoosh(.55), .4)
groove(s['inbox'], 3, (BM, G_, A_), clap_=.8, pd=1.2)
for i, t in enumerate(C['dings']): put(fx, t, bell((78, 81, 86)[i], 1.6), .2, .2, .5); put(fx, t - .02, pop(480), .22)
# 7 record
put(fx, s['record'] - .5, whoosh(.55), .4)
groove(s['record'], 2, (D_, G_), clap_=.9)
put(fx, C['recordTap'], pop(300), .4); put(fx, C['recordTap'] + .06, marimba(74, .5), .22, 0, .4)
for i, m in enumerate((86, 90, 93)): put(fx, C['star'] + i * .05, bell(m, 1.5), .13, .2, .5)
# 8 setup
put(fx, s['setup'] - .5, whoosh(.55), .4)
groove(s['setup'], 1, (BM,), hats=.8, riff=.8)
groove(s['setup'] + 2, 1, (EM,), clap_=1, riff=1)
groove(s['setup'] + 4, 1, (A_,), k=1, bas=.7, riff=1.1)
for i in range(12): put(fx, C['type'] + i * .083, click(900 + 260 * rng.random()), .4, .1)
put(fx, C['code'], pop(360), .35); put(fx, C['scan'], np.concatenate([edge(np.sin(2 * np.pi * 1560 * T(.1)), .004, .02)]), .15, .2, .3)
chirp(C['connected'], .32)
put(fx, s['end'] - 2, riser(2), .6, 0, .3)
for i in range(16): put(drums, s['end'] - 2 + i * B / 4, SN, (.04 + .018 * i))
# 9 end
put(fx, s['end'], boom(), .6); put(fx, s['end'], crash(), .55, 0, .2)
groove(s['end'], 2, (D_, G_), riff=1.2, pd=1.3, cut=2200)
for i, m in enumerate((81, 86, 90, 88, 86, 81, 83, 86)): put(keys, s['end'] + i * B, bell(m, 1.2), .085, 0, .6)
z = C['lastHit']
put(drums, z, K, .8); put(fx, z, boom(), .6); put(fx, z, crash(), .4, 0, .3)
if not TRACK:
    x = pad([50, 57, 62, 66, 69, 74], .5, cut=2000, a=.01, r=1.6); pads[int(z * SR):int(z * SR) + len(x)] += x * .1; send[int(z * SR):int(z * SR) + len(x)] += x * .05
chirp(z + .5, .34)

# ---- voices (Kokoro, Apache-2.0, one of the voices the app offers)
def speech(name, t, v):
    r, x = wavfile.read(HERE / f'{name}.wav'); x = x.astype(np.float32); x /= np.abs(x).max()
    x = filt(resample_poly(x, SR // r, 1), 90, 'high'); put(voice, t, x, v, 0, .06); return t, t + len(x) / SR
said = [speech('ask', C['ask'], .95), speech('answer', C['answer'], 1.05)]

def recorded(level):
    """The recorded track: in time with the film, muffled in the quiet scenes, open in the loud ones,
    and stopped on the last hit. `level` is the loudness (RMS) of its loud scenes."""
    speed = TL['bpm'] / TRACK['bpm']
    f = ['-af', f'rubberband=tempo={speed}'] if abs(speed - 1) > .001 else []
    raw = subprocess.run(['ffmpeg', '-v', 'error', '-i', str(HERE / TRACK['file']), *f, '-f', 'f32le', '-ac', '2', '-ar', str(SR), '-'], check=True, capture_output=True).stdout
    x = np.frombuffer(raw, np.float32).reshape(-1, 2)
    first = TRACK['firstBeat'] / speed + TRACK['startBar'] * 4 * B   # the bar that plays at 0:00
    x = x[max(0, int(first * SR)):][:N].copy(); x = np.pad(x, ((0, N - len(x)), (0, 0)))
    talk = TRACK.get('talk', .7)
    at, vol, open_ = zip(*[(0, 0, .0), (.8, .5, .0), (5.9, .75, .5), (6, 1, 1), (9.8, 1, 1), (10.3, talk, .3),
                           (18.5, talk, .3), (20, 1, 1), (25.8, 1, 1), (26.1, .6, .1), (30.9, .75, .5), (31, 1, 1), (60, 1, 1)])
    t = np.arange(N) / SR
    w = np.interp(t, at, open_)[:, None].astype(np.float32); v = np.interp(t, at, vol)[:, None].astype(np.float32)
    x = x * w + filt(x, 500) * (1 - w)
    loud = (t > 20) & (t < 25.8); x *= level / np.sqrt((x[loud] ** 2).mean())
    stop = int((C['lastHit'] + .3) * SR); fade = np.ones(N, np.float32)
    fade[stop:stop + SR // 4] = np.linspace(1, 0, SR // 4) ** 2; fade[stop + SR // 4:] = 0
    x = x * v * fade[:, None]
    tail = int((C['lastHit'] - .1) * SR); send[tail:] += x[tail:] * .5   # rings out in the room
    return x

# ---- mix
tt = np.arange(N) / SR
pump = np.ones(N, np.float32)   # the kick makes room for itself
for bar0, bar1 in ((s['reveal'], s['talk']), (s['dial'], s['allow']), (a, s['end'] + 4)):
    m = (tt >= bar0) & (tt < bar1); ph = ((tt[m] - bar0) % B) / B; pump[m] = 1 - .5 * np.exp(-5.5 * ph)
duck = np.ones(N, np.float32)
for u, w in said: duck *= 1 - (.6 if TRACK else .52) * np.clip(np.minimum((tt - u + .15) / .15, (w + .3 - tt) / .3), 0, 1)
L = int(1.7 * SR); e = np.exp(-np.arange(L) / SR * 3.6)[:, None]
ir = filt(filt(rng.standard_normal((L, 2)) * e, 5200), 250, 'high'); ir[:int(.012 * SR)] = 0; ir /= np.sqrt((ir ** 2).sum(0))
played = recorded(TRACK.get('level', .17)) if TRACK else 0
rev = np.stack([fftconvolve(send[:, c], ir[:, c])[:N] for c in (0, 1)], 1)
music = drums * .8 + low * pump[:, None] * .5 + (keys * 2.3 + pads * 1.9) * pump[:, None] + rev * .8 + fx * .95 + played
mix = music * duck[:, None] + voice
mix = filt(mix, 28, 'high')
end = np.clip((LEN - tt) / 1.0, 0, 1)[:, None]
mix = (mix * end)[:LEN * SR]
mix /= np.percentile(np.abs(mix), 99.9) / .74
mix = np.where(np.abs(mix) > .7, np.sign(mix) * (.7 + .27 * np.tanh((np.abs(mix) - .7) / .27)), mix)
out = args[0] if args else HERE / 'music.wav'
wavfile.write(out, SR, (mix * 32767).astype(np.int16))
print('peak', round(float(np.abs(mix).max()), 3))
