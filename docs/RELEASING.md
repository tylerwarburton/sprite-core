# Releasing the bridge (`npx opencoms`)

The phone app tells people to run `npx opencoms`. That downloads the
`opencoms` package from npm, which the release workflow
(`.github/workflows/release-bridge.yml`) publishes. The workflow file is kept at
`ci/release-bridge.yml` because Claude can't add files under `.github/workflows`;
the owner copies it in once (step 4 below).

## One-time setup (owner)

1. Create an npm account at https://www.npmjs.com/signup and turn on
   two-factor authentication (npm requires it to publish).
2. Create a token: npmjs.com > your avatar > Access Tokens > Generate New Token >
   **Granular Access Token**. Name it `opencoms-github`, set an expiry,
   Packages and scopes: **Read and write**, All packages (the package doesn't
   exist yet; after the first release you can narrow it to `opencoms`). Copy it.
3. GitHub: the sprite-core repo > Settings > Secrets and variables > Actions >
   New repository secret. Name `NPM_TOKEN`, paste the token, Add secret.
4. Turn on the workflow: copy `ci/release-bridge.yml` to
   `.github/workflows/release-bridge.yml` on the OpenComs base branch and commit.
   From a clone (Git Bash):
   ```bash
   git checkout claude/project-thread-wgjjcl && git pull
   mkdir -p .github/workflows && cp ci/release-bridge.yml .github/workflows/
   git add .github/workflows/release-bridge.yml
   git commit -m "Enable npm release workflow" && git push
   ```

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
  `release-bridge.yml` in this repository is refused. Before moving or renaming
  the repository or workflow, ship a version that accepts both (`src/update/release.ts`).
- To stop a bad release, run `npm deprecate opencoms@<version> "<why>"`, then
  publish a higher version. Computers never go to a lower version.
- Newer versions must keep reading the `config.json` that older ones wrote, and
  the messages between launcher and bridge (`src/update/launcher.ts`) can only be added to.
- 0.1.1 and older can't update themselves: those need `npx opencoms@latest` once.

Check it worked: `npx opencoms@latest --help` from any folder.

## How the package is built

`pnpm --filter opencoms build` runs `scripts/bundle.mjs` (esbuild). The
workspace relay and all npm dependencies are bundled in, so the one signed
package is everything that runs. Add new dependencies to `devDependencies`. `pnpm pack` in `packages/bridge` makes the same
tarball the workflow publishes.
