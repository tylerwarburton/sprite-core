# apps/apple

OpenComs for iPhone and iPad: pair with your computer, pick an AI, write with it, and allow or deny what it wants to do. An Apple Watch app comes later.

**On real devices:** an earlier version was built, paired and answered by Claude Code and Codex on an iPad Pro 11" (M5) and an iPhone 14 Pro (27.2.1, free Apple account), also through a self-hosted relay over HTTPS. Not tried on one yet: Allow and Deny, mobile data, the widgets and the newest version. In the simulators the app pairs and talks to the real relay and computer program.

| | |
|---|---|
| `OpenComs/` | The screens (SwiftUI). A new file in this folder is part of the app by itself |
| `Widgets/` | The Home Screen and Lock Screen widgets. What they show is `Glance.swift` in the kit |
| `Notify/` | Writes on a notification who it is from and what they said. The work is `Notice.swift` in the kit |
| `Shared/` | What the app and the widgets both draw with |
| `OpenComsKit/` | Everything else: the messages, pairing and encryption (SPEC.md §3 and §6), the connection, the chats. `Companion.swift` is the core. Nothing but Apple's own frameworks |
| `OpenComs.xcodeproj` | The project. Its settings don't name anyone's team |
| `Config.xcconfig` | The team and the app ID, the only place for both |
| `run.sh` | Builds the app and starts it on a device |

## Build it and run it

Testing it for the first time? [docs/APPLE_TESTING.md](../../docs/APPLE_TESTING.md) is the page for people.

You need a Mac with Xcode 26 or newer. A free Apple account is enough.

```bash
apps/apple/run.sh              # on the iPhone or iPad connected to this Mac
apps/apple/run.sh simulator    # in the iPad simulator, without an Apple account
```

It finds the Apple team in Xcode's settings, writes it to `Local.xcconfig` (git ignores that file), builds, installs and opens the app. When something is missing, it stops and says what to do. Then run it again.

**For an AI doing this for someone.** Run it and read what it prints. The whole build log is `apps/apple/build/log.txt`. Only the person can do these, so ask them, one at a time:

1. Install Xcode, open it once, and sign in under **Xcode > Settings > Accounts**. Never ask for their Apple password.
2. Connect the device, unlock it, tap **Trust**.
3. On the device: **Settings > Privacy & Security > Developer Mode**. It restarts.
4. After the first install: **Settings > General > VPN & Device Management**, their account, **Trust**.

Several devices: `run.sh iPad`, `run.sh iPhone` or a part of the name picks one. One that was connected before can still show up over Wi-Fi. Several teams: `run.sh ABCDE12345` picks one, and it is remembered. Don't write a team into the project or into `Config.xcconfig`. The computer part is `npx opencoms`; it shows the code to scan. Don't put that code into a log or an issue.

**In Xcode instead:** open `OpenComs.xcodeproj`, choose your team under **Signing & Capabilities**, pick your device and press Run. That writes your team into the project file: don't commit it.

If a free account says that it has reached its limit of app IDs or apps on the device, remove another app you built yourself, or wait a week.

## Test it

On a Mac, without any Apple account:

```bash
swift test --package-path apps/apple/OpenComsKit
ci/apple-e2e.sh swift test --package-path apps/apple/OpenComsKit    # also talks to the real relay and computer program
```

Without a Mac, from the repository's folder with Docker:

```bash
docker run --rm -v "$PWD":/w -w /w/apps/apple/OpenComsKit swift:6.2-noble swift test --scratch-path /tmp/build
```

Linux can't build the screens, and its tests use the slower way to connect, because Swift has no WebSockets there.

`apps/apple/run.test.sh` tests `run.sh` with stand-ins for Apple's tools, also on Linux.

`ci/apple.sh` does everything on a Mac: these tests, also in an iPhone and an Apple Watch simulator, then the app itself in an iPhone and an iPad simulator, where it pairs, says something and waits for the answer.

## Talking and reading aloud

`Voice.swift` uses what comes with every device: `SFSpeechRecognizer` writes down what is said, `AVSpeechSynthesizer` reads answers aloud. No key, no account, no cost. Speech stays on the device where Apple has a model for its language; otherwise it goes to Apple. An answer to something that was said is read aloud by itself, any other with the speaker under it.

## Widgets

A widget only shows what the app wrote down while it was open (`Glance`): it must never ask the relay itself, because a message it fetched would be gone for the app. The two share a folder, an "app group". If Apple refuses that for a free account, `run.sh` builds without it and the widgets only open the app. `OPENCOMS_ENTITLEMENTS` in `Config.xcconfig` is the switch.

## Notifications

While the app is closed, the relay asks Apple to show "You have a new message.", the same for everyone. Before Apple shows it, `NotifyService` looks at the relay with the pairing it shares with the app in the Keychain, opens the message on the device and writes the agent's name and words instead. It only looks and never confirms a message, or that would be gone for the app. A request for an OK says only that there is one. Without a connection or a shared folder the words stay as they came.

The simulator can't show this whole way. The kit's tests cover everything but Apple's part.

## Rules for the apps

- **Anyone can build them for their own devices.** The Apple team and the app ID are set in one place and nowhere else.
- **They run without push.** A free Apple account can't sign an app that asks for remote notifications, so that part is optional and off unless the builder turns it on (`OPENCOMS_PUSH`). Everything else has to work.
- **They take only encrypted pairings** (`PairingLink.isEncrypted`).
- **They remember proof.** After the first message where `X1.proves` is true and `X1.open` succeeds, save that for the pairing, and from then on refuse what `X1.lacksProof` names. A new pairing starts over.
- A state or word this version doesn't know must not lose the message: received states are plain strings.
- On a real Apple Watch, WebSockets work only while audio is streaming or during a call. The simulator lets them through, so don't trust it: use plain HTTPS requests or go through the iPhone ([Apple's TN3135](https://developer.apple.com/documentation/technotes/tn3135-low-level-networking-on-watchos)).

Changes here don't build new Android versions (`ci/build.sh`).
