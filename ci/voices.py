"""TEST BRANCH ONLY. Synthetic talks with known changes: python voices.py model.onnx outdir"""
import functools, json, os, subprocess, sys
import numpy as np
from piper_tts import PiperVoice, SynthesisConfig
model, out = sys.argv[1:3]; os.makedirs(out, exist_ok=True)
v = PiperVoice.load(model); R = 16000; T0 = 1766700000000
S = """The delivery from the harbor arrives early on Tuesday morning.|We should paint the fence before the weather turns cold again.|I left the blue folder on the table next to the window.|The new bakery around the corner opens at seven every day.|Our train was late, so we missed the first part of the show.|Please send me the list of guests before the end of the week.|The garden needs water twice a day when it is this warm.|She found an old map of the city in her grandfather's desk.|We could take the smaller car and leave the big one at home.|The meeting room upstairs is free from ten until noon.|He repaired the kitchen lamp with a piece of copper wire.|There are three boxes of apples left in the cellar.|The museum shows paintings of ships until the end of March.|I would rather walk along the river than sit in traffic.|The teacher asked everybody to bring a favorite book.|Dinner is ready as soon as the potatoes are soft.|My neighbor plays the piano every evening after eight.|The road over the hill is closed because of the snow.|We counted forty birds on the lake this morning.|The printer on the second floor is out of paper again.|Nobody remembered where the spare key was hidden.|The farmer sells honey and eggs at the market on Friday.|A long bridge connects the island with the mainland.|They planned the trip for months and then it rained.""".split("|")
def ff(x, *a):
    p = subprocess.run(["ffmpeg","-v","error","-f","s16le","-ar",str(v.config.sample_rate),"-ac","1","-i","-",*a,"-ar",str(R),"-f","s16le","-"], input=x, capture_output=True, check=True); return np.frombuffer(p.stdout, np.int16).astype(np.float32)
@functools.lru_cache(None)
def say(who, text, how):
    cfg = SynthesisConfig(speaker_id=who, length_scale=0.62 if how=="faster" else 1.0)
    raw = b"".join(c.audio_int16_bytes for c in v.synthesize(text, cfg))
    sr = v.config.sample_rate
    x = ff(raw, *(["-af", f"asetrate={int(sr*1.35)},aresample={sr},atempo={1/1.35}"] if how=="higher" else []))
    x = x[np.flatnonzero(np.abs(x) > 300)[0]:np.flatnonzero(np.abs(x) > 300)[-1]]
    return x / np.sqrt(np.mean(x**2)) * 1600 * {"louder":2.8,"quieter":0.36}.get(how,1)
def talk(id, people, names, first, n, change={}, noise=None, times=1):
    snd, lines, truth, at = [], [], {}, 0
    for i in range(n):
        s = i % len(people); how = change.get(i)
        x = say(people[s], S[(first+i) % len(S)], how); gap = np.zeros(R//2, np.float32)
        lines.append(dict(at=at*1000//R, text=S[(first+i) % len(S)], speaker=s+1, end=(at+len(x))*1000//R)); at += len(x)+len(gap); snd += [x, gap]
        if how: truth[i] = how
    x = np.concatenate(snd); one = len(x)*1000//R
    if noise is not None: x = x + np.random.default_rng(1).normal(0, 1600*10**(-noise/20), len(x))
    base = list(lines)
    for k in range(1, times): lines += [{**l, "at": l["at"]+k*one, "end": l["end"]+k*one} for l in base]
    x = np.tile(np.clip(x, -32767, 32767).astype(np.int16), times); d = len(x)*1000//R
    subprocess.run(["ffmpeg","-v","error","-y","-f","s16le","-ar",str(R),"-ac","1","-i","-","-c:a","aac","-b:a","32k","-f","adts",f"{out}/{id}.aac"], input=x.tobytes(), check=True)
    json.dump(dict(recording=dict(id=id, startedAt=T0, durationMs=d, ended=True, format=2, zone="America/New_York"), lines=lines, names=names), open(f"{out}/{id}.json","w"))
    json.dump(truth, open(f"{out}/{id}.truth","w")); print(id, f"{d/1000:.0f}s, {len(lines)} lines")
A, B, C, D, E = 10, 25, 60, 120, 300
ch = {8:"louder", 13:"faster", 18:"higher", 23:"quieter", 28:"faster", 33:"louder"}
talk("short", [A, B], {1:"Anna", 2:"Ben"}, 0, 70, ch)
talk("again", [C, A], {}, 7, 24)
talk("strangers", [D, E], {}, 3, 24)
talk("noisy", [B, C, A], {}, 11, 30, noise=10)
talk("long", [A, B], {1:"Anna", 2:"Ben"}, 0, 70, ch, times=20)
