<#
.SYNOPSIS
  Functional check: delivery mode radios update prefs and Local TLS listen state.
#>
$ErrorActionPreference = 'Stop'
$HU = 'emulator-5560'
$Work = Join-Path $env:TEMP 'pinnacar-delivery-modes'
New-Item -ItemType Directory -Force -Path $Work | Out-Null
$Results = [System.Collections.Generic.List[string]]::new()
function Pass([string]$m) { $Results.Add("PASS  $m"); Write-Host "PASS  $m" -ForegroundColor Green }
function Fail([string]$m) { $Results.Add("FAIL  $m"); throw "FAIL  $m" }

function DumpUi([string]$OutXml) {
  for ($a = 1; $a -le 6; $a++) {
    cmd /c "adb -s $HU shell rm -f /sdcard/uidump.xml >nul 2>&1"
    $out = cmd /c "adb -s $HU shell uiautomator dump /sdcard/uidump.xml 2>&1"
    if ("$out" -match 'null root node|ERROR') { Start-Sleep -Milliseconds 600; continue }
    cmd /c "adb -s $HU pull /sdcard/uidump.xml `"$OutXml`" >nul 2>&1"
    if ((Test-Path $OutXml) -and ((Get-Item $OutXml).Length -gt 200)) { return }
    Start-Sleep -Milliseconds 600
  }
  throw "UI dump failed"
}

function FindCenter([string]$XmlPath, [string]$ContainsText) {
  [xml]$x = Get-Content -Raw -LiteralPath $XmlPath
  foreach ($n in $x.SelectNodes('//*[@text]')) {
    $t = [string]$n.GetAttribute('text')
    if (-not $t) { continue }
    if (-not $t.ToLowerInvariant().Contains($ContainsText.ToLowerInvariant())) { continue }
    $b = $n.GetAttribute('bounds')
    if ($b -match '\[(\d+),(\d+)\]\[(\d+),(\d+)\]') {
      return @{
        X = [int](([int]$Matches[1] + [int]$Matches[3]) / 2)
        Y = [int](([int]$Matches[2] + [int]$Matches[4]) / 2)
        Text = $t
      }
    }
  }
  return $null
}

function ReadDeliveryMode() {
  $xml = adb -s $HU shell run-as com.pinnacar.app cat shared_prefs/pinnacar.xml 2>$null
  if ("$xml" -match 'name="delivery_mode"[^>]*>([^<]+)<') { return $Matches[1].Trim() }
  if ("$xml" -match 'name="delivery_mode"\s+value="([^"]+)"') { return $Matches[1].Trim() }
  return ''
}

function LocalPortListening() {
  # Default local port 8787 = 0x2253 little-endian in /proc/net/tcp → 5322
  $tcp = adb -s $HU shell cat /proc/net/tcp 2>$null
  $tcp6 = adb -s $HU shell cat /proc/net/tcp6 2>$null
  $all = "$tcp`n$tcp6"
  # Listening state 0A; port 8787 = 2253 hex
  return [bool]($all -match ':[0-9A-Fa-f]*2253\s+[0-9A-Fa-f:]+\s+0A\b')
}

function OpenSettings() {
  adb -s $HU shell am force-stop com.pinnacar.app | Out-Null
  Start-Sleep -Seconds 1
  adb -s $HU shell am start -n com.pinnacar.app/.PinActivity | Out-Null
  Start-Sleep -Seconds 3
  $xml = Join-Path $Work 'pin.xml'
  DumpUi $xml
  $s = FindCenter $xml 'Settings'
  if (-not $s) { Fail 'open-settings: Settings missing on pin card' }
  adb -s $HU shell input tap $s.X $s.Y | Out-Null
  Start-Sleep -Seconds 2
}

function EnsureModeVisible([string]$Needle) {
  $xml = Join-Path $Work 'scroll.xml'
  for ($i = 0; $i -lt 8; $i++) {
    DumpUi $xml
    $hit = FindCenter $xml $Needle
    if ($hit) { return $hit }
    if ($i % 2 -eq 0) {
      adb -s $HU shell input swipe 540 1500 540 700 250 | Out-Null
    } else {
      adb -s $HU shell input swipe 540 700 540 1500 250 | Out-Null
    }
    Start-Sleep -Milliseconds 350
  }
  Fail "label not found: $Needle"
}

function SelectMode([string]$Needle, [string]$ExpectWire, [bool]$ExpectListen) {
  $hit = EnsureModeVisible $Needle
  $sw = [Diagnostics.Stopwatch]::StartNew()
  adb -s $HU shell input tap $hit.X $hit.Y | Out-Null
  # Prefs apply() is sync enough within a few hundred ms
  $mode = ''
  for ($i = 0; $i -lt 20; $i++) {
    Start-Sleep -Milliseconds 100
    $mode = ReadDeliveryMode
    if ($mode -eq $ExpectWire) { break }
  }
  $sw.Stop()
  $prefsMs = $sw.ElapsedMilliseconds
  if ($mode -ne $ExpectWire) {
    Fail "prefs after '$Needle': want '$ExpectWire' got '$mode' (${prefsMs}ms)"
  }
  if ($prefsMs -gt 600) {
    Fail "prefs update slow for '$Needle': ${prefsMs}ms (UI should be instant)"
  }
  Pass "prefs $ExpectWire (${prefsMs}ms) after tap '$($hit.Text)'"

  # Allow debounce (300ms) + TLS start/stop
  $deadline = (Get-Date).AddSeconds(8)
  $listen = $null
  while ((Get-Date) -lt $deadline) {
    $listen = LocalPortListening
    if ($listen -eq $ExpectListen) { break }
    Start-Sleep -Milliseconds 400
  }
  if ($listen -ne $ExpectListen) {
    Fail "port 8787 listening=$listen want=$ExpectListen for mode=$ExpectWire"
  }
  Pass "listen:$ExpectListen for mode=$ExpectWire"
}

# --- install + run ---
$apk = Get-ChildItem (Join-Path (Split-Path (Split-Path $PSScriptRoot)) 'app\build\outputs\apk\debug') -Filter 'Pinnacar_HUT_*.apk' |
  Sort-Object LastWriteTime -Descending | Select-Object -First 1 -ExpandProperty FullName
if (-not $apk) { Fail 'missing Pinnacar_HUT_*.apk' }
adb -s $HU install -r $apk | Out-Null
adb -s $HU shell pm grant com.pinnacar.app android.permission.POST_NOTIFICATIONS 2>$null | Out-Null

OpenSettings

# Section title rename
$title = EnsureModeVisible 'Link Sharing Mode'
if (-not $title) { Fail 'Link Sharing Mode title missing' }
Pass "UI title '$($title.Text)'"

# Exact UI needles (special hyphen in Wi‑Fi) — twice to catch sticky listen state
SelectMode -Needle 'Online (ntfy)' -ExpectWire 'online' -ExpectListen:$false
SelectMode -Needle 'Local Wi' -ExpectWire 'local' -ExpectListen:$true
SelectMode -Needle 'Auto (local then online)' -ExpectWire 'auto' -ExpectListen:$true
SelectMode -Needle 'Online (ntfy)' -ExpectWire 'online' -ExpectListen:$false
SelectMode -Needle 'Local Wi' -ExpectWire 'local' -ExpectListen:$true
SelectMode -Needle 'Auto (local then online)' -ExpectWire 'auto' -ExpectListen:$true

Write-Host ''
Write-Host '======== DELIVERY MODE FUNCTIONAL ========'
$Results | ForEach-Object { Write-Host $_ }
Write-Host '======== ALL PASSED ========'
exit 0
