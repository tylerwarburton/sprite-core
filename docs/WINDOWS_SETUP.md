# Set up a Windows PC for OpenComs development

Follow this top to bottom on a fresh Windows 10/11 computer. It takes about
30 minutes, most of it downloads. Every command goes in **PowerShell**
(Start menu > type `PowerShell` > Enter) unless it says Git Bash.

When you finish you will have this layout (any folder works; the commands below use this one):

```
C:\Users\<you>\Desktop\AI\OpenComs\
  repos\sprite-core\   the code (branch claude/project-thread-wgjjcl)
  builds\              APKs you download or build
  notes\               your own notes, logs, screenshots
```

> Tip: after each `winget install`, close PowerShell and open a new one so
> the new command is found.

## 1. Install the tools

| Tool | Why you need it | Command |
|---|---|---|
| Git | get and push the code | `winget install --id Git.Git -e` |
| Node.js LTS (22.18 or newer) | relay, bridge, tests | `winget install --id OpenJS.NodeJS.LTS -e` |
| pnpm 9.15 | the repo's package manager | `npm install -g pnpm@9.15.0` |
| adb (platform-tools) | install apps on the phone and watch | `winget install --id Google.PlatformTools -e` |
| GitHub CLI (optional) | see PRs and CI from the terminal | `winget install --id GitHub.cli -e` |

Check them (each should print a version):

```powershell
git --version
node --version     # v22.18 or higher
pnpm --version     # 9.15.0
adb version
```

### Only if you want to build the Android apps yourself

You don't need this to test: CI builds fresh APKs on every push (see
step 4). To build locally, install a JDK 17 and Android Studio, then open
Android Studio once so it downloads the Android SDK (API 36):

```powershell
winget install --id EclipseAdoptium.Temurin.17.JDK -e
winget install --id Google.AndroidStudio -e
```

## 2. Sign in to Git and GitHub

```powershell
git config --global user.name "Your Name"
git config --global user.email "the email on your GitHub account"
gh auth login       # pick GitHub.com > HTTPS > Login with a web browser
```

No GitHub CLI? Git for Windows asks you to sign in through the browser the
first time you push. That's fine too.

## 3. Make the workspace and clone the repo

First make your own copy of the project: open
https://github.com/tylerwarburton/sprite-core/fork and click **Create fork**.

```powershell
$ws = "$env:USERPROFILE\Desktop\AI\OpenComs"
New-Item -ItemType Directory -Force "$ws\repos", "$ws\builds", "$ws\notes" | Out-Null
cd "$ws\repos"
git clone -b claude/project-thread-wgjjcl https://github.com/<you>/sprite-core.git   # your fork
cd sprite-core
pnpm install
pnpm test
```

They should all pass. If they do, the computer is ready for code work.

If PowerShell says that running scripts is disabled, type `pnpm.cmd` and
`npx.cmd` instead of `pnpm` and `npx`.

To get the latest changes later: `git pull` inside `repos\sprite-core`.

## 4. Get the latest APKs

Download the newest CI build into `builds\`, keeping the version in the
file names (e.g. `opencoms-phone-v0.1.90.apk`):

```powershell
$ws = "$env:USERPROFILE\Desktop\AI\OpenComs"
$rel = Invoke-RestMethod "https://api.github.com/repos/tylerwarburton/sprite-core/releases/tags/opencoms-dev"
$rel.assets | Where-Object { $_.name -like "opencoms-*-v*.apk" } | ForEach-Object {
  Invoke-WebRequest $_.browser_download_url -OutFile "$ws\builds\$($_.name)"
}
```

Every build also has its own permanent release, so an older version stays
downloadable: `https://github.com/tylerwarburton/sprite-core/releases/download/opencoms-v0.1.N/opencoms-phone-v0.1.N.apk`
(same for `opencoms-watch-v0.1.N.apk`; the newest 20 builds are kept).

## 5. Pair the phone and watch with adb (wireless)

The computer, phone and watch must be on the **same Wi-Fi**. Turn off any VPN
on the computer while pairing.

**Watch** (Galaxy Watch / Pixel Watch):

1. Settings > About watch > Software information > tap **Software version**
   5 times. Developer options appear.
2. Settings > Developer options > turn on **ADB debugging** and
   **Wireless debugging**.
3. Tap **Pair new device**. Note the IP:port and the 6-digit code.

**Phone** (Samsung; other brands have **Build number** under About phone too): Settings > About phone > Software information >
tap **Build number** 7 times. Then Settings > Developer options >
**Wireless debugging** > on > **Pair device with pairing code**.

**On the computer**, for each device:

```powershell
adb pair 192.168.1.42:37123 123456   # IP:port and code from the pairing screen
adb connect 192.168.1.42:41234       # IP:port on the main Wireless debugging screen (different port)
adb devices                          # the device should say "device"
```

Install the apps (`-s` picks the device when both are connected; use the
IP:port shown by `adb devices`):

```powershell
cd "$env:USERPROFILE\Desktop\AI\OpenComs\builds"
adb -s <phone-ip:port> install -r opencoms-phone-v0.1.N.apk   # the version you downloaded
adb -s <watch-ip:port> install -r opencoms-watch-v0.1.N.apk
```

Turn Wireless debugging off on both when you're done to save battery. The
pairing is remembered, so next time you only need `adb connect`.

Prefer a guided version for the watch? `scripts\install-opencoms.ps1` does
the download and adb steps with prompts.

## 6. Connect the computer's agents to the phone

```powershell
cd "$env:USERPROFILE\Desktop\AI\OpenComs\repos\sprite-core"
pnpm --filter opencoms build
node packages/bridge/dist/cli.js
```

It prints a QR code. Scan it with the phone camera (it opens OpenComs).
The bridge uses the project's hosted relay by default. Both sides dial out
to it, so there is nothing to open in Windows Firewall and no Cloudflare
account needed.

Without a clone, `npx.cmd opencoms` does the same thing (npm version 0.1.1 or
newer).

## 7. Relay deploys (only when you change the relay)

The hosted relay is already live. You only need this to deploy relay
changes yourself, and it uses **your** Cloudflare account, which
end users never need:

```powershell
cd "$env:USERPROFILE\Desktop\AI\OpenComs\repos\sprite-core\packages\relay"
npx.cmd wrangler login    # opens the browser, click Allow
pnpm worker:deploy
```

Details: [HOSTED_RELAY.md](HOSTED_RELAY.md).

## Working from two computers

- **Code:** each computer has its own clone. Before you start on one,
  `git pull`. Before you switch away, commit and `git push`. Never edit the same branch on both without pulling first.
- **adb:** each computer pairs with the phone and watch once (step 5). After
  that, `adb connect <ip:port>` is enough. The watch can only use one
  computer's adb at a time, so disconnect on one (`adb disconnect`) before
  connecting from the other. The watch's IP:port can change after a reboot.
- **Watch over USB:** Wear OS watch chargers carry power only, no data, so
  the watch always installs over Wi-Fi. The phone can use a USB cable
  instead (turn on **USB debugging**, plug in, accept the prompt, then
  `adb install -r opencoms-phone.apk`).
- **Bridge:** the phone app is paired with one computer at a time. Scanning
  the other computer's QR replaces the pairing, and scanning the first one's QR
  again switches it back. Each computer keeps its own settings in
  `%USERPROFILE%\.opencoms\`.

## Checklist

- [ ] `git`, `node`, `pnpm`, `adb` all print versions
- [ ] Repo cloned on `claude/project-thread-wgjjcl`, `pnpm test` passes
- [ ] Phone and watch show up in `adb devices` and have the latest APKs
- [ ] Bridge QR scanned, phone shows the computer's agents
