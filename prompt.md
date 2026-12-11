PinRouter


Role

You are a senior Android engineer (Kotlin, Jetpack Compose, Android intents, car head units). Simplicity is the top priority. Choose the simplest solution that works. Write complete, compilable code with no placeholders or TODOs.

Simplicity Rules (Hard Limits)

• Modules (fixed): `:app` (HU, Compose M3), `:send` (phone Share target, Views), `:crypto` (pure Kotlin AES-GCM + PinPayload). Plus `sender/index.html` (vanilla JS PWA). No further modules.
• No dependency-injection framework, no Room, no navigation library.
• HU screens: Pin card (chooser) and Settings only. Phone: Main + translucent Share activity.
• Dependencies: AndroidX core/activity/lifecycle, Compose M3 (`:app` only), coroutines, ZXing. JDK for networking and crypto. Ask before adding anything else.
• Store settings and state in SharedPreferences. If a feature isn't listed below (or already shipped by explicit request), don't build it.

Required Skills & References

Project skills (prefer these): `pinrouter`, `pinrouter-relay`, `pinrouter-crypto-wire`, `pinrouter-nav-targets`. Rule: `.cursor/rules/pinrouter-simplicity.mdc`.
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

One shared car has an Android head unit (HU) with internet. Google Maps works on it. Drivers use both Android phones and iPhones, and they mostly share Google Maps links in WhatsApp. Running WhatsApp on the HU is ruled out: there's no spare phone number for the car, and nobody wants to link their personal account to it. Existing tools (GeoShare, ntfy, Send to Navigation, Map2Geo) each do one part. PinRouter does the whole job in one simple app.

How It Works

1. Pair once: HU Settings shows a QR. Android phones scan `pinrouter://pair?…` into the Send to Car app; iPhone/browser scan the web QR (`#t=&k=&s=`) into the hosted PWA.
2. Send: Android → system Share → Send to Car. iPhone/browser → paste into the PWA and Send.
3. Relay: ciphertext posts to an ntfy topic (ntfy.sh by default, configurable).
4. Receive: HU listens and shows a big card → target buttons for installed maps apps + Dismiss.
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

• A foreground service listens to the ntfy JSON stream while the HU is on. It starts on boot and when the app opens.
• Reconnect: exponential backoff (1 s up to 60 s), and reconnect immediately when the network comes back.
• Catch-up: on reconnect, fetch missed messages with since=<last message id>.
• New pin: if the app is open, show the card. Otherwise, show a heads-up notification that opens the card.

4. Sender Web Page (one index.html, vanilla JS)

• A text box, an optional label field, a Send button, and a status line ("Sent ✓", "Queued", or "Failed").
• Reads the topic, key, and server from the URL #fragment on first open and saves them in localStorage.
• Offline: if a send fails, keep the message in localStorage and retry when the phone is back online or the page is reopened. Messages expire after 2 hours.

5. Settings Screen

• Pairing QR code (shown only when tapped) and a Reset car channel button.
• Google Maps mode: Navigate or Preview.
• Radarbot toggle and app picker.
• Relay server URL.

Security & Privacy (Minimum Required)

• End-to-end encryption: AES-256-GCM, with the key created on the HU using SecureRandom. The key is shared only through the QR code's URL #fragment, which never reaches any server. The relay sees only ciphertext.
• Payload:
json
{ "v": 1, "id": "<uuid>", "text": "...", "label": "...", "from": "...", "ts": 0 }
Use code with caution.
• Drop any message that fails to decrypt, is larger than 4 KB, is older than 2 hours, or has an id already seen.
• Never launch a URI that came from the payload. Extract only lat, lon, and label, then build the target URI inside the app.
• Reset car channel creates a new topic and key, so old pairings stop working.
• android:allowBackup="false". Don't log coordinates or keys in release builds. Notifications use VISIBILITY_PRIVATE.
• Don't put sender names or labels in ntfy headers; keep them inside the encrypted payload.

Must-Work Scenarios

• An iPhone user pastes a Google short link into the page. The HU card appears, and tapping Yandex Navigator routes there.
• Raw Arabic-digit coordinates ٢٥٫٤١٢٣، ٥١٫١٩٨٧ route correctly with no internet.
• A pin is sent while the HU is off. It appears exactly once after the car starts.
• The sender has no signal. The pin is queued and sent automatically later.
• A target app isn't installed. Its button is hidden, and nothing crashes.
• A forged, replayed, or intent:// payload is ignored.

Not in v1 (Do NOT Build)

History, Apple Shortcut, extra map apps (Waze, OsmAnd, and so on), DMS parsing, Yandex web link parsing, auto-open without asking, debug screens, themes, self-hosting guides, and analytics of any kind.
(Arabic + language picker already shipped by request — do not expand further locales unless asked.)

Deliverables

• Gradle files and AndroidManifest.xml:
	• <queries> for the 3 packages and their schemes.
	• Permissions: INTERNET, ACCESS_NETWORK_STATE, FOREGROUND_SERVICE plus the type-specific permission, RECEIVE_BOOT_COMPLETED, POST_NOTIFICATIONS.
• Kotlin source: Parser.kt, LinkExpander.kt, Crypto.kt, Targets.kt, RelayService.kt, PinActivity.kt, SettingsActivity.kt, Prefs.kt.
• sender/index.html.
• JUnit tests for the parser (all formats, Arabic digits), crypto round-trip and tampering, and payload rejection rules.
• A short README covering build and sideload, hosting the sender page, and pairing.

Response Format

Put each file in its own fenced code block with its path. Write complete files. If the output is too long for one response, split it into numbered parts and end each part with "Continue with Part N".