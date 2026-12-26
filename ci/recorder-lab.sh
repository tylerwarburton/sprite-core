#!/usr/bin/env bash
set -uo pipefail
PART=$1; ( sleep 1800; echo TOO-LONG; kill $$ ) &
export ANDROID_USER_HOME=/tmp/android ANDROID_AVD_HOME=/tmp/avd; mkdir -p /tmp/android /tmp/avd
export JAVA_HOME="${JAVA_HOME_17_X64:-$JAVA_HOME}"; SDK=$ANDROID_HOME; export PATH=$SDK/platform-tools:$SDK/emulator:$SDK/cmdline-tools/latest/bin:$PATH
echo 'KERNEL=="kvm", GROUP="kvm", MODE="0666", OPTIONS+="static_node=kvm"' | sudo tee /etc/udev/rules.d/99-kvm4all.rules >/dev/null; sudo udevadm control --reload-rules; sudo udevadm trigger --name-match=kvm
PIMG="system-images;android-34;google_apis;x86_64"; WIMG="system-images;android-34;android-wear;x86_64"
( yes | sdkmanager --licenses; sdkmanager emulator platform-tools "$PIMG" "$WIMG" ) >/tmp/sdk.log 2>&1 & s=$!
( sudo apt-get update; sudo apt-get install -y ffmpeg pulseaudio pulseaudio-utils libpulse0; pip install --break-system-packages numpy ) >/tmp/apt.log 2>&1 & a=$!
(cd apps/android && ./gradlew --no-daemon --continue :phone:assembleDebug :wear:assembleDebug 2>&1 | grep -E "PROBE|^e: |FAILED|BUILD|went wrong|Exception" ); wait $s $a; tail -n 2 /tmp/sdk.log; tail -n 2 /tmp/apt.log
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

if [ $PART != D ]; then
######## phone
APK=apps/android/phone/build/outputs/apk/debug/phone-debug.apk; SVC=dev.opencoms.phone.PhoneRecorderService; ACT=dev.opencoms.phone.MainActivity; LIVE=$D/recording; DONE=$D/recordings; STOP="svc stop"
avd phone "$PIMG" pixel_6; boot phone; prefs $APK
prefs $APK true; sh "cmd location set-location-enabled true"
geo(){ for k in $(seq $3); do adb emu geo fix $1 $2 >/dev/null; sleep 2; done; }
gps(){ echo "  $1: $(sh dumpsys location | grep -A3 'gps provider:' | grep service:)"; }
seen(){ echo "  $1 after ${2}s: $(sh "cat $LIVE/*.json $DONE/*.json 2>/dev/null" | grep -oE '"(places|resumed)":\[[^]]*\]' | tr '\n' ' ')"; }
t "H1 first place, GPS off again, pause and 5 km, 2nd pause with location off"; geo -74.0060 40.7128 2; begin; gps "just begun"; geo -74.0060 40.7128 5; seen "first" 10; sleep 5; gps "with a place"
svc pause; sleep 1; gps "paused"; geo -74.0060 40.7600 4; svc resume; geo -74.0060 40.7600 6; seen "after the pause" 12; sleep 3; gps "with a place"
svc pause; sh "cmd location set-location-enabled false"; sleep 3; svc resume; sleep 8; seen "location off" 8; $STOP; sleep 3; running; look; crash; wipe
t "H2 location off at the start, on after 20 s"; begin; sleep 20; sh "cmd location set-location-enabled true"; geo -73.9 40.8 25; seen "switched on late" 50; $STOP; sleep 3; crash; wipe
t "H3 no position at all for 130 s: does GPS give up"; adb emu geo status >/dev/null; begin; sleep 100; gps "after 100 s"; sleep 35; gps "after 135 s"; $STOP; sleep 3; crash; wipe
echo LAB-DONE; adb emu kill; exit 0
adb emu kill; sleep 8
fi
######## watch
APK=apps/android/wear/build/outputs/apk/debug/wear-debug.apk; SVC=dev.opencoms.wear.RecorderService; ACT=dev.opencoms.wear.WatchActivity; LIVE=$D/recordings; DONE=$D/none
grep -n "RecorderService" -A6 apps/android/wear/src/main/AndroidManifest.xml | head -8
avd watch "$WIMG" wearos_large_round; boot watch; prefs $APK
t "W1 microphone off for 15 s on the watch, screen off"; begin; sleep 4; note; sh "input keyevent 223; cmd sensor_privacy enable 0 microphone"; sleep 13; note; vib; sh "cmd sensor_privacy disable 0 microphone; input keyevent 224"; sleep 3; echo "  back on:"; note; look; crash
t "W2 killed, then opened"; sh 'kill -9 $(pidof dev.opencoms)'; sleep 3; open; sleep 5; look; note; crash; wipe
adb emu kill; sleep 3; echo LAB-DONE
