# Releasing the bridge (`npx opencoms`)

The phone app tells people to run `npx opencoms` (`npx.cmd opencoms` on Windows). That downloads the
`opencoms` package from npm, which the release workflow
(`.github/workflows/release-bridge.yml`) publishes.

## One-time setup (owner)

1. Create an npm account at https://www.npmjs.com/signup and turn on
   two-factor authentication (npm requires it to publish).
2. On npmjs.com open the `opencoms` package > Settings > **Trusted Publisher** >
   GitHub Actions. Fill in, spelled exactly like this:
   - Organization or user: `tylerwarburton`
   - Repository: `OpenComs`
   - Workflow filename: `release-bridge.yml`
   - Environment name: leave empty
   - Allowed actions: turn on `npm publish`. By default only `npm stage publish` is on.
3. Publish a release within 2 days, or npm drops this setting and you add it again.

npm then trusts the workflow itself, so there is no token that can run out. Until
0.1.13 a token in the secret `NPM_TOKEN` did this. It stopped working on December 27,
2026, and npm ends publishing with tokens in January 2027.

## Each release

1. Bump `version` in `packages/bridge/package.json` (e.g. 0.1.0 -> 0.1.1) and merge.
2. Tag the merged commit and push the tag:
   ```bash
   git tag opencoms-v0.1.1
   git push origin opencoms-v0.1.1
   ```
3. Watch Actions > "Release bridge to npm". It tests, packs, smoke-tests the
   tarball, then publishes with provenance. A published version can't be
   replaced, only superseded by a higher version.

Computers that run OpenComs pick a release up by themselves within about 6 hours:
they check that this workflow built it from the tag of the same version, install
it next to the running one, switch in a pause of 10 minutes, and go back if it
doesn't connect. So:

- A release that isn't tagged `opencoms-v<version>` or isn't built by
  `release-bridge.yml` in this repository is refused. Computers accept
  `tylerwarburton/sprite-core` and `tylerwarburton/OpenComs` (spelled exactly like that). Before moving anywhere else or renaming the
  workflow, ship a version that accepts both (`src/update/release.ts`).
- To stop a bad release, run `npm deprecate opencoms@<version> "<why>"`, then
  publish a higher version. Computers never go to a lower version.
- Newer versions must keep reading the `config.json` that older ones wrote, and
  the messages between launcher and bridge (`src/update/launcher.ts`) can only be added to.
- 0.1.1 and older can't update themselves: those need `npx opencoms@latest` once.

Publishing fails with "404 Not Found - PUT"? npm didn't accept the sign-in: check the Trusted Publisher setting.

Check it worked: `npx opencoms@latest --help` from any folder.

## How the package is built

`pnpm --filter opencoms build` runs `scripts/bundle.mjs` (esbuild). The
workspace relay and all npm dependencies are bundled in, so the one signed
package is everything that runs. Add new dependencies to `devDependencies`. `pnpm pack` in `packages/bridge` makes the same
tarball the workflow publishes.

# Releasing the phone and watch apps

Every push to the base branch publishes both apps on GitHub, and the phone app
offers that build under Settings > Devices > Updates. Google Play gets a second build of the
same code (the `release` build type): it can't update itself, because Play does
that and forbids apps that do. Both report the same build number, so phone and
watch still match when one comes from Play and the other from GitHub.

## The private key (once, when Google Play is ready)

Until now every build is signed with `apps/android/debug.keystore`, which is
public: anyone could sign an app that Android accepts as an update. Play needs a
private key. Android never updates an app to a different key, so on the day the
key is switched each phone and watch needs one uninstall and reinstall, a new QR
scan, and any typed keys again. Do it once, and give Play the same key.

**Recordings first.** They live only in the phone app, and uninstalling deletes them.
Before anyone uninstalls: open OpenComs on the watch until every recording has reached
the phone, then on the phone's recorder page tap **Save all to a file** and keep that
file outside the app. After the reinstall, **Load** brings them back. Tell testers too.

1. On the owner's computer, not in this repo (Java's `keytool`; it asks for a password):
   ```bash
   keytool -genkeypair -v -keystore opencoms.keystore -storetype PKCS12 -alias opencoms \
     -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=OpenComs"
   ```
   Keep a copy of the file and its password in a password manager. Losing it means
   another reinstall for everyone who uses the GitHub builds.
2. GitHub > Settings > Secrets and variables > Actions: add `OPENCOMS_KEYSTORE_PASSWORD`
   first, then `OPENCOMS_KEYSTORE_BASE64` with the output of `base64 -w0 opencoms.keystore`.
   **The next build uses the new key**, for GitHub and for Play.
3. That build's GitHub release also has `opencoms-phone-play-*.aab` and
   `opencoms-watch-play-*.aab`. In Play Console, **before the first upload is rolled
   out**: Protected with Play > Play Store distribution > Play Store protection >
   Manage Play app signing > **Change key**, and provide a copy of this key instead of
   the one Google makes. Otherwise Play and GitHub builds can't replace each other.
4. Phone file: Test and release > Testing > Internal testing.
   Watch file: Test and release > Advanced settings > Form factors > add Wear OS
   (it wants a watch screenshot), then its own track.

The package name in Play Console has to be `io.github.tylerwarburton.app`. It can't be changed later.

Before a public listing: every vendor logo marked `cleared: false` in
`characters/logos/` needs that vendor's OK first.
