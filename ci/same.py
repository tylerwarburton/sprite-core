"""TEST BRANCH ONLY. Is the recording as it was put there, and what was added to it?"""
import json, statistics as st, sys
i = sys.argv[1]; b = json.load(open(f"/tmp/voices/{i}.json")); n = json.load(open("/tmp/now.json"))
sound = open(f"/tmp/voices/{i}.aac","rb").read() == open("/tmp/now.aac","rb").read()
keep = all(n["recording"][k] == v for k, v in b["recording"].items()) and n.get("names", {}) == b["names"] and [{k: l.get(k) for k in b["lines"][0]} for l in n["lines"]] == b["lines"]
print(f"  {i}: sound {'same' if sound else 'CHANGED'}, text {'same' if keep else 'CHANGED'}, voices {n.get('voices')}, tones {len(n.get('tones', {}))} of {len(b['lines'])}")
t = n.get("tones")
if t:
    truth = json.load(open(f"/tmp/voices/{i}.truth")); every = 70; right = wrong = missed = 0
    for k, x in sorted(t.items(), key=lambda a: int(a[0])):
        want = truth.get(str(int(k) % every)); got = x.get("notes", [])
        right += want in got if want else 0; missed += bool(want) and want not in got; wrong += len([g for g in got if g != want])
        if int(k) < every and (want or got): print(f"    line {k}: made {want}, app says {got}, {x['db']:.1f} dB, {x.get('hz') or 0:.0f} Hz, {x.get('pace') or 0:.1f} letters/s")
    for s in (1, 2):
        m = [x for k, x in t.items() if b["lines"][int(k)]["speaker"] == s]; print(f"    speaker {s}: usually {st.median(x['db'] for x in m):.1f} dB, {st.median(x.get('hz') or 0 for x in m):.0f} Hz, {st.median(x.get('pace') or 0 for x in m):.1f} letters/s, no pitch in {sum(not x.get('hz') for x in m)}")
    print(f"    made changes found {right}, missed {missed}, other notes {wrong}")
