# Agent notes — PinRouter / AKPinnacar

Read `prompt.md` and `.cursor/rules/pinrouter-simplicity.mdc` first.

## Skills to load

| When | Skill |
|------|--------|
| Any PinRouter task | `.cursor/skills/pinrouter` |
| Relay / FGS / ntfy / notifications | `.cursor/skills/pinrouter-relay` |
| AES-GCM / WIRE_VERSION / pairing fragment | `.cursor/skills/pinrouter-crypto-wire` |
| Targets / geo: / share / pair intents | `.cursor/skills/pinrouter-nav-targets` |

Optional installed generics under `.agents/skills/` (see `skills-lock.json`): use `android-intent-security`, `android-permissions-security`, or `gradle-run` when those topics apply. Do not pull in adaptive layouts, Hilt, or screenshot E2E stacks unless the user asks.

## Verify

```bash
./gradlew :crypto:test :app:test :send:test
```
