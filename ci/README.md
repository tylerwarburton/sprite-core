# CI

`build.sh` is the whole pipeline: it tests the TypeScript packages, tests and builds both Android apps and, on the base branch, publishes them. The workflow only runs it, so most changes happen here.

Workflow files live in `.github/workflows/`. Claude's cloud sessions can't change that folder; a push from the owner's own computer can.

- `checks.yml` runs on every pull request: `build.sh`, and the TypeScript tests again on Windows. It has a read-only token and no secrets, so it can't publish. A pull request can change its own checks, so look closely at one that touches `.github/` or `ci/`. If only Markdown changed, it passes without building. GitHub doesn't start it while the pull request has a merge conflict.
- `ci.yml` builds and publishes what lands on the base branch, unless only Markdown changed. Another branch is built by it only with `[test-apk]` in the commit message.
- `apple.yml` runs `apple.sh` on a Mac when Apple files or the protocol change. When only Apple files change, `build.sh` stops at once, so nobody's Android phone gets a new version.
- `apple-testflight.yml` in this folder sends the iPhone and iPad app to TestFlight, once the owner has copied it to `.github/workflows/` (docs/RELEASING.md).
- `release-bridge.yml` publishes `npx opencoms` (docs/RELEASING.md).
- `protect-base-branch.json` is the rule for the base branch: changes come in through a pull request whose two checks passed. The owner imports it under Settings > Rules > Rulesets > New ruleset > Import a ruleset. If a check gets another name, change it there too, or nothing can be merged.
- `deploy-relay.yml` in this folder is optional and not switched on: copied there, it deploys the relay when it changes (docs/HOSTED_RELAY.md).
