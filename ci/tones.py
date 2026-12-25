"""make OUT: one tone per second, each its own pitch, so any moment of a recording says when it was played.
read REC JSON T0MS: compares the clock time the app gives each moment with when it was really played."""
import sys, json, subprocess, numpy as np
R=16000; F0=400; STEP=24; N=280
if sys.argv[1]=="make":
    t=np.arange(R)/R
    x=np.concatenate([np.sin(2*np.pi*(F0+STEP*k)*t)*.5 for k in range(N)])
    subprocess.run(["ffmpeg","-v","error","-y","-f","s16le","-ar",str(R),"-ac","1","-i","-",sys.argv[2]],input=(x*32767).astype("<i2").tobytes(),check=True); sys.exit()
rec,meta,t0=sys.argv[2],json.load(open(sys.argv[3])),float(sys.argv[4]); r=meta.get("recording",meta)
raw=subprocess.run(["ffmpeg","-v","error","-i",rec,"-f","s16le","-ar",str(R),"-ac","1","-"],capture_output=True).stdout
x=np.frombuffer(raw,"<i2").astype(float); print("  sound %.3f s, app says %.3f s, loudness %.0f, exact-zero part %.1f s"%(len(x)/R,r["durationMs"]/1000,np.sqrt((x**2).mean()) if len(x) else 0,(x==0).sum()/R))
W=R//4; H=R//50; win=np.hanning(W); ks=[]
for i in range(0,len(x)-W,H):
    s=x[i:i+W]
    if np.sqrt((s**2).mean())<30: ks.append(-1); continue
    sp=np.abs(np.fft.rfft(s*win,8*W)); f=np.argmax(sp)*R/(8*W); k=(f-F0)/STEP; ks.append(round(k) if abs(k-round(k))<.3 and 0<=round(k)<N else -1)
def timeof(at):
    z=[p for p in r.get("resumed",[]) if p["at"]<=at]; return z[-1]["time"]+at-z[-1]["at"] if z else r["startedAt"]+at
# each change to the next pitch is an exact second of the source
off=[]
for i in range(1,len(ks)):
    if ks[i]==ks[i-1]+1 and ks[i-1]>=0:
        at=(i*H+W/2)/R*1000; off.append((at,timeof(at)-(t0+ks[i]*1000)))
seg=[0]+[p["at"] for p in r.get("resumed",[])]+[1e12]
for a,b in zip(seg,seg[1:]):
    o=[v for at,v in off if a<=at<b]
    if o: print("  from %7.1f s in the sound: app's clock minus real clock, median %6.0f ms (%d points)"%(a/1000,np.median(o),len(o)))
