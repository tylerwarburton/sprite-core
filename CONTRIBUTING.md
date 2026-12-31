# Contributing to OpenComs

Bug reports, fixes, new agents and test results from other phones and watches are all welcome.

OpenComs lives on the branch **`claude/project-thread-wgjjcl`** (odd name, but it is the real one: releases are built from it). `main` holds an older project. Start from that branch and send pull requests to it.

Something doesn't work? Turn on **Settings > Developer > Debug log** in the phone app, let it happen again, then tap **Send the log**. It makes one text file from phone and watch. `npx opencoms logs` prints the computer's part, and `npx opencoms info` how everything there is connected and what looks wrong. The settings of phone and watch go along in the file. Messages and keys are left out, but look through the file before you post it in public.

## Set up

You need Git, [Node.js](https://nodejs.org) 22.18 or newer, and pnpm 9.15 (`npm install -g pnpm@9.15.0`). On Windows, [docs/WINDOWS_SETUP.md](docs/WINDOWS_SETUP.md) goes step by step.

Fork the repo on GitHub, then:

```bash
git clone -b claude/project-thread-wgjjcl https://github.com/<you>/sprite-core.git
cd sprite-core
pnpm install
pnpm test        # about a minute, should all pass
```

Before you send something, also run `pnpm typecheck` and `pnpm lint`, and `pnpm lint:kotlin` if you changed Kotlin (it needs Java; `pnpm lint:kotlin --format` fixes what it can).

## Try it without a phone or watch

One terminal runs the bridge with a built-in agent that repeats what you say:

```bash
pnpm --filter opencoms dev --local --agent echo --no-browser
```

Copy the `opencoms://pair?...` link it prints. A second terminal plays the phone:

```bash
pnpm --filter opencoms dev simulate --agent echo "opencoms://pair?..."
```

Type a message and press Enter. Without `--agent echo` it talks to a real AI on this computer, on your plan. If you also use OpenComs on this computer, set `OPENCOMS_HOME` to another folder in both terminals first, so your real pairing stays untouched.

## Find your way in the code

The code map shows every file, what uses it, and the way a message takes. Install [Graphify](https://github.com/Graphify-Labs/graphify) once (`uv tool install graphifyy==0.9.133`, see [AGENTS.md](AGENTS.md#code-map-graphify) if you don't have uv), then:

```bash
pnpm code-map        # makes graphify-out/code-map.html; open it in a browser
```

## The Android apps

You need JDK 17 and the Android SDK (platform 36), which Android Studio installs. Open `apps/android`, or from that folder:

```bash
./gradlew :protocol:test :phone:testDebugUnitTest :wear:testDebugUnitTest
./gradlew :phone:assembleDebug :wear:assembleDebug
```

(`gradlew.bat` on Windows.) The screen tests draw the real screens without a device and save them in `phone/build/shots` and `wear/build/shots`. Putting your build on a phone or watch: [docs/INSTALL.md](docs/INSTALL.md). On a Galaxy watch with a round middle button, [one more command](docs/INSTALL.md#developers-the-watchs-middle-button) lets that button open OpenComs (not tested on a real watch yet).

A build of your own has a low version number, so Android refuses to install it over a downloaded one. Uninstall that first (this forgets the pairing).

## Send a pull request

1. Make a branch from `claude/project-thread-wgjjcl`. One change per pull request, kept small.
2. Add or update tests. Never skip a test to make it pass.
3. For anything on screen, add a before and after picture.
4. Say what you tested, and on which phone or watch if you used one.
5. Open it against `claude/project-thread-wgjjcl`. The checks then run by themselves, on Linux and Windows, and all have to pass. For your first pull request someone here may have to start them.

For something big, open an issue first so we agree on it before you build it. A change to the messages between phone, watch and computer always comes first, in its own pull request ([SPEC.md](SPEC.md), section 3).

Written with an AI? Fine, just check it yourself first. Point your agent at [AGENTS.md](AGENTS.md).

## Add an agent

Ideas are in the [README](README.md#ais-you-could-add). First check that the company lets other apps use its plan, and link the page that says so in your pull request. We only run the company's own, unmodified tool, signed in by the person; [docs/subscriptions.md](docs/subscriptions.md) has the rule and what we found so far.

1. **Protocol.** If people should link it from the phone, its id goes into the protocol first, in its own pull request.
2. **Computer.** If its tool speaks the [Agent Client Protocol](https://agentclientprotocol.com), it's one small block in `packages/bridge/src/adapters/acp-agents.ts`: copy Kimi Code's. Otherwise write an adapter next to it (interface in `types.ts`). List it in `index.ts`, and add how it is installed and signed in to `packages/bridge/src/accounts/`.
3. **Asking first.** Before it runs a command or changes a file, it must ask on the phone, and a "no" must stop it. Try this with the real tool: some never ask, or let the person's own settings skip it.
4. **Tests** with a fake version of the tool, like `packages/bridge/test/acp-agents.test.ts`.
5. **Phone.** Its entry in `Vendors.kt`, and its badge (["Adding an agent"](characters/README.md#adding-an-agent)).
6. **Docs.** Its row in `packages/bridge/README.md` and in `docs/subscriptions.md`, and take it off the README's list.

Say in the pull request whether you tried it with a real account. If you can't do the phone part, send the rest and say so.

## Test the apps

Install the newest build ([docs/INSTALL.md](docs/INSTALL.md)), use it, and [report what goes wrong](https://github.com/tylerwarburton/sprite-core/issues/new/choose). The version is at the top of each app. Reports are public: leave out private messages, keys and pairing links. For anything private, write to [contact@opencoms.app](mailto:contact@opencoms.app).

## Security problems

Never put a key, token or pairing link in an issue, a pull request or the code. If you find a hole, don't describe it in public: report it privately, see [SECURITY.md](SECURITY.md).

By contributing you agree that your work is released under the [MIT license](LICENSE).
