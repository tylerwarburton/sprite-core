#!/usr/bin/env bash
# Builds OpenComs and starts it on the iPhone or iPad that is connected to this Mac.
#   ./run.sh              on your device, with your free or paid Apple account
#   ./run.sh iPad         on this one, when several are connected: iPhone, iPad or a part of its name
#   ./run.sh ABCDE12345   with this Apple team (only needed once, if you have several)
#   ./run.sh simulator    in the iPad simulator, without an account
# When something is missing it says what to do. Do that and run it again.
set -euo pipefail
cd "$(dirname "$0")"

say() { printf '\n%s\n' "$*"; }
stop() { say "$1" >&2; exit 1; }

[ "$(uname)" = Darwin ] || stop "This needs a Mac with Xcode."
xcodebuild -version >/dev/null 2>&1 || stop "Install Xcode from the App Store and open it once. If it is already there, run:
  sudo xcode-select -s /Applications/Xcode.app
  sudo xcodebuild -license accept"

again=
build() { # destination, then further options
  say "Building. The first time takes a few minutes."
  mkdir -p build
  if xcodebuild build -quiet -project OpenComs.xcodeproj -scheme OpenComs -destination "$@" -derivedDataPath build >build/log.txt 2>&1; then return; fi
  # The widgets read what the app wrote in a shared folder, an "app group". Not every free account gets one.
  if grep -E 'error:' build/log.txt | grep -qiE 'app group|application-groups' && ! grep -qs '^OPENCOMS_ENTITLEMENTS' Local.xcconfig; then
    say "Apple doesn't let this account share messages with the widgets, so they will only open the app. Building again."
    echo "OPENCOMS_ENTITLEMENTS =" >>Local.xcconfig
    build "$@"
    return
  fi
  # Seen once on a real Mac: it failed without a word, and the same build then worked.
  if [ ! -s build/log.txt ]; then
    [ -z "$again" ] || stop "Xcode stopped twice without saying why. Open OpenComs.xcodeproj in Xcode and press Run there: it may ask you something."
    again=1
    say "Xcode stopped without saying why. Trying once more."
    build "$@"
    return
  fi
  grep -E 'error:|is not installed' build/log.txt | sort -u | head -20 >&2 || tail -40 build/log.txt >&2
  if grep -q 'is not installed' build/log.txt; then stop "Xcode is missing a part. Run:  xcodebuild -downloadPlatform iOS"; fi
  if grep -qE 'No Account|No profiles|requires a development team|provisioning' build/log.txt; then
    stop "Apple didn't let Xcode sign the app. Look in Xcode > Settings > Accounts: is your account there, without a warning?
If the team is the wrong one, run ./run.sh with the right team ID."
  fi
  stop "The build failed. All of it is in apps/apple/build/log.txt."
}

if [ "${1:-}" = simulator ]; then
  id=$(xcrun simctl list devices available --json | python3 -c '
import json, sys
found = [d["udid"] for r, ds in json.load(sys.stdin)["devices"].items() if "SimRuntime.iOS-" in r for d in ds if d["name"].startswith("iPad")]
print(found[-1] if found else "")')
  [ -n "$id" ] || stop "No iPad simulator here. Run:  xcodebuild -downloadPlatform iOS"
  build "id=$id"
  app=build/Build/Products/Debug-iphonesimulator/OpenComs.app
  xcrun simctl bootstatus "$id" -b >/dev/null
  xcrun simctl install "$id" "$app"
  xcrun simctl launch "$id" "$(/usr/libexec/PlistBuddy -c 'Print CFBundleIdentifier' "$app/Info.plist")" >/dev/null
  open -a Simulator || true
  say "OpenComs is open in the simulator."
  exit 0
fi

team='' wanted=''
for word in "$@"; do
  if [[ $word =~ ^[A-Z0-9]{10}$ ]]; then team=$word; else wanted="${wanted:+$wanted }$word"; fi
done

# The Apple team: given here, kept from last time, or the only one Xcode knows.
if [ -n "$team" ]; then
  echo "DEVELOPMENT_TEAM = $team" >Local.xcconfig
elif [ ! -f Local.xcconfig ]; then
  teams=$(defaults read com.apple.dt.Xcode 2>/dev/null | grep -Eo 'teamID = "?[A-Z0-9]{10}' | grep -Eo '[A-Z0-9]{10}$' | sort -u || true)
  case $(grep -c . <<<"$teams" || true) in
    0) stop "Xcode has no Apple account yet. Open Xcode > Settings > Accounts, press + and sign in. A free account is enough.
If it is already there: open OpenComs.xcodeproj, choose your team under Signing & Capabilities and press Run." ;;
    1) echo "DEVELOPMENT_TEAM = $teams" >Local.xcconfig ;;
    *) stop "You have several Apple teams. Run ./run.sh with one of them:
$teams" ;;
  esac
fi

list=$(mktemp)
trap 'rm -f "$list"' EXIT
xcrun devicectl list devices --json-output "$list" >/dev/null 2>&1 || true
found=$(python3 - "$list" "$wanted" <<'PY'
import json, sys
try:
    devices = json.load(open(sys.argv[1]))["result"]["devices"]
except Exception:
    devices = []
wanted = sys.argv[2].lower()
rows = []
for d in devices:
    hardware, about, link = (d.get(k, {}) for k in ("hardwareProperties", "deviceProperties", "connectionProperties"))
    if hardware.get("deviceType") not in ("iPhone", "iPad") or hardware.get("reality", "physical") != "physical":
        continue
    # Seen before, not here now.
    if link.get("tunnelState") == "unavailable":
        continue
    kind, name = hardware["deviceType"], about.get("name", "your device")
    # Its kind or its whole name first, so that "iPad" isn't also the phone called "Not my iPad".
    fits = 0 if not wanted or wanted in (kind.lower(), name.lower()) else 1 if wanted in name.lower() else 2
    if fits < 2:
        rows.append((fits, [hardware.get("udid", ""), link.get("pairingState", "paired"), about.get("developerModeStatus", "enabled"), f"{name} ({kind})"]))
best = min((f for f, _ in rows), default=0)
for f, row in rows:
    if f == best:
        print(*row, sep="\t")
PY
)
[ -n "$found" ] || stop "No ${wanted:-iPhone or iPad} found. Connect it with a cable, unlock it and tap Trust."
if [ "$(grep -c . <<<"$found")" -gt 1 ]; then
  stop "Which one? Run ./run.sh with iPhone, iPad or a part of the name:
$(cut -f4 <<<"$found")"
fi
IFS=$'\t' read -r udid paired developer name <<<"$found"
[ "$paired" = paired ] || stop "Unlock $name and tap Trust on it."
[ "$developer" != disabled ] || stop "On $name: Settings > Privacy & Security > Developer Mode, turn it on and let it restart. Then run this again.
If Developer Mode isn't in the list, open Xcode while the device is connected and look again."

build "id=$udid" -allowProvisioningUpdates -allowProvisioningDeviceRegistration

app=build/Build/Products/Debug-iphoneos/OpenComs.app
xcrun devicectl device install app --device "$udid" "$app" >build/install.txt 2>&1 || { tail -15 build/install.txt >&2; stop "It couldn't be installed on $name. Is it unlocked, with Developer Mode on (Settings > Privacy & Security)?"; }
xcrun devicectl device process launch --device "$udid" "$(/usr/libexec/PlistBuddy -c 'Print CFBundleIdentifier' "$app/Info.plist")" >build/launch.txt 2>&1 ||
  stop "OpenComs is on $name, but it didn't open. The first time: unlock it, then Settings > General > VPN & Device Management, tap your account and Trust. Then open OpenComs."
say "OpenComs is open on $name."
