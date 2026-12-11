<#
.SYNOPSIS
  Live emulator smoke: pair Send→HU with PIN, send a pin, approve device.
#>
$ErrorActionPreference = 'Stop'
$HU = 'emulator-5560'
$PH = 'emulator-5562'
$Root = Split-Path (Split-Path $PSScriptRoot)
$ZX = 'C:\Users\aak\.gradle\caches\modules-2\files-2.1\com.google.zxing\core\3.5.3\ca1349214a356cd7958651b2d5a0e1f3811a9c4b\core-3.5.3.jar'
$Lab = Join-Path $Root 'tools\lab'
$Work = Join-Path $env:TEMP 'pinrouter-live'
New-Item -ItemType Directory -Force -Path $Work | Out-Null

function AdbHu { & adb -s $HU @args }
function AdbPh { & adb -s $PH @args }

function DumpUi([string]$Serial, [string]$OutXml) {
  & adb -s $Serial shell uiautomator dump /sdcard/uidump.xml | Out-Null
  & adb -s $Serial pull /sdcard/uidump.xml $OutXml | Out-Null
}

function FindCenter([string]$XmlPath, [string]$ContainsText) {
  [xml]$x = Get-Content -Raw -LiteralPath $XmlPath
  $nodes = $x.SelectNodes('//*[@text]')
  foreach ($n in $nodes) {
    $t = [string]$n.GetAttribute('text')
    if ($t -and $t.ToLowerInvariant().Contains($ContainsText.ToLowerInvariant())) {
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

Write-Host '=== Grant notifications (HU) ==='
AdbHu shell pm grant com.pinrouter.app android.permission.POST_NOTIFICATIONS 2>$null

Write-Host '=== Launch PinActivity → Settings on HU ==='
AdbHu shell am force-stop com.pinrouter.app
AdbHu shell am start -n com.pinrouter.app/.PinActivity
Start-Sleep -Seconds 3

$xml0 = Join-Path $Work 'hu0.xml'
DumpUi $HU $xml0
$settings = FindCenter $xml0 'Settings'
if (-not $settings) { $settings = FindCenter $xml0 'الإعدادات' }
if (-not $settings) { throw "Could not find Settings. Dump: $xml0" }
Write-Host "Tap Settings at $($settings.X),$($settings.Y)"
Tap $HU $settings.X $settings.Y
Start-Sleep -Seconds 2

$xml1 = Join-Path $Work 'hu1.xml'
DumpUi $HU $xml1
$btn = FindCenter $xml1 'Show pairing QR'
if (-not $btn) { $btn = FindCenter $xml1 'عرض رمز الاقتران' }
if (-not $btn) { throw "Could not find Show pairing QR button. Dump: $xml1" }
Write-Host "Tap QR button at $($btn.X),$($btn.Y) [$($btn.Text)]"
Tap $HU $btn.X $btn.Y
Start-Sleep -Seconds 2

Write-Host '=== Capture QR + read PIN ==='
$png = Join-Path $Work 'hu-qr.png'
AdbHu exec-out screencap -p > $png
# PowerShell redirect can corrupt PNG; use cmd
Remove-Item -LiteralPath $png -Force -ErrorAction SilentlyContinue
& cmd /c "adb -s $HU exec-out screencap -p > `"$png`""
$pairUrl = & java -cp "$Lab;$ZX" DecodeQr $png
if (-not $pairUrl -or $pairUrl -notmatch '^pinrouter://pair') {
  throw "QR decode failed: $pairUrl"
}
Write-Host "Pair URL length: $($pairUrl.Length)"

$xml2 = Join-Path $Work 'hu2.xml'
DumpUi $HU $xml2
$pinNode = FindCenter $xml2 'PIN:'
if (-not $pinNode) { $pinNode = FindCenter $xml2 'رمز PIN:' }
if (-not $pinNode) { throw "PIN text not found on HU" }
if ($pinNode.Text -notmatch '(\d{6})') { throw "PIN digits not found in '$($pinNode.Text)'" }
$pin = $Matches[1]
Write-Host "PIN: $pin"

# Dismiss dialog (Close)
$close = FindCenter $xml2 'Close'
if (-not $close) { $close = FindCenter $xml2 'إغلاق' }
if ($close) { Tap $HU $close.X $close.Y; Start-Sleep -Seconds 1 }

Write-Host '=== Pair on phone (VIEW + PIN) ==='
AdbPh shell am force-stop com.pinrouter.send
# Persist URL on device so '#' / '&' survive the shell
$urlFile = Join-Path $Work 'pair.url'
[System.IO.File]::WriteAllText($urlFile, $pairUrl)
AdbPh push $urlFile /data/local/tmp/pair.url | Out-Null
AdbPh shell 'am start -a android.intent.action.VIEW -d "$(cat /data/local/tmp/pair.url)"'
Start-Sleep -Seconds 2

$xml3 = Join-Path $Work 'ph1.xml'
DumpUi $PH $xml3
# Focus PIN field: tap hint or title area roughly center if needed
$pinField = FindCenter $xml3 '6-digit'
if (-not $pinField) { $pinField = FindCenter $xml3 '6 أرقام' }
if (-not $pinField) { $pinField = FindCenter $xml3 'Enter car PIN' }
if (-not $pinField) { $pinField = FindCenter $xml3 'أدخل رمز' }
if ($pinField) {
  Tap $PH $pinField.X ($pinField.Y + 80)
  Start-Sleep -Milliseconds 400
}
AdbPh shell input text $pin
Start-Sleep -Milliseconds 400

$xml4 = Join-Path $Work 'ph2.xml'
DumpUi $PH $xml4
$pairBtn = FindCenter $xml4 'Pair'
if (-not $pairBtn) { $pairBtn = FindCenter $xml4 'اقتران' }
if (-not $pairBtn) { throw "Pair button not found" }
Tap $PH $pairBtn.X $pairBtn.Y
Start-Sleep -Seconds 2

$xml5 = Join-Path $Work 'ph3.xml'
DumpUi $PH $xml5
$paired = (Get-Content -Raw $xml5) -match 'Paired|مقترن'
if (-not $paired) {
  Write-Host (Get-Content -Raw $xml5).Substring(0, [Math]::Min(1500, (Get-Item $xml5).Length))
  throw 'Phone did not show paired status'
}
Write-Host 'Phone paired OK'

Write-Host '=== Bring HU pin activity to front ==='
AdbHu shell am start -n com.pinrouter.app/.PinActivity
Start-Sleep -Seconds 1

Write-Host '=== Send map link from phone ==='
$shareText = 'https://maps.google.com/?q=25.2854,51.5310'
AdbPh shell am start -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT $shareText -n com.pinrouter.send/.ShareActivity
Start-Sleep -Seconds 5

Write-Host '=== Wait for pin / approve on HU ==='
$deadline = (Get-Date).AddSeconds(45)
$approved = $false
while ((Get-Date) -lt $deadline) {
  $xmlH = Join-Path $Work 'hu-pin.xml'
  DumpUi $HU $xmlH
  $raw = Get-Content -Raw $xmlH
  $approve = FindCenter $xmlH 'Approve'
  if (-not $approve) { $approve = FindCenter $xmlH 'موافقة' }
  if ($approve) {
    Write-Host "Approving device at $($approve.X),$($approve.Y)"
    Tap $HU $approve.X $approve.Y
    Start-Sleep -Seconds 2
    $approved = $true
    DumpUi $HU $xmlH
    $raw = Get-Content -Raw $xmlH
  }
  if ($raw -match '25\.285|51\.531|Google Maps|خرائط Google|Ready|جاهز|Villaggio|Shared pin|نقطة') {
    Write-Host 'HU shows pin card content'
    if ($raw -match 'Google Maps|خرائط Google|Yandex|ياندكس') {
      Write-Host 'Target buttons visible'
      Write-Host '=== LIVE TEST PASS ==='
      exit 0
    }
    if ($approved -or $raw -match 'Ready|جاهز|Dismiss|تجاهل') {
      Write-Host 'Pin present (maps may be missing on AVD)'
      Write-Host '=== LIVE TEST PASS (pin delivered) ==='
      exit 0
    }
  }
  Start-Sleep -Seconds 3
}

Write-Host 'HU dump on failure:'
Get-Content -Raw (Join-Path $Work 'hu-pin.xml') | Select-Object -First 1
throw 'Timeout waiting for HU pin card'
