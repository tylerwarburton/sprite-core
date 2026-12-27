"""The sound of one video: effects from short-videos/music.py, the voices, and a track that steps back while someone speaks.

python3 sound.py film.json effects.wav [music.wav track.mp3 26.125]
"""
import json, os, subprocess, sys, tempfile, wave
import numpy as np

here = os.path.dirname(os.path.abspath(__file__)); sr = 48000
film = json.load(open(sys.argv[1])); N = int(film['dur'] * sr)

def read(path, *cut):
    raw = subprocess.run(['ffmpeg', '-v', 'error', *cut, '-i', path, '-ac', '2', '-ar', str(sr), '-f', 'f32le', '-'], check=True, capture_output=True).stdout
    return np.frombuffer(raw, '<f4').reshape(-1, 2).T.astype(float)

def write(path, x):
    x = x * min(1, .9 / np.abs(x).max())
    with wave.open(path, 'wb') as o: o.setnchannels(2); o.setsampwidth(2); o.setframerate(sr); o.writeframes((x.T * 32767).astype('<i2').tobytes())

with tempfile.TemporaryDirectory() as d:  # music.py knows its own videos by name. 'talk' only decides on the band, which isn't used.
    json.dump({**film, 'id': 'talk'}, open(d + '/cue.json', 'w'))
    subprocess.run([sys.executable, here + '/../short-videos/music.py', d + '/cue.json', d + '/fx.wav', 'none'], check=True)
    x = np.zeros((2, N)); fx = read(d + '/fx.wav')[:, :N]; x[:, :fx.shape[1]] = fx * .5 / np.abs(fx).max()

speaks = np.zeros(N)
for name, at in film['voices']:
    v = read(f'{here}/voices/{name}.wav'); i = int(at * sr); n = min(v.shape[1], N - i)
    x[:, i:i + n] += v[:, :n] * .085 / np.sqrt((v ** 2).mean()); speaks[max(0, i - sr // 5):i + n + sr // 8] = 1
write(sys.argv[2], x)

if len(sys.argv) > 3:
    song = read(sys.argv[4], '-ss', sys.argv[5], '-t', str(film['dur']))
    if song.shape[1] < N - sr // 50: raise SystemExit('the track ends before the video does')
    song = np.pad(song, ((0, 0), (0, max(0, N - song.shape[1]))))[:, :N]
    k = np.ones(sr // 5) / (sr // 5); duck = 1 - .72 * np.convolve(speaks, k, 'same')
    end = int(film['end'] * sr); out = np.ones(N); out[:960] = np.linspace(0, 1, 960); out[end:] = np.linspace(1, 0, N - end) ** .7
    write(sys.argv[3], x + song * .1 / np.sqrt((song ** 2).mean()) * duck * out)
