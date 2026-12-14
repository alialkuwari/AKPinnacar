# Pinnacar

Android **head-unit** app that receives encrypted map pins over [ntfy](https://ntfy.sh) and opens Google Maps / Yandex with one tap.

Android **phones** use a tiny companion app, **Pinnacar Client**, in the system share sheet (WhatsApp → Share → Pinnacar Client). No browser.

## Build

Requirements: Android SDK, JDK 17.

```bash
./gradlew assembleDebug
```

| APK | Path |
|-----|------|
| Head unit (Pinnacar Server) | `app/build/outputs/apk/debug/Pinnacar_HUT_<version>.apk` |
| Phone (Pinnacar Client) | `send/build/outputs/apk/debug/Pinnacar_Phone_<version>.apk` |

Shared AES-GCM wire format lives in the `:crypto` module (keep in sync with `sender/index.html` `WIRE_VERSION`).

### Release build / signing

Release builds enable R8 minify. Both `:app` and `:send` load signing from a local file (never commit secrets):

1. Create a keystore (once):

```bash
keytool -genkey -v -keystore pinnacar.keystore -alias pinnacar -keyalg RSA -keysize 2048 -validity 10000
```

2. Copy [`keystore.properties.example`](keystore.properties.example) → `keystore.properties` (gitignored) and fill in:

```properties
PINNACAR_STORE_FILE=pinnacar.keystore
PINNACAR_STORE_PASSWORD=…
PINNACAR_KEY_ALIAS=pinnacar
PINNACAR_KEY_PASSWORD=…
```

You can also set the same `PINNACAR_*` keys in `~/.gradle/gradle.properties` or the environment. Shared logic: [`gradle/pinnacar-signing.gradle`](gradle/pinnacar-signing.gradle).

3. Build:

```bash
./gradlew assembleRelease
```

| APK | Path |
|-----|------|
| HU release | `app/build/outputs/apk/release/app-release.apk` |
| Phone release | `send/build/outputs/apk/release/send-release.apk` |

Without `keystore.properties`, `assembleRelease` still runs but the APK is **unsigned** (not installable). Sideload on H9 after signing: `adb install -r app/build/outputs/apk/release/app-release.apk`.

## Android phone → car (no browser)

1. Install **Pinnacar Client** on the phone: `adb install -r send/build/outputs/apk/debug/Pinnacar_Phone_1.2.0.apk`
2. Install **Pinnacar Server** on the HU; open Settings → pick **Delivery mode** → **Show pairing QR (Android app)**.
3. Scan the QR with the phone camera → **Paired ✓** (no PIN).
4. First pin from that phone: HU asks **Approve** / **Block** (gates accidental QR scans).
5. WhatsApp (or Maps/Chrome): **Share** → **Pinnacar Client** → toast **Sent to car ✓** (or queued if offline).
6. HU pin card → tap Google Maps / Yandex / …

Pairing uses `pinnacar://pair#t&k&s&m&l&c` (secrets in the **fragment** only; AES key never goes to a web server). `c` pins the HU TLS certificate for Local HTTPS.

**Delivery modes (HU Settings):** Online (ntfy) · Local Wi‑Fi (Android→HU LAN HTTPS + HMAC) · Auto (local then ntfy).

For **iOS / browser** (interim until a native iOS app): set HU to Local or Auto on car Wi‑Fi, then **Show web pairing QR**. The HU serves the sender over **local HTTPS** (self-signed CA). Browse after accepting the cert, or install `/ca.crt` once (iOS: Full Trust) for a durable Home Screen PWA. After pairing, Online sends go via ntfy from anywhere. Prefer **Pinnacar Client** on Android.

## Sideload on the head unit

1. Enable developer options and USB debugging.
2. `adb install -r app/build/outputs/apk/debug/Pinnacar_HUT_1.2.0.apk`
3. Open Pinnacar Server once and grant notifications if asked.
4. The relay listener starts on open and on boot.

## Settings (HU)

- **Delivery mode** — Online / Local Wi‑Fi / Auto; shows current LAN URL when available.
- **Paired devices** — Approve / Block / Revoke without a full channel reset.
- **Reset paired devices** — new topic and key; clears devices; old pairings stop working (other settings kept).
- **Reset app** — full wipe (double confirm); all settings and secrets cleared.
- **Google Maps** — Navigate or Preview.
- **Radarbot** — pin-card button when installed. Default `com.vialsoft.radarbot_free`.
- **H9 Yandex** — Automotive Navi `ru.yandex.yandexnavi.auto`, then phone Yandex packages.
- Future nav apps: append a `NavAppSpec` in `Targets` — installed packages become chooser buttons automatically.
- **Relay server** — default `https://ntfy.sh`.
- **Web / iOS pairing QR** — HU local HTTPS sender + secret fragment (needs car Wi‑Fi / Local|Auto); shows cert fingerprint; optional `/ca.crt`.

### WhatsApp share (what we use)

| User sees | Android intent | Our app |
|-----------|----------------|---------|
| **Share / Send to** | `ACTION_SEND` + `text/plain` | **Yes** — `ShareActivity` |
| Open with | `ACTION_VIEW` | Only for pairing (`pinnacar://pair`) |

Lab: open the **system Share sheet** (no `-n` component), then **Pinnacar Client** → **Just once**:

```powershell
adb -s emulator-5562 shell am start -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT "https://maps.google.com/?q=25.3,51.5"
# then tap Pinnacar Client / Just once on the phone emulator
```

Real phone: WhatsApp → Share → **Pinnacar Client**.

### When a pin arrives (HU)

| HU state | What happens |
|----------|----------------|
| App open | Pin card updates in place (no extra notification) |
| App in background / on Home | **System notification** (channel `pins`) **and** pin card is brought to the front |

`RelayService` keeps listening while the UI is closed (foreground service + boot start).

### Language / RTL

Both **Pinnacar Server** and **Pinnacar Client** support:

- **System default** (auto-detect device locale; Arabic → RTL)
- **English**
- **العربية** (full UI + RTL)

Change under Settings (HU) or the language spinner (phone app).

## Share on the head unit

Pinnacar also appears in the HU share sheet for plain text (links opened in the car browser).

## Parser formats

Offline extraction: `geo:`, Google, Apple, Yandex, Waze, OSM / OsmAnd, HERE, Magic Earth, Mapy.com, 2GIS, Plus Codes, DMS, raw pairs, Arabic-Indic digits. Short links are expanded over HTTPS for allowed hosts.

## Tests

```bash
./gradlew :crypto:test :app:test :send:test
```

CI runs the same on push/PR to `main` (see `.github/workflows/android.yml`).

## Interactive lab

```powershell
.\gradlew.bat assembleDebug
.\tools\lab\Start-PinnacarLab.ps1
# on Phone AVD:
adb -s emulator-5562 install -r send\build\outputs\apk\debug\Pinnacar_Phone_1.2.0.apk
```

See [tools/lab/README.md](tools/lab/README.md).
