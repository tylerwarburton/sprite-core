# CI

`build.sh` is the whole pipeline: it tests the TypeScript packages, tests and builds both Android apps and, on the base branch, publishes them. The workflow only runs it, so most changes happen here.

Workflow files live in `.github/workflows/`. Claude's cloud sessions can't change that folder; a push from the owner's own computer can.

- `ci.yml` runs on every push that changes more than Markdown, and on pull requests from forks. Those get a read-only token, so they can't publish.
- `apple.yml` runs `apple.sh` on a Mac when Apple files or the protocol change. When only Apple files change, `build.sh` stops at once, so nobody's Android phone gets a new version.
- `release-bridge.yml` publishes `npx opencoms` (docs/RELEASING.md).
- `deploy-relay.yml` in this folder is optional and not switched on: copied there, it deploys the relay when it changes (docs/HOSTED_RELAY.md).
