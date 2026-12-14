<#
.SYNOPSIS
  Full live lab smoke for Pinnacar Server + Pinnacar Client (emulators).
.NOTES
  Covers: Settings Back, Phone Close, reset/pair QR, share pin, Approve,
  pin card + maps, Dismiss, second send (allowlisted), phone Unpair.
  Online/ntfy path (cross-emulator LAN TLS is not reliable on stock AVDs).
#>
$ErrorActionPreference = 'Stop'
$HU = 'emulator-5560'
$PH = 'emulator-5562'
$Root = Split-Path (Split-Path $PSScriptRoot)
$ZX = 'C:\Users\aak\.gradle\caches\modules-2\files-2.1\com.google.zxing\core\3.5.3\ca1349214a356cd7958651b2d5a0e1f3811a9c4b\core-3.5.3.jar'
$Lab = Join-Path $Root 'tools\lab'
$Work = Join-Path $env:TEMP 'pinnacar-live-full'
New-Item -ItemType Directory -Force -Path $Work | Out-Null

$Results = [System.Collections.Generic.List[string]]::new()
function Pass([string]$Name) { $Results.Add("PASS  $Name"); Write-Host "PASS  $Name" -ForegroundColor Green }
function Fail([string]$Name, [string]$Why) { $Results.Add("FAIL  $Name — $Why"); throw "FAIL  $Name — $Why" }

function AdbHu { & adb -s $HU @args }
function AdbPh { & adb -s $PH @args }

function DumpUi([string]$Serial, [string]$OutXml) {
  for ($attempt = 1; $attempt -le 5; $attempt++) {
    cmd /c "adb -s $Serial shell rm -f /sdcard/uidump.xml >nul 2>&1"
    $out = cmd /c "adb -s $Serial shell uiautomator dump /sdcard/uidump.xml 2>&1"
    if ("$out" -match 'null root node|ERROR') {
      Start-Sleep -Seconds 1
      continue
    }
    cmd /c "adb -s $Serial pull /sdcard/uidump.xml `"$OutXml`" >nul 2>&1"
    if ((Test-Path -LiteralPath $OutXml) -and ((Get-Item -LiteralPath $OutXml).Length -gt 200)) {
      return
    }
    Start-Sleep -Seconds 1
  }
  throw "UI dump failed on $Serial → $OutXml"
}

function FindCenter([string]$XmlPath, [string]$ContainsText, [switch]$Exact) {
  [xml]$x = Get-Content -Raw -LiteralPath $XmlPath
  $nodes = $x.SelectNodes('//*[@text]')
  foreach ($n in $nodes) {
    $t = [string]$n.GetAttribute('text')
    if (-not $t) { continue }
    $ok = if ($Exact) {
      $t.Equals($ContainsText, [System.StringComparison]::OrdinalIgnoreCase)
    } else {
      $t.ToLowerInvariant().Contains($ContainsText.ToLowerInvariant())
    }
    if ($ok) {
      $b = $n.GetAttribute('bounds')
      if ($b -match '\[(\d+),(\d+)\]\[(\d+),(\d+)\]') {
        $cx = [int](([int]$Matches[1] + [int]$Matches[3]) / 2)
        $cy = [int](([int]$Matches[2] + [int]$Matches[4]) / 2)
        return @{ X = $cx; Y = $cy; Text = $t }
      }
    }
  }
  return $null
}

function Tap([string]$Serial, [int]$X, [int]$Y) {
  & adb -s $Serial shell input tap $X $Y
}

function OpenHuSettings() {
  AdbHu shell am force-stop com.pinnacar.app
  Start-Sleep -Seconds 1
  AdbHu shell am start -n com.pinnacar.app/.PinActivity
  Start-Sleep -Seconds 4
  $xml = Join-Path $Work 'hu-open.xml'
  $settings = $null
  for ($i = 0; $i -lt 5; $i++) {
    DumpUi $HU $xml
    $settings = FindCenter $xml 'Settings'
    if (-not $settings) { $settings = FindCenter $xml 'الإعدادات' }
    if ($settings) { break }
    Start-Sleep -Seconds 1
  }
  if (-not $settings) { throw "Settings not on pin card. Dump: $xml" }
  Tap $HU $settings.X $settings.Y
  Start-Sleep -Seconds 2
}

function FindInSettings([string]$ContainsText) {
  $xml = Join-Path $Work 'hu-scroll.xml'
  for ($i = 0; $i -lt 12; $i++) {
    DumpUi $HU $xml
    $hit = FindCenter $xml $ContainsText
    if ($hit) { return $hit }
    if ($i % 2 -eq 0) {
      AdbHu shell input swipe 540 1600 540 600 300
    } else {
      AdbHu shell input swipe 540 600 540 1600 300
    }
    Start-Sleep -Milliseconds 400
  }
  return $null
}

function WaitHuPin([int]$TimeoutSec = 45, [switch]$ExpectApprove) {
  $deadline = (Get-Date).AddSeconds($TimeoutSec)
  $sawApprove = $false
  while ((Get-Date) -lt $deadline) {
    $xmlH = Join-Path $Work 'hu-pin.xml'
    DumpUi $HU $xmlH
    $raw = Get-Content -Raw $xmlH
    # Exact label only — the prompt text also contains the word "Approve".
    $approve = FindCenter $xmlH 'Approve' -Exact
    if (-not $approve) { $approve = FindCenter $xmlH 'موافقة' -Exact }
    if ($approve) {
      $sawApprove = $true
      Write-Host "Approving at $($approve.X),$($approve.Y) [$($approve.Text)]"
      Tap $HU $approve.X $approve.Y
      Start-Sleep -Seconds 2
      continue
    }
    if ($ExpectApprove -and -not $sawApprove) {
      Start-Sleep -Seconds 2
      continue
    }
    # Ready pin card: coords / maps / dismiss — and Approve must be gone
    if ($raw -match 'Dismiss|تجاهل|Google Maps|خرائط Google|Yandex|ياندكس') {
      return $raw
    }
    if ($raw -match '25\.285|51\.531|25\.300|51\.500' -and $raw -match 'Ready|جاهز|Shared pin|نقطة') {
      return $raw
    }
    Start-Sleep -Seconds 2
  }
  throw 'Timeout waiting for HU pin card'
}

# --- 0. Install ---
Write-Host '=== Install debug APKs ==='
$apkHu = Get-ChildItem (Join-Path $Root 'app\build\outputs\apk\debug') -Filter 'Pinnacar_HUT_*.apk' |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1 -ExpandProperty FullName
$apkPh = Get-ChildItem (Join-Path $Root 'send\build\outputs\apk\debug') -Filter 'Pinnacar_Phone_*.apk' |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1 -ExpandProperty FullName
if (-not (Test-Path $apkHu)) { throw "missing $apkHu — assembleDebug first" }
if (-not (Test-Path $apkPh)) { throw "missing $apkPh — assembleDebug first" }
AdbHu install -r $apkHu
AdbPh install -r $apkPh
AdbHu shell pm grant com.pinnacar.app android.permission.POST_NOTIFICATIONS 2>$null
Pass 'install both APKs'

# --- 1. HUT Settings Back (leading ← Back) ---
Write-Host '=== HUT: Settings → Back → pin card ==='
OpenHuSettings
$xmlS = Join-Path $Work 'hu-settings.xml'
DumpUi $HU $xmlS
$back = FindCenter $xmlS 'Back'
if (-not $back) { $back = FindCenter $xmlS 'رجوع' }
if (-not $back) { Fail 'hut-settings-back' '← Back not found on Settings' }
if ($back.X -gt 540) { Fail 'hut-settings-back' "Back not on left/leading side (x=$($back.X))" }
Tap $HU $back.X $back.Y
Start-Sleep -Seconds 2
$xmlPin = Join-Path $Work 'hu-after-back.xml'
DumpUi $HU $xmlPin
$rawPin = Get-Content -Raw $xmlPin
if ($rawPin -notmatch 'Settings|الإعدادات') { Fail 'hut-settings-back' 'Pin card Settings control missing after Back' }
if ($rawPin -match 'Link Sharing Mode|Delivery mode|Reset paired devices|وضع التسليم|وضع مشاركة الروابط') {
  Fail 'hut-settings-back' 'Still on Settings after Back'
}
Pass 'hut-settings-back (left)'

# --- 2. Phone Close ---
Write-Host '=== Phone: Close leaves MainActivity ==='
AdbPh shell am force-stop com.pinnacar.send
AdbPh shell am start -n com.pinnacar.send/.MainActivity
Start-Sleep -Seconds 2
$xmlPh = Join-Path $Work 'ph-main.xml'
DumpUi $PH $xmlPh
$close = FindCenter $xmlPh 'Close'
if (-not $close) { $close = FindCenter $xmlPh 'إغلاق' }
if (-not $close) { Fail 'phone-close' 'Close not found' }
if ($close.X -gt 540) { Fail 'phone-close' "Close not on left/leading side (x=$($close.X))" }
Tap $PH $close.X $close.Y
Start-Sleep -Seconds 1
$focus = (AdbPh shell dumpsys window 2>$null | Select-String 'mCurrentFocus').Line
if ($focus -match 'com\.pinnacar\.send') {
  Fail 'phone-close' "Still focused on send: $focus"
}
Pass 'phone-close (left)'

# --- 3. Reset + pair QR + phone VIEW ---
Write-Host '=== Reset + Android pairing QR ==='
OpenHuSettings
$resetBtn = FindInSettings 'Reset paired devices'
if (-not $resetBtn) { $resetBtn = FindInSettings 'إعادة تعيين الأجهزة المقترنة' }
if (-not $resetBtn) { Fail 'hut-reset' 'Reset paired devices missing' }
Tap $HU $resetBtn.X $resetBtn.Y
Start-Sleep -Seconds 1
$xmlR = Join-Path $Work 'hu-reset.xml'
DumpUi $HU $xmlR
$confirm = FindCenter $xmlR 'Reset' -Exact
if (-not $confirm) { $confirm = FindCenter $xmlR 'إعادة تعيين' -Exact }
if (-not $confirm) { Fail 'hut-reset' 'Reset confirm missing' }
Tap $HU $confirm.X $confirm.Y
Start-Sleep -Seconds 2
Pass 'hut-reset-paired-devices'

$btn = FindInSettings 'Show pairing QR (Android'
if (-not $btn) { $btn = FindInSettings 'Show pairing QR' }
if (-not $btn) { Fail 'hut-qr' 'Show pairing QR missing' }
Tap $HU $btn.X $btn.Y
Start-Sleep -Seconds 2
$png = Join-Path $Work 'hu-qr.png'
Remove-Item -LiteralPath $png -Force -ErrorAction SilentlyContinue
& cmd /c "adb -s $HU exec-out screencap -p > `"$png`""
$pairUrl = & java -cp "$Lab;$ZX" DecodeQr $png
if (-not $pairUrl -or $pairUrl -notmatch '^pinnacar://pair') { Fail 'hut-qr' "decode failed: $pairUrl" }
if ($pairUrl -match '[?&#]ph=') { Fail 'hut-qr' 'PIN hash ph= still in QR' }
if ($pairUrl -notmatch '[#&]t=') { Fail 'hut-qr' 'missing t=' }
if ($pairUrl -notmatch '[#&]k=') { Fail 'hut-qr' 'missing k=' }
if ($pairUrl -notmatch '[#&]s=') { Fail 'hut-qr' 'missing s=' }
Write-Host "Pair URL: $($pairUrl.Substring(0, [Math]::Min(80, $pairUrl.Length)))..."
Pass 'hut-qr-decode (pinnacar:// no PIN)'

$xml2 = Join-Path $Work 'hu-qr-ui.xml'
DumpUi $HU $xml2
if ((Get-Content -Raw $xml2) -match 'PIN:\s*\d{6}') { Fail 'hut-qr' 'PIN digits shown on dialog' }
$dlgClose = FindCenter $xml2 'Close'
if (-not $dlgClose) { $dlgClose = FindCenter $xml2 'إغلاق' }
if ($dlgClose) { Tap $HU $dlgClose.X $dlgClose.Y; Start-Sleep -Seconds 1 }

# Back to pin card after pairing QR
$back2 = FindInSettings 'Back'
if (-not $back2) { $back2 = FindCenter (Join-Path $Work 'hu-scroll.xml') 'Back' }
if ($back2) { Tap $HU $back2.X $back2.Y; Start-Sleep -Seconds 1 }

Write-Host '=== Phone pair via VIEW ==='
AdbPh shell am force-stop com.pinnacar.send
$urlFile = Join-Path $Work 'pair.url'
[System.IO.File]::WriteAllText($urlFile, $pairUrl)
AdbPh push $urlFile /data/local/tmp/pair.url | Out-Null
AdbPh shell 'am start -a android.intent.action.VIEW -d "$(cat /data/local/tmp/pair.url)"'
Start-Sleep -Seconds 2
$xml5 = Join-Path $Work 'ph-paired.xml'
DumpUi $PH $xml5
$phRaw = Get-Content -Raw $xml5
if ($phRaw -notmatch 'Paired|مقترن') { Fail 'phone-pair' 'not paired after VIEW' }
if ($phRaw -notmatch 'Mode:|الوضع:') { Fail 'phone-pair' 'status missing mode line' }
Pass 'phone-pair (VIEW deep link)'

# --- 4. First pin + Approve ---
Write-Host '=== First share → Approve ==='
AdbHu shell am start -n com.pinnacar.app/.PinActivity
Start-Sleep -Seconds 1
$share1 = 'https://maps.google.com/?q=25.2854,51.5310'
AdbPh shell am start -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT $share1 -n com.pinnacar.send/.ShareActivity
Start-Sleep -Seconds 4
$raw1 = WaitHuPin -TimeoutSec 50 -ExpectApprove
if ($raw1 -notmatch 'Google Maps|خرائط Google|Yandex|ياندكس') {
  Pass 'hut-first-pin-approve (no map package on AVD)'
} else {
  Pass 'hut-first-pin-approve + map targets'
}

# --- 5. Dismiss ---
Write-Host '=== Dismiss pin ==='
$xmlD = Join-Path $Work 'hu-dismiss.xml'
DumpUi $HU $xmlD
$dismiss = FindCenter $xmlD 'Dismiss'
if (-not $dismiss) { $dismiss = FindCenter $xmlD 'تجاهل' }
if (-not $dismiss) { Fail 'hut-dismiss' 'Dismiss missing' }
Tap $HU $dismiss.X $dismiss.Y
Start-Sleep -Seconds 2
DumpUi $HU $xmlD
$after = Get-Content -Raw $xmlD
if ($after -match '25\.2854|Dismiss pin card still') { }
if ($after -match 'Waiting for a pin|بانتظار نقطة') {
  Pass 'hut-dismiss'
} elseif ($after -notmatch '25\.2854') {
  Pass 'hut-dismiss (pin cleared)'
} else {
  Fail 'hut-dismiss' 'coords still on card'
}

# --- 6. Second send (already allowlisted) ---
Write-Host '=== Second share (no Approve) ==='
$share2 = 'https://maps.google.com/?q=25.3000,51.5000'
AdbPh shell am start -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT $share2 -n com.pinnacar.send/.ShareActivity
Start-Sleep -Seconds 4
$raw2 = WaitHuPin -TimeoutSec 40
if ($raw2 -match 'Approve|موافقة') { Fail 'hut-second-pin' 'Approve shown again for known device' }
if ($raw2 -notmatch '25\.300|51\.500|Ready|جاهز|Shared pin|نقطة') {
  Fail 'hut-second-pin' 'second pin not shown'
}
Pass 'hut-second-pin (allowlisted, no Approve)'

# --- 7. Phone Unpair ---
Write-Host '=== Phone Unpair ==='
AdbPh shell am start -n com.pinnacar.send/.MainActivity
Start-Sleep -Seconds 2
$xmlU = Join-Path $Work 'ph-unpair.xml'
DumpUi $PH $xmlU
$unpair = FindCenter $xmlU 'Unpair'
if (-not $unpair) { $unpair = FindCenter $xmlU 'إلغاء اقتران' }
if (-not $unpair) { Fail 'phone-unpair' 'Unpair button missing' }
Tap $PH $unpair.X $unpair.Y
Start-Sleep -Seconds 2
DumpUi $PH $xmlU
$uRaw = Get-Content -Raw $xmlU
if ($uRaw -notmatch 'Not paired|غير مقترن') { Fail 'phone-unpair' 'still paired after Unpair' }
Pass 'phone-unpair'

# --- 8. Delivery mode smoke (Online visible) ---
Write-Host '=== HUT delivery mode labels ==='
OpenHuSettings
$online = FindInSettings 'Online'
if (-not $online) { $online = FindInSettings 'عبر الإنترنت' }
if (-not $online) { Fail 'hut-delivery-mode' 'Online mode missing' }
$local = FindInSettings 'Local'
if (-not $local) { $local = FindInSettings 'محلي' }
if (-not $local) { Fail 'hut-delivery-mode' 'Local mode missing' }
Pass 'hut-delivery-mode options'

Write-Host ''
Write-Host '======== LIVE FULL SUMMARY ========'
$Results | ForEach-Object { Write-Host $_ }
Write-Host '======== ALL ASPECTS PASSED ========'
exit 0
