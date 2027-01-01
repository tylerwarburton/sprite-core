#!/usr/bin/env bash
# The Apple pipeline, run on a Mac by .github/workflows/apple.yml. It needs no account, key or secret.
set -euo pipefail
cd "$(dirname "$0")/.."
xcodebuild -version

if [ "${1:-}" = app ]; then
  # Started by ci/apple-e2e.sh, with a real computer program waiting: pair, say something, and see that the answer came.
  id=$2 app=$3 shot=$4
  xcrun simctl bootstatus "$id" -b >/dev/null
  xcrun simctl install "$id" "$app"
  bundle=$(/usr/libexec/PlistBuddy -c 'Print CFBundleIdentifier' "$app/Info.plist")
  picture() {
    xcrun simctl io "$id" screenshot "/tmp/$1.png" >/dev/null
    sips -Z 1100 "/tmp/$1.png" >/dev/null
    echo "SHOT-BEGIN $1.png"; base64 -b 2000 -i "/tmp/$1.png"; echo "SHOT-END"
  }
  xcrun simctl launch "$id" "$bundle"
  sleep 8
  picture "$shot-connect"
  SIMCTL_CHILD_OPENCOMS_WIDGETS=1 xcrun simctl launch --terminate-running-process "$id" "$bundle"
  sleep 4
  picture "$shot-widgets"
  SIMCTL_CHILD_OPENCOMS_AGENTS=$(python3 -c '
import json
agents = [dict(id=i, name=n, kind="cli", vendor=i, characterId=i, online=True) for i, n in [("openrouter", "OpenRouter"), ("grok", "Grok"), ("chatgpt", "ChatGPT"), ("claude", "Claude")]]
print(json.dumps({"v": 0, "id": "01HZZZZZZZZZZZZZZZZZZZZZZY", "ts": 0, "pair": "p", "from": "bridge", "type": "agents.list.result", "body": {"agents": agents}}))') \
    xcrun simctl launch --terminate-running-process "$id" "$bundle"
  sleep 4
  picture "$shot-agents"
  SIMCTL_CHILD_OPENCOMS_EXAMPLE=1 xcrun simctl launch --terminate-running-process "$id" "$bundle"
  sleep 6
  picture "$shot-example"
  said=$'Hello from '$shot$'\n\n## A list\n- **bold** and `code`\n- [a link](https://example.com)\n\n```\nlet answer = 42\n```'
  export SIMCTL_CHILD_OPENCOMS_LINK=$OPENCOMS_LINK SIMCTL_CHILD_OPENCOMS_SAY=$said
  SIMCTL_CHILD_OPENCOMS_REQUEST=$(python3 -c '
import json, time
now = int(time.time() * 1000)
text = "mkdir -p notes\n" + "\n".join(f"echo line {n} >> notes/list.txt" for n in range(1, 13))
request = dict(id="r1", seen="s1", agent="echo", agentName="Echo", title="Run a command", summary="Write a list to notes/list.txt", text=text, expiresAt=now + 300000, canAllow=True, state="open")
print(json.dumps({"v": 0, "id": "01HZZZZZZZZZZZZZZZZZZZZZZZ", "ts": now, "pair": "p", "from": "bridge", "type": "approvals.state", "body": {"session": "a", "access": "on", "items": [request]}}))')
  export SIMCTL_CHILD_OPENCOMS_REQUEST
  xcrun simctl launch --terminate-running-process "$id" "$bundle"
  chats="$(xcrun simctl get_app_container "$id" "$bundle" data)/Library/Application Support/OpenComs/chats.json"
  ok=1
  for _ in $(seq 60); do
    # The echo agent repeats it, so it is there once as ours and once as the answer.
    python3 -c '
import json, sys
items = json.load(open(sys.argv[1]))["items"]
sys.exit(not any(not i["mine"] and sys.argv[2] in i["text"] for i in items))' "$chats" "Hello from $shot" 2>/dev/null && { ok=0; break; }
    sleep 1
  done
  sleep 3
  picture "$shot-chat"
  # What the widgets read, in the folder both may open.
  group=$(xcrun simctl get_app_container "$id" "$bundle" groups | awk '{print $2; exit}')
  grep -q "Hello from $shot" "$group/glance.json" || { echo "::error title=Widgets::The app on $shot left nothing for its widgets"; ok=1; }
  [ -d "$app/PlugIns/OpenComsWidgets.appex" ] || { echo "::error title=Widgets::They are missing from the app"; ok=1; }
  xcrun simctl shutdown "$id"
  [ -d "$app/PlugIns/OpenComsNotify.appex" ] || { echo "::error title=Notifications::Their part is missing from the app"; ok=1; }
  [ $ok = 0 ] || echo "::error title=No answer::The app on $shot paired or talked without an answer from the computer program"
  exit $ok
fi

echo "::group::Build the app, for simulators and for real devices"
project=(-project apps/apple/OpenComs.xcodeproj -scheme OpenComs -derivedDataPath /tmp/opencoms-app)
xcodebuild build -quiet "${project[@]}" -destination "generic/platform=iOS Simulator"
xcodebuild build -quiet "${project[@]}" -destination "generic/platform=iOS" -configuration Release CODE_SIGNING_ALLOWED=NO
echo "::endgroup::"

echo "::group::Pack it for TestFlight, without the last step that needs the owner's key"
OPENCOMS_PUSH=YES ci/apple-release.sh pack
echo "::endgroup::"

echo "::group::Tests of run.sh"
apps/apple/run.test.sh
echo "::endgroup::"

kit=apps/apple/OpenComsKit
echo "::group::Tests on the Mac, one of them with the real relay and computer program"
ci/apple-e2e.sh swift test --package-path "$kit"
echo "::endgroup::"

echo "::group::What the computer program does differently on a Mac"
npx -y pnpm@9.15.0 --filter opencoms exec vitest run test/port.test.ts test/startup.test.ts test/cli.test.ts
echo "::endgroup::"

# The newest simulators this Mac has.
sims=$(xcrun simctl list devices available --json)
simulator() {
  python3 -c '
import json, re, sys
runtimes = [(tuple(map(int, re.findall(r"\d+", r))), d) for r, d in json.load(sys.stdin)["devices"].items() if f"SimRuntime.{sys.argv[1]}-" in r]
found = [x["udid"] for _, d in sorted(runtimes, key=lambda r: r[0]) for x in d if x["name"].startswith(sys.argv[2])]
print(found[-1] if found else "")' "$1" "$2" <<<"$sims"
}
need() {
  id=$(simulator "$1" "$2")
  [ -n "$id" ] || { echo "::error title=No simulator::This Mac has no $2 simulator"; exit 1; }
}

for target in "iOS|iPhone" "watchOS|Apple Watch"; do
  os=${target%|*} device=${target#*|}
  need "$os" "$device"
  echo "::group::Tests on $device"
  (cd "$kit" && xcodebuild test -quiet -scheme OpenComsKit -destination "platform=$os Simulator,id=$id" -derivedDataPath "/tmp/opencoms-$os")
  echo "::endgroup::"
done

for device in iPhone iPad; do
  need iOS "$device"
  echo "::group::The app on $device, with the real relay and computer program"
  ci/apple-e2e.sh bash ci/apple.sh app "$id" /tmp/opencoms-app/Build/Products/Debug-iphonesimulator/OpenComs.app "$device"
  echo "::endgroup::"
done
echo "::notice title=Apple tests passed::Mac, iPhone and Apple Watch, and the app on iPhone and iPad"
