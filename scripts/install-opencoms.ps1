# OpenComs installer for Windows: puts the latest dev build on your Wear OS watch
# (and optionally your phone) over Wi-Fi with adb. Run in PowerShell:
#   powershell -ExecutionPolicy Bypass -File install-opencoms.ps1
$ErrorActionPreference = "Stop"
$root = Join-Path $env:USERPROFILE "opencoms"
New-Item -ItemType Directory -Force -Path $root | Out-Null
Set-Location $root

# 1. adb (Google platform-tools)
$adb = Join-Path $root "platform-tools\adb.exe"
if (-not (Test-Path $adb)) {
  Write-Host "Downloading Android platform-tools (adb)..."
  Invoke-WebRequest "https://dl.google.com/android/repository/platform-tools-latest-windows.zip" -OutFile "platform-tools.zip"
  Expand-Archive "platform-tools.zip" -DestinationPath $root -Force
}

# 2. Latest APKs from the rolling dev release, saved with their version in the name
$rel = Invoke-RestMethod "https://api.github.com/repos/tylerwarburton/sprite-core/releases/tags/opencoms-dev"
$watchApk = ($rel.assets | Where-Object { $_.name -like "opencoms-watch-v*.apk" } | Select-Object -First 1).name
$phoneApk = ($rel.assets | Where-Object { $_.name -like "opencoms-phone-v*.apk" } | Select-Object -First 1).name
$base = "https://github.com/tylerwarburton/sprite-core/releases/download/opencoms-dev"
Write-Host "Downloading $watchApk and $phoneApk..."
Invoke-WebRequest "$base/$watchApk" -OutFile $watchApk
Invoke-WebRequest "$base/$phoneApk" -OutFile $phoneApk

# 3. Watch over wireless debugging
Write-Host ""
Write-Host "On the WATCH: Settings > Developer options > Wireless debugging (on), then 'Pair new device'."
Write-Host "(No Developer options? Settings > About watch > Software information > tap 'Software version' 5 times.)"
$pairAddr = Read-Host "Pairing IP:port shown on the watch (e.g. 192.168.1.42:37123)"
$pairCode = Read-Host "Pairing code shown on the watch"
& $adb pair $pairAddr $pairCode
$connAddr = Read-Host "Now the IP:port on the main Wireless debugging screen (different port)"
& $adb connect $connAddr
& $adb -s $connAddr install -r $watchApk
Write-Host "Watch app installed."

# 4. Phone (optional; you can also just open the release page on the phone and tap the APK)
$doPhone = Read-Host "Install on the phone over Wi-Fi too? (y/N)"
if ($doPhone -eq "y") {
  Write-Host "On the PHONE: Settings > Developer options > Wireless debugging > Pair device with pairing code."
  $pAddr = Read-Host "Phone pairing IP:port"
  $pCode = Read-Host "Phone pairing code"
  & $adb pair $pAddr $pCode
  $pConn = Read-Host "Phone IP:port on the main Wireless debugging screen"
  & $adb connect $pConn
  & $adb -s $pConn install -r $phoneApk
  Write-Host "Phone app installed."
}
Write-Host "Done. Open OpenComs on the watch, hold the button, talk."
