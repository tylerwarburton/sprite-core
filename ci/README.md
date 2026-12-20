# CI workflow (pending install)

The automation token used by Claude can't create files under `.github/workflows/`
(GitHub requires the `workflow` scope). `github-ci.yml` here is the real workflow:
copy it to `.github/workflows/ci.yml` (one click via the GitHub web editor) and
every push builds and tests the TS packages and both APKs, then publishes them to
the rolling `opencoms-dev` prerelease.
