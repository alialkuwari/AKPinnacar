<#
.SYNOPSIS
  Live emulator smoke: reset devices, pair Send→HU (no PIN), send pin, HU Approve.
#>
$ErrorActionPreference = 'Stop'
$HU = 'emulator-5560'
$PH = 'emulator-5562'
$Root = Split-Path (Split-Path $PSScriptRoot)
$ZX = 'C:\Users\aak\.gradle\caches\modules-2\files-2.1\com.google.zxing\core\3.5.3\ca1349214a356cd7958651b2d5a0e1f3811a9c4b\core-3.5.3.jar'
$Lab = Join-Path $Root 'tools\lab'
$Work = Join-Path $env:TEMP 'pinnacar-live'
New-Item -ItemType Directory -Force -Path $Work | Out-Null

function AdbHu { & adb -s $HU @args }
function AdbPh { & adb -s $PH @args }

function DumpUi([string]$Serial, [string]$OutXml) {
  & adb -s $Serial shell uiautomator dump /sdcard/uidump.xml | Out-Null
  & adb -s $Serial pull /sdcard/uidump.xml $OutXml | Out-Null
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

Write-Host '=== Grant notifications (HU) ==='
AdbHu shell pm grant com.pinnacar.app android.permission.POST_NOTIFICATIONS 2>$null

Write-Host '=== Launch PinActivity → Settings on HU ==='
AdbHu shell am force-stop com.pinnacar.app
AdbHu shell am start -n com.pinnacar.app/.PinActivity
Start-Sleep -Seconds 3

$xml0 = Join-Path $Work 'hu0.xml'
DumpUi $HU $xml0
$settings = FindCenter $xml0 'Settings'
if (-not $settings) { $settings = FindCenter $xml0 'الإعدادات' }
if (-not $settings) { throw "Could not find Settings. Dump: $xml0" }
Write-Host "Tap Settings at $($settings.X),$($settings.Y)"
Tap $HU $settings.X $settings.Y
Start-Sleep -Seconds 2

function FindInSettings([string]$ContainsText) {
  $xml = Join-Path $Work 'hu-scroll.xml'
  for ($i = 0; $i -lt 10; $i++) {
    DumpUi $HU $xml
    $hit = FindCenter $xml $ContainsText
    if ($hit) { return $hit }
    # Alternate: scroll toward bottom, then toward top
    if ($i % 2 -eq 0) {
      AdbHu shell input swipe 540 1600 540 600 300
    } else {
      AdbHu shell input swipe 540 600 540 1600 300
    }
    Start-Sleep -Milliseconds 400
  }
  return $null
}

Write-Host '=== Reset paired devices (force Approve on next pin) ==='
$resetBtn = FindInSettings 'Reset paired devices'
if (-not $resetBtn) { $resetBtn = FindInSettings 'إعادة تعيين الأجهزة المقترنة' }
if (-not $resetBtn) { throw 'Could not find Reset paired devices' }
Tap $HU $resetBtn.X $resetBtn.Y
Start-Sleep -Seconds 1
$xmlR = Join-Path $Work 'hu-reset.xml'
DumpUi $HU $xmlR
$confirm = FindCenter $xmlR 'Reset' -Exact
if (-not $confirm) { $confirm = FindCenter $xmlR 'إعادة تعيين' -Exact }
if (-not $confirm) { throw "Reset confirm dialog not found. Dump: $xmlR" }
Write-Host "Confirm reset at $($confirm.X),$($confirm.Y)"
Tap $HU $confirm.X $confirm.Y
Start-Sleep -Seconds 2

Write-Host '=== Show pairing QR ==='
$btn = FindInSettings 'Show pairing QR (Android'
if (-not $btn) { $btn = FindInSettings 'Show pairing QR' }
if (-not $btn) { $btn = FindInSettings 'عرض رمز الاقتران (تطبيق' }
if (-not $btn) { $btn = FindInSettings 'عرض رمز الاقتران' }
if (-not $btn) { throw 'Could not find Show pairing QR button' }
Write-Host "Tap QR button at $($btn.X),$($btn.Y) [$($btn.Text)]"
Tap $HU $btn.X $btn.Y
Start-Sleep -Seconds 2

Write-Host '=== Capture QR (no PIN on HU) ==='
$png = Join-Path $Work 'hu-qr.png'
Remove-Item -LiteralPath $png -Force -ErrorAction SilentlyContinue
& cmd /c "adb -s $HU exec-out screencap -p > `"$png`""
$pairUrl = & java -cp "$Lab;$ZX" DecodeQr $png
if (-not $pairUrl -or $pairUrl -notmatch '^pinnacar://pair') {
  throw "QR decode failed: $pairUrl"
}
if ($pairUrl -match '[?&#]ph=') { throw "QR still contains PIN hash ph=: $pairUrl" }
Write-Host "Pair URL length: $($pairUrl.Length)"

$xml2 = Join-Path $Work 'hu2.xml'
DumpUi $HU $xml2
if ((Get-Content -Raw $xml2) -match 'PIN:\s*\d{6}|رمز PIN:\s*\d{6}') {
  throw 'PIN still shown on HU QR dialog'
}
$close = FindCenter $xml2 'Close'
if (-not $close) { $close = FindCenter $xml2 'إغلاق' }
if ($close) { Tap $HU $close.X $close.Y; Start-Sleep -Seconds 1 }

Write-Host '=== Pair on phone (VIEW, no PIN) ==='
AdbPh shell am force-stop com.pinnacar.send
$urlFile = Join-Path $Work 'pair.url'
[System.IO.File]::WriteAllText($urlFile, $pairUrl)
AdbPh push $urlFile /data/local/tmp/pair.url | Out-Null
AdbPh shell 'am start -a android.intent.action.VIEW -d "$(cat /data/local/tmp/pair.url)"'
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
AdbHu shell am start -n com.pinnacar.app/.PinActivity
Start-Sleep -Seconds 1

Write-Host '=== Send map link from phone ==='
$shareText = 'https://maps.google.com/?q=25.2854,51.5310'
AdbPh shell am start -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT $shareText -n com.pinnacar.send/.ShareActivity
Start-Sleep -Seconds 5

Write-Host '=== Wait for pin / approve on HU ==='
$deadline = (Get-Date).AddSeconds(45)
$approved = $false
while ((Get-Date) -lt $deadline) {
  $xmlH = Join-Path $Work 'hu-pin.xml'
  DumpUi $HU $xmlH
  $raw = Get-Content -Raw $xmlH
  $approve = FindCenter $xmlH 'Approve' -Exact
  if (-not $approve) { $approve = FindCenter $xmlH 'موافقة' -Exact }
  if ($approve) {
    Write-Host "Approving device at $($approve.X),$($approve.Y)"
    Tap $HU $approve.X $approve.Y
    Start-Sleep -Seconds 2
    $approved = $true
    DumpUi $HU $xmlH
    $raw = Get-Content -Raw $xmlH
  }
  if ($approved -and ($raw -match '25\.285|51\.531|Google Maps|خرائط Google|Ready|جاهز|Villaggio|Shared pin|نقطة|Dismiss|تجاهل')) {
    Write-Host 'HU shows pin card after Approve'
    if ($raw -match 'Google Maps|خرائط Google|Yandex|ياندكس') {
      Write-Host 'Target buttons visible'
      Write-Host '=== LIVE TEST PASS ==='
      exit 0
    }
    Write-Host 'Pin present (maps may be missing on AVD)'
    Write-Host '=== LIVE TEST PASS (pin delivered after Approve) ==='
    exit 0
  }
  Start-Sleep -Seconds 3
}

Write-Host 'HU dump on failure:'
Get-Content -Raw (Join-Path $Work 'hu-pin.xml') | Select-Object -First 1
throw 'Timeout waiting for HU pin card'
