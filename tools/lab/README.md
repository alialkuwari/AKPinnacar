# Pinnacar interactive lab

## Reality check (this PC)

| Want | Possible? |
|------|-----------|
| arm64 emulator for H9 APKs | **No** — Intel x86_64 host cannot run arm64 AVDs |
| Play Store x86_64 HU + Phone | **Yes** — lab AVD profiles `Pinnacar_HUT` / `Pinnacar_Phone` (local emulator IDs; product is Pinnacar) |
| Live send from second emu / host browser | **Yes** |

Install **Yandex Navigator / Radarbot from Play Store** (or `apks/`) on the HU AVD. The arm64 files in `apks/` are for the real H9.

## One-time setup (already done if you followed the agent)

- System image: `android-34;google_apis_playstore;x86_64`
- AVDs: local profiles still named `Pinnacar_HUT` / `Pinnacar_Phone` (4 GB RAM, Play enabled)

## Start the lab

```powershell
cd C:\Users\aak\AKPinnacar
.\gradlew.bat assembleDebug
.\tools\lab\Start-PinnacarLab.ps1
```

| Role | Serial | AVD |
|------|--------|-----|
| Car HU | `emulator-5560` | Pinnacar_HUT |
| Phone | `emulator-5562` | Pinnacar_Phone |

## Interactive flow (native share)

```powershell
adb -s emulator-5562 install -r send\build\outputs\apk\debug\Pinnacar_Phone_1.2.0.apk
```

1. **HU** — Settings → **Show pairing QR (Android app)** → copy `pinnacar://pair?t=…&k=…&s=…`
2. **Phone** — open that URI (quote it so `&` survives):  
   `adb -s emulator-5562 shell am start -a android.intent.action.VIEW -d 'pinnacar://pair?t=TOPIC&k=KEY&s=https://ntfy.sh'`
3. Simulate WhatsApp share:  
   `adb -s emulator-5562 shell am start -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT "https://maps.google.com/?q=25.3,51.5" -n com.pinnacar.send/.ShareActivity`
4. **HU** — pin card → tap Google Maps

Optional web sender (legacy): `.\tools\lab\Start-SenderLab.ps1`

## adb helpers

```powershell
$adb = "C:\Android\platform-tools\adb.exe"
& $adb -s emulator-5560 devices
& $adb -s emulator-5560 install -r apks\GoogleMaps-x86_64.apk
& $adb -s emulator-5560 shell am start -n com.pinnacar.app/.PinActivity
```
