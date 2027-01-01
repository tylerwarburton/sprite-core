#!/usr/bin/env bash
# Whole CI pipeline. The workflow files just check out and run this, so the
# pipeline can change without touching .github/workflows.
set -uo pipefail
export JAVA_HOME="${JAVA_HOME_17_X64:-$JAVA_HOME}"
status=0

pnpm() { npx -y pnpm@9.15.0 "$@"; }

# Only Apple files changed: ci/apple.sh tests those. Nothing to build here, and no new version for everyone's Android phone.
# When in doubt (the question fails, or too many files to list) it builds as always.
if [ "${GITHUB_EVENT_NAME:-}" = "push" ]; then
  main=claude/project-thread-wgjjcl
  from=$main
  [ "$GITHUB_REF_NAME" = "$main" ] && from=$(jq -r '.before // ""' "$GITHUB_EVENT_PATH")
  changed=$(gh api "repos/$GITHUB_REPOSITORY/compare/$from...$GITHUB_SHA" --jq 'if (.files | length) < 300 then .files[] | .filename, (.previous_filename // empty) else "too many" end' 2>/dev/null) || changed=""
  if [ -n "$changed" ] && ! grep -qvE '^(apps/apple/.*|ci/apple[^/]*\.sh|\.github/workflows/apple\.yml|.*\.md)$' <<<"$changed"; then
    echo "::notice title=Nothing to build::Only Apple files changed"
    exit 0
  fi
fi

echo "::group::TypeScript packages"
pnpm install --frozen-lockfile && pnpm -r test || { status=1; echo "::error title=TS tests failed::see log"; }
echo "::endgroup::"

echo "::group::Types and style"
pnpm typecheck || { status=1; echo "::error title=Type check failed::run pnpm typecheck"; }
pnpm lint || { status=1; echo "::error title=Style check failed::run pnpm lint"; }
pnpm lint:kotlin || { status=1; echo "::error title=Kotlin style check failed::run pnpm lint:kotlin --format"; }
echo "::endgroup::"

echo "::group::Android"
pushd apps/android >/dev/null
./gradlew --no-daemon --continue :protocol:test :phone:testDebugUnitTest :wear:testDebugUnitTest \
  :phone:assembleDebug :wear:assembleDebug :phone:bundleRelease :wear:bundleRelease 2>&1 | tee build.log
gstatus=${PIPESTATUS[0]}
popd >/dev/null
echo "::endgroup::"
# Branch builds: put the app screenshots in the log, so a UI change can be looked at before it merges.
if [ "${GITHUB_REF_NAME:-}" != "claude/project-thread-wgjjcl" ]; then
  echo "::group::App screenshots (base64 PNG)"
  for f in apps/android/{phone,wear}/build/shots/*.png; do
    [ -f "$f" ] && { echo "SHOT-BEGIN $(basename "$f")"; base64 -w 2000 "$f"; echo "SHOT-END"; }
  done
  echo "::endgroup::"
fi
if [ "$gstatus" -ne 0 ]; then
  msg=$(grep -E "^e: |error:|What went wrong|FAILED|Could not|Exception|warning:.*unresolved" -A2 apps/android/build.log | head -100 | sed 's/%/%25/g' | awk '{printf "%s%%0A", $0}')
  echo "::error title=Android build failed::${msg}"
  exit 1
fi

# Google Play rejects an app that can install apps, and may question one that can change protected
# settings, so the Play builds must not ask for either.
for app in phone wear; do
  play_manifest=$(find apps/android/$app/build/intermediates/merged_manifest* -path '*elease*' -name AndroidManifest.xml | head -1)
  if [ -z "$play_manifest" ] || grep -q "INSTALL_PACKAGES\|UPDATE_PACKAGES\|InstallResultReceiver\|WRITE_SECURE_SETTINGS\|SYSTEM_ALERT_WINDOW" "$play_manifest"; then
    echo "::error title=Play build asks for too much::$app: ${play_manifest:-no merged manifest found}"
    exit 1
  fi
  # The Play build goes without the recorder, so Google needs no videos and no reason for the location.
  if grep -q "FOREGROUND_SERVICE\|foregroundServiceType=\"[a-z]*\(microphone\|location\)\|_LOCATION\"" "$play_manifest"; then
    echo "::error title=Recorder permissions in the Play build::$app: $play_manifest"
    exit 1
  fi
  # Nor can it be the phone's assistant, which gets a picture of the screen: the privacy policy has to say that first.
  if grep -q "AssistService\|AssistSessionService\|VOICE_INTERACTION\|VoiceInteractionService" "$play_manifest"; then
    echo "::error title=Assistant button in the Play build::$app: $play_manifest"
    exit 1
  fi
  # The privacy policy promises no analytics. Libraries add such reports to the manifest by themselves.
  if grep -qi "TelemetryInitializer\|\.AD_ID\"\|firebase\.analytics\|crashlytics" "$play_manifest"; then
    echo "::error title=A library reports people's use in the Play build::$app: $play_manifest"
    exit 1
  fi
  # Play keeps the ID of the first upload for good, and phone and watch only talk with the same one.
  if ! grep -q 'package="io.github.tylerwarburton.app"' "$play_manifest"; then
    echo "::error title=Wrong app ID in the Play build::$app: $play_manifest"
    exit 1
  fi
done

# Push gives Google an address for the phone: the privacy policy and Google's data form have to say that first.
play_config=$(find apps/android/phone/build/generated -path '*/release/*' -name BuildConfig.java | head -1)
if [ -z "$play_config" ] || ! grep -q 'FIREBASE_APP = ""' "$play_config"; then
  echo "::error title=Push in the Play build::${play_config:-no BuildConfig found}"
  exit 1
fi

mkdir -p out
ver="0.1.${GITHUB_RUN_NUMBER:-0}"
cp apps/android/phone/build/outputs/apk/debug/phone-debug.apk "out/opencoms-phone-v${ver}.apk"
cp apps/android/wear/build/outputs/apk/debug/wear-debug.apk "out/opencoms-watch-v${ver}.apk"
# What gets uploaded to Google Play. Only with the private key: Play keeps the first key it sees.
play=()
if [ -n "${OPENCOMS_KEYSTORE_BASE64:-}" ]; then
  play=("out/opencoms-phone-play-v${ver}.aab" "out/opencoms-watch-play-v${ver}.aab")
  cp apps/android/phone/build/outputs/bundle/release/phone-release.aab "${play[0]}"
  cp apps/android/wear/build/outputs/bundle/release/wear-release.aab "${play[1]}"
fi
# stable names too, for the installer script and bookmarks
cp "out/opencoms-phone-v${ver}.apk" out/opencoms-phone.apk
cp "out/opencoms-watch-v${ver}.apk" out/opencoms-watch.apk
# What the phone app reads to see whether there is something newer (Updates.kt).
app() { printf '{"url":"https://github.com/%s/releases/download/opencoms-v%s/%s","sha256":"%s","size":%s}' "$GITHUB_REPOSITORY" "$ver" "$1" "$(sha256sum "out/$1" | cut -d' ' -f1)" "$(stat -c %s "out/$1")"; }
printf '{"version":"%s","build":%s,"phone":%s,"watch":%s}\n' "$ver" "${GITHUB_RUN_NUMBER:-0}" \
  "$(app "opencoms-phone-v${ver}.apk")" "$(app "opencoms-watch-v${ver}.apk")" > out/update.json
cat out/update.json
ls -la out

# GitHub sometimes fails while it takes the files (HTTP 500), so try again, without what the failed try left behind.
release() {
  for try in 1 2 3; do
    gh release create "$@" && return
    gh release delete "$1" --yes || true
    sleep $((try * ${RETRY_WAIT:-20}))
  done
  return 1
}

# Never publish something that failed a check above. A run started by hand counts too: it publishes what was merged with [skip ci].
if [ "$status" -eq 0 ] && { [ "${GITHUB_EVENT_NAME:-}" = "push" ] || [ "${GITHUB_EVENT_NAME:-}" = "workflow_dispatch" ]; } && [ "${GITHUB_REF_NAME:-}" = "claude/project-thread-wgjjcl" ] && [ -n "${GH_TOKEN:-}" ]; then
  # A permanent release per build, so versioned links keep working after newer builds.
  release "opencoms-v${ver}" "out/opencoms-phone-v${ver}.apk" "out/opencoms-watch-v${ver}.apk" "${play[@]}" \
    --prerelease --target "$GITHUB_SHA" --latest=false \
    --title "OpenComs v${ver}" \
    --notes "Build ${GITHUB_SHA::7} from ${GITHUB_REF_NAME}. Install steps: docs/INSTALL.md" || exit 1
  # Last, because its update.json points at the release above. Without that one, phones would be offered a download that isn't there.
  gh release delete opencoms-dev --yes --cleanup-tag || true
  release opencoms-dev out/*.apk out/update.json \
    --prerelease --target "$GITHUB_SHA" \
    --title "OpenComs v${ver}-dev" \
    --notes "Latest build from ${GITHUB_REF_NAME} (${GITHUB_SHA::7}). Install steps: docs/INSTALL.md" || status=1
  # Keep the newest 20 per-build releases. The bridge's npm releases share the tag prefix but aren't prereleases: never touch those.
  gh release list --limit 200 --json tagName,createdAt,isPrerelease --jq '[.[] | select(.isPrerelease and (.tagName | startswith("opencoms-v")))] | sort_by(.createdAt) | reverse | .[20:] | .[].tagName' \
    | while read -r old; do gh release delete "$old" --yes --cleanup-tag || true; done
  echo "::notice title=APKs published::https://github.com/${GITHUB_REPOSITORY}/releases/download/opencoms-v${ver}/opencoms-phone-v${ver}.apk"
fi

# A branch can publish a test build: put [test-apk] in the commit message. It gets the
# usual versioned names but never touches the "latest" opencoms-dev release.
if [ "$status" -eq 0 ] && [ "${GITHUB_EVENT_NAME:-}" = "push" ] && [ "${GITHUB_REF_NAME:-}" != "claude/project-thread-wgjjcl" ] && [ -n "${GH_TOKEN:-}" ] \
  && git log -1 --format=%B | grep -qF '[test-apk]'; then
  release "opencoms-v${ver}" "out/opencoms-phone-v${ver}.apk" "out/opencoms-watch-v${ver}.apk" "${play[@]}" \
    --prerelease --target "$GITHUB_SHA" --latest=false \
    --title "OpenComs v${ver} (test build)" \
    --notes "Test build ${GITHUB_SHA::7} from ${GITHUB_REF_NAME}, not merged yet." || status=1
fi
exit $status
