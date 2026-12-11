# Sharing notes

## Android (preferred)

Use the native **Send to Car** app (`:send` module) — WhatsApp → Share → Send to Car. No browser.

See root [README.md](../README.md).

## iOS / web

Hosted PWA (GitHub Pages):

**https://alialkuwari.github.io/AKPinnacar/**

1. On the car: Settings → set **iOS / web sender URL** if needed (defaults to the URL above on fresh installs) → **Show web pairing QR**.
2. On iPhone: scan the QR (or open the fragment URL) in Safari → Add to Home Screen for share target.
3. WhatsApp → Share → **Send to Car** (PWA), or paste a link on the page.

Local lab without Pages: `.\tools\lab\Start-SenderLab.ps1` then point the HU at `http://<pc-lan-ip>:8765/` (HTTPS preferred for install/share target).
