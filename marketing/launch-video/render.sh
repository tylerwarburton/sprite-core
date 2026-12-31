#!/bin/sh
# Makes the finished video: ./render.sh [output.mp4] [--cast=letters|neutral] [--shape=tall] [--scene=tap] [--track=none]
# FPS=30 halves the time. Frames go to a folder of their own in /tmp.
set -e
cd "$(dirname "$0")"
out="opencoms-launch.mp4"; cast=""; track=""
for a in "$@"; do case "$a" in --cast=*|--shape=*|--scene=*) cast="$cast $a" ;; --track=*) track="$a" ;; *) out="$a" ;; esac; done
fps="${FPS:-60}"; jobs="${JOBS:-$(nproc)}"; frames="$(mktemp -d)"
pids=""
trap 'kill $pids 2>/dev/null || true; wait; rm -rf "$frames"' EXIT
python3 audio/music.py $track
npm run --silent build -- --log-level=error
i=0
while [ "$i" -lt "$jobs" ]; do node shoot.js frames "$frames" "$i" "$jobs" "$fps" $cast & pids="$pids $!"; i=$((i + 1)); done
for p in $pids; do wait "$p"; done
ffmpeg -v error -y -framerate "$fps" -i "$frames/%05d.jpg" -i audio/music.wav \
  -vf "scale=in_range=pc:in_color_matrix=bt601:out_range=tv:out_color_matrix=bt709,format=yuv420p" \
  -c:v libx264 -preset slow -crf 17 -color_range tv -colorspace bt709 -color_primaries bt709 -color_trc bt709 \
  -af "volume=-1.5dB" -c:a aac -b:a 256k -movflags +faststart -shortest "$out"
ls -l "$out"
