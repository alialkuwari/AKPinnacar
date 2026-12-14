---
name: pinnacar-crypto-wire
description: >-
  Pinnacar AES-256-GCM wire format shared by :crypto, Pinnacar Client, and
  sender/index.html. Use when changing encrypt/decrypt, PinPayload fields,
  WIRE_VERSION, key/QR pairing fragments, replay/age/size rejection, or WebCrypto.
---

# Pinnacar crypto wire format

Canonical: `crypto/.../Crypto.kt`, `crypto/.../PinPayload.kt`,
`sender/index.html` (`WIRE_VERSION`), `send/.../Publisher.kt`, HU `Prefs` key storage.

## Format (must stay identical on all sides)

1. Payload JSON: `{ "v", "id", "text", "label", "from", "ts", "deviceId" }` (`v` == `WIRE_VERSION` = **2**).
2. Encrypt AES-256-GCM, 12-byte IV, 128-bit tag, no AAD.
3. Wire bytes: `IV ‖ ciphertext ‖ tag`, then Base64 (standard).
4. Kotlin: `javax.crypto` `AES/GCM/NoPadding`. JS: `crypto.subtle` AES-GCM `tagLength: 128`.
5. Android Send sets a stable `deviceId` UUID; PWA uses `deviceId: "web_<uuid>"` per browser (`localStorage`).

Any format change: bump `Crypto.WIRE_VERSION` **and** `WIRE_VERSION` in `sender/index.html`,
then update `crypto/src/test` round-trip + rejection tests.

## Rejection (decrypt returns null / drop)

- Key not 32 bytes; Base64 decode fail; ciphertext > 4 KB; IV missing.
- Decrypt/auth failure (tamper).
- Missing/blank `id`; `alreadySeen(id)`; age > 2 hours vs `ts`.
- Never throw across the relay boundary for bad messages — drop silently.

## Key handling

- Key created on HU with `SecureRandom` (32 bytes).
- Travels only in pairing QR / deep link **`#fragment`** (`t`, `k`, `s`, `m`, `l`, `c`) — never to a server.
- Send parser: secrets **fragment-only** (reject query `k=`). `l=` must be private-LAN **HTTPS** (HTTP only loopback/emu); `c=` is leaf SPKI SHA-256 pin.
- LAN transport HMAC (`lanSign` / `lanVerify`) is separate from `WIRE_VERSION` payload crypto.
- No on-screen pairing PIN (useless next to the QR). Accidental scans are gated by HU **Approve** on the first pin from a new `deviceId`.
- Store AES key in **EncryptedSharedPreferences**; never log key material in release.
- Reset paired devices → new topic + new key + cleared device allowlist; old pairings stop working.
- Reset app → clear all prefs + secure key store, then fresh channel (double confirm in Settings).

## Module boundary

- `:crypto` is pure Kotlin — **no Android imports**.
- Android modules call `Crypto.encrypt` / `decryptAndValidate` / `newPayload` only.
- Keep WebCrypto path in `sender/index.html` bit-compatible with JVM tests.
---

## Anti-patterns

- Do not put sender names or labels in ntfy headers.
- Do not launch any URI found inside decrypted `text` — parse coords only, build intents in `Targets`.
- Do not “improve” IV length, tag size, or Base64 variant without a version bump + dual clients.
- Do not put `k=` in the query string of `pinnacar://pair` — fragment only.
