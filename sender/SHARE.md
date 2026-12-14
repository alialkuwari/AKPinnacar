# Sharing notes

## Android (preferred)

Use the native **Pinnacar Client** app (`:send` module) — WhatsApp → Share → Pinnacar Client. No browser.

See root [README.md](../README.md).

## iOS / web (interim)

The HU serves this sender over **local HTTPS** (self-signed CA + IP SAN). Pair once on car Wi‑Fi; Online ntfy works afterward from anywhere.

1. HU: Delivery **Local** or **Auto**, on car Wi‑Fi → **Show web pairing QR**.
2. iPhone: scan QR in Safari. Accept the certificate warning, or open `/ca.crt` once and enable **Full Trust** (Settings → General → About → Certificate Trust Settings) for a durable Home Screen PWA.
3. WhatsApp → Share → **Pinnacar Client** (PWA), or paste a Maps link on the page.

Local lab without a head unit: copy `sender/` behind any HTTPS with a trusted cert, or install the HU CA from a real device session.
