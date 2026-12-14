<#
.SYNOPSIS
  HU Revoke denylists deviceId → send drops (no Approve); client clears pairing; re-pair mints new id.
#>
$ErrorActionPreference = 'Stop'
$HU = 'emulator-5560'
$PH = 'emulator-5562'
$Root = Split-Path (Split-Path $PSScriptRoot)
$ZX = 'C:\Users\aak\.gradle\caches\modules-2\files-2.1\com.google.zxing\core\3.5.3\ca1349214a356cd7958651b2d5a0e1f3811a9c4b\core-3.5.3.jar'
$Lab = Join-Path $Root 'tools\lab'
$Work = Join-Path $env:TEMP 'pinnacar-revoke-send'
$TraceLog = Join-Path $Work 'trace.log'
New-Item -ItemType Directory -Force -Path $Work | Out-Null
'' | Set-Content -LiteralPath $TraceLog -Encoding UTF8
$script:StepSw = [Diagnostics.Stopwatch]::StartNew()

function Trace([string]$Msg) {
  $line = ('[{0,7:N1}s] {1}' -f $script:StepSw.Elapsed.TotalSeconds, $Msg)
  Write-Host $line -ForegroundColor Cyan
  Add-Content -LiteralPath $TraceLog -Value $line -Encoding UTF8
}
function Fail([string]$n, [string]$w) { Trace "FAIL $n — $w"; throw "FAIL  $n — $w" }
function Pass([string]$n) { Write-Host "PASS  $n" -ForegroundColor Green; Trace "PASS $n" }

function Invoke-AdbTimed([string]$Device, [string]$RestArgs, [int]$TimeoutSec = 20) {
  $argLine = "-s $Device $RestArgs"
  $tag = [guid]::NewGuid().ToString('N').Substring(0, 8)
  $outFile = Join-Path $Work "adb-$tag-out.txt"
  $errFile = Join-Path $Work "adb-$tag-err.txt"
  $p = Start-Process -FilePath 'adb.exe' -ArgumentList $argLine -NoNewWindow -PassThru `
    -RedirectStandardOutput $outFile -RedirectStandardError $errFile
  if (-not $p.WaitForExit($TimeoutSec * 1000)) {
    try { $p.Kill() } catch {}
    throw "adb timeout ${TimeoutSec}s: adb $argLine"
  }
  $out = ''
  if (Test-Path -LiteralPath $outFile) {
    $out = [string](Get-Content -Raw -LiteralPath $outFile -ErrorAction SilentlyContinue)
  }
  Remove-Item -LiteralPath $outFile, $errFile -Force -ErrorAction SilentlyContinue
  return $out
}

function DumpUi([string]$Serial, [string]$OutXml) {
  for ($a = 1; $a -le 8; $a++) {
    if (Test-Path -LiteralPath $OutXml) {
      Remove-Item -LiteralPath $OutXml -Force
    }
    Invoke-AdbTimed $Serial 'shell rm -f /sdcard/uidump.xml' 8 | Out-Null
    $out = Invoke-AdbTimed $Serial 'shell uiautomator dump /sdcard/uidump.xml' 15
    if ("$out" -match 'null root node|ERROR|failed') { Start-Sleep 1; continue }
    Invoke-AdbTimed $Serial "pull /sdcard/uidump.xml `"$OutXml`"" 15 | Out-Null
    if ((Test-Path -LiteralPath $OutXml) -and ((Get-Item -LiteralPath $OutXml).Length -gt 200)) {
      return
    }
    Start-Sleep 1
  }
  Fail 'uidump' "failed on $Serial"
}
function FindCenter([string]$XmlPath, [string]$ContainsText, [switch]$Exact) {
  [xml]$doc = Get-Content -Raw -LiteralPath $XmlPath
  foreach ($n in $doc.SelectNodes('//*[@text]')) {
    $t = [string]$n.GetAttribute('text')
    $ok = if ($Exact) { $t.Equals($ContainsText, [StringComparison]::OrdinalIgnoreCase) }
    else { $t.ToLowerInvariant().Contains($ContainsText.ToLowerInvariant()) }
    if (-not $ok) { continue }
    $b = $n.GetAttribute('bounds')
    if ($b -match '\[(\d+),(\d+)\]\[(\d+),(\d+)\]') {
      return @{ X = [int](([int]$Matches[1] + [int]$Matches[3]) / 2); Y = [int](([int]$Matches[2] + [int]$Matches[4]) / 2); Text = $t }
    }
  }
  return $null
}
function FindCarRow([string]$XmlPath) {
  $connected = FindCenter $XmlPath 'Connected' -Exact
  if ($connected) { return $connected }
  $paired = FindCenter $XmlPath 'Paired' -Exact
  if ($paired) { return $paired }
  [xml]$doc = Get-Content -Raw -LiteralPath $XmlPath
  foreach ($n in $doc.SelectNodes('//*[@text]')) {
    $t = [string]$n.GetAttribute('text')
    if (-not $t) { continue }
    if (-not $t.StartsWith('Car ', [StringComparison]::Ordinal)) { continue }
    $b = $n.GetAttribute('bounds')
    if ($b -match '\[(\d+),(\d+)\]\[(\d+),(\d+)\]') {
      return @{ X = [int](([int]$Matches[1] + [int]$Matches[3]) / 2); Y = [int](([int]$Matches[2] + [int]$Matches[4]) / 2); Text = $t }
    }
  }
  return $null
}
function Tap([string]$Serial, [int]$X, [int]$Y) {
  Invoke-AdbTimed $Serial "shell input tap $X $Y" 20 | Out-Null
}
function UiTexts([string]$XmlPath) {
  [xml]$x = Get-Content -Raw -LiteralPath $XmlPath
  $list = @()
  foreach ($n in $x.SelectNodes('//*[@text]')) {
    $t = [string]$n.GetAttribute('text')
    if ($t) { $list += $t }
  }
  return $list
}

function HuDevicesXml() { Invoke-AdbTimed $HU 'shell run-as com.pinnacar.app cat shared_prefs/pinnacar.xml' 15 }
function PhPrefsXml() { Invoke-AdbTimed $PH 'shell run-as com.pinnacar.send cat shared_prefs/pinnacar_send.xml' 15 }
function PhDeviceId() {
  $x = PhPrefsXml
  if ("$x" -match 'name="pairings"[^>]*>([^<]*)<') {
    $json = [System.Net.WebUtility]::HtmlDecode($Matches[1])
    if ($json -match '"deviceId"\s*:\s*"([^"]+)"') { return $Matches[1].Trim() }
  }
  if ("$x" -match 'name="device_id"[^>]*>([^<]+)<') { return $Matches[1].Trim() }
  return ''
}
function PhIsPaired() {
  $x = PhPrefsXml
  if ("$x" -match 'name="pairings"[^>]*>([^<]*)<') {
    $json = [System.Net.WebUtility]::HtmlDecode($Matches[1]).Trim()
    return [bool]($json -and $json -ne '[]')
  }
  return [bool]($x -match 'name="topic"')
}
function HuDeviceStatus([string]$Id) {
  $x = HuDevicesXml
  if ("$x" -match 'name="devices"[^>]*>([^<]+)<') {
    $json = [System.Net.WebUtility]::HtmlDecode($Matches[1])
  } elseif ("$x" -match 'name="devices"\s+value="([^"]+)"') {
    $json = $Matches[1].Replace('&quot;', '"')
  } else { return 'missing' }
  $m = [regex]::Matches($json, '\{[^}]+\}')
  foreach ($o in $m) {
    if ($o.Value -match [regex]::Escape($Id) -and $o.Value -match '"status"\s*:\s*"(\w+)"') {
      return $Matches[1]
    }
  }
  return 'missing'
}
function HuIsRevoked([string]$Id) {
  if ([string]::IsNullOrWhiteSpace($Id)) { return $false }
  $x = HuDevicesXml
  $raw = ''
  if ("$x" -match 'name="revoked_ids"[^>]*>([^<]*)<') {
    $raw = [System.Net.WebUtility]::HtmlDecode($Matches[1])
  } elseif ("$x" -match 'name="revoked_ids"\s+value="([^"]*)"') {
    $raw = $Matches[1].Replace('&quot;', '"')
  }
  return [bool]($raw -and $raw.Contains($Id))
}

function EnsureHuRunning() {
  $pidof = ("$(Invoke-AdbTimed $HU 'shell pidof com.pinnacar.app' 10)").Trim()
  if (-not $pidof) {
    Invoke-AdbTimed $HU 'shell am start -n com.pinnacar.app/.PinActivity' 15 | Out-Null
    Start-Sleep 2
  }
}
function OnHuSettingsScreen([string]$Raw) {
  return [bool]($Raw -match 'Link Sharing Mode|Delivery mode|Reset paired devices|Online \(ntfy\)|Local Wi')
}
function OpenHuSettings() {
  Trace 'OpenHuSettings'
  EnsureHuRunning
  Invoke-AdbTimed $HU 'shell am start -n com.pinnacar.app/.PinActivity' 15 | Out-Null
  Start-Sleep 1
  $xml = Join-Path $Work 'hu-settings.xml'
  DumpUi $HU $xml
  if (-not (OnHuSettingsScreen (Get-Content -Raw $xml))) {
    $s = FindCenter $xml 'Settings'
    if (-not $s) { Fail 'settings' 'Settings missing' }
    Tap $HU $s.X $s.Y
    Start-Sleep 2
    DumpUi $HU $xml
  }
  if (-not (OnHuSettingsScreen (Get-Content -Raw $xml))) { Fail 'settings' 'failed to open' }
}
function FindInSettings([string]$Needle, [switch]$Exact, [int]$MaxDown = 5) {
  $xml = Join-Path $Work 'scroll.xml'
  for ($i = 0; $i -le $MaxDown; $i++) {
    DumpUi $HU $xml
    $h = if ($Exact) { FindCenter $xml $Needle -Exact } else { FindCenter $xml $Needle }
    if ($h) { return $h }
    if ($i -ge $MaxDown) { break }
    Invoke-AdbTimed $HU 'shell input swipe 540 1500 540 700 250' 10 | Out-Null
    Start-Sleep -Milliseconds 250
  }
  return $null
}
function LeaveSettingsToPin() {
  Trace 'LeaveSettingsToPin'
  $xml = Join-Path $Work 'leave.xml'
  for ($i = 0; $i -lt 4; $i++) {
    DumpUi $HU $xml
    $raw = Get-Content -Raw $xml
    if (-not (OnHuSettingsScreen $raw)) { break }
    $back = FindCenter $xml '←'
    if (-not $back) { $back = FindCenter $xml 'Back' }
    if ($back) { Tap $HU $back.X $back.Y } else { Invoke-AdbTimed $HU 'shell input keyevent 4' 15 | Out-Null }
    Start-Sleep 1
  }
  Invoke-AdbTimed $HU 'shell am start -n com.pinnacar.app/.PinActivity --activity-clear-top' 15 | Out-Null
  Start-Sleep 1
}

function CapturePairUrl() {
  Trace 'CapturePairUrl'
  OpenHuSettings
  $btn = FindInSettings 'Show pairing QR (Android' -MaxDown 2
  if (-not $btn) { $btn = FindInSettings 'Show pairing QR' -MaxDown 2 }
  if (-not $btn) { Fail 'qr' 'missing' }
  Tap $HU $btn.X $btn.Y
  Start-Sleep 2
  $png = Join-Path $Work 'qr.png'
  Remove-Item $png -Force -ErrorAction SilentlyContinue
  cmd /c "adb -s $HU exec-out screencap -p > `"$png`"" | Out-Null
  $url = & java -cp "$Lab;$ZX" DecodeQr $png
  if ($url -notmatch '^pinnacar://pair') { Fail 'qr' "bad decode: $url" }
  Trace "pair url len=$($url.Length)"
  $xml = Join-Path $Work 'qrdlg.xml'
  DumpUi $HU $xml
  $cl = FindCenter $xml 'Close'
  if ($cl) { Tap $HU $cl.X $cl.Y; Start-Sleep 1 }
  LeaveSettingsToPin
  return $url
}
function PairPhone([string]$Url) {
  Trace 'PairPhone'
  Invoke-AdbTimed $PH 'shell am force-stop com.pinnacar.send' 15 | Out-Null
  $f = Join-Path $Work 'pair.url'
  [IO.File]::WriteAllText($f, $Url)
  adb -s $PH push $f /data/local/tmp/pair.url | Out-Null
  adb -s $PH shell 'am start -a android.intent.action.VIEW -d "$(cat /data/local/tmp/pair.url)"' | Out-Null
  Start-Sleep 2
  Invoke-AdbTimed $PH 'shell am start -n com.pinnacar.send/.MainActivity' 15 | Out-Null
  Start-Sleep 1
  $xml = Join-Path $Work 'ph.xml'
  DumpUi $PH $xml
  if ((Get-Content -Raw $xml) -notmatch 'Paired|مقترن') { Fail 'pair' 'phone not paired' }
}
function SharePin([string]$CoordText) {
  Trace "SharePin $CoordText"
  LeaveSettingsToPin
  Invoke-AdbTimed $PH "shell am start -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT $CoordText -n com.pinnacar.send/.ShareActivity" 20 | Out-Null
  $xml = Join-Path $Work 'share-pick.xml'
  $tapped = $false
  for ($i = 0; $i -lt 35; $i++) {
    Start-Sleep 1
    try {
      DumpUi $PH $xml
      $raw = Get-Content -Raw -LiteralPath $xml
      # Share picker only (MainActivity also has Connected/Paired), after probe finishes.
      if ($raw -notmatch 'Send to which car|الإرسال إلى أي سيارة') { continue }
      if ($raw -match 'Checking which cars|جار') { continue }
      $row = FindCarRow $xml
      if ($row) {
        Trace "SharePin tap car at $($row.X),$($row.Y) text=$($row.Text)"
        Tap $PH $row.X $row.Y
        $tapped = $true
        break
      }
    } catch {
      Trace "SharePin wait: $($_.Exception.Message)"
    }
  }
  if (-not $tapped) { Fail 'share' 'picker car row never ready' }
  Start-Sleep 16
}
function WaitHuRaw([int]$Sec, [scriptblock]$Pred) {
  $deadline = (Get-Date).AddSeconds($Sec)
  $xml = Join-Path $Work 'pinwait.xml'
  while ((Get-Date) -lt $deadline) {
    DumpUi $HU $xml
    $raw = Get-Content -Raw $xml
    if (& $Pred $raw) { return $raw }
    Start-Sleep 2
  }
  return (Get-Content -Raw $xml)
}
function ApproveIfNeeded() {
  $xml = Join-Path $Work 'pinwait.xml'
  DumpUi $HU $xml
  $approve = FindCenter $xml 'Approve' -Exact
  if (-not $approve) {
    Invoke-AdbTimed $HU 'shell cmd statusbar expand-notifications' 10 | Out-Null
    Start-Sleep 1
    DumpUi $HU $xml
    $notif = FindCenter $xml 'New device'
    if (-not $notif) { $notif = FindCenter $xml 'device' }
    if ($notif) { Tap $HU $notif.X $notif.Y; Start-Sleep 2; DumpUi $HU $xml }
    $approve = FindCenter $xml 'Approve' -Exact
  }
  if (-not $approve) { Fail 'approve' 'Approve missing' }
  Tap $HU $approve.X $approve.Y
  Start-Sleep 2
  DumpUi $HU $xml
}
function DismissPin() {
  $xml = Join-Path $Work 'dismiss.xml'
  DumpUi $HU $xml
  $d = FindCenter $xml 'Dismiss'
  if ($d) { Tap $HU $d.X $d.Y; Start-Sleep 1 }
}
function RevokeFromHu() {
  Trace 'RevokeFromHu'
  OpenHuSettings
  $rev = FindInSettings 'Revoke' -Exact -MaxDown 6
  if (-not $rev) { $rev = FindInSettings 'إلغاء' -Exact -MaxDown 6 }
  if (-not $rev) { Fail 'revoke' 'Revoke button missing' }
  Tap $HU $rev.X $rev.Y
  Start-Sleep 2
  LeaveSettingsToPin
}

# ===== Demo =====
Trace '=== setup: pair to CURRENT HU channel + approve ==='
EnsureHuRunning
$url = CapturePairUrl
PairPhone $url
$id = PhDeviceId
Trace "deviceId=$id"
SharePin 'https://maps.google.com/?q=25.0101,51.0101'
$null = WaitHuRaw 40 {
  param($r)
  return [bool]((FindCenter (Join-Path $Work 'pinwait.xml') 'Approve' -Exact) -or $r -match '25\.0101|Dismiss|Google Maps')
}
if ((HuDeviceStatus $id) -ne 'allowed') {
  ApproveIfNeeded
}
$st = HuDeviceStatus $id
if ($st -ne 'allowed') { Fail 'setup' "want allowed got $st" }
Pass "baseline allowed deviceId=$id"
DismissPin

Trace '=== HU Revoke only ==='
RevokeFromHu
if (-not (HuIsRevoked $id)) { Fail 'revoke' 'revoked_ids missing' }
if ((HuDeviceStatus $id) -ne 'missing') { Fail 'revoke' 'still on allowlist' }
if (-not (PhIsPaired)) { Fail 'client' 'client unpaired before send' }
Pass 'HU denylisted; client still paired before next send'

Trace '=== send after revoke (must NOT Approve; client must clear) ==='
Invoke-AdbTimed $HU 'logcat -c' 10 | Out-Null
SharePin 'https://maps.google.com/?q=25.1313,51.1313'
Start-Sleep 2
$lc = Invoke-AdbTimed $HU 'logcat -d -t 80 -s Pinnacar:I Pinnacar:D' 15
Trace (("log: " + (($lc -split "`n" | Where-Object { $_ -match 'ingest|revoked|deliver' } | Select-Object -First 8) -join ' || ')))

$xml = Join-Path $Work 'after-revoke.xml'
DumpUi $HU $xml
# Exact Approve button only — setup hint also contains the word "Approve".
if (FindCenter $xml 'Approve' -Exact) { Fail 'gate' 'Approve button must not appear for revoked device' }
if ((HuDeviceStatus $id) -eq 'pending' -or (HuDeviceStatus $id) -eq 'allowed') {
  Fail 'status' "revoked id must not return to allowlist (got $(HuDeviceStatus $id))"
}
if (-not (HuIsRevoked $id)) { Fail 'status' 'revoked_ids lost deviceId' }

$cleared = $false
for ($i = 0; $i -lt 15; $i++) {
  if (-not (PhIsPaired)) { $cleared = $true; break }
  Start-Sleep 1
}
if (-not $cleared) { Fail 'client' 'client still paired after revoked send' }
Pass 'send after HU Revoke → dropped; client unpaired'

Trace '=== re-pair with new deviceId → Approve ==='
PairPhone $url
$id2 = PhDeviceId
if ($id2 -eq $id) { Fail 'repair' 'expected new deviceId on re-pair' }
SharePin 'https://maps.google.com/?q=25.1414,51.1414'
$null = WaitHuRaw 40 {
  param($r)
  return [bool](FindCenter (Join-Path $Work 'pinwait.xml') 'Approve' -Exact)
}
ApproveIfNeeded
if ((HuDeviceStatus $id2) -ne 'allowed') { Fail 'repair' "new id not allowed got $(HuDeviceStatus $id2)" }
if (-not (HuIsRevoked $id)) { Fail 'repair' 'old id should stay denylisted' }
Pass "re-pair new deviceId=$id2 allowed; old id still revoked"

Write-Host ''
Write-Host 'RESULT: Server Revoke denylists the deviceId — no re-Approve.' -ForegroundColor Green
Write-Host 'Client learns revoke, clears pairing, and must scan QR (new identity).' -ForegroundColor Green
