#!/usr/bin/env bash
# Makes the app for TestFlight on a Mac (docs/RELEASING.md, "iPhone and iPad").
#   ci/apple-release.sh pack     only build and pack it: no account, key or secret (ci/apple.sh tries this each time)
#   ci/apple-release.sh upload   also sign it with the owner's Apple key and send it to App Store Connect
# The upload needs APPLE_TEAM_ID, APPLE_KEY_ID, APPLE_ISSUER_ID and APPLE_KEY (the text of the .p8 file), and BUILD_NUMBER.
set -euo pipefail
umask 077
cd "$(dirname "$0")/.."
fail() { echo "::error title=$1::$2" >&2; exit 1; }

# For good: Apple never lets an app change its ID. The same as on Google Play.
id=io.github.tylerwarburton.app
group=group.$id
mode=${1:-pack}
build=${BUILD_NUMBER:-1}
[[ $build =~ ^[0-9]+$ ]] || fail "Build number" "BUILD_NUMBER must be a whole number"
case $mode in
  pack) ;;
  upload)
    for name in APPLE_TEAM_ID APPLE_KEY_ID APPLE_ISSUER_ID APPLE_KEY; do
      [ -n "${!name:-}" ] || fail "Missing secret" "$name isn't set (docs/RELEASING.md)"
    done
    [[ $APPLE_TEAM_ID =~ ^[A-Z0-9]{10}$ ]] || fail "Wrong secret" "APPLE_TEAM_ID is 10 letters and digits"
    [[ $APPLE_KEY == *"BEGIN PRIVATE KEY"* ]] || fail "Wrong secret" "APPLE_KEY is the whole text of the .p8 file, with its first and last line" ;;
  *) fail "Usage" "ci/apple-release.sh pack or upload" ;;
esac

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
archive=$work/OpenComs.xcarchive

# Signing starts at the export. Before that Xcode would ask for a registered device, and the owner may have none.
xcodebuild archive -quiet -project apps/apple/OpenComs.xcodeproj -scheme OpenComs -configuration Release \
  -destination "generic/platform=iOS" -archivePath "$archive" -derivedDataPath "$work/data" \
  OPENCOMS_APP_ID="$id" CURRENT_PROJECT_VERSION="$build" CODE_SIGNING_ALLOWED=NO

# The export keeps the permissions it finds in the signature, so they have to be in one: the folder shared with the widgets.
app=$archive/Products/Applications/OpenComs.app
widgets=$app/PlugIns/OpenComsWidgets.appex
cat >"$work/entitlements.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict><key>com.apple.security.application-groups</key><array><string>$group</string></array></dict></plist>
PLIST
for part in "$widgets" "$app"; do codesign --force --sign - --entitlements "$work/entitlements.plist" "$part" 2>/dev/null; done

check() { # an app and how it is called in messages
  local part have
  for part in "$1" "$1/PlugIns/OpenComsWidgets.appex"; do
    codesign --verify --strict "$part" || fail "$2" "The signature of ${part##*/} is broken"
    have=$(codesign -d --entitlements - --xml "$part" 2>/dev/null)
    [[ $have == *"<string>$group</string>"* ]] || fail "$2" "${part##*/} lost the folder it shares with the widgets"
    [ "$(/usr/libexec/PlistBuddy -c 'Print CFBundleVersion' "$part/Info.plist")" = "$build" ] || fail "$2" "${part##*/} has the wrong build number"
  done
  [ "$(/usr/libexec/PlistBuddy -c 'Print CFBundleIdentifier' "$1/Info.plist")" = "$id" ] || fail "$2" "The app ID is wrong"
  [ "$(/usr/libexec/PlistBuddy -c 'Print CFBundleIdentifier' "$1/PlugIns/OpenComsWidgets.appex/Info.plist")" = "$id.widgets" ] || fail "$2" "The widgets' ID is wrong"
  [ "$(/usr/libexec/PlistBuddy -c 'Print ITSAppUsesNonExemptEncryption' "$1/Info.plist")" = false ] || fail "$2" "The line about encryption is missing"
  [ -f "$1/PrivacyInfo.xcprivacy" ] || fail "$2" "The privacy file is missing"
}
check "$app" "Packing"
echo "Packed OpenComs $(/usr/libexec/PlistBuddy -c 'Print CFBundleShortVersionString' "$app/Info.plist") ($build)"
[ "$mode" = upload ] || exit 0

key=$work/AuthKey.p8
printf '%s\n' "$APPLE_KEY" >"$key"
export_to() { # destination (export or upload), folder
  cat >"$work/options.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
  <key>method</key><string>app-store-connect</string>
  <key>destination</key><string>$1</string>
  <key>teamID</key><string>$APPLE_TEAM_ID</string>
  <key>signingStyle</key><string>automatic</string>
  <key>manageAppVersionAndBuildNumber</key><false/>
  <key>uploadSymbols</key><true/>
</dict></plist>
PLIST
  xcodebuild -exportArchive -archivePath "$archive" -exportPath "$2" -exportOptionsPlist "$work/options.plist" \
    -allowProvisioningUpdates -authenticationKeyPath "$key" -authenticationKeyID "$APPLE_KEY_ID" -authenticationKeyIssuerID "$APPLE_ISSUER_ID"
}
# First into a folder, to look at what Apple's signature holds. Only a good one goes up.
export_to export "$work/ipa"
ditto -x -k "$work/ipa/OpenComs.ipa" "$work/signed"
check "$work/signed/Payload/OpenComs.app" "Signing"
export_to upload "$work/sent"
echo "::notice title=Sent to Apple::Build $build. Apple checks it for some minutes, then it shows in App Store Connect under TestFlight."
