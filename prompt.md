Pinnacar


Role

You are a senior Android engineer (Kotlin, Jetpack Compose, Android intents, car head units). Simplicity is the top priority. Choose the simplest solution that works. Write complete, compilable code with no placeholders or TODOs.
Product names: **Pinnacar Server** (head unit) and **Pinnacar Client** (phone). Arabic UI keeps its existing translated labels (do not replace them with English).

Simplicity Rules (Hard Limits)

• Modules (fixed): `:app` (HU, Compose M3), `:send` (phone Share target, Views), `:crypto` (pure Kotlin AES-GCM + PinPayload). Plus `sender/index.html` (vanilla JS PWA). No further modules.
• No dependency-injection framework, no Room, no navigation library.
• HU screens: Pin card (chooser) and Settings only. Phone: Main + translucent Share activity.
• Dependencies: AndroidX core/activity/lifecycle, Compose M3 (`:app` only), coroutines, ZXing. JDK for networking and crypto. Ask before adding anything else.
• Store settings and state in SharedPreferences. If a feature isn't listed below (or already shipped by explicit request), don't build it.

Required Skills & References

Project skills (prefer these): `pinnacar`, `pinnacar-relay`, `pinnacar-crypto-wire`, `pinnacar-nav-targets`. Rule: `.cursor/rules/pinnacar-simplicity.mdc`.
Use only documented APIs. If a vendor scheme isn't documented, add // VERIFY ON DEVICE and always fall back to geo:.
• Kotlin + coroutines, Jetpack Compose (Material 3)
• Android intents and package visibility (<queries>, resolveActivity)
• Foreground services (API 34 foregroundServiceType) and notifications (API 33+)
• Google Maps Intents for Android (developer.android.com)
• Yandex app-launch URL schemes (yandex.com/dev)
• ntfy publish/subscribe and since= (docs.ntfy.sh)
• AES-GCM with WebCrypto (MDN) and javax.crypto
• JUnit 5
• Installed Agent Skills are guidance, not a mandate for new architecture (no multi-pane / Hilt / E2E harness unless asked).

Background

One shared car has an Android head unit (HU) with internet. Google Maps works on it. Drivers use both Android phones and iPhones, and they mostly share Google Maps links in WhatsApp. Running WhatsApp on the HU is ruled out: there's no spare phone number for the car, and nobody wants to link their personal account to it. Existing tools (GeoShare, ntfy, Send to Navigation, Map2Geo) each do one part. Pinnacar does the whole job in one simple app.

How It Works

1. Pair once: HU Settings shows a QR (no PIN). Android phones use Pinnacar Client → Scan pairing QR (`pinnacar://pair#…`, secrets in fragment). iPhone/browser scan the web QR (`#t=&k=&s=`) into the HU local HTTPS PWA. The phone stays unapproved until the HU taps Approve (Share stays hidden until then).
2. Send: Android → system Share → Pinnacar Client. iPhone/browser → paste into the PWA and Send.
3. Delivery (Settings): **Online** (ntfy), **Local Wi‑Fi** (Android → HU LAN `POST /pin`), or **Auto** (local then ntfy). Ciphertext only on the wire.
4. Receive: HU decrypts; first pin from a new `deviceId` asks Approve/Block. Then shows the pin card → map target buttons + Dismiss.
5. Open: Tapping a button launches that app with the destination.
The HU also appears in the Android Share sheet (ACTION_SEND text), so links opened on the HU go to the same card.

Inspiration

Behavior only; don't copy code; GeoShare is GPL-3.0.
• GeoShare: how to pull coordinates out of Google and Apple Maps links, including short links.
• ntfy: a simple HTTP relay where the topic name acts as the secret.
• Send to Navigation / Map2Geo: one tap from a link to a list of target apps.

Features (v1, Complete List)


1. Parser (plain Kotlin, no Android imports)

• Normalize text: convert Arabic-Indic digits (٠-٩) and ٫ ، to ASCII, and trim whitespace.
• Extract coordinates from, in this order:
	1. geo: URIs.
	2. Google URL patterns: !3d<lat>!4d<lon>, q=, daddr=, destination=, @lat,lon.
	3. Apple Maps links: ll=, q=, daddr=.
	4. Raw pairs such as 25.2854, 51.5310, with at least 3 decimal places each.
• Short links (maps.app.goo.gl, goo.gl/maps):
	• Follow redirects manually: maximum 5 hops, 4 s timeout, https only, and only to *.google.com / goo.gl / maps.apple.com.
	• Re-parse every URL along the way, and unwrap continue=.
	• If no coordinates are found, read the first 256 KB of the final page and parse og:url or embedded coordinates.
• No coordinates found: fall back to geo:0,0?q=<place name>.
• Validate |lat| <= 90 and |lon| <= 180. Format numbers with Locale.US to 6 decimal places.
• Label: use the payload label, else the place name from the URL, else "Shared pin". Maximum 60 characters.

2. Targets (only show the ones that are installed)

• Google Maps (com.google.android.apps.maps): google.navigation:q=<lat>,<lon>. One toggle in Settings switches this to preview mode: geo:0,0?q=<lat>,<lon>(<label>).
• Yandex Navigator (ru.yandex.yandexnavi): yandexnavi://build_route_on_map?lat_to=<lat>&lon_to=<lon>.
• Yandex Maps (ru.yandex.yandexmaps): package-scoped geo:<lat>,<lon>?q=<lat>,<lon>(<label>).
• Fallback for every target: package-scoped geo:, then generic geo:. Wrap each attempt in try/catch, and never crash.
• Radarbot: when installed, show a chooser button on the pin card (same pattern as other targets; package configurable in Settings).

3. Relay Listener (HU)

• A foreground service listens while the HU is on (boot + app open). Modes: ntfy and/or local JDK HTTP `POST /pin`.
• Reconnect: exponential backoff (1 s up to 60 s), abort long-poll on network change, reconnect immediately.
• Catch-up: on reconnect, fetch missed messages with since=<last message id>.
• New pin: device allowlist gate, then card (or heads-up if background).

4. Sender Web Page (one index.html, vanilla JS)

• Online (ntfy) only. Text box, optional label, Send, status. WIRE_VERSION 2 + `deviceId: "web"`.
• Reads topic/key/server from URL #fragment; saves in localStorage. Client 4 KB cap.
• Offline queue in localStorage; retry when online. Messages expire after 2 hours.

5. Settings Screen

• Delivery mode: Online / Local / Auto. LAN URL status.
• Pairing QR (Android + web); first-device Approve on HU; Reset paired devices; Reset app (double confirm).
• Paired devices list (Approve / Block / Revoke).
• Google Maps Navigate or Preview; Radarbot package; relay server. Web pairing QR only (no URL field; secrets in fragment).

Security & Privacy (Minimum Required)

• End-to-end encryption: AES-256-GCM, key from SecureRandom on the HU. Shared only via QR **#fragment** (+ Android PIN hash `ph`). Never posted to a server.
• AES key at rest in EncryptedSharedPreferences.
• Payload v2: `{ "v", "id", "text", "label", "from", "ts", "deviceId" }`.
• Drop fail-decrypt, >4 KB, >2 h age, replay id. Blocked devices dropped.
• Never launch a URI from the payload; build targets in-app from lat/lon/label.
• Reset channel → new topic/key + cleared devices. Revoke can drop one device without full reset.
• android:allowBackup="false". No key/coord logs. Notifications VISIBILITY_PRIVATE. No names in ntfy headers.

Must-Work Scenarios

• An iPhone user pastes a Google short link into the page. The HU card appears, and tapping Yandex Navigator routes there.
• Raw Arabic-digit coordinates ٢٥٫٤١٢٣، ٥١٫١٩٨٧ route correctly with no internet.
• A pin is sent while the HU is off. It appears exactly once after the car starts.
• The sender has no signal. The pin is queued and sent automatically later.
• A target app isn't installed. Its button is hidden, and nothing crashes.
• A forged, replayed, or intent:// payload is ignored.

Not in v1 (Do NOT Build)

History, Apple Shortcut, auto-open without asking, debug screens, themes, self-hosting guides, analytics, DI/Room/Navigation, and new locales beyond EN/AR.
Parser already covers more map vendors (Waze, OSM family, HERE, Mapy, 2GIS, Plus Codes, DMS, Yandex links) — do not expand Targets (chooser apps) unless asked.
Arabic + language picker already shipped by request.

Shipped shape (operator truth; prefer README for build steps)

• Modules: `:app` (HU), `:send` (phone Share), `:crypto` (AES-GCM v2), plus `sender/` PWA.
• Delivery: online / local Wi‑Fi (Android) / auto. Device allowlist (Approve gates accidental QR scans).
• HU: Pin card + Settings. Phone: Main + Share. Relay FGS + boot + LocalPinServer.
• JUnit: crypto, Parser, LinkExpander, pairing/publish helpers. CI: tests + assembleDebug/Release.
• Web/iOS sender: HU local HTTPS (bundled `sender/`); not GitHub Pages.