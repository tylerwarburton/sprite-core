"""Music and sounds for the launch video. The sounds are made here; the music is a recorded
track (tracks.json, credit in ../README.md).
Reads the times from ../timeline.json. Writes music.wav (48 kHz stereo).
python3 music.py [output.wav] [--track=name]
--track=none leaves the music out and keeps the sounds and voices, for places where you add the music yourself."""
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
KEY = -2   # semitones that move the ringing sounds from D into the track's key, A minor

def bus(): return np.zeros((N, 2), np.float32)
fx, voice, send = bus(), bus(), bus()

def put(t, s, v=1.0, pan=0.0, wet=0.0, b=fx):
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

def marimba(m, d=.7): t = T(d); f = hz(m + KEY); return edge(np.sin(2 * np.pi * f * t) * np.exp(-7 * t) + .3 * np.sin(2 * np.pi * 3.93 * f * t) * np.exp(-22 * t), .002, .05)
def bell(m, d=2.2):
    t = T(d); f = hz(m + KEY)
    return edge((np.sin(2 * np.pi * f * t) + .4 * np.sin(2 * np.pi * 2.76 * f * t) * np.exp(-5 * t) + .18 * np.sin(2 * np.pi * 5.4 * f * t) * np.exp(-10 * t)) * np.exp(-2.6 * t), .002, .1)
def whoosh(d=.6, top=6000):
    t = T(d); e = (t / d) ** 2 * np.minimum(1, (d - t) / (d * .18)); x = noise(d); k = t / d
    return (filt(x, 700) * (1 - k) + filt(x, [900, top], 'band') * k) * e
def riser(d): t = T(d); f = 180 * 2 ** (3 * t / d); return (filt(noise(d), 2500, 'high') * .25 + .12 * np.sin(2 * np.pi * np.cumsum(f) / SR)) * (t / d) ** 2.2
def boom(): t = T(1.8); return np.sin(2 * np.pi * np.cumsum(38 + 60 * np.exp(-9 * t)) / SR) * np.exp(-2.6 * t)
def crash(): t = T(2.6); return filt(noise(2.6), 4200, 'high') * np.exp(-1.9 * t) * .35
def click(f=2100): t = T(.03); return (np.sin(2 * np.pi * f * t) * np.exp(-190 * t) + filt(noise(.03), 3000, 'high') * np.exp(-420 * t) * .5)
def pop(f=420): t = T(.13); return np.sin(2 * np.pi * (f * t + f * 2.6 * t * t)) * np.exp(-30 * t)
def buzz(d=.32): t = T(d); return edge(np.tanh(3 * np.sin(2 * np.pi * 158 * t) * (.65 + .35 * np.sin(2 * np.pi * 27 * t))), .01, .03) * .4

def chirp(t, v=.2):
    """The OpenComs sound: two quick rising notes, like a radio opening."""
    for i, m in enumerate((81, 86)): put(t + i * .11, marimba(m, .5) + .5 * bell(m, 1.4)[:int(.5 * SR)], v, .1 * (-1) ** i, .5)

# ---- the sounds, scene by scene
s = S
def scene(n, hit=.35): put(s[n] - .5, whoosh(.55), .4); put(s[n], boom(), hit)
# desk
for i in range(4): put(.3 + i * .1, pop(380 + 80 * i), .22, (i - 1.5) / 3, .3)
put(s['reveal'] - 1.5, riser(1.5), .5, 0, .3)
for i in range(4): put(C['leap'] + i * .08, whoosh(.45), .3, (i - 1.5) / 2)
# reveal
put(s['reveal'], boom(), .6); put(s['reveal'], crash(), .5, 0, .2)
chirp(C['logo'], .3)
# talk
scene('talk')
put(C['hold'], pop(300), .3); chirp(C['letGo'], .17); put(C['answer'] - .12, pop(560), .16)
# dial: the ring clicks as it turns
put(s['dial'] - 1, riser(1), .4, 0, .3); put(s['dial'], crash(), .4)
for n, t in enumerate(C['turns']):
    for i in range(9): put(t - .24 + i * .045, click(1700 + 110 * i), .34, -.3 + i * .08, .05)
    put(t - .02, marimba(86 + 2 * (n % 3), .4), .13, .2, .3)
# allow
a = C['allowTap']
scene('allow', .45)
for i in (0, .42): put(C['buzz'] + i, buzz(), .55)
put(C['read'], whoosh(.35, 2500), .16)
put(a - 1, riser(1), .55, 0, .3)
put(a, boom(), .5); put(a, crash(), .5, 0, .2); put(a, pop(520), .35)
for i, m in enumerate((74, 78, 81, 86)): put(a + i * .07, bell(m), .12, (-.3, .3)[i % 2], .5)
put(a + .2, whoosh(.9, 8000), .45, .4)
# inbox
scene('inbox', .3)
for i, t in enumerate(C['dings']): put(t, bell((78, 81, 86)[i], 1.6), .2, .2, .5); put(t - .02, pop(480), .22)
# record
scene('record', .3)
put(C['recordTap'], pop(300), .4); put(C['recordTap'] + .06, marimba(74, .5), .22, 0, .4)
for i, m in enumerate((86, 90, 93)): put(C['star'] + i * .05, bell(m, 1.5), .13, .2, .5)
# setup
scene('setup', .3)
for i in range(12): put(C['type'] + i * .079, click(900 + 260 * rng.random()), .4, .1)
put(C['code'], pop(360), .35); put(C['scan'], edge(np.sin(2 * np.pi * 1560 * T(.1)), .004, .02), .15, .2, .3)
chirp(C['connected'], .32)
put(s['end'] - 1.5, riser(1.5), .55, 0, .3)
# end
put(s['end'], boom(), .6); put(s['end'], crash(), .55, 0, .2)
z = C['lastHit']
put(z, boom(), .6); put(z, crash(), .4, 0, .3)
chirp(z + .15, .34)

# ---- voices (Kokoro, Apache-2.0, one of the voices the app offers)
def speech(name, t, v):
    r, x = wavfile.read(HERE / f'{name}.wav'); x = x.astype(np.float32); x /= np.abs(x).max()
    x = filt(resample_poly(x, SR // r, 1), 90, 'high'); put(t, x, v, 0, .06, voice); return t, t + len(x) / SR
said = [speech('ask', C['ask'], .95), speech('answer', C['answer'], 1.05)]

def recorded(level):
    """The track: in time with the film, muffled in the quiet scenes, open in the loud ones, and stopped
    on the last hit. `level` is the loudness (RMS) of its loud scenes."""
    speed = TL['bpm'] / TRACK['bpm']
    f = ['-af', f'rubberband=tempo={speed}'] if abs(speed - 1) > .001 else []
    raw = subprocess.run(['ffmpeg', '-v', 'error', '-i', str(HERE / TRACK['file']), *f, '-f', 'f32le', '-ac', '2', '-ar', str(SR), '-'], check=True, capture_output=True).stdout
    x = np.frombuffer(raw, np.float32).reshape(-1, 2)
    first = TRACK['drop'] / speed - s['reveal']   # its drums come in with the logo
    x = x[max(0, int(first * SR)):][:N].copy(); x = np.pad(x, ((0, N - len(x)), (0, 0)))
    # when, how loud, how open
    at, vol, open_ = zip((0, .6, .3), (s['reveal'] - .1, .9, .6), (s['reveal'], 1, 1), (s['talk'] - .2, 1, 1), (s['talk'] + .3, TRACK['talk'], .3),
                         (s['dial'] - 1, TRACK['talk'], .3), (s['dial'], 1, 1), (s['allow'] - .2, 1, 1), (s['allow'] + .1, .6, .1), (a - .1, .75, .5), (a, 1, 1), (LEN, 1, 1))
    t = np.arange(N) / SR
    w = np.interp(t, at, open_)[:, None].astype(np.float32); v = np.interp(t, at, vol)[:, None].astype(np.float32)
    x = x * w + filt(x, 500) * (1 - w)
    loud = (t > s['inbox']) & (t < s['end']); x *= level / np.sqrt((x[loud] ** 2).mean())
    stop = int((z + .3) * SR); fade = np.ones(N, np.float32)
    fade[stop:stop + SR // 4] = np.linspace(1, 0, SR // 4) ** 2; fade[stop + SR // 4:] = 0
    x = x * v * fade[:, None]
    tail = int((z - .1) * SR); send[tail:] += x[tail:] * .5   # rings out in the room
    return x

# ---- mix
tt = np.arange(N) / SR
duck = np.ones(N, np.float32)
for u, w in said: duck *= 1 - .6 * np.clip(np.minimum((tt - u + .15) / .15, (w + .3 - tt) / .3), 0, 1)
played = recorded(.17) if TRACK else 0
L = int(1.7 * SR); e = np.exp(-np.arange(L) / SR * 3.6)[:, None]
ir = filt(filt(rng.standard_normal((L, 2)) * e, 5200), 250, 'high'); ir[:int(.012 * SR)] = 0; ir /= np.sqrt((ir ** 2).sum(0))
rev = np.stack([fftconvolve(send[:, c], ir[:, c])[:N] for c in (0, 1)], 1)
mix = (rev * .8 + fx * .95 + played) * duck[:, None] + voice
mix = filt(mix, 28, 'high')
end = np.clip((LEN - tt) / .6, 0, 1)[:, None]
mix = (mix * end)[:LEN * SR]
mix /= np.percentile(np.abs(mix), 99.9) / .74
mix = np.where(np.abs(mix) > .7, np.sign(mix) * (.7 + .27 * np.tanh((np.abs(mix) - .7) / .27)), mix)
out = args[0] if args else HERE / 'music.wav'
wavfile.write(out, SR, (mix * 32767).astype(np.int16))
print('peak', round(float(np.abs(mix).max()), 3))
