<#
.SYNOPSIS
  Cross-app edge cases: Client ↔ Server intended behaviors.
.NOTES
  Intent:
  - Client Unpair: best-effort unpair cmd → HU revokes device; clears phone secrets; keeps deviceId; hides Share target.
  - Re-pair same channel after client unpair: new deviceId + Approve (allowlist forgotten, not denylisted).
  - HU Revoke: denylists deviceId → next pin dropped (no Approve); client clears pairing; re-pair mints new deviceId + Approve.
  - HU Block: further pins silently dropped until Revoke (denylist).
  - HU Reset paired devices: new topic/key; old client pairing useless until re-scan.
  - Share while unpaired: ShareActivity disabled (not in chooser); explicit send must not deliver.
  - After pair: Share enabled; wizard hidden; optional next-steps tip until first send.
  - HU empty allowlist: setup hint + Open Settings CTA.
#>
$ErrorActionPreference = 'Stop'
$HU = 'emulator-5560'
$PH = 'emulator-5562'
$Root = Split-Path (Split-Path $PSScriptRoot)
$ZX = 'C:\Users\aak\.gradle\caches\modules-2\files-2.1\com.google.zxing\core\3.5.3\ca1349214a356cd7958651b2d5a0e1f3811a9c4b\core-3.5.3.jar'
$Lab = Join-Path $Root 'tools\lab'
$Work = Join-Path $env:TEMP 'pinnacar-edge'
$TraceLog = Join-Path $Work 'trace.log'
New-Item -ItemType Directory -Force -Path $Work | Out-Null
'' | Set-Content -LiteralPath $TraceLog -Encoding UTF8
$Results = [System.Collections.Generic.List[string]]::new()
$script:StepSw = [Diagnostics.Stopwatch]::StartNew()

function Trace([string]$Msg) {
  $line = ('[{0,7:N1}s] {1}' -f $script:StepSw.Elapsed.TotalSeconds, $Msg)
  Write-Host $line -ForegroundColor Cyan
  Add-Content -LiteralPath $TraceLog -Value $line -Encoding UTF8
}
function Pass([string]$n) { $Results.Add("PASS  $n"); Write-Host "PASS  $n" -ForegroundColor Green; Trace "PASS $n" }
function Fail([string]$n, [string]$w) {
  Trace "FAIL $n — $w"
  try {
    adb -s $HU logcat -d -t 80 -s Pinnacar:D Pinnacar:I Pinnacar:W 2>$null |
      Out-File -FilePath (Join-Path $Work 'logcat-fail.txt') -Encoding utf8
    Trace "logcat saved → $Work\logcat-fail.txt"
  } catch {}
  $Results.Add("FAIL  $n — $w")
  throw "FAIL  $n — $w"
}

# Named Invoke-AdbTimed so it never shadows adb.exe (PS binds -s to $Serial!).
function Invoke-AdbTimed([string]$Device, [string]$RestArgs, [int]$TimeoutSec = 20) {
  # Redirect to files (not pipes) so large adb output cannot deadlock WaitForExit.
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
  $err = ''
  if (Test-Path -LiteralPath $outFile) {
    $out = [string](Get-Content -Raw -LiteralPath $outFile -ErrorAction SilentlyContinue)
  }
  if (Test-Path -LiteralPath $errFile) {
    $err = [string](Get-Content -Raw -LiteralPath $errFile -ErrorAction SilentlyContinue)
  }
  Remove-Item -LiteralPath $outFile, $errFile -Force -ErrorAction SilentlyContinue
  if ($err -and $err -notmatch 'file pulled|Warning: Activity not started' -and (
      $p.ExitCode -ne 0 -or $err -match 'Exception|Error|DENIED|timeout'
    )) {
    Trace "adb stderr: $($err.Trim())"
  }
  return $out
}

function DumpUi([string]$Serial, [string]$OutXml) {
  for ($a = 1; $a -le 8; $a++) {
    try {
      if (Test-Path -LiteralPath $OutXml) {
        Remove-Item -LiteralPath $OutXml -Force
      }
      Invoke-AdbTimed $Serial 'shell rm -f /sdcard/uidump.xml' 8 | Out-Null
      $out = Invoke-AdbTimed $Serial 'shell uiautomator dump /sdcard/uidump.xml' 15
      if ("$out" -match 'null root node|ERROR|failed') {
        Trace "DumpUi $Serial attempt ${a}: $out"
        Start-Sleep 1
        continue
      }
      Invoke-AdbTimed $Serial "pull /sdcard/uidump.xml `"$OutXml`"" 15 | Out-Null
      if ((Test-Path -LiteralPath $OutXml) -and ((Get-Item -LiteralPath $OutXml).Length -gt 200)) {
        return
      }
    } catch {
      Trace "DumpUi $Serial attempt $a error: $($_.Exception.Message)"
    }
    Start-Sleep 1
  }
  throw "dump failed $Serial"
}

function FindCenter([string]$XmlPath, [string]$ContainsText, [switch]$Exact) {
  [xml]$x = Get-Content -Raw -LiteralPath $XmlPath
  foreach ($n in $x.SelectNodes('//*[@text]')) {
    $t = [string]$n.GetAttribute('text')
    if (-not $t) { continue }
    $ok = if ($Exact) { $t.Equals($ContainsText, [StringComparison]::OrdinalIgnoreCase) }
    else { $t.ToLowerInvariant().Contains($ContainsText.ToLowerInvariant()) }
    if (-not $ok) { continue }
    $b = $n.GetAttribute('bounds')
    if ($b -match '\[(\d+),(\d+)\]\[(\d+),(\d+)\]') {
      return @{ X = [int](([int]$Matches[1]+[int]$Matches[3])/2); Y = [int](([int]$Matches[2]+[int]$Matches[4])/2); Text = $t }
    }
  }
  return $null
}
# Prefer Connected (live car) over Paired / "Car …" — multi-car lists may keep a stale pairing.
function FindCarRow([string]$XmlPath) {
  $connected = FindCenter $XmlPath 'Connected' -Exact
  if ($connected) { return $connected }
  $paired = FindCenter $XmlPath 'Paired' -Exact
  if ($paired) { return $paired }
  [xml]$x = Get-Content -Raw -LiteralPath $XmlPath
  foreach ($n in $x.SelectNodes('//*[@text]')) {
    $t = [string]$n.GetAttribute('text')
    if (-not $t) { continue }
    if (-not $t.StartsWith('Car ', [StringComparison]::Ordinal)) { continue }
    $b = $n.GetAttribute('bounds')
    if ($b -match '\[(\d+),(\d+)\]\[(\d+),(\d+)\]') {
      return @{ X = [int](([int]$Matches[1]+[int]$Matches[3])/2); Y = [int](([int]$Matches[2]+[int]$Matches[4])/2); Text = $t }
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
    Trace 'EnsureHuRunning: starting PinActivity'
    Invoke-AdbTimed $HU 'shell am start -n com.pinnacar.app/.PinActivity' 15 | Out-Null
    Start-Sleep 2
  }
}

# Open via Pin → Settings (SettingsActivity is exported=false; am start from adb is denied).
# Never force-stop — keeps ntfy listen alive.
function OpenHuSettings() {
  Trace 'OpenHuSettings'
  EnsureHuRunning
  Invoke-AdbTimed $HU 'shell am start -n com.pinnacar.app/.PinActivity' 15 | Out-Null
  Start-Sleep 1
  $xml = Join-Path $Work 'hu-settings.xml'
  DumpUi $HU $xml
  if (OnHuSettingsScreen (Get-Content -Raw $xml)) {
    Trace 'already on Settings'
  } else {
    $s = FindCenter $xml 'Settings'
    if (-not $s) { Fail 'settings' 'Settings control missing on pin card' }
    Tap $HU $s.X $s.Y
    Start-Sleep 2
    DumpUi $HU $xml
  }
  if (-not (OnHuSettingsScreen (Get-Content -Raw $xml))) { Fail 'settings' 'failed to open Settings' }
  Trace ("Settings texts: " + ((UiTexts $xml | Select-Object -First 12) -join ' | '))
}

function FindInSettings([string]$Needle, [switch]$Exact, [int]$MaxDown = 5) {
  $xml = Join-Path $Work 'scroll.xml'
  for ($i = 0; $i -le $MaxDown; $i++) {
    DumpUi $HU $xml
    $h = if ($Exact) { FindCenter $xml $Needle -Exact } else { FindCenter $xml $Needle }
    if ($h) {
      Trace "FindInSettings '$Needle' hit='$($h.Text)' at $($h.X),$($h.Y) after $i down-swipes"
      return $h
    }
    if ($i -ge $MaxDown) { break }
    Trace "FindInSettings '$Needle' swipe down $i"
    Invoke-AdbTimed $HU 'shell input swipe 540 1500 540 700 250' 10 | Out-Null
    Start-Sleep -Milliseconds 250
  }
  Trace "FindInSettings '$Needle' NOT FOUND. texts=$(UiTexts $xml | Select-Object -First 20)"
  return $null
}

function OnHuSettingsScreen([string]$Raw) {
  # Do NOT match pin-card setup copy (it also mentions "Show pairing QR").
  return [bool]($Raw -match 'Link Sharing Mode|Delivery mode|Reset paired devices|Online \(ntfy\)|Local Wi')
}

function LeaveSettingsToPin() {
  Trace 'LeaveSettingsToPin'
  $xml = Join-Path $Work 'leave.xml'
  for ($i = 0; $i -lt 4; $i++) {
    try {
      DumpUi $HU $xml
      $raw = Get-Content -Raw $xml
      if (-not (OnHuSettingsScreen $raw)) { break }
      # UI label is "←  Back" (leading arrow) — never Exact "Back" only.
      $back = FindCenter $xml '←'
      if (-not $back) { $back = FindCenter $xml 'Back' }
      if ($back) {
        try { Tap $HU $back.X $back.Y } catch {
          Invoke-AdbTimed $HU 'shell input keyevent 4' 15 | Out-Null
        }
      } else {
        Invoke-AdbTimed $HU 'shell input keyevent 4' 15 | Out-Null
      }
    } catch {
      Trace "LeaveSettings dump/tap issue: $($_.Exception.Message) — KEYCODE_BACK"
      Invoke-AdbTimed $HU 'shell input keyevent 4' 15 | Out-Null
    }
    Start-Sleep 1
  }
  # CLEAR_TOP finishes Settings if it is above PinActivity.
  Invoke-AdbTimed $HU 'shell am start -n com.pinnacar.app/.PinActivity --activity-clear-top' 15 | Out-Null
  Start-Sleep 1
  DumpUi $HU $xml
  if (OnHuSettingsScreen (Get-Content -Raw $xml)) {
    Invoke-AdbTimed $HU 'shell input keyevent 4' 15 | Out-Null
    Start-Sleep 1
    Invoke-AdbTimed $HU 'shell am start -n com.pinnacar.app/.PinActivity --activity-clear-top' 15 | Out-Null
    Start-Sleep 1
    DumpUi $HU $xml
  }
  if (OnHuSettingsScreen (Get-Content -Raw $xml)) { Fail 'settings-focus' 'still on Settings after Back' }
}
function TapBackInSettings() { LeaveSettingsToPin }

function ResetChannel() {
  Trace 'ResetChannel'
  OpenHuSettings
  $r = FindInSettings 'Reset paired devices'
  if (-not $r) { Fail 'reset' 'button missing' }
  Tap $HU $r.X $r.Y
  Start-Sleep 1
  $xml = Join-Path $Work 'confirm.xml'
  DumpUi $HU $xml
  $c = FindCenter $xml 'Reset' -Exact
  if (-not $c) { Fail 'reset' 'confirm missing' }
  Tap $HU $c.X $c.Y
  Start-Sleep 2
  LeaveSettingsToPin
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
  # screencap via cmd redirection (binary)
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
  # Single-quoted so PowerShell does not expand $(cat); the device shell does.
  adb -s $PH shell 'am start -a android.intent.action.VIEW -d "$(cat /data/local/tmp/pair.url)"' | Out-Null
  Start-Sleep 2
  # Bring Main to front so refreshStatus/ShareTarget.sync always runs after deep link.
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
  # Picker: wait for car list / Connected|Paired, tap first car row.
  $xml = Join-Path $Work 'share-pick.xml'
  $tapped = $false
  for ($i = 0; $i -lt 35; $i++) {
    Start-Sleep 1
    try {
      DumpUi $PH $xml
      $raw = Get-Content -Raw -LiteralPath $xml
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
  # Ack / revoke poll can take ~10s after tap.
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
  Trace "WaitHuRaw timeout ${Sec}s texts=$((UiTexts $xml | Select-Object -First 15) -join ' | ')"
  return (Get-Content -Raw $xml)
}

function ApproveIfNeeded([string]$Raw) {
  $xml = Join-Path $Work 'pinwait.xml'
  $approve = FindCenter $xml 'Approve' -Exact
  if ($approve) {
    Trace "Tap Approve at $($approve.X),$($approve.Y)"
    Tap $HU $approve.X $approve.Y
    Start-Sleep 2
    DumpUi $HU $xml
    return Get-Content -Raw $xml
  }
  return $Raw
}

function ExpectPin([string]$CoordHint, [switch]$NeedApprove) {
  Trace "ExpectPin $CoordHint needApprove=$NeedApprove"
  $xml = Join-Path $Work 'pinwait.xml'
  $raw = WaitHuRaw 45 {
    param($r)
    DumpUi $HU $xml
    if ($NeedApprove) { return [bool](FindCenter $xml 'Approve' -Exact) }
    if (FindCenter $xml 'Approve' -Exact) { return $true }
    return $r -match [regex]::Escape($CoordHint) -or $r -match 'Dismiss|Google Maps|Ready'
  }
  DumpUi $HU $xml
  $hasApproveBtn = [bool](FindCenter $xml 'Approve' -Exact)
  if ($NeedApprove) {
    if (-not $hasApproveBtn) {
      # PENDING also posts a notification — try opening shade once
      Trace 'ExpectPin: no Approve on card — expanding notifications'
      Invoke-AdbTimed $HU 'shell cmd statusbar expand-notifications' 10 | Out-Null
      Start-Sleep 1
      DumpUi $HU $xml
      $notif = FindCenter $xml 'New device' 
      if (-not $notif) { $notif = FindCenter $xml 'device' }
      if ($notif) { Tap $HU $notif.X $notif.Y; Start-Sleep 2; DumpUi $HU $xml }
      $hasApproveBtn = [bool](FindCenter $xml 'Approve' -Exact)
    }
    if (-not $hasApproveBtn) { Fail 'approve-gate' "expected Approve button for $CoordHint" }
    $raw = ApproveIfNeeded $raw
    DumpUi $HU $xml
    if (FindCenter $xml 'Approve' -Exact) { Fail 'approve-gate' "Approve still present after tap ($CoordHint)" }
    $st = HuDeviceStatus (PhDeviceId)
    Trace "after Approve prefs status=$st"
    if ($st -ne 'allowed') { Fail 'approve-gate' "prefs after Approve want allowed got $st" }
  } else {
    if ($hasApproveBtn) { Fail 'approve-gate' "unexpected Approve for allowlisted send ($CoordHint)" }
  }
  $raw = Get-Content -Raw $xml
  if ($raw -notmatch [regex]::Escape($CoordHint) -and $raw -notmatch 'Dismiss|Google Maps|Ready|Shared pin') {
    Fail 'pin' "HU missing pin for $CoordHint"
  }
  return $raw
}

function ExpectNoPin([string]$CoordHint, [int]$Sec = 12) {
  Trace "ExpectNoPin $CoordHint wait ${Sec}s"
  Start-Sleep $Sec
  $xml = Join-Path $Work 'nopin.xml'
  DumpUi $HU $xml
  $raw = Get-Content -Raw $xml
  if ($raw -match [regex]::Escape($CoordHint)) { Fail 'no-pin' "HU showed pin that should be dropped: $CoordHint" }
}

function DismissPin() {
  Trace 'DismissPin'
  $xml = Join-Path $Work 'dismiss.xml'
  DumpUi $HU $xml
  $d = FindCenter $xml 'Dismiss'
  if ($d) { Tap $HU $d.X $d.Y; Start-Sleep 1 }
}

function PhShareComponentEnabled() {
  # query-activities omits ShareActivity when the component is disabled.
  $res = Invoke-AdbTimed $PH 'shell cmd package query-activities --brief -a android.intent.action.SEND -t text/plain' 20
  return [bool]($res -match 'com\.pinnacar\.send/\.ShareActivity')
}

function AssertShareEnabled([bool]$Want) {
  $en = PhShareComponentEnabled
  Trace "ShareActivity enabled=$en want=$Want"
  if ($en -ne $Want) {
    Fail 'share-target' "ShareActivity enabled=$en expected=$Want"
  }
}

function PhoneUnpair() {
  Trace 'PhoneUnpair'
  Invoke-AdbTimed $PH 'shell am start -n com.pinnacar.send/.MainActivity' 15 | Out-Null
  Start-Sleep 2
  $xml = Join-Path $Work 'unpair.xml'
  DumpUi $PH $xml
  $row = FindCarRow $xml
  if (-not $row) { Fail 'unpair' 'car row missing' }
  Trace "PhoneUnpair tap row at $($row.X),$($row.Y) text=$($row.Text)"
  Tap $PH $row.X $row.Y
  Start-Sleep 1
  DumpUi $PH $xml
  $u = FindCenter $xml 'Unpair' -Exact
  if (-not $u) { $u = FindCenter $xml 'إلغاء الاقتران' -Exact }
  if (-not $u) { Fail 'unpair' "Unpair action missing texts=$((UiTexts $xml) -join ' | ')" }
  Tap $PH $u.X $u.Y
  Start-Sleep 1
  DumpUi $PH $xml
  $confirm = FindCenter $xml 'Unpair' -Exact
  if (-not $confirm) { $confirm = FindCenter $xml 'إلغاء الاقتران' -Exact }
  if (-not $confirm) { Fail 'unpair' 'confirm dialog Unpair button missing' }
  Trace "Confirm unpair at $($confirm.X),$($confirm.Y)"
  Tap $PH $confirm.X $confirm.Y
  Start-Sleep 5
  DumpUi $PH $xml
  $raw = Get-Content -Raw $xml
  if ($raw -notmatch 'Waiting for a pairing|Connect a device|Connect this device|wizard|اربط|بانتظار مسح') {
    if ($raw -notmatch 'Not paired|غير مقترن') {
      Fail 'unpair' 'wizard / unpaired UI missing after confirm'
    }
  }
  if (PhIsPaired) { Fail 'unpair' 'prefs still have pairings' }
  AssertShareEnabled $false
}

function HuRevokeFirstDevice() {
  Trace 'HuRevokeFirstDevice'
  OpenHuSettings
  $rev = FindInSettings 'Revoke' -Exact -MaxDown 5
  if (-not $rev) { Fail 'revoke' 'Revoke missing (need ALLOWED/BLOCKED device)' }
  Tap $HU $rev.X $rev.Y
  Start-Sleep 2
  $id = PhDeviceId
  $st = HuDeviceStatus $id
  Trace "after Revoke tap prefs status=$st"
  if ($st -ne 'missing') {
    DumpUi $HU (Join-Path $Work 'revoke-retry.xml')
    $rev2 = FindCenter (Join-Path $Work 'revoke-retry.xml') 'Revoke' -Exact
    if ($rev2) { Tap $HU $rev2.X $rev2.Y; Start-Sleep 2 }
  }
  LeaveSettingsToPin
}

# Block from Settings list (PENDING row) — does not depend on pin-card foreground races.
function HuBlockPendingDevice() {
  Trace 'HuBlockPendingDevice'
  OpenHuSettings
  $block = FindInSettings 'Block' -Exact -MaxDown 5
  if (-not $block) { Fail 'block' 'Block missing on Settings (need PENDING device)' }
  Tap $HU $block.X $block.Y
  Start-Sleep 2
  $st = HuDeviceStatus (PhDeviceId)
  Trace "after Block tap prefs status=$st"
  if ($st -ne 'blocked') { Fail 'block' "status want blocked got $st" }
  LeaveSettingsToPin
}

# ===== Install =====
Trace '=== EDGE SUITE START ==='
adb -s $HU logcat -c 2>$null | Out-Null
$apkHu = Get-ChildItem (Join-Path $Root 'app\build\outputs\apk\debug') -Filter 'Pinnacar_HUT_*.apk' | Sort-Object LastWriteTime -Descending | Select-Object -First 1 -ExpandProperty FullName
$apkPh = Get-ChildItem (Join-Path $Root 'send\build\outputs\apk\debug') -Filter 'Pinnacar_Phone_*.apk' | Sort-Object LastWriteTime -Descending | Select-Object -First 1 -ExpandProperty FullName
if (-not $apkHu -or -not $apkPh) { Fail 'install' 'missing named APKs' }
Trace "install HU=$apkHu"
# Uninstall phone first so ShareActivity resets to manifest enabled=false (install -r keeps prior component state).
adb.exe -s $PH uninstall com.pinnacar.send 2>$null | Out-Null
adb.exe -s $HU install -r $apkHu | Out-Null
adb.exe -s $PH install $apkPh | Out-Null
adb.exe -s $HU shell pm grant com.pinnacar.app android.permission.POST_NOTIFICATIONS 2>$null | Out-Null
AssertShareEnabled $false
Pass 'install (Share disabled until pair)'

# ===== 1. Baseline =====
ResetChannel
$pairUrl = CapturePairUrl
PairPhone $pairUrl
$idBefore = PhDeviceId
if (-not $idBefore) { Fail 'deviceId' 'missing after pair' }
Pass "baseline-pair deviceId=$idBefore"
AssertShareEnabled $true
Pass 'share-target enabled after pair'

# HU should leave setup-empty state after first Approve path starts — check setup CTA before first pin
LeaveSettingsToPin
$xmlSetup = Join-Path $Work 'hu-setup.xml'
DumpUi $HU $xmlSetup
# After reset+pair but before first pin, devices list still empty → setup hint OK
# (first pin creates PENDING). Either setup or waiting is fine pre-pin.
Trace ("HU idle texts: " + ((UiTexts $xmlSetup | Select-Object -First 8) -join ' | '))

SharePin 'https://maps.google.com/?q=25.1111,51.1111'
ExpectPin '25.1111' -NeedApprove | Out-Null
Pass 'baseline-first-pin-needs-Approve'
DismissPin
SharePin 'https://maps.google.com/?q=25.2222,51.2222'
ExpectPin '25.2222' | Out-Null
Pass 'baseline-second-pin-no-Approve'
DismissPin

# ===== 2. Client Unpair → HU revoke =====
$status = HuDeviceStatus $idBefore
if ($status -ne 'allowed') { Fail 'unpair-intent' "HU status before unpair want allowed got $status" }
PhoneUnpair
if (PhIsPaired) { Fail 'unpair-intent' 'still paired after unpair' }
Pass 'client-unpair clears pairing'
# Best-effort unpair command should revoke on HU (wait for ntfy)
$revoked = $false
for ($i = 0; $i -lt 20; $i++) {
  $st = HuDeviceStatus $idBefore
  Trace "wait revoke after unpair prefs=$st ($i)"
  if ($st -eq 'missing') { $revoked = $true; break }
  Start-Sleep 2
}
if (-not $revoked) { Fail 'unpair-intent' "HU should forget device after client unpair (got $(HuDeviceStatus $idBefore))" }
if (HuIsRevoked $idBefore) { Fail 'unpair-intent' 'client unpair must not denylist' }
Pass 'client-unpair forgets HU allowlist (not denylist)'

# ===== 3. Share while unpaired (component disabled) =====
AssertShareEnabled $false
# Explicit component start should not deliver a pin (disabled / unpaired)
SharePin 'https://maps.google.com/?q=25.3333,51.3333'
ExpectNoPin '25.3333' 10
Pass 'share-while-unpaired: no HU pin + Share disabled'

# ===== 4. Re-pair same channel → new deviceId + Approve =====
PairPhone $pairUrl
AssertShareEnabled $true
$idAfterRepair = PhDeviceId
if ($idAfterRepair -eq $idBefore) { Fail 're-pair' 'expected new deviceId on pair after unpair' }
Pass "share-target re-enabled after re-pair deviceId=$idAfterRepair"
SharePin 'https://maps.google.com/?q=25.4444,51.4444'
ExpectPin '25.4444' -NeedApprove | Out-Null
Pass 're-pair-after-client-unpair: Approve required (new deviceId)'
DismissPin

# ===== 5. HU Revoke → denylist; no Approve; client forced re-pair =====
$idRevoked = PhDeviceId
HuRevokeFirstDevice
$st = HuDeviceStatus $idRevoked
if ($st -ne 'missing') { Fail 'revoke' "device still listed: $st" }
if (-not (HuIsRevoked $idRevoked)) { Fail 'revoke' 'revoked_ids missing deviceId' }
Pass 'hu-revoke removes device and denylists'
SharePin 'https://maps.google.com/?q=25.5555,51.5555'
ExpectNoPin '25.5555' 14
$xmlPin = Join-Path $Work 'nopin.xml'
# Exact Approve button only — setup hint text also contains the word "Approve".
if (FindCenter $xmlPin 'Approve' -Exact) {
  Fail 'revoke-gate' 'Approve button must not appear for denylisted device'
}
if ((HuDeviceStatus $idRevoked) -ne 'missing') {
  Fail 'revoke-gate' "denylisted id returned to allowlist: $(HuDeviceStatus $idRevoked)"
}
$cleared = $false
for ($i = 0; $i -lt 12; $i++) {
  if (-not (PhIsPaired)) { $cleared = $true; break }
  Start-Sleep 1
}
if (-not $cleared) { Fail 'revoke-client' 'client still paired after revoked send' }
AssertShareEnabled $false
Pass 'after-revoke: no Approve; client cleared pairing'
PairPhone $pairUrl
$idAfterRevokeRepair = PhDeviceId
if ($idAfterRevokeRepair -eq $idRevoked) { Fail 'revoke-repair' 'expected new deviceId after revoke re-pair' }
SharePin 'https://maps.google.com/?q=25.5556,51.5556'
ExpectPin '25.5556' -NeedApprove | Out-Null
Pass 're-pair after HU revoke: new deviceId + Approve'
DismissPin

# ===== 6. Allowlisted + Block via Settings =====
SharePin 'https://maps.google.com/?q=25.6666,51.6666'
ExpectPin '25.6666' | Out-Null
Pass 'after-approve: allowlisted send needs no Approve'
DismissPin

# Pending row for Block: client unpair (forget) + re-pair new id + first pin
PhoneUnpair
PairPhone $pairUrl
$idPending = PhDeviceId
SharePin 'https://maps.google.com/?q=25.7777,51.7777'
$pendingOk = $false
for ($i = 0; $i -lt 20; $i++) {
  $st = HuDeviceStatus $idPending
  Trace "wait pending prefs=$st ($i)"
  if ($st -eq 'pending') { $pendingOk = $true; break }
  Start-Sleep 2
}
if (-not $pendingOk) { Fail 'block-setup' "device never became pending after share (got $(HuDeviceStatus $idPending))" }
HuBlockPendingDevice
Pass 'hu-block from Settings pending row'
SharePin 'https://maps.google.com/?q=25.8888,51.8888'
ExpectNoPin '25.8888' 12
Pass 'blocked device pins are dropped'
HuRevokeFirstDevice
if (-not (HuIsRevoked $idPending)) { Fail 'revoke' 'blocked device not denylisted after Revoke' }
Pass 'revoke blocked device (denylist)'

# ===== 7. HU Reset =====
ResetChannel
LeaveSettingsToPin
$xmlEmpty = Join-Path $Work 'hu-empty.xml'
DumpUi $HU $xmlEmpty
$emptyRaw = Get-Content -Raw $xmlEmpty
if ($emptyRaw -notmatch 'Open Settings to pair|No phones paired|فتح الإعدادات|لا توجد هواتف') {
  Fail 'setup-empty' 'HU missing setup empty-state after reset'
}
Pass 'hu-setup empty state after reset'
SharePin 'https://maps.google.com/?q=25.9999,51.9999'
ExpectNoPin '25.9999' 12
Pass 'after-hu-reset: stale client pairing cannot deliver'
# Drop the dead pairing so Share picks the new channel car (multi-car keeps stale otherwise).
if (PhIsPaired) { PhoneUnpair }
$pairUrl2 = CapturePairUrl
PairPhone $pairUrl2
SharePin 'https://maps.google.com/?q=26.0001,51.0001'
ExpectPin '26.0001' -NeedApprove | Out-Null
Pass 're-scan after reset: Approve then deliver'
DismissPin

# ===== 8. Non-map share =====
Invoke-AdbTimed $PH 'shell am start -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT hello -n com.pinnacar.send/.ShareActivity' 15 | Out-Null
ExpectNoPin 'hello' 8
Pass 'non-map share does not invent a pin'

Write-Host ''
Write-Host '======== EDGE CASE SUMMARY ========'
$Results | ForEach-Object { Write-Host $_ }
Trace '=== ALL EDGE CASES PASSED ==='
Write-Host '======== ALL EDGE CASES PASSED ========'
Write-Host "Trace log: $TraceLog"
exit 0

