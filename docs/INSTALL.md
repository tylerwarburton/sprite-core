# Install OpenComs (dev build) on an Android phone + Wear OS watch

Downloads: https://github.com/tylerwarburton/sprite-core/releases/tag/opencoms-dev
(`opencoms-phone-v0.1.N.apk` and `opencoms-watch-v0.1.N.apk`, rebuilt on every push; N is the build number,
also shown at the top of each app). Older builds stay downloadable from their own release, `opencoms-v0.1.N`.
Scripts can use the fixed names `opencoms-phone.apk` / `opencoms-watch.apk` in the same release.

Both apps are signed with the same public dev key, so each new build installs over the last one.
Works with any Android 8+ phone and any Wear OS 3+ watch (Galaxy Watch 4 and newer, Pixel Watch, etc.).

## 1. Phone (2 minutes)
1. On the phone, open the release link above in Chrome and tap **opencoms-phone-v0.1.N.apk**.
2. When asked, allow Chrome to install unknown apps, then tap **Install**.
3. Open OpenComs. It should say "Watch found, but OpenComs isn't installed on it yet".

## 2. Watch, from any computer (5 minutes)
Android has no other way yet to put an app that isn't in the Play Store on a watch. You only do this once.

**On the watch**
1. **Settings > About watch > Software information**, tap **Software version** 5 times. Developer options appear.
2. Make sure it's on the same Wi-Fi as the computer (**Settings > Connections > Wi-Fi**).
3. **Settings > Developer options**: turn on **ADB debugging** and **Wireless debugging**. Tap **Pair new device** and note the IP:port and code.

The names differ a little on a Pixel Watch: the build number is under **Settings > System > About > Versions**.

### Windows
Easiest: download [`scripts/install-opencoms.ps1`](../scripts/install-opencoms.ps1), right-click > Run with PowerShell, and answer its prompts. It fetches adb and the APKs for you.

By hand:
1. Download https://dl.google.com/android/repository/platform-tools-latest-windows.zip and unzip it (e.g. to `C:\platform-tools`).
2. PowerShell in the platform-tools folder:
   ```powershell
   .\adb pair 192.168.1.42:37123 123456      # pairing IP:port and code from the watch
   .\adb connect 192.168.1.42:41234          # IP:port on the main Wireless debugging screen
   .\adb -s 192.168.1.42:41234 install -r C:\Users\you\Downloads\opencoms-watch-v0.1.N.apk
   ```
### Mac and Linux
1. Get adb. Mac with [Homebrew](https://brew.sh): `brew install --cask android-platform-tools`. Debian or Ubuntu: `sudo apt install adb`.
   Fedora: `sudo dnf install android-tools`. Without any of these, unzip Google's download for
   [Mac](https://dl.google.com/android/repository/platform-tools-latest-darwin.zip) or
   [Linux](https://dl.google.com/android/repository/platform-tools-latest-linux.zip) and type `./adb` in that folder instead of `adb`.
2. In a terminal:
   ```bash
   curl -fLo opencoms-watch.apk https://github.com/tylerwarburton/sprite-core/releases/download/opencoms-dev/opencoms-watch.apk
   adb pair 192.168.1.42:37123 123456      # pairing IP:port and code from the watch
   adb connect 192.168.1.42:41234          # IP:port on the main Wireless debugging screen
   adb -s 192.168.1.42:41234 install -r opencoms-watch.apk
   ```
   A Mac may ask whether your terminal may find devices on your network. Allow it, or adb can't reach the watch.

### Afterwards
- Turn Wireless debugging off to save battery.
- Two watches: do the same on each one, with its own IP:port. Both work with the same phone. Galaxy watches take
  turns on Bluetooth: Galaxy Wearable switches to the one you put on (**Settings > Auto switch**).
- From then on the watch updates itself: open OpenComs on it, go to the last page and tap **Update**. It downloads over Wi-Fi
  (over Bluetooth it takes minutes) and closes when it's done. The first time, allow OpenComs to install apps. If your watch has
  no switch for that (Samsung may open its general settings instead), run this once, with the watch connected as above: `adb shell appops set dev.opencoms REQUEST_INSTALL_PACKAGES allow`.

## 3. Use it
- Watch: **press and hold anywhere, talk, let go**.
- Phone: **tap the microphone and talk**. Without a speech service (**Settings > Voice > Speech to text**) phone and watch use the
  recognition that comes with them. The arrow sends it. The square stops and puts your words in the message field, so you can
  change them first.
- Watch: OpenComs stays open when your wrist turns away, until you leave it (home button or swipe it away). The answer
  to what you just asked is read out if you're still on that agent. Any other message buzzes three times first. What
  comes then is your choice in the phone app, under **Settings > Calls and messages**: it's read out if you look at the watch
  with that agent on screen, it's always read out, or it waits silently. Do Not Disturb on the watch wins. While messages wait, the
  first page shows the logo of everyone who left one: tap a logo to open and hear it. A message you read on the phone stops waiting
  on the watch, and the other way round.
- Watch: the side buttons can do things in OpenComs. Choose them in the phone app under **Settings > Devices**, on the watch's page, then **Buttons**.
  It shows only the buttons that work on your watch.
- Watch: to open OpenComs from the watch face, hold the face, edit it and put **Talk** in a free spot, or add the OpenComs tile. This works on every watch.
- For developers: on some Galaxy watches the middle button can open OpenComs from the watch face, [once you unlock it](#developers-the-watchs-middle-button).
- Interactive screens (off at first): switch them on for an agent on its page in the phone app. It may then answer with a page to fill in: turn
  the dial for a number or a time, tick off a list, pick one of a few, and your answer goes back to it. Without this such a page shows as text.
- A long job shows how far it is, if the agent keeps a plan, and **Stop** ends it. A question an agent asks by itself has its answers to tap
  on the watch; **Later** asks you again in about 10 minutes.
- Watch: drag along the edge, like turning a dial. Clockwise is louder on the left (7 to 11 o'clock) and the next agent on the right (1 to 5 o'clock), the other way is quieter and back. Turning the real dial or swiping also changes the agent.
- Recorder (experimental): switch it on in the phone app under **Settings > Recorder**, then open it from the menu next to your agents. Phone and watch each record by themselves, also
  with the screen off or another app open. On the watch it's the last page before settings: it has buttons for
  highlight, pause and stop. The screen dims after a moment, and the first touch brings them back. ElevenLabs (your key, billed to your account) turns recordings into text. Android keeps a phone from hearing its own calls:
  put the call on speaker and record it with the watch.
  Tap a speaker to say who it is, and choose **Two people?** there when one voice was really two. **Rename** gives the recording a name. In the text,
  tap a name to move only that line, or hold a line to fix its words or highlight it. **Location** notes where you record, if you switch it on: the exact place or only the general area. **Share** gives the text, the sound, or a data
  file with who said what, when and where, for a CRM or an AI. Recordings stay on this phone: uninstalling the app deletes them,
  so use **Save all to a file** first, and **Load** to bring them back.
- Tap a character's face for quick prompts (handy in noisy rooms).
- Phone: **Agents & keys** lets you add an OpenRouter key (real answers today) or pair your computer.

## 4. Connect your computer's agents (optional)
The computer needs [Node.js](https://nodejs.org/en/download) 22 or newer. Check with `node --version`.
On the computer, run `npx.cmd opencoms` (Windows) or `npx opencoms` (Mac or Linux) and scan the QR it prints with the phone app. Link your agents in the app.
From a clone instead: `pnpm install && pnpm --filter opencoms build && node packages/bridge/dist/cli.js`.

## Developers: the watch's middle button
**Not tested on a real watch yet.** One press on the watch face opens OpenComs, two presses open Samsung's workouts, and you can choose
something else in the phone app. Samsung keeps this button from apps, so the watch needs one unlock over adb. Everything about it is in the phone app under
**Settings > Developer > Watch's middle button**, which only shows for a watch that has the button.

- **Which watches:** Galaxy watches with a round button in the middle: Watch 8 Classic, Watch Ultra and Ultra 2. `adb shell getprop ro.product.model`
  starts with `SM-L50`, `SM-L70` or `SM-L71`. It does nothing on other watches. The Google Play version doesn't have it.
- **What it allows:** OpenComs may change protected settings on the watch and open over other apps. It only changes the one setting for this button.
  Android can't limit the permission to that one, so **the watch's owner decides**. An AI agent asks them first, says what it allows, and waits for a yes.

With the watch connected as in step 2 and OpenComs installed on it (more than one device connected? Put `-s <watch-ip:port>` after `adb`):

1. Write down what the button does now: `adb shell settings get global setting_action_button_press`
2. Unlock it:
   ```
   adb shell "pm grant dev.opencoms android.permission.WRITE_SECURE_SETTINGS; appops set dev.opencoms SYSTEM_ALERT_WINDOW allow"
   ```
3. Check it. The first should say `granted=true`, the second `allow`:
   ```
   adb shell "dumpsys package dev.opencoms | grep WRITE_SECURE_SETTINGS"
   adb shell appops get dev.opencoms SYSTEM_ALERT_WINDOW
   ```
4. Open OpenComs on the watch once and go back to the watch face. Press the button once, then twice. If something else happens, `adb logcat -d -s OpenComsButtons` shows what OpenComs saw.

It stays on through updates and restarts. After uninstalling and installing again, run it again.

**Undo it**, always before you uninstall OpenComs, or the button points at an app that's gone. If step 1 showed something else than Samsung's
workouts (`com.samsung.android.wear.shealth/…`), put that in instead:
```
adb shell "settings put global setting_action_button_press com.samsung.android.wear.shealth/com.samsung.android.wear.shealth.service.ActionButtonService; pm revoke dev.opencoms android.permission.WRITE_SECURE_SETTINGS; appops set dev.opencoms SYSTEM_ALERT_WINDOW default"
```

## Troubleshooting
- PowerShell says "running scripts is disabled on this system": type `npx.cmd` instead of `npx`.
- The agents stop answering when you walk away from a laptop: it went to sleep. In the phone app, **Settings > Devices > your computer >
  Keep it awake** helps while it's plugged in and open (Windows and Mac).
- "No watch connected": pair the watch in Galaxy Wearable / Pixel Watch app first.
- The watch says "OpenComs needs the app on your phone", and it's there: open OpenComs on the phone once.
- No voice: install or enable a text-to-speech engine (Settings > General > Text-to-speech) on the watch.
