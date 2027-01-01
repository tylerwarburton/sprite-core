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
   - Repository: `sprite-core`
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
they check that this workflow built it from the tag of the same version (in
`tylerwarburton/OpenComs`, `main` counts too), install
it next to the running one, switch in a pause of 10 minutes, and go back if it
doesn't connect. So:

- A release that isn't tagged `opencoms-v<version>` or isn't built by
  `release-bridge.yml` in this repository is refused. Computers accept
  `tylerwarburton/sprite-core` and `tylerwarburton/OpenComs` (spelled exactly like that). Before moving anywhere else or renaming the
  workflow, ship a version that accepts both (`src/update/release.ts`).
  From `tylerwarburton/OpenComs` they also accept a build of `main` without a tag, from version 0.1.33 on.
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
that and forbids apps that do. Both report the same build number.

A merge with `[skip ci]` in its title publishes nothing. To build what was collected that way, start the "CI" workflow by
hand on the base branch. Never write those words in a commit of a pull request, not even to explain them: its checks
then don't run.

Until the move to the new repository these are two separate apps:

| | GitHub build | Google Play build |
|---|---|---|
| App ID | `dev.opencoms` | `io.github.tylerwarburton.app`, for good |
| Key | `apps/android/debug.keystore`, public | the private key |
| Icon | DEV across it (`src/debug/res`) | the plain one |

Both can be on one phone, and nobody has to install the GitHub one again. But phone and
watch have to come from the same place, or they can't talk to each other. A computer has
one phone at a time, and the Play app counts as another phone: pairing it unlinks the
GitHub one, and what agents may do by themselves has to be chosen again. Chats and recordings stay in
the app they were made in.

The Play build has no recorder for now. Google wants a video for each kind of background
service and a reason for the exact location, and only the recorder needs those. `src/release/AndroidManifest.xml`
of phone and watch says how to bring it back; update the Play Console forms at the same time.

It also can't be the phone's assistant for now (`Assist.kt`): Android hands an assistant a picture of the screen.
Before that comes back, the privacy policy and the data safety form have to say so.

If Google objects to the companies' logos inside the app: `opencoms.playLettersOnly=true` in
`apps/android/gradle.properties` makes the Play build show names and letters. The GitHub build keeps the logos.

At the move the GitHub build gets the same app ID and key as the Play build. Android
never updates an app to a different key, so whoever uses the GitHub build then needs one
reinstall, a new QR scan, and any typed keys again.
**Recordings first.** They live only in the phone app, and uninstalling deletes them.
Before anyone uninstalls: open OpenComs on the watch until every recording has reached
the phone, then on the phone's recorder page tap **Save all to a file** and keep that
file outside the app. After the reinstall, **Load** brings them back. Tell testers too.

## The private key (once, before the first upload to Google Play)

1. On the owner's computer, not in this repo (Java's `keytool`; it asks for a password):
   ```bash
   keytool -genkeypair -v -keystore opencoms.keystore -storetype PKCS12 -alias opencoms \
     -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=OpenComs"
   ```
   Keep a copy of the file and its password in a password manager. Losing it means
   another reinstall for everyone who uses the GitHub builds after the move.
2. GitHub > Settings > Secrets and variables > Actions: add `OPENCOMS_KEYSTORE_PASSWORD`
   first, then `OPENCOMS_KEYSTORE_BASE64` with the output of `base64 -w0 opencoms.keystore`.
   From the next build on, each GitHub release also has `opencoms-phone-play-*.aab` and
   `opencoms-watch-play-*.aab`. The other files don't change.
3. In Play Console, **before the first upload is rolled out**: Protected with Play > Play
   Store distribution > Play Store protection > Manage Play app signing > **Change key**,
   and provide a copy of this key instead of the one Google makes. Otherwise Play and
   GitHub builds can't replace each other after the move.
4. Phone file: Test and release > Testing > Internal testing.
   Watch file: Test and release > Advanced settings > Form factors > add Wear OS
   (it wants a watch screenshot), then its own track.

The first upload fixes the app ID in Play Console. It can't be changed later.

Before a public listing: every vendor logo marked `cleared: false` in
`characters/logos/` needs that vendor's OK first.

# Releasing the iPhone and iPad app (TestFlight)

The workflow "TestFlight" builds the app on one of GitHub's Macs, signs it with a certificate that Apple keeps, and
sends it to App Store Connect. Nobody needs a Mac. It never starts by itself. `ci/apple-release.sh` does the work; every
Apple build tries all of it but the signing and sending.

| | |
|---|---|
| App ID | `io.github.tylerwarburton.app`, for good |
| Widgets | `io.github.tylerwarburton.app.widgets` |
| Notifications | `io.github.tylerwarburton.app.notify` |
| Shared folder (app group) | `group.io.github.tylerwarburton.app` |

An app that someone builds with `apps/apple/run.sh` has another ID, so both fit on one device. A computer has one phone,
though: pairing one unlinks the other.

## One-time setup (owner, with a paid Apple membership)

1. At https://developer.apple.com/account/resources/identifiers/list make the app group, then the three App IDs (explicit,
   with the capability App Groups, and that group chosen under Configure). Names as in the table. The app's own also gets
   the capability Push Notifications.
2. At https://appstoreconnect.apple.com/apps press **+ > New App**: iOS, that App ID, name OpenComs, SKU `opencoms`.
3. At https://appstoreconnect.apple.com/access/integrations/api make a team key with the role **Admin**. Other roles can't use
   the certificate that Apple keeps. The `.p8` file can be downloaded once.
4. In the GitHub repository, **Settings > Environments > New environment**, called `testflight`: turn on **Required
   reviewers** with only the owner, and under **Deployment branches** allow only the base branch. Then add its secrets:
   `APPLE_TEAM_ID`, `APPLE_KEY_ID`, `APPLE_ISSUER_ID`, `APPLE_KEY` (the whole text of the `.p8` file). Not as repository
   secrets: those would be open to every workflow.
5. Copy `ci/apple-testflight.yml` to `.github/workflows/`.

That key can do nearly everything in the Apple account. If it ever leaks, revoke it on the page of step 3.

## Messages while the app is closed

Off until `push` in `ci/apple-release.sh` says `YES`. First the hosted relay needs Apple's push key and this version of the
relay ([HOSTED_RELAY.md](HOSTED_RELAY.md)), and the privacy policy has to name the push address. A build with `NO` never asks for
the permission and leaves the part for notifications out.

## Each release

**Actions > TestFlight > Run workflow**, then approve it. Each run has a higher build number. In a new repository the numbers
start at 1 again, and Apple refuses a number it has seen for the same version: raise `MARKETING_VERSION` in the Xcode project then.
A TestFlight build works for 90 days.
