---
name: pinrouter
description: >-
  PinRouter product map and which domain skills to load. Use for any PinRouter /
  AKPinnacar / Send to Car / HU / ntfy / pairing / maps-pin work before coding.
---

# PinRouter — when to load what

Authoritative product brief: repo root `prompt.md` (simplicity + security).
Repo shape today: `:app` + `:send` + `:crypto` + `sender/` (see always-applied
`.cursor/rules/pinrouter-simplicity.mdc`).

## Load these project skills by task

| Task | Skill |
|------|--------|
| RelayService, FGS, ntfy listen/publish, notifications, boot | `pinrouter-relay` |
| AES-GCM, PinPayload, WIRE_VERSION, QR key fragment | `pinrouter-crypto-wire` |
| Targets, `<queries>`, geo:/Maps/Yandex, share/pair intents | `pinrouter-nav-targets` |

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

Hosted sender: https://alialkuwari.github.io/AKPinnacar/
