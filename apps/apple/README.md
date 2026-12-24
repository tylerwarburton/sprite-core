# apps/apple

The start of OpenComs for iPhone and Apple Watch. There is no app to install yet, only the part both will share:

`OpenComsKit` is the Swift copy of the protocol (SPEC.md §3 and §6): the messages, pairing and the encryption. It does what `apps/android/protocol` does in Kotlin, and is tested with the same examples from `packages/protocol/fixtures`. It uses nothing but Apple's own frameworks.

## Test it

On a Mac with Xcode 26 or newer, without any Apple account:

```bash
cd apps/apple/OpenComsKit && swift test
```

Without a Mac, from the repository's folder with Docker:

```bash
docker run --rm -v "$PWD":/w -w /w/apps/apple/OpenComsKit swift:6.2-noble swift test --scratch-path /tmp/build
```

`ci/apple.sh` runs the tests on a Mac, an iPhone simulator and an Apple Watch simulator.

## Rules for the apps

- **Anyone can build them for their own devices.** The Apple team and the app ID are set in one file and nowhere else, so a stranger changes two lines.
- **They run without push.** A free Apple account can't sign an app that asks for remote notifications, so that part is optional and off unless the builder turns it on. Everything else has to work.
- **They take only encrypted pairings** (`PairingLink.isEncrypted`).
- A state or word this version doesn't know must not lose the message: received states are plain strings.
- On a real Apple Watch, WebSockets work only while audio is streaming or during a call. The simulator lets them through, so don't trust it: use plain HTTPS requests or go through the iPhone ([Apple's TN3135](https://developer.apple.com/documentation/technotes/tn3135-low-level-networking-on-watchos)).

Changes here don't build new Android versions (`ci/build.sh`).
