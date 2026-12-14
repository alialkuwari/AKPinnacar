---
name: pinnacar
description: >-
  Pinnacar product map and which domain skills to load. Use for any Pinnacar /
  AKPinnacar / Pinnacar Client / HU / ntfy / pairing / maps-pin work before coding.
---

# Pinnacar — when to load what

Authoritative product brief: repo root `prompt.md` (simplicity + security).
Repo shape today: `:app` + `:send` + `:crypto` + `sender/` (see always-applied
`.cursor/rules/pinnacar-simplicity.mdc`).

## Load these project skills by task

| Task | Skill |
|------|--------|
| RelayService, FGS, ntfy listen/publish, notifications, boot | `pinnacar-relay` |
| AES-GCM, PinPayload, WIRE_VERSION, QR key fragment | `pinnacar-crypto-wire` |
| Targets, `<queries>`, geo:/Maps/Yandex, share/pair intents | `pinnacar-nav-targets` |

## Prefer over generic Android skills

Installed `.agents/skills` (Compose adaptive, profiler, screenshot E2E, Hilt
testing, etc.) are optional. Do **not** introduce multi-pane layouts, DI,
Navigation, Room, or heavy test infra unless the user explicitly asks.

Useful generics when relevant: `android-intent-security`, `android-permissions-security`,
`gradle-run` (prefer its wrapper for Gradle), `r8-analyzer` for minify issues.

## Verify

```bash
./gradlew :crypto:test :app:test :send:test
```

Web/iOS sender: HU local HTTPS (Settings → web pairing QR on car Wi‑Fi); not github.io.
