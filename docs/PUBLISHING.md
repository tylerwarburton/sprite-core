# Publishing

SpriteCore ships several artifacts across three registries. npm is the main one
for the plugin + SDKs + MCP server; Kotlin goes to Maven (GitHub Packages) and
Swift via SwiftPM (git tag).

## npm packages

Published (public) in **dependency order** — pnpm handles the order and rewrites
`workspace:^` to the real version automatically:

| Package | Depends on (internal) |
|---|---|
| `@tylerwarburton/sprite-core-schema` | — |
| `@tylerwarburton/sprite-core-client` | schema |
| `@tylerwarburton/sprite-core-pixellab` | — (jszip, sharp) |
| `@tylerwarburton/sprite-core-mcp` | schema, client, pixellab |
| `@tylerwarburton/sprite-core` (plugin) | pixellab (peer: openclaw) |

`@tylerwarburton/sprite-core-ui` is `private: true` — bundled into the plugin's
`ui-dist/`, never published.

### Auth (the "node token")

An npm **automation** access token with publish rights to the `@tylerwarburton`
scope. Either:

```bash
npm config set //registry.npmjs.org/:_authToken=$NPM_TOKEN
# or add to ~/.npmrc:  //registry.npmjs.org/:_authToken=${NPM_TOKEN}
```

### Release steps

```bash
pnpm install
pnpm -r build          # schema, client, pixellab, mcp, ui all build their dist
pnpm -r test           # all green (plugin 100 + pixellab 7 + client + schema)

# Optional: bump the shared version (every package is kept in lockstep, so
# the bump is one number applied everywhere; scripts/check-versions.mjs gates it).
#   edit version in each package.json (kept in lockstep) + CHANGELOG.md

# Publish everything publishable, in topo order, converting workspace: deps.
pnpm publish -r --access public
#   add --no-git-checks if publishing from a feature branch / dirty tree
```

`prepack` rebuilds each package's `dist` (and the MCP widget bundle) at pack
time, so the artifact always matches source.

### Verify

```bash
npm view @tylerwarburton/sprite-core-mcp version
npx -y @tylerwarburton/sprite-core-mcp <path-to>.atlas.json   # smoke the bin
```

Once published, the MCP server installs anywhere with one line — e.g. a host
config of `npx -y @tylerwarburton/sprite-core-mcp` (the "plug-and-play
everywhere" goal).

## Kotlin (Maven / GitHub Packages)

Handled by `.github/workflows/release.yml` on a release tag. Needs a GitHub
**PAT** with `write:packages` (the workflow's `GITHUB_TOKEN`/`GH_PAT`). Artifacts
publish under the `ai.openclaw.spritecore` group.

## Swift (SwiftPM)

No registry push — consumers pin the git tag. Tag the release
(`git tag vX.Y.Z && git push --tags`) and SwiftPM resolves
`SpriteCoreClient` from the tag.
