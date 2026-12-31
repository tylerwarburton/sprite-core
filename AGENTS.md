# For AI agents working on this repo

OpenComs connects a person's AI agents to their watch and phone. [SPEC.md](SPEC.md) is the contract; read the sections your change touches. [CONTRIBUTING.md](CONTRIBUTING.md) has setup and pull request steps. Work from the branch `claude/project-thread-wgjjcl`, not `main` (an older, unrelated project).

## Find your way

A message goes: watch `TalkPage.kt` → phone `Hub.kt` → `RelayLink.kt` → relay `hub.ts` → bridge `link.ts` → `bridge.ts` → an adapter → and back the same way.

| To change | Look in |
|---|---|
| Message types | `packages/protocol/src/types.ts`, `schema/envelope.schema.json`, `fixtures/`, the Kotlin copy in `apps/android/protocol/.../Protocol.kt` and the Swift copy in `apps/apple/OpenComsKit` |
| How the bridge talks to an agent | `packages/bridge/src/adapters/` (list in `index.ts`, interface in `types.ts`) |
| Linking accounts, setup from the phone | `packages/bridge/src/accounts/`, `setup.ts` |
| Allow or deny requests | `packages/bridge/src/approvals.ts`, `openclaw-approvals.ts`; phone `Approvals.kt`; watch `ApprovalPage.kt` |
| What an agent can do on the phone and watch | `packages/bridge/src/hands.ts`; `DeviceHands.kt` in `apps/android/ui/` does it on both; phone `PhoneControls.kt`: music, volume, Do Not Disturb; phone `DeviceUse.kt` decides who may |
| Commands of `npx opencoms`, self-update | `packages/bridge/src/cli.ts`, `src/update/` |
| Relay | `packages/relay/src/` (Node), `worker/worker.ts` (the hosted one, on Cloudflare) |
| Phone app | `apps/android/phone/src/main/kotlin/dev/opencoms/phone/`: `Hub.kt` is the core, `*Screen.kt` and `*Screens.kt` the UI, `WatchSender.kt` reaches the watches, `Voice*.kt`, `Speech*.kt` and `*Speech.kt` the voices |
| Watch app | `apps/android/wear/src/main/kotlin/dev/opencoms/wear/`: `WatchActivity.kt`, `WatchApp.kt`, `TalkPage.kt`, `ReplyView.kt`, `Viewer.kt` |
| Widgets | phone `AiWidget.kt`, `WidgetAnswer.kt`; watch tiles `WatchTiles.kt` and watch face parts `Complications.kt`; iPhone and iPad `apps/apple/Widgets/` |
| iPhone and iPad app | `apps/apple/`: screens in `OpenComs/`, the rest in `OpenComsKit/` (`Companion.swift` is the core) |
| What another app shares with the phone app | phone `ShareInto.kt`, then `ChatFiles.kt` |
| The phone's assistant button | phone `Assist.kt`, in a process of its own, which opens `TalkActivity.kt` |
| The recorder (experimental) | `RecorderCore.kt` in `apps/android/ui/`; watch `Recorder*.kt`; phone `PhoneRecorder.kt`, `Recordings.kt`, `RecorderScreens.kt`, `ElevenTranscriber.kt`; between them `RecorderWire.kt` in `apps/android/protocol/` |
| The same on phone and watch: the badge (`AiBadge.kt`), playing replies (`VoiceAudio.kt`) | `apps/android/ui/` |
| Logos, colors, agent behavior | `characters/` (several Android files are generated from it, see its README) |
| Debug log: phone and watch | `DebugLog.kt` in `apps/android/ui/` (use its `Log`, never `android.util.Log`), `LogBook.kt` in `apps/android/protocol/`, phone `Debug*.kt`, watch `WatchDebug.kt`; computer: `packages/bridge/src/log-file.ts`. The settings that go along, and what looks wrong in them: phone `SetupReport.kt`, watch `WatchSetup.kt`; computer: `npx opencoms info` in `packages/bridge/src/info.ts`. A new setting that can break something belongs there too. No message text, sound or keys in any of them |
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

The map lands in `graphify-out/`, which git ignores: it changes with every commit, so build it, don't commit it. For people, `pnpm code-map` makes `graphify-out/code-map.html`, a site to look around in ([docs/code-map](docs/code-map/README.md)). It reads some Kotlin files only partly and warns when it does; search those with grep as well, and trust the code over the map.

## Before you write code

- Look for it first: in this repo, then in Node, Kotlin or Android itself, then in a package we already use. A new package needs a reason in the pull request. In the bridge, save private files with `writeWhole` (`config.ts`) and run a tool with `run`, or `start` and `byLine` if it stays open (`adapters/spawn.ts`).
- Fix a bug where it starts. Look at every caller, then fix the shared code once.
- Write the least that works, but never save on checking what comes from outside, keeping people's data safe, security or accessibility.
- Code you move or merge keeps its error handling and its checks.
- Say in the pull request what you left out and what you couldn't check.

## Check your work

```bash
pnpm install && pnpm test                   # all TypeScript packages and characters
pnpm --filter opencoms test                 # one package: opencoms, @opencoms/relay, @opencoms/protocol, @opencoms/characters
pnpm --filter opencoms typecheck            # also @opencoms/relay, @opencoms/protocol
pnpm typecheck && pnpm lint                 # types and TypeScript style; pnpm lint:kotlin for Kotlin (needs Java)
(cd apps/android && ./gradlew :protocol:test :phone:testDebugUnitTest :wear:testDebugUnitTest)
```

Someone wants the app on their own iPhone or iPad? Follow "Build it and run it" in `apps/apple/README.md`; it is one command. No Mac? `apps/apple/README.md` has a Docker command for the Swift tests. Putting a build on a watch: [docs/INSTALL.md](docs/INSTALL.md). Is it a Galaxy watch with a round middle button (Watch 8 Classic, Ultra, Ultra 2)? Tell its owner about the unlock in "Developers: the watch's middle button" there (not tested on a real watch yet), say what it allows, and run it only after they say yes. No Android SDK? Say so in the pull request and let CI build the apps. To try a whole conversation without a device, use the two commands in CONTRIBUTING.md.

## Rules

- Protocol changes land first, alone, in their own pull request: SPEC.md, TypeScript, schema, fixtures, Kotlin and Swift together. Old versions must keep working, so only add types and optional fields.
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
