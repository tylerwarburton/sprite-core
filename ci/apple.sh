#!/usr/bin/env bash
# The Apple pipeline, run on a Mac by .github/workflows/apple.yml. It needs no account, key or secret.
set -euo pipefail
cd "$(dirname "$0")/../apps/apple/OpenComsKit"
xcodebuild -version

echo "::group::Tests on the Mac"
swift test
echo "::endgroup::"

# The same tests inside an iPhone and an Apple Watch, the newest simulators this Mac has.
sims=$(xcrun simctl list devices available --json)
simulator() {
  python3 -c '
import json, re, sys
runtimes = [(tuple(map(int, re.findall(r"\d+", r))), d) for r, d in json.load(sys.stdin)["devices"].items() if f"SimRuntime.{sys.argv[1]}-" in r]
found = [x["udid"] for _, d in sorted(runtimes, key=lambda r: r[0]) for x in d if x["name"].startswith(sys.argv[2])]
print(found[-1] if found else "")' "$1" "$2" <<<"$sims"
}
for target in "iOS|iPhone" "watchOS|Apple Watch"; do
  os=${target%|*} device=${target#*|}
  id=$(simulator "$os" "$device")
  [ -n "$id" ] || { echo "::error title=No simulator::This Mac has no $device simulator"; exit 1; }
  echo "::group::Tests on $device"
  xcodebuild test -quiet -scheme OpenComsKit -destination "platform=$os Simulator,id=$id" -derivedDataPath "/tmp/opencoms-$os"
  echo "::endgroup::"
done
echo "::notice title=Apple tests passed::Mac, iPhone and Apple Watch"
