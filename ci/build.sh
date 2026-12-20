#!/usr/bin/env bash
# Whole CI pipeline. The workflow file just checks out and runs this, so the
# pipeline can change without touching .github/workflows.
set -uo pipefail
export JAVA_HOME="${JAVA_HOME_17_X64:-$JAVA_HOME}"
status=0

echo "::group::TypeScript packages"
npx -y pnpm@9.15.0 install --frozen-lockfile && npx -y pnpm@9.15.0 -r test || { status=1; echo "::error title=TS tests failed::see log"; }
echo "::endgroup::"

echo "::group::Android"
pushd apps/android >/dev/null
./gradlew --no-daemon --continue :protocol:test :phone:testDebugUnitTest :wear:testDebugUnitTest \
  :phone:assembleDebug :wear:assembleDebug 2>&1 | tee build.log
gstatus=${PIPESTATUS[0]}
popd >/dev/null
echo "::endgroup::"
if [ "$gstatus" -ne 0 ]; then
  msg=$(grep -E "^e: |error:|What went wrong|FAILED|Could not|Exception|warning:.*unresolved" -A2 apps/android/build.log | head -100 | sed 's/%/%25/g' | awk '{printf "%s%%0A", $0}')
  echo "::error title=Android build failed::${msg}"
  exit 1
fi

mkdir -p out
ver="0.1.${GITHUB_RUN_NUMBER:-0}"
cp apps/android/phone/build/outputs/apk/debug/phone-debug.apk "out/opencoms-phone-v${ver}.apk"
cp apps/android/wear/build/outputs/apk/debug/wear-debug.apk "out/opencoms-watch-v${ver}.apk"
# stable names too, for the installer script and bookmarks
cp "out/opencoms-phone-v${ver}.apk" out/opencoms-phone.apk
cp "out/opencoms-watch-v${ver}.apk" out/opencoms-watch.apk
ls -la out

if [ "${GITHUB_EVENT_NAME:-}" = "push" ] && [ -n "${GH_TOKEN:-}" ]; then
  # Builds from several branches can publish at once and delete each other's
  # draft mid-upload (HTTP 404). Retry a few times before calling it a failure.
  published=0
  for attempt in 1 2 3; do
    gh release delete opencoms-dev --yes --cleanup-tag || true
    if gh release create opencoms-dev out/*.apk \
      --prerelease --target "$GITHUB_SHA" \
      --title "OpenComs v${ver}-dev" \
      --notes "Latest build from ${GITHUB_REF_NAME} (${GITHUB_SHA::7}). Install steps: docs/INSTALL.md"; then
      published=1
      break
    fi
    echo "release upload failed (attempt ${attempt}), retrying"
    sleep $((attempt * 15))
  done
  [ "$published" = 1 ] || status=1
  echo "::notice title=APKs published::https://github.com/${GITHUB_REPOSITORY}/releases/tag/opencoms-dev"
fi
exit $status
