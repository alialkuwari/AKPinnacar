---
name: pinrouter-crypto-wire
description: >-
  PinRouter AES-256-GCM wire format shared by :crypto, Send to Car, and
  sender/index.html. Use when changing encrypt/decrypt, PinPayload fields,
  WIRE_VERSION, key/QR pairing fragments, replay/age/size rejection, or WebCrypto.
---

# PinRouter crypto wire format

Canonical: `crypto/.../Crypto.kt`, `crypto/.../PinPayload.kt`,
`sender/index.html` (`WIRE_VERSION`), `send/.../Publisher.kt`, HU `Prefs` key storage.

## Format (must stay identical on all sides)

1. Payload JSON: `{ "v", "id", "text", "label", "from", "ts" }` (`v` == `WIRE_VERSION`).
2. Encrypt AES-256-GCM, 12-byte IV, 128-bit tag, no AAD.
3. Wire bytes: `IV ‖ ciphertext ‖ tag`, then Base64 (standard).
4. Kotlin: `javax.crypto` `AES/GCM/NoPadding`. JS: `crypto.subtle` AES-GCM `tagLength: 128`.

Any format change: bump `Crypto.WIRE_VERSION` **and** `WIRE_VERSION` in `sender/index.html`,
then update `crypto/src/test` round-trip + rejection tests.

## Rejection (decrypt returns null / drop)

- Key not 32 bytes; Base64 decode fail; ciphertext > 4 KB; IV missing.
- Decrypt/auth failure (tamper).
- Missing/blank `id`; `alreadySeen(id)`; age > 2 hours vs `ts`.
- Never throw across the relay boundary for bad messages — drop silently.

## Key handling

- Key created on HU with `SecureRandom` (32 bytes).
- Travels only in pairing QR / deep link / URL `#fragment` (`t`, `k`, `s`) — never to a server.
- Store in SharedPreferences; never log key material in release.
- Reset channel → new topic + new key; old pairings must stop working.

## Module boundary

- `:crypto` is pure Kotlin — **no Android imports**.
- Android modules call `Crypto.encrypt` / `decryptAndValidate` / `newPayload` only.
- Keep WebCrypto path in `sender/index.html` bit-compatible with JVM tests.
---

## Anti-patterns

- Do not put sender names or labels in ntfy headers.
- Do not launch any URI found inside decrypted `text` — parse coords only, build intents in `Targets`.
- Do not “improve” IV length, tag size, or Base64 variant without a version bump + dual clients.
