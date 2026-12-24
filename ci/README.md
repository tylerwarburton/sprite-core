# CI

`build.sh` is the whole pipeline: it tests the TypeScript packages, tests and builds both Android apps and, on the base branch, publishes them. The workflow only runs it, so most changes happen here.

Workflow files live in `.github/workflows/`, which only the owner can change. Two are waiting here to be copied there:

- `workflow.yml` → `ci.yml`. Adds checks for pull requests from forks, skips builds when only Markdown changed, and passes the private app key once there is one (docs/RELEASING.md).
- `deploy-relay.yml` → `deploy-relay.yml`. Optional: deploys the relay when it changes (docs/HOSTED_RELAY.md).
