#!/usr/bin/env bash
set -uo pipefail
PART=$1; ( sleep 1800; echo TOO-LONG; kill $$ ) &
export ANDROID_USER_HOME=/tmp/android ANDROID_AVD_HOME=/tmp/avd; mkdir -p /tmp/android /tmp/avd
export JAVA_HOME="${JAVA_HOME_17_X64:-$JAVA_HOME}"; SDK=$ANDROID_HOME; export PATH=$SDK/platform-tools:$SDK/emulator:$SDK/cmdline-tools/latest/bin:$PATH
echo 'KERNEL=="kvm", GROUP="kvm", MODE="0666", OPTIONS+="static_node=kvm"' | sudo tee /etc/udev/rules.d/99-kvm4all.rules >/dev/null; sudo udevadm control --reload-rules; sudo udevadm trigger --name-match=kvm
PIMG="system-images;android-34;google_apis;x86_64"; WIMG="system-images;android-34;android-wear;x86_64"
( yes | sdkmanager --licenses; sdkmanager emulator platform-tools "$PIMG" ) >/tmp/sdk.log 2>&1 & s=$!
( sudo apt-get update; sudo apt-get install -y ffmpeg pulseaudio pulseaudio-utils libpulse0; pip install --break-system-packages numpy ) >/tmp/apt.log 2>&1 & a=$!
( python3 -m venv /tmp/v; /tmp/v/bin/pip -q install piper-tts numpy; mkdir -p /tmp/tts; curl -sL https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-en_US-libritts_r-medium.tar.bz2 | tar xj -C /tmp/tts; for i in $(seq 100); do command -v ffmpeg >/dev/null && break; sleep 3; done; /tmp/v/bin/python ci/voices.py /tmp/tts/vits*/en_US-libritts_r-medium.onnx /tmp/voices ) >/tmp/voices.log 2>&1 & vo=$!
(cd apps/android && ./gradlew --no-daemon --continue :phone:assembleDebug 2>&1 | grep -E "PROBE|^e: |FAILED|BUILD|went wrong|Exception" ); wait $s $a; tail -n 2 /tmp/sdk.log; tail -n 2 /tmp/apt.log
grep -rh "PROBE" apps/android/phone/build/test-results 2>/dev/null | sort -u
python3 ci/tones.py make /tmp/tones.wav
export XDG_RUNTIME_DIR=/tmp/xdg; mkdir -p -m700 $XDG_RUNTIME_DIR; pulseaudio --start --exit-idle-time=-1; pactl load-module module-null-sink sink_name=room; pactl set-default-sink room; pactl set-default-source room.monitor; pactl info | grep Default
export QEMU_AUDIO_DRV=pa
avd(){ echo no | avdmanager create avd -f -n "$1" -k "$2" -d "$3" 2>&1 | tail -1; printf 'hw.audioInput=yes\ndisk.dataPartition.size=6G\nhw.keyboard=yes\n' >> /tmp/avd/$1.avd/config.ini; }
boot(){ nohup emulator -avd "$1" -no-window -no-snapshot -gpu swiftshader_indirect -allow-host-audio -no-boot-anim -memory 4096 >/tmp/emu.log 2>&1 & up; }
up(){ timeout 60 adb wait-for-device || { tail -n 30 /tmp/emu.log; echo NO-DEVICE; pkill -f qemu; exit 0; }; for i in $(seq 150); do [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && break; sleep 2; done; adb root >/dev/null; sleep 2; timeout 60 adb wait-for-device; adb emu avd hostmicon >/dev/null; adb shell 'svc power stayon true; input keyevent 82; settings put global device_provisioned 1' ; echo "booted $(date +%T)"; }
sh(){ adb shell "$@" | tr -d '\r'; }
D=/data/data/dev.opencoms/files
svc(){ sh am start-foreground-service -n "dev.opencoms/$SVC" ${1:+-a $1} | grep -iv "^Starting"; }
open(){ sh am start -W -n dev.opencoms/$ACT | grep -i "error"; sleep 3; }
begin(){ open; svc; sleep 1; }
running(){ sh "ls $LIVE/*.json 2>/dev/null; dumpsys activity services dev.opencoms | grep -c 'isForeground=true'" | tr '\n' ' '; echo; }
wipe(){ sh "rm -rf $LIVE/* $DONE/*"; }
look(){ echo "  live: $(sh ls -s $LIVE | tr '\n' ' ') | kept: $(sh ls -s $DONE | tr '\n' ' ')"; for j in $(sh "ls $LIVE/*.json $DONE/*.json 2>/dev/null" | sort -u); do echo "  ${j##*/}: $(sh cat $j | head -c 1500)"; done; }
crash(){ adb logcat -d -b crash | grep -E "FATAL|Exception|Process:|at dev.opencoms" | head -${1:-8} | sed 's/^/  crash: /'; adb logcat -d | grep OpenComsRecorder | tail -5 | cut -c1-220 | sed 's/^/  log: /'; adb logcat -c; adb logcat -b crash -c; }
note(){ sh dumpsys notification --noredact | grep -A60 "pkg=dev.opencoms" | grep -E "android.(title|text)=" | head -4 | sed 's/^ */  notice: /'; }
play(){ T0=$(date +%s%3N); paplay /tmp/tones.wav & PP=$!; }
hush(){ kill $PP 2>/dev/null; }
skew(){ local a b c; a=$(date +%s%3N); b=$(sh date +%s%3N); c=$(date +%s%3N); echo $(( b-(a+c)/2 )); }
compare(){ rm -rf /tmp/pull; mkdir /tmp/pull; for d in $LIVE $DONE; do adb pull $d/. /tmp/pull/ >/dev/null 2>&1; done; for j in /tmp/pull/*.json; do [ -f "$j" ] && python3 ci/tones.py read "${j%.json}.aac" "$j" $((T0+$(skew))); done; }
t(){ echo; echo "=== $* [$(date +%T)]"; adb logcat -c 2>/dev/null; }
MARK=mark
prefs(){ adb install -r -g "$1" | tail -1; open; sh "am force-stop dev.opencoms"; U=$(sh stat -c %u /data/data/dev.opencoms)
 sh "mkdir -p /data/data/dev.opencoms/shared_prefs; echo '<map><boolean name=\"on\" value=\"true\"/><boolean name=\"explained\" value=\"true\"/><boolean name=\"places\" value=\"${2:-false}\"/></map>' > /data/data/dev.opencoms/shared_prefs/opencoms_recorder.xml; chown -R $U:$U /data/data/dev.opencoms/shared_prefs; restorecon -R /data/data/dev.opencoms/shared_prefs"; }
cycle(){ play; begin; for i in $(seq $1); do sleep 6; svc pause; sleep 4; svc resume; sleep 0.4; svc mark; done; sleep 5; $STOP; sleep 3; hush; compare; look; crash; }

######## "Look closer" on the phone. T = tone of voice, V = who is speaking
wait $vo; tail -6 /tmp/voices.log
APK=apps/android/phone/build/outputs/apk/debug/phone-debug.apk; ACT=dev.opencoms.phone.MainActivity; DONE=$D/recordings; LIVE=$D/recording
avd phone "$PIMG" pixel_6; boot phone; prefs $APK
put(){ sh "mkdir -p $DONE"; for i in "$@"; do adb push -q /tmp/voices/$i.aac /tmp/voices/$i.json $DONE/ >/dev/null; done; sh "chown -R $U:$U $D; restorecon -R $D"; }
lab(){ sh "am broadcast -n dev.opencoms/dev.opencoms.phone.LabReceiver --es what $1 --es id ${2:-x} --ei who ${3:-1}" >/dev/null; }
logs(){ adb logcat -d -v time | grep -E " I/LAB|not analyzed|OutOfMemory|FATAL|ANR in|lowmemorykiller.*opencoms|Killing.*opencoms|am_freeze.*opencoms|freez.*opencoms" | cut -c1-260 | sed 's/^/  /' | tail -${1:-14}; }
end(){ for i in $(seq $1); do adb logcat -d -s LAB:I | grep -qE "ms (done|FAILED)" && return; sleep 1; done; echo "  NOT-DONE after $1 s"; }
pid(){ sh pidof dev.opencoms; }
mem(){ P=$(pid); [ -n "$P" ] && echo "  memory: $(sh "grep -E 'VmHWM|VmRSS' /proc/$P/status" | tr -s '\n\t ' ' ')"; }
fresh(){ sh "echo 5 > /proc/$(pid)/clear_refs"; }
same(){ for i in "$@"; do adb pull $DONE/$i.aac /tmp/now.aac >/dev/null; adb pull $DONE/$i.json /tmp/now.json >/dev/null; python3 ci/same.py $i; done; }
net(){ sh "svc wifi $1; svc data $1"; sleep ${2:-0}; }
die(){ sh "kill -9 $(pid)"; sleep 2; echo "  killed; files: $(sh ls -s $D | grep voice | tr '\n' ' ')"; }
if [ $PART = T ]; then
put short long; open
t "T1 tone, 3 min"; mem; fresh; lab tone short; end 60; mem; logs; same short
t "T2 tone, 60 min, app killed after 3 s"; lab tone long; sleep 3; logs; die; same long; open
t "T3 tone, 60 min, again after the kill"; mem; fresh; lab tone long; end 400; mem; logs; same long; crash
t "T4 tone twice: a second tap while it works"; lab tone long; sleep 1; lab tone short; sleep 2; logs; end 400
t "T5 home button, then 60 min in the background"; open; adb logcat -c; lab tone long; sleep 1; sh input keyevent 3; for i in 1 2 3 4; do sleep 15; echo "  $((i*15)) s: frozen $(sh "cat /sys/fs/cgroup/uid_$U/pid_$(pid)/cgroup.freeze" 2>&1 | tail -c 40) done $(adb logcat -d -s LAB:I | grep -c 'ms done')"; done; logs; open; end 400; logs 6
t "T6 damaged sound: cut in the middle of a frame, and empty"; sh "head -c 200001 $DONE/short.aac > $DONE/cut.aac; sed s/short/cut/ $DONE/short.json > $DONE/cut.json; : > $DONE/empty.aac; sed s/short/empty/ $DONE/short.json > $DONE/empty.json; chown -R $U:$U $D; restorecon -R $D; am force-stop dev.opencoms"; open; lab tone cut; end 60; logs 5; adb logcat -c; lab tone empty; end 30; logs 5
else
put short again strangers noisy long; net disable 3; open
t "V1 no network at the first try"; lab remember short 1; end 60; logs; echo "  $(sh ls -s $D | tr '\n' ' ')"; same short
part(){ sh "for i in \$(seq 3000); do s=\$(stat -c %s $D/voice-model.onnx.part 2>/dev/null || echo 0); [ \$s -gt $1 ] && break; done; echo \$s"; }
t "V2 network lost in the middle of the download"; net enable 12; adb emu network speed 6000:6000; lab remember short 1; echo "  at $(part 3000000)"; net disable; end 100; logs; echo "  $(sh ls -s $D | grep voice | tr '\n' ' ')"
t "V3 app killed in the middle of the download"; net enable 12; open; lab remember short 1; echo "  at $(part 3000000)"; die; same short; open; lab list; logs 4
t "V4 network goes silent in the middle"; lab remember short 1; echo "  at $(part 3000000)"; sh "for i in wlan0 eth0 radio0; do iptables -I INPUT -i \$i -j DROP; done"; end 150; logs; sh "for i in wlan0 eth0 radio0; do iptables -D INPUT -i \$i -j DROP; done"; adb emu network speed full
t "V5 try again: download and remember Anna"; mem; fresh; lab remember short 1; end 120; mem; logs; echo "  $(sh ls -s $D | grep voice | tr '\n' ' ')"
t "V6 remember Ben, without network"; net disable 2; lab remember short 2; end 90; logs; adb logcat -c; lab list; sleep 1; logs
t "V7 Anna is speaker 2 of another recording, speaker 1 is a stranger"; lab check again; end 90; logs; same again; lab alike again; sleep 15; logs 4
t "V8 two strangers"; lab check strangers; end 90; logs; same strangers; lab alike strangers; sleep 15; logs 4
t "V9 noise 10 dB below the voices: 1 Ben, 2 stranger, 3 Anna"; lab check noisy; end 90; logs; same noisy; lab alike noisy; sleep 15; logs 5
t "V10 60 min recording, killed after 3 s, then again"; lab check long; sleep 3; die; same long; open; lab list; sleep 1; logs 4; adb logcat -c; mem; fresh; lab check long; end 400; mem; logs; same long; crash
fi
echo LAB-DONE; adb emu kill
