# Try OpenComs on an iPhone or iPad

You build the app yourself, on your Mac. Your own Claude can do nearly all of it. Plan about an hour, most of it waiting for Xcode to download.

**What works so far.** An outside tester built an earlier version with a free Apple account and ran it on an iPad Pro 11" (M5) and an iPhone 14 Pro, both on 27.2.1: pairing by scanning the code, and answers from Claude Code and Codex. Nobody has tried these on a real device yet: Allow and Deny, mobile data, the widgets, and the newest version. If something fails, it is most likely us, not you.

## You need

- A Mac with [Xcode](https://apps.apple.com/app/xcode/id497799835) 26 or newer, opened once. Which Xcode your macOS can run: [Apple's table](https://developer.apple.com/xcode/system-requirements).
- An iPhone or iPad with iOS 17 or newer, and its cable.
- An Apple account. A free one is enough: no paid membership, but the app stops opening after 7 days until you build it again. Your chats stay.
- [Node.js](https://nodejs.org) 22.18 or newer, and an AI signed in on this Mac, such as Claude Code.

## 1. Four things only you can do

1. In Xcode, open **Settings > Accounts**, press **+** and sign in with your Apple account.
2. Connect the iPhone or iPad with the cable, unlock it and tap **Trust**.
3. On it, turn on **Settings > Privacy & Security > Developer Mode** and let it restart. Not in the list? Open Xcode while the device is connected and look again.
4. Get the code:
   ```bash
   git clone -b claude/project-thread-wgjjcl https://github.com/tylerwarburton/sprite-core.git
   cd sprite-core
   ```

## 2. Build it

Start Claude Code in that folder and say:

> Read apps/apple/README.md. Build OpenComs and start it on the iPad connected to this Mac. Tell me when I have to do something myself.

Or do it yourself: `apps/apple/run.sh`. It builds the app and opens it on your device, or says what is missing. Two devices? Name one: `apps/apple/run.sh iPad`. The first time, your device asks you to trust yourself: **Settings > General > VPN & Device Management**, tap your account, **Trust**.

## 3. Connect it to your computer

1. In a terminal on the Mac: `npx opencoms`. It shows a code. Leave it running, and the Mac awake.
2. In the app, tap **Scan code**. No camera button on an older iPad? Point the Camera app at the code.
3. Pick an AI and write to it.

No AI in the list? Stop it with Ctrl+C, run `npx opencoms link claude` (your browser may open to sign in), then `npx opencoms` again. A code works once, for 10 minutes: type `qr` and press Enter for a new one.

**An iPhone and an iPad together?** Each needs its own `npx opencoms`, with its own settings folder. In a second terminal on the Mac: `OPENCOMS_HOME="$HOME/.opencoms-ipad" npx opencoms`, and scan that code with the second device. Always use the same folder for the same device.

## 4. What to try

- Write to an AI. Then something longer, with a list or some code in the answer.
- Tap the flag under an answer to report it. Say in the note that it is a test.
- Ask Claude to make a file on your computer. A request should appear in the app: try **Deny**, then **Allow**.
- Leave the app while an answer is being written, and come back.
- Turn Wi-Fi off and on.
- On an iPad: turn it, and put OpenComs beside another app.
- Hold an AI in the list and drag it to another place, or do it in **Settings > Agents**. Do the list and the widgets keep your order, also after you close the app?
- Add the widgets: hold a free spot on the Home Screen, tap **Edit > Add Widget**, look for OpenComs. Three kinds, and two of them also fit the Lock Screen. Do they show your AIs and the last message? They change only while the app is open.
- Close the app and open it again. Your chats should still be there.

Not in this version: voice, pictures and files, notifications (answers wait up to a day until you open the app), and the Apple Watch.

## 5. Tell us

[Open an issue](https://github.com/tylerwarburton/sprite-core/issues/new/choose): what you did, what happened, a screenshot, your device and its iOS version. The app's version is at the bottom of its settings. Build failed? Add the last lines of `apps/apple/build/log.txt`; they can show your name or Apple team, so look before you post.

**Never post the pairing code or the `opencoms://` link**, also not in a screenshot.
