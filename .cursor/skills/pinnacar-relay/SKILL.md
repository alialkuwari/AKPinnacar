---
name: pinnacar-relay
description: >-
  Pinnacar ntfy relay, foreground service, boot start, and pin notifications.
  Use when changing RelayService, BootReceiver, ntfy listen/publish, since=
  catch-up, reconnect backoff, POST_NOTIFICATIONS, or FGS dataSync type.
---

# Pinnacar relay + FGS

Canonical files: `app/.../RelayService.kt`, `app/.../LocalPinServer.kt`,
`app/src/main/AndroidManifest.xml`, `send/.../Publisher.kt`, `sender/index.html`.

## Manifest (do not weaken)

- Permissions: `INTERNET`, `ACCESS_NETWORK_STATE`, `FOREGROUND_SERVICE`,
  `FOREGROUND_SERVICE_DATA_SYNC`, `RECEIVE_BOOT_COMPLETED`, `POST_NOTIFICATIONS`.
- Service: `android:exported="false"` and `foregroundServiceType="dataSync"`.
- Boot: `BootReceiver` exported for `BOOT_COMPLETED` only → `RelayService.start`.
- Runtime FGS: `ServiceCompat.startForeground(..., FOREGROUND_SERVICE_TYPE_DATA_SYNC)`.

## Delivery modes (`Prefs.deliveryMode`)

- `online` — ntfy long-poll only.
- `local` — JDK `LocalPinServer` `POST /pin` only (no ntfy poll).
- `auto` — local server + ntfy; Send tries LAN then ntfy.

## Listen loop (ntfy)

- Long-poll/stream: `GET {server}/{topic}/json` with `Accept: application/x-ndjson, application/json`.
- Catch-up: if `prefs.lastMessageId` set, append `?since=<id>`. Update last id on every `event=message`.
- Backoff: 1s → double → max 60s after disconnect/error. Reset to 1s after a clean session.
- Reconnect immediately when `ConnectivityManager` reports internet (`reconnectNow`).
  Abort the active `HttpURLConnection` on network lost/available so long-poll does not stall.
- After **Reset paired devices** / **Reset app**, call `RelayService.reloadChannel` (not bare
  `start`): abort the long-poll so the next `listenOnce` uses the new topic/key. `start()` alone
  leaves an active listen job on the old topic.
- `readTimeout = 0` on the stream connection; short connect timeout OK.

## Message handling

- Process ntfy `event == "message"` or local `/pin` body.
- Body is Base64 ciphertext only — never put `from` / `label` in ntfy title/headers.
- Reject blank/oversized body before decrypt.
- Decrypt via `:crypto` + `hasSeenId` / `markSeenId`.
- Device allowlist: unknown `deviceId` → PENDING (Approve/Block); BLOCKED → drop; ALLOWED → targets.
  PWA uses per-browser `web_<uuid>` (legacy blank → `web`).
- PENDING: notification only (no fullscreen intent / no bring-to-front).
- Local server: TLS on private Wi‑Fi/Ethernet IPv4 only (local CA + IP SAN leaf);
  serves bundled `sender/` + `POST /pin`; per-request HMAC; max 4 concurrent;
  rate limits; `GET /ca.crt` for optional PWA trust.
- Broadcast `ACTION_PIN` with `setPackage`; register `RECEIVER_NOT_EXPORTED`.
  PendingIntents: `FLAG_IMMUTABLE`. Notifications `VISIBILITY_PRIVATE`.

## Publish

- ntfy: `POST {server}/{topic}` text/plain ciphertext.
- Local: `POST {localUrl}/pin` same body.
- Send: offline queue 2h; generic failure toast.
---

## Anti-patterns

- Do not change FGS type away from `dataSync` without a concrete Android requirement.
- Do not log topic, key, or coordinates in release.
- Do not skip `since=` catch-up.
