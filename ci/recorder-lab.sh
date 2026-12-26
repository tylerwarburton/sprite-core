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
if [ $PART = A ]; then
t "P0a Record pressed right after opening the app, with one left over from a killed app; 6 times"
for i in $(seq 6); do begin; sleep 6; sh 'kill -9 $(pidof dev.opencoms)'; sleep 1; sh "am start -n dev.opencoms/$ACT >/dev/null; sleep 0.$i; am start-foreground-service -n dev.opencoms/$SVC >/dev/null"; sleep 6; $STOP; sleep 2; done
echo "  12 recordings made, kept: $(sh "ls $DONE/*.json | wc -l; ls $DONE/*.aac | wc -l; ls $LIVE | wc -l" | tr '\n' ' ') (pages, sounds, still in the other folder)"; crash; wipe
t "P0b app killed 0 to 0.45 s after Stop, 10 times"
for i in $(seq 0 9); do begin; sleep 4; sh "(am start-foreground-service -n dev.opencoms/$SVC -a stop >/dev/null) & sleep 0.$((i*5/10))$((i*5%10)); kill -9 \$(pidof dev.opencoms)"; sleep 1; done; open; sleep 3
echo "  10 recordings made, kept: $(sh "ls $DONE/*.json | wc -l; ls $DONE/*.aac | wc -l; ls $LIVE | wc -l" | tr '\n' ' ') (pages, sounds, still in the other folder)"; crash; wipe
t "P1 plain, then 8 pauses with a highlight 0.4 s after each"; cycle 8; wipe
fi; if [ $PART = B ]; then
t "P2 another app, screen off, deep sleep, 40 s"; play; begin; sleep 4; sh "input keyevent 3; sleep 2; svc power stayon false; input keyevent 223; dumpsys battery unplug; dumpsys deviceidle force-idle"; sleep 35; note; sh "dumpsys deviceidle unforce; dumpsys battery reset; input keyevent 224; svc power stayon true"; $STOP; sleep 3; hush; compare; look; crash; wipe
t "P3 swiped away from recent apps"; begin; sleep 5; sh "input keyevent 187"; sleep 2; sh "input swipe 540 1200 540 100 200"; sleep 8; running; $STOP; sleep 3; look; crash; wipe
t "P4 app killed while recording"; begin; sleep 15; svc mark; sleep 5; sh 'kill -9 $(pidof dev.opencoms)'; sleep 5; echo "  by itself again? $(sh pidof dev.opencoms)"; note; look; open; sleep 3; echo "  after opening the app:"; look; note; crash; wipe
t "P5 power gone, 0.5 s after a highlight"; for w in 0.5 3; do begin; sleep 40; svc mark; sleep $w; timeout 5 adb shell 'echo b > /proc/sysrq-trigger'; sleep 8; pgrep -f "avd phone" >/dev/null || boot phone; up; echo "  after the restart (highlight $w s before):"; look; open; sleep 3; echo "  after opening the app:"; look; crash; wipe; done
t "P6 update installed while recording"; begin; sleep 12; adb install -r -g $APK | tail -1; sleep 5; look; open; sleep 3; echo "  after opening the app:"; look; crash 3; wipe
t "P7 storage nearly full"; begin; sleep 6; F=$(sh "df -k /data | tail -1" | awk '{print $4}'); sh "fallocate -l $(( (F-100000)*1024 )) /data/local/tmp/fill"; sh "df -h /data | tail -1"; sleep 12; running; note; look; crash
wipe; t "P8 storage completely full in one go, then a highlight"; sh rm -f /data/local/tmp/fill; begin; sleep 6; sh "fallocate -l \$(( (\$(df -k /data | tail -1 | awk '{print \$4}')-20000)*1024 )) /data/local/tmp/fill; dd if=/dev/zero of=/data/local/tmp/fill2 bs=1M 2>/dev/null; df -h /data | tail -1; am start-foreground-service -n dev.opencoms/$SVC -a mark >/dev/null"; sleep 12; look; crash 10; sh "rm -f /data/local/tmp/fill /data/local/tmp/fill2"; open; sleep 3; echo "  with space again, app opened:"; look; crash 3; wipe
fi; if [ $PART = C ]; then
t "P9 microphone switched off for 15 s"; play; begin; sleep 8; sh cmd sensor_privacy enable 0 microphone; sleep 15; note; sh cmd sensor_privacy disable 0 microphone; sleep 8; $STOP; sleep 3; hush; compare; look; crash; wipe
t "P10 phone call for 15 s"; play; begin; sleep 8; adb emu gsm call 5551234 >/dev/null; sleep 4; sh input keyevent 5; sleep 15; note; sh "dumpsys audio | grep -iE 'mode *[:=]|silenced' | head -4"; adb emu gsm cancel 5551234 >/dev/null; sleep 8; $STOP; sleep 3; hush; compare; look; crash; wipe
t "P11 clock set 1 h back while recording, then a pause; time zone changed"; sh "settings put global auto_time 0; settings put global auto_time_zone 0; setprop persist.sys.timezone America/New_York"; begin; sleep 6; sh 'date @$(( $(date +%s) - 3600 )) >/dev/null'; sleep 5; svc mark; svc pause; sleep 3; svc resume; sleep 3; sh "service call alarm 3 s16 Asia/Tokyo >/dev/null; setprop persist.sys.timezone Asia/Tokyo"; sleep 2; svc mark; $STOP; sleep 3; look; sh 'date @'$(date +%s)' >/dev/null; setprop persist.sys.timezone America/New_York'; crash; wipe
prefs $APK true
t "P12 places: first, 30 m, 5 km, location off, then moved again"; geo(){ adb emu geo fix $1 $2 >/dev/null; }; sh "cmd location set-location-enabled true"; geo -74.0060 40.7128; begin; for i in 1 2 3; do geo -74.0060 40.7128; sleep 5; done; geo -74.0060 40.7131; sleep 65; for i in 1 2 3 4; do geo -74.0060 40.7600; sleep 20; done; sh "cmd location set-location-enabled false"; sleep 5; geo -74.0060 41.5; sleep 10; svc mark; $STOP; sleep 3; look; crash; wipe
t "P13 location off at the start, on later"; begin; sleep 8; sh "cmd location set-location-enabled true"; for i in 1 2 3 4; do geo -73.9 40.8; sleep 18; done; $STOP; sleep 3; look; crash; wipe
t "P14 location permission taken away while recording"; begin; sleep 10; sh "pm revoke dev.opencoms android.permission.ACCESS_FINE_LOCATION; pm revoke dev.opencoms android.permission.ACCESS_COARSE_LOCATION"; sleep 4; echo "  still running? $(running)"; note; look; open; sleep 3; look; crash; wipe
fi
echo LAB-DONE; adb emu kill; exit 0
fi
######## watch
APK=apps/android/wear/build/outputs/apk/debug/wear-debug.apk; SVC=dev.opencoms.wear.RecorderService; ACT=dev.opencoms.wear.WatchActivity; LIVE=$D/recordings; DONE=$D/none
grep -n "RecorderService" -A6 apps/android/wear/src/main/AndroidManifest.xml | head -8
avd watch "$WIMG" wearos_large_round; boot watch; prefs $APK
t "W1 record 30 s with the screen off, killed"; play; begin; sleep 6; sh "svc power stayon false; input keyevent 223"; sleep 25; running; sh 'kill -9 $(pidof dev.opencoms)'; sleep 4; hush; echo "  by itself again? $(sh pidof dev.opencoms)"; compare; look; sh "input keyevent 224"; open; sleep 5; echo "  after opening the app:"; look; note; crash; wipe
t "W2 microphone off for 15 s"; begin; sleep 8; sh cmd sensor_privacy enable 0 microphone; sleep 15; note; sh cmd sensor_privacy disable 0 microphone; sleep 4; sh "am stopservice -n dev.opencoms/$SVC"; sleep 4; look; crash; wipe
adb emu kill; sleep 3; echo LAB-DONE
