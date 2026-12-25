#!/usr/bin/env bash
set -uo pipefail
export JAVA_HOME="${JAVA_HOME_17_X64:-$JAVA_HOME}"; SDK=$ANDROID_HOME; export PATH=$SDK/platform-tools:$SDK/emulator:$SDK/cmdline-tools/latest/bin:$PATH
echo 'KERNEL=="kvm", GROUP="kvm", MODE="0666", OPTIONS+="static_node=kvm"' | sudo tee /etc/udev/rules.d/99-kvm4all.rules >/dev/null; sudo udevadm control --reload-rules; sudo udevadm trigger --name-match=kvm
PIMG="system-images;android-34;google_apis;x86_64"; WIMG="system-images;android-34;android-wear;x86_64"
( yes | sdkmanager --licenses; sdkmanager emulator platform-tools "$PIMG" "$WIMG" ) >/tmp/sdk.log 2>&1 & s=$!
( sudo apt-get update; sudo apt-get install -y ffmpeg pulseaudio pulseaudio-utils libpulse0; pip install --break-system-packages numpy ) >/tmp/apt.log 2>&1 & a=$!
(cd apps/android && ./gradlew --no-daemon --continue :phone:assembleDebug :wear:assembleDebug :phone:testDebugUnitTest --tests '*RecorderProbe*' 2>&1 | grep -E "PROBE|^e: |FAILED|BUILD|went wrong|Exception" ); wait $s $a; tail -2 /tmp/sdk.log /tmp/apt.log
grep -rh "PROBE" apps/android/phone/build/test-results 2>/dev/null | sort -u
python3 ci/tones.py make /tmp/tones.wav
export XDG_RUNTIME_DIR=/tmp/xdg; mkdir -p -m700 $XDG_RUNTIME_DIR; pulseaudio --start --exit-idle-time=-1; pactl load-module module-null-sink sink_name=room; pactl set-default-sink room; pactl set-default-source room.monitor; pactl info | grep Default
export QEMU_AUDIO_DRV=pa
avd(){ echo no | avdmanager create avd -f -n "$1" -k "$2" -d "$3" 2>&1 | tail -1; printf 'hw.audioInput=yes\ndisk.dataPartition.size=6G\nhw.keyboard=yes\n' >> ~/.android/avd/$1.avd/config.ini; }
boot(){ nohup emulator -avd "$1" -no-window -no-snapshot -gpu swiftshader_indirect -allow-host-audio -no-boot-anim -memory 4096 >/tmp/emu.log 2>&1 & up; }
up(){ timeout 60 adb wait-for-device; for i in $(seq 150); do [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && break; sleep 2; done; adb root >/dev/null; sleep 2; adb wait-for-device; adb emu avd hostmicon >/dev/null; adb shell 'svc power stayon true; input keyevent 82; settings put global device_provisioned 1' ; echo "booted $(date +%T)"; }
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

######## phone
APK=apps/android/phone/build/outputs/apk/debug/phone-debug.apk; SVC=dev.opencoms.phone.PhoneRecorderService; ACT=dev.opencoms.phone.MainActivity; LIVE=$D/recording; DONE=$D/recordings; STOP="svc stop"
avd phone "$PIMG" pixel_6; boot phone; prefs $APK
t "P1 plain, then 8 pauses with a highlight 0.4 s after each"; cycle 8; wipe
t "P0a Record pressed right after opening the app, with one left over from a killed app; 6 times"
for i in $(seq 6); do begin; sleep 6; sh 'kill -9 $(pidof dev.opencoms)'; sleep 1; sh "am start -n dev.opencoms/$ACT >/dev/null; sleep 0.$i; am start-foreground-service -n dev.opencoms/$SVC >/dev/null"; sleep 6; $STOP; sleep 2; done
echo "  12 recordings made, kept: $(sh "ls $DONE/*.json | wc -l; ls $DONE/*.aac | wc -l; ls $LIVE | wc -l" | tr '\n' ' ') (pages, sounds, still in the other folder)"; crash; wipe
t "P0b app killed 0 to 0.45 s after Stop, 10 times"
for i in $(seq 0 9); do begin; sleep 4; sh "(am start-foreground-service -n dev.opencoms/$SVC -a stop >/dev/null) & sleep 0.$((i*5/10))$((i*5%10)); kill -9 \$(pidof dev.opencoms)"; sleep 1; done; open; sleep 3
echo "  10 recordings made, kept: $(sh "ls $DONE/*.json | wc -l; ls $DONE/*.aac | wc -l; ls $LIVE | wc -l" | tr '\n' ' ') (pages, sounds, still in the other folder)"; crash; wipe
adb emu kill; sleep 3; echo LAB-DONE
