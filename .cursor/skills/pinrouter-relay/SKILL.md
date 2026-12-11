---
name: pinrouter-relay
description: >-
  PinRouter ntfy relay, foreground service, boot start, and pin notifications.
  Use when changing RelayService, BootReceiver, ntfy listen/publish, since=
  catch-up, reconnect backoff, POST_NOTIFICATIONS, or FGS dataSync type.
---

# PinRouter relay + FGS

Canonical files: `app/.../RelayService.kt`, `app/src/main/AndroidManifest.xml`,
`send/.../Publisher.kt`, `sender/index.html` (publish).

## Manifest (do not weaken)

- Permissions: `INTERNET`, `ACCESS_NETWORK_STATE`, `FOREGROUND_SERVICE`,
  `FOREGROUND_SERVICE_DATA_SYNC`, `RECEIVE_BOOT_COMPLETED`, `POST_NOTIFICATIONS`.
- Service: `android:exported="false"` and `foregroundServiceType="dataSync"`.
- Boot: `BootReceiver` exported for `BOOT_COMPLETED` only → `RelayService.start`.

## Listen loop

- Long-poll/stream: `GET {server}/{topic}/json` with `Accept: application/x-ndjson, application/json`.
- Catch-up: if `prefs.lastMessageId` set, append `?since=<id>`. Update last id on every `event=message`.
- Backoff: 1s → double → max 60s after disconnect/error. Reset to 1s after a clean session.
- Reconnect immediately when `ConnectivityManager` reports internet (`reconnectNow`).
- `readTimeout = 0` on the stream connection; short connect timeout OK.

## Message handling

- Only process ntfy lines with `event == "message"`.
- Body is Base64 ciphertext only — never put `from` / `label` in ntfy title/headers.
- Reject blank body or body > 4 KB before decrypt.
- Decrypt via `:crypto` `Crypto.decryptAndValidate` + `prefs.hasSeenId` / `markSeenId`.
- Deliver: broadcast `ACTION_PIN` with `setPackage(packageName)` (never implicit
  global). Register with `RECEIVER_NOT_EXPORTED`. If UI foreground → no notification.
  Else heads-up on channel `pins` (`IMPORTANCE_HIGH`, `VISIBILITY_PRIVATE`) and bring
  `PinActivity` forward (API 34+ prefer `PendingIntent` + background-start allowed).
  PendingIntents: `FLAG_IMMUTABLE`.

## Notifications

- Channel `relay`: low importance, ongoing FGS notification.
- Channel `pins`: high importance, private lockscreen visibility.
- Always `VISIBILITY_PRIVATE`. Never put coordinates or keys in notification text.

## Publish (phone / PWA)

- `POST {server}/{topic}` with body = Base64 ciphertext, `Content-Type: text/plain`.
- Same wire format as `:crypto`. No plaintext metadata in headers.
---

## Anti-patterns

- Do not change FGS type away from `dataSync` without a concrete Android requirement.
- Do not log topic, key, or coordinates in release.
- Do not skip `since=` catch-up — duplicate-or-miss pins violate must-work scenarios.
