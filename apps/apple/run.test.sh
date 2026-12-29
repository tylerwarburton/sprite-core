#!/usr/bin/env bash
# Tests run.sh with stand-ins for Apple's tools, on a Mac or on Linux: apps/apple/run.test.sh
set -euo pipefail
cd "$(dirname "$0")"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
mkdir "$tmp/bin"
cp run.sh "$tmp"
stand_in() { printf '#!/bin/sh\n%s\n' "$2" >"$tmp/bin/$1"; chmod +x "$tmp/bin/$1"; }
stand_in uname 'echo Darwin'
stand_in defaults 'echo "teamID = ABCDE12345;"'
# FAIL: how often the build fails, with SAYS in its log.
stand_in xcodebuild '[ "$1" = build ] || exit 0
echo "$*" >>calls
[ "$(wc -l <calls)" -le "${FAIL:-0}" ] || exit 0
[ -z "${SAYS:-}" ] || echo "$SAYS"
exit 65'
stand_in xcrun '[ "$2 $3" != "list devices" ] || printf "%s" "$DEVICES" >"$5"'

device() { printf '{"hardwareProperties":{"deviceType":"%s","udid":"%s"},"deviceProperties":{"name":"%s","developerModeStatus":"enabled"},"connectionProperties":{"pairingState":"paired"}}' "$1" "$2" "$3"; }
devices() { local IFS=,; printf '{"result":{"devices":[%s]}}' "$*"; }
both=$(devices "$(device iPhone P1 "Ana's phone")" "$(device iPad T1 "Kitchen")" "$(device iPhone P2 "Not my iPad")")

failed=0
# name, exit code, a piece of what it says, the device it builds for; then the arguments
check() {
  local name=$1 code=$2 says=$3 id=$4 got=0 out
  shift 4
  rm -f "$tmp/calls" "$tmp/Local.xcconfig"
  out=$(cd "$tmp" && PATH="$tmp/bin:$PATH" ./run.sh "$@" 2>&1) || got=$?
  if [ "$got" = "$code" ] && [[ $out == *"$says"* ]] && { [ -z "$id" ] || grep -q "id=$id " "$tmp/calls"; }; then echo "ok   $name"; return; fi
  printf 'FAIL %s (exit %s)\n%s\n' "$name" "$got" "$out"
  failed=1
}

export DEVICES
DEVICES=$(devices "$(device iPad T1 Kitchen)")
check "the only device" 0 "open on Kitchen" T1
check "a team and a device" 0 "open on Kitchen" T1 FGHIJ67890 ipad
FAIL=1 check "a build that fails without a word is tried again" 0 "Trying once more" T1
FAIL=2 check "but only once" 1 "twice without saying why" ""
FAIL=1 SAYS="error: something" check "a build that says why isn't" 1 "error: something" ""
DEVICES=$both
check "several devices: asks" 1 "Kitchen (iPad)" ""
check "by kind" 0 "open on Kitchen" T1 iPad
check "by a part of its name" 0 "open on Ana's phone" P1 ana
check "a name with spaces" 0 "open on Not my iPad" P2 Not my iPad
check "still two of a kind" 1 "Which one?" "" iPhone
check "one that isn't there" 1 "No watch found" "" watch
DEVICES=$(devices)
check "no device" 1 "No iPhone or iPad found" ""
exit $failed
