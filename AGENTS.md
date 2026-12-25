# For AI agents working on this repo

OpenComs connects a person's AI agents to their watch and phone. [SPEC.md](SPEC.md) is the contract; read the sections your change touches. [CONTRIBUTING.md](CONTRIBUTING.md) has setup and pull request steps. Work from the branch `claude/project-thread-wgjjcl`, not `main` (an older, unrelated project).

## Find your way

A message goes: watch `TalkPage.kt` → phone `Hub.kt` → `RelayLink.kt` → relay `hub.ts` → bridge `link.ts` → `bridge.ts` → an adapter → and back the same way.

| To change | Look in |
|---|---|
| Message types | `packages/protocol/src/types.ts`, `schema/envelope.schema.json`, `fixtures/`, and the Kotlin copy in `apps/android/protocol/.../Protocol.kt` |
| How the bridge talks to an agent | `packages/bridge/src/adapters/` (list in `index.ts`, interface in `types.ts`) |
| Linking accounts, setup from the phone | `packages/bridge/src/accounts/`, `setup.ts` |
| Allow or deny requests | `packages/bridge/src/approvals.ts`, `openclaw-approvals.ts`; phone `Approvals.kt`; watch `ApprovalPage.kt` |
| Commands of `npx opencoms`, self-update | `packages/bridge/src/cli.ts`, `src/update/` |
| Relay | `packages/relay/src/` (Node), `worker/worker.ts` (the hosted one, on Cloudflare) |
| Phone app | `apps/android/phone/src/main/kotlin/dev/opencoms/phone/`: `Hub.kt` is the core, `*Screen.kt` and `*Screens.kt` the UI, `WatchSender.kt` reaches the watches, `Voice*.kt`, `Speech*.kt` and `*Speech.kt` the voices |
| Watch app | `apps/android/wear/src/main/kotlin/dev/opencoms/wear/`: `WatchActivity.kt`, `WatchApp.kt`, `TalkPage.kt`, `ReplyView.kt`, `Viewer.kt` |
| The recorder (experimental) | `RecorderCore.kt` in `apps/android/ui/`; watch `Recorder*.kt`; phone `PhoneRecorder.kt`, `Recordings.kt`, `RecorderScreens.kt`, `ElevenTranscriber.kt`; between them `RecorderWire.kt` in `apps/android/protocol/` |
| The same on phone and watch: the badge (`AiBadge.kt`), playing replies (`VoiceAudio.kt`) | `apps/android/ui/` |
| Logos, colors, agent behavior | `characters/` (several Android files are generated from it, see its README) |
| CI and releases | `ci/build.sh`, `docs/RELEASING.md` |

Each package has a README with the details.

### Code map (Graphify)

[Graphify](https://github.com/Graphify-Labs/graphify) turns the code into a graph you can ask, so you don't have to read whole files. It runs offline and needs no API key. The first map takes up to half a minute, later ones a few seconds. The package is `graphifyy`, with two y's:

```bash
uv tool install graphifyy==0.9.133     # once; or: pipx install graphifyy==0.9.133
uv tool update-shell                   # once, if "graphify" isn't found; then open a new terminal
graphify update .                      # build the map, and again after you change or pull code
```

```bash
graphify outline packages/bridge/src/bridge.ts   # what's in a file, with line numbers
graphify def ClaudeCodeAdapter                   # where something is defined
graphify callers parseEmotionMarkers             # who calls it
graphify affected ClaudeCodeAdapter              # what a change could break
graphify query "how does pairing work"           # a starting point for a question
```

No uv? Windows: `winget install astral-sh.uv`. Mac or Linux: `curl -LsSf https://astral.sh/uv/install.sh | sh`. Then open a new terminal.

The map lands in `graphify-out/`, which git ignores: it changes with every commit, so build it, don't commit it. `graphify-out/graph.html` is the same map for people. It reads some Kotlin files only partly and warns when it does; search those with grep as well, and trust the code over the map.

## Check your work

```bash
pnpm install && pnpm test                   # all TypeScript packages and characters
pnpm --filter opencoms test                 # one package: opencoms, @opencoms/relay, @opencoms/protocol, @opencoms/characters
pnpm --filter opencoms typecheck            # also @opencoms/relay, @opencoms/protocol
(cd apps/android && ./gradlew :protocol:test :phone:testDebugUnitTest :wear:testDebugUnitTest)
```

No Android SDK? Say so in the pull request and let CI build the apps. To try a whole conversation without a device, use the two commands in CONTRIBUTING.md.

## Rules

- Protocol changes land first, alone, in their own pull request: SPEC.md, TypeScript, schema, fixtures and Kotlin together. Old versions must keep working, so only add types and optional fields.
- Every change ships with tests. Never skip or disable a test to get green.
- No secrets in the repo, in logs or in test data. Keys live on the person's computer or in the phone's keystore. The relay never sees message text or keys, except the few cases listed in `packages/relay/README.md`.
- The bridge never runs a command that arrived in a message (SPEC.md §3, `setup.*`).
- Agents appear under their real product names, never invented characters. Vendor logos only from `characters/logos/`: the vendor's own file, unchanged, with its download URL and rules recorded. The ones marked `cleared: false` need the vendor's OK before a store listing. No imitations of official voices.
- Use an AI plan only the way its vendor allows: `docs/subscriptions.md`.
- Keep words in the apps short and plain.

## Don't break people's updates

Installed apps and computers update themselves from this repo. Don't rename or move these without reading `docs/RELEASING.md`: the repository, the base branch, `.github/workflows/release-bridge.yml`, the tags `opencoms-dev` and `opencoms-v*`, the APK names, the app id `dev.opencoms`, and `apps/android/debug.keystore` (public on purpose, for test builds).

Every push to the base branch publishes new test builds to everyone's phone. Only the owner merges there and publishes to npm.

To add an agent: an adapter in `packages/bridge/src/adapters/` listed in `index.ts`, tests with a fake CLI or server, its badge ("Adding an agent" in `characters/README.md`), its entry in the phone's `Vendors.kt` (app, links, key steps, sign-in sites), and its row in the bridge README. If it uses a plan, add it to `accounts/` and `docs/subscriptions.md` too.
