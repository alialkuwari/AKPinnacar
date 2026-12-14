<#
.SYNOPSIS
  Starts Pinnacar lab emulators (HU + Phone) for interactive live testing.

.NOTES
  Host is x86_64 — arm64 H9 APKs will not install. Use Play Store (x86/universal APKs).
  Uses ports 5560 (HU) and 5562 (Phone) so an existing emulator-5554 can keep running.
#>
param(
  [switch]$HuOnly,
  [switch]$PhoneOnly,
  [switch]$NoInstall
)

$ErrorActionPreference = 'Stop'
$Sdk = if ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { 'C:\Android' }
$env:ANDROID_SDK_ROOT = $Sdk
$env:ANDROID_HOME = $Sdk
$Emu = Join-Path $Sdk 'emulator\emulator.exe'
$Adb = Join-Path $Sdk 'platform-tools\adb.exe'
$Project = Split-Path (Split-Path $PSScriptRoot)
$ApkDir = Join-Path $Project 'app\build\outputs\apk\debug'
$Apk = Get-ChildItem -LiteralPath $ApkDir -Filter 'Pinnacar_HUT_*.apk' -ErrorAction SilentlyContinue |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1 -ExpandProperty FullName
if (-not $Apk) { $Apk = Join-Path $ApkDir 'app-debug.apk' }
$MapsApk = Join-Path $Project 'apks\GoogleMaps-x86_64.apk'
$HuSerial = 'emulator-5560'
$PhoneSerial = 'emulator-5562'

function Start-Avd([string]$Name, [int]$Port) {
  $serial = "emulator-$Port"
  $running = & $Adb devices | Select-String "^$([regex]::Escape($serial))\s+device"
  if ($running) {
    Write-Host "Already running: $serial ($Name)"
    return
  }
  Write-Host "Starting $Name on port $Port ..."
  Start-Process -FilePath $Emu -ArgumentList @(
    '-avd', $Name,
    '-port', "$Port",
    '-netdelay', 'none',
    '-netspeed', 'full',
    '-gpu', 'auto'
  ) -WindowStyle Normal
}

function Wait-Device([string]$Serial, [int]$TimeoutSec = 300) {
  $deadline = (Get-Date).AddSeconds($TimeoutSec)
  while ((Get-Date) -lt $deadline) {
    $line = & $Adb devices | Select-String "^$([regex]::Escape($Serial))\s+(device|offline)"
    if ($line -and $line.Line -match '\s+device$') {
      $boot = (& $Adb -s $Serial shell getprop sys.boot_completed 2>$null | Out-String).Trim()
      if ($boot -eq '1') {
        Write-Host "READY $Serial"
        return
      }
    } else {
      Write-Host "waiting for $Serial ..."
    }
    Start-Sleep -Seconds 5
  }
  throw "Timeout waiting for $Serial"
}

if (-not (Test-Path $Emu)) { throw "emulator not found: $Emu" }

if (-not $PhoneOnly) { Start-Avd 'Pinnacar_HUT' 5560 }
if (-not $HuOnly) { Start-Avd 'Pinnacar_Phone' 5562 }

if (-not $PhoneOnly) { Wait-Device $HuSerial }
if (-not $HuOnly) { Wait-Device $PhoneSerial }

# SubtleCrypto needs a secure context — use 127.0.0.1 via adb reverse (not 10.0.2.2)
if (-not $PhoneOnly) { & $Adb -s $HuSerial reverse tcp:8765 tcp:8765 | Out-Null }
if (-not $HuOnly) { & $Adb -s $PhoneSerial reverse tcp:8765 tcp:8765 | Out-Null }

if ($NoInstall) { return }

if (-not $PhoneOnly) {
  if ($Apk -and (Test-Path $Apk)) {
    Write-Host "Installing Pinnacar Server ($([IO.Path]::GetFileName($Apk)))..."
    & $Adb -s $HuSerial install -r $Apk
  } else {
    Write-Warning "Missing Pinnacar_HUT_*.apk — run: gradlew assembleDebug"
  }
  if (Test-Path $MapsApk) {
    Write-Host "Installing Google Maps (x86_64) on HU (skip if Play-preinstalled)..."
    & $Adb -s $HuSerial install -r $MapsApk 2>&1 | ForEach-Object {
      if ($_ -match 'UPDATE_INCOMPATIBLE|Success|Serving') { Write-Host $_ }
      else { Write-Host $_ }
    }
  }
  & $Adb -s $HuSerial shell pm grant com.pinnacar.app android.permission.POST_NOTIFICATIONS 2>$null
  & $Adb -s $HuSerial shell am start -n com.pinnacar.app/.PinActivity
}

if (-not $HuOnly) {
  $SendDir = Join-Path $Project 'send\build\outputs\apk\debug'
  $SendApk = Get-ChildItem -LiteralPath $SendDir -Filter 'Pinnacar_Phone_*.apk' -ErrorAction SilentlyContinue |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1 -ExpandProperty FullName
  if ($SendApk) {
    Write-Host "Installing Pinnacar Client ($([IO.Path]::GetFileName($SendApk)))..."
    & $Adb -s $PhoneSerial install -r $SendApk
  } else {
    Write-Warning "Missing Pinnacar_Phone_*.apk — run: gradlew assembleDebug"
  }
}

Write-Host @"

Lab up.
  HU (Pinnacar):  $HuSerial   AVD Pinnacar_HUT
  Phone (sender):  $PhoneSerial   AVD Pinnacar_Phone
  adb reverse:     tcp:8765 -> host (both AVDs)

Interactive live test:
  1. Host:  .\tools\lab\Start-SenderLab.ps1
  2. HU Settings -> Sender web page URL = http://127.0.0.1:8765/
  3. HU -> Show pairing QR  (or copy pairing URL)
  4. Phone Chrome -> open that pairing URL (must keep #t=&k=&s= intact)
  5. HU Play Store (sign in): install Yandex Navigator, Radarbot, Route Recorder
  6. Phone: paste a Maps link -> Send -> HU card -> tap targets

H9 arm64 APKs in apks\ will NOT install on these AVDs. Use Play Store builds for lab.
Host browser alternative: http://127.0.0.1:8765/ + paste the HU pairing #fragment.
"@
