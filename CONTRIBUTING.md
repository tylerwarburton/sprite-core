# Contributing to OpenComs

Bug reports, fixes, new agents and test results from other phones and watches are all welcome.

OpenComs lives on the branch **`claude/project-thread-wgjjcl`** (odd name, but it is the real one: releases are built from it). `main` holds an older project. Start from that branch and send pull requests to it.

## Set up

You need Git, [Node.js](https://nodejs.org) 22.18 or newer, and pnpm 9.15 (`npm install -g pnpm@9.15.0`). On Windows, [docs/WINDOWS_SETUP.md](docs/WINDOWS_SETUP.md) goes step by step.

Fork the repo on GitHub, then:

```bash
git clone -b claude/project-thread-wgjjcl https://github.com/<you>/sprite-core.git
cd sprite-core
pnpm install
pnpm test        # about a minute, should all pass
```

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

## The Android apps

You need JDK 17 and the Android SDK (platform 36), which Android Studio installs. Open `apps/android`, or from that folder:

```bash
./gradlew :protocol:test :phone:testDebugUnitTest :wear:testDebugUnitTest
./gradlew :phone:assembleDebug :wear:assembleDebug
```

(`gradlew.bat` on Windows.) The screen tests draw the real screens without a device and save them in `phone/build/shots` and `wear/build/shots`. Putting your build on a phone or watch: [docs/INSTALL.md](docs/INSTALL.md).

A build of your own has a low version number, so Android refuses to install it over a downloaded one. Uninstall that first (this forgets the pairing).

## Send a pull request

1. Make a branch from `claude/project-thread-wgjjcl`. One change per pull request, kept small.
2. Add or update tests. Never skip a test to make it pass.
3. For anything on screen, add a before and after picture.
4. Say what you tested, and on which phone or watch if you used one.
5. Open it against `claude/project-thread-wgjjcl`.

For something big, open an issue first so we agree on it before you build it. A change to the messages between phone, watch and computer always comes first, in its own pull request ([SPEC.md](SPEC.md), section 3).

Written with an AI? Fine, just check it yourself first. Point your agent at [AGENTS.md](AGENTS.md).

## Test the apps

Install the newest build ([docs/INSTALL.md](docs/INSTALL.md)), use it, and [report what goes wrong](https://github.com/tylerwarburton/sprite-core/issues/new/choose). The version is at the top of each app. Reports are public: leave out private messages, keys and pairing links.

## Security problems

Never put a key, token or pairing link in an issue, a pull request or the code. If you find a hole, don't describe it in public: open an issue that only says you found a security problem, and we'll arrange a private way to talk.

By contributing you agree that your work is released under the [MIT license](LICENSE).
