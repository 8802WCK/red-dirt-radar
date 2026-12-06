# 0.7.1 beta (vc31): GPS auto-select of the nearest radar (William, Nov 21)

## What was already there (since 0.3.6)
An "Auto: nearest to my location" row in the site sheet (on by default), `Logic.nearest` (great-circle/haversine to every site in sites.json, TDWRs excluded) and `Logic.autoSite` hysteresis (switch only when another radar is ≥ 10 km AND ≥ 15 % closer, at most once per 10 min). It was driven by the app's existing location updates (GPS + network, 30 s / 200 m). The persisted `site` / `autoSite` prefs already kept the choice across launches.

## What 0.7.1 adds
- **Poor or stale fixes never move the site** (`Logic.fixUsable`, Logic.kt:55–58): accuracy worse than **5 km** (half the 10 km switch margin) or a fix older than **30 min** (e.g. an old last-known fix from another city) is ignored; accuracy not reported is accepted. A fix with no age at all is ignored.
- **One decision function** `Logic.autoSiteFor` (Logic.kt:63) used by both the location effect (MainActivity.kt:253) and the "Auto" row (MainActivity.kt:788). Auto off, no permission, no fix or an unusable fix → stay on the current (last used) site. Tapping Auto with a usable fix → nearest at once (no margin, no hold); afterwards the hysteresis applies.
- **Launch fallback** `Prefs.startSite` (Prefs.kt:47): last used site, else the last manually picked site (`manualSite`, written on every manual pick, MainActivity.kt:793), else KTLX.
- `siteFixOf(Location)` (MainActivity.kt:878): accuracy only when reported; age from elapsed realtime, else wall clock.

## Thresholds (kept / chosen)
| Rule | Value | Note |
|---|---|---|
| Distance margin | ≥ 10 km closer | kept from 0.3.6 |
| Relative margin | new ≤ 85 % of current (≥ 15 % closer) | kept (brief asked ~10 %; 15 % is stricter, so less flip-flop) |
| Hold | ≤ 1 auto switch per 10 min | kept |
| Fix accuracy | ≤ 5 km | new |
| Fix age | ≤ 30 min | new |

## TOKC (Oklahoma City TDWR)
TDWRs are never auto-picked (unchanged): their ~90 km Doppler range and the short-range cuts make them a poor "nearest" default, and KTLX is ~24 km from TOKC. Picking TOKC manually still works and turns Auto off. If Auto is on while a TDWR is the current site, the next usable fix moves to the nearest NEXRAD at once (unchanged).

## Permissions, battery, data
No new permissions (FINE/COARSE were already requested). No new location requests or polling: the existing listener feeds it. A site switch costs a Level II restart/backfill as before, which the hysteresis keeps rare.
