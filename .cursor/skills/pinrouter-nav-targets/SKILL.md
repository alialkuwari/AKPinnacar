---
name: pinrouter-nav-targets
description: >-
  PinRouter map target launches, package visibility, share/pairing intents, and
  geo: fallbacks for car head units. Use when changing Targets.kt, <queries>,
  Google Maps / Yandex / Radarbot launches, PinActivity share handling, or
  undocumented vendor URI schemes.
---

# PinRouter nav targets + HU intents

Canonical: `app/.../Targets.kt`, `app/src/main/AndroidManifest.xml`,
`PinActivity` / `SettingsActivity`, `send` share + `pinrouter://pair`.

## Security invariant

**Never** `startActivity` on a URI taken from payload/share text.
Extract lat/lon/label via `Parser` / `LinkExpander`, then build intents only in `Targets`.

## Catalog pattern

- Add apps as `NavAppSpec` entries in `Targets` (id, label, package candidates, launch).
- Pin card buttons = installed packages only (`getPackageInfo` / hide missing).
- Keep `<queries>` in sync when adding packages or schemes.

## Documented launch URIs

| Target | Prefer | Fallback |
|--------|--------|----------|
| Google Maps navigate | `google.navigation:q=lat,lon` + package | package `geo:0,0?q=…(label)` then generic `geo:` |
| Google Maps preview | package `geo:0,0?q=lat,lon(label)` | generic `geo:` |
| Yandex Navigator / Auto | `yandexnavi://build_route_on_map?lat_to=&lon_to=` + package | package then generic `geo:` |
| Yandex Maps | package-scoped `geo:lat,lon?q=…` | generic `geo:` |
| Radarbot | package `geo:` or launch package | never crash |

Every attempt: `try/catch` via `tryLaunch`; missing app → no button, no crash.

## Undocumented schemes

If a vendor scheme is not on developer.android.com / vendor docs: mark
`// VERIFY ON DEVICE` and always keep a `geo:` fallback path.

## Manifest intents (HU)

- Share: `ACTION_SEND` + `text/plain` on `PinActivity` (exported).
- Optional `geo:` VIEW for links opened on the HU browser/share path.
- Settings: `exported="false"`.
- Pairing for phone app: deep link `pinrouter://pair?t=&k=&s=` (key in query/fragment only).

## Head-unit notes

- Prefer large tap targets; assume poor touch precision.
- Background pin: notification + bring card forward (see `pinrouter-relay`).
- Do not assume Play Services beyond what already works on the device under test.
---

## Anti-patterns

- Do not add Navigation libraries, multi-pane choosers, or auto-open without user tap.
- Do not expand `<queries>` to broad `QUERY_ALL_PACKAGES`-style approaches.
- Do not copy GPL GeoShare code — behavior inspiration only.
