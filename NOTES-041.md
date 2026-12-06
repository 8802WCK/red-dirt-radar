# 0.4.1 notes
Base: 0.4.0 (vc21). This is the one fix-build from Claude’s 0.4.0 review: 0.4.1 (vc22). Same package and same keystore. Public NOAA/NWS data only. 0.3.8.1 is still the long-term stable radar baseline; 0.4.0 is the previous alerts build if you need to compare.

## What you’ll see
The radar loop is unchanged. The new work is in alerts, plus two short lines in the Layers sheet under **Places & warning alerts**:

- If storm mode can’t start in the background, a **Storm mode blocked** line appears. Use **Allow background checks** so the phone will ignore battery optimization for this app (needed on Android 12+ when the app is closed).
- **Tornado warning sound settings** opens the Tornado channel. Turn on **Override Do Not Disturb**, or a 3 a.m. warning can stay silent in Bedtime mode. Android ignores the app’s own “bypass DND” flag, so this step is on you.

Background checks now ask the official NWS feed “what is in force at this exact point?” for the phone (if the fix is fresh) and each saved place, up to 9 points. County-wide tornado watches and zone-only warnings are no longer skipped.

## Each fix

1. **Two offices, same warning number.** A Norman #12 and a Tulsa #12 are different warnings. Both ring loud. (The map still merges a watch issued by two offices into one outline.)
2. **Upgrade to a Tornado Emergency.** If a warning goes from RADAR INDICATED to OBSERVED, or CONSIDERABLE to CATASTROPHIC, it rings loud again instead of updating silently.
3. **Watches and zone-only warnings.** The background path now uses `/alerts/active?point=lat,lon` for each point. A Tornado Watch with no polygon starts storm mode (still no notification). A zone-only Tornado Warning now notifies.
4. **Empty or flaky response.** A bad or empty poll no longer wipes the “already seen” list or re-rings everything. Seen alerts are kept 24 hours. A notification is cancelled only after the alert is missing for two polls in a row, or when it is expired, cancelled, or replaced. A failed or non-200 reply is treated as “no information,” not as “no alerts.”
5. **Storm mode in the background.** If Android 12+ blocks starting the storm service from the worker, the failure is recorded and the Layers sheet says **Storm mode blocked**. There is a one-time prompt (the first time you open Layers with alerts on) plus the **Allow background checks** button.
6. **Do Not Disturb.** The button described above. The channel still requests a loud sound; DND override has to be flipped in system settings.
7. **Stale location.** On Android 11+ the app asks for a current fix (with a short timeout). Last-known or stored location is used only if it is newer than about 30 minutes. Older than that is skipped, so a hours-old “my location” is not watched. Saved places are still watched.
8. **No double ring.** The 15-minute worker and storm-mode checker cannot run a poll at the same time.

## Setup steps (battery and DND)
1. Install `red-dirt-radar-0.4.1.apk` over 0.4.0 (same app). Keep 0.3.8.1 if you want a radar-only rollback.
2. Open Layers → Places & warning alerts, and leave **Warning alerts** on.
3. Allow notifications if asked.
4. When the battery-optimization screen appears (once), allow it. If you skipped it, tap **Allow background checks**.
5. Tap **Tornado warning sound settings** and turn on **Override Do Not Disturb**.
6. Saved places still work the same. Location all-the-time is still optional.

## Test results (this box, evening of Nov 11, 2026, Central Time)
- Unit tests `-Pci`: **221 total, 210 passed, 0 failed, 11 skipped**. The 11 skips are the usual live-network / probe tests (need `-Plive`).
- Lint: **0 errors, 29 warnings, 1 hint**.
- `V038Test.tokcAllMomentsLongAndAll` (TOKC REF, VEL, SRV, SW in Long-range and All) passed again.
- All 16 new `V041Test` cases passed, including the Norman/Tulsa #12 repro, threat upgrades, geometry-null watch and warning, empty poll then same alert (no re-ring), failed poll keeps notifications, 30-minute fix age, and single-flight poll.
- Existing `V040Test` cases still passed, including silent same-office VTEC refresh. No behavioral asserts were loosened. The 0.4.0 version test is now a 0.4.x / vc ≥ 21 lineage check; 0.4.1 is asserted exactly in `V041Test.versionIs041`.

## What was and wasn’t tested on a phone
**Tested here (unit tests, not a phone):** items 1–4, 7 (the age check), 8, TOKC fixture loops, and the 0.4.0 alert tests.

**Not tested on a phone:**
- The battery-optimization prompt and whether storm mode actually starts with the app closed on Android 12+
- Override Do Not Disturb on a real Tornado channel (including Bedtime mode)
- Live point-query alerts against a real NWS warning or watch
- Stale-location skip with a real hours-old last fix
- Reboot, 30+ minutes screen-off, tap-to-polygon, battery overnight
- **TOKC velocity near an OKC storm** — still open, not run

## Soak list
- After install, allow battery optimization and turn on Override Do Not Disturb for the Tornado channel.
- Save Home plus a place in another office’s county (for example Tulsa) and confirm two different #N warnings would both be wanted.
- Leave the app closed 30+ minutes; confirm quiet hours stay quiet and a real warning still arrives.
- Confirm a Tornado Watch starts the quiet storm-mode notice, even though watches have no polygon.
- If you see **Storm mode blocked**, use **Allow background checks** and try again.
- Confirm a flaky night of cell data does not re-blast an alert you already got.
- On TOKC, walk REF / VEL / SRV / SW in Long-range and All. The velocity-near-OKC storm check stays on your list.

## Fresh-eyes: what this could break
- Changing the shared `vtecKey` would have split a two-office watch outline. It was left office-less; only the background dedupe key includes the office.
- A cancelled warning’s notification may linger until a second quiet poll (~15 min) unless the feed clearly marks it cancelled, expired, or replaced. That is the trade for not re-ringing after one empty poll.
- Point queries are up to 9 small HTTP calls instead of one area call. A bit more data; the off switch still stops all of it.
- Skipping a stale GPS fix means: if you have no saved places and the last fix is older than 30 minutes, background alerts have nothing to watch until a fresh fix or a saved place. The sheet still lets you save places.
- A 0.4.0 stored fix with no timestamp is treated as stale (safer than watching a hours-old point).
- The one-time battery prompt fires the first time you open Layers with alerts on. After that it is only the button.
- `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` is declared; this is a sideloaded app, as agreed.
- The worker and storm service now wait on one mutex, so they will not double-ring; a poll may start a few seconds later.
- Same-office VTEC updates are still silent unless a threat tag goes up.

## Known limits / not fixed
- Still not an official warning source.
- Zone shapes on the in-app map are unchanged (that path already loaded zones). Only the background path moved to point queries.
- Battery and DND still need a one-time human tap. We cannot flip Override Do Not Disturb from the app.
- Storm mode can still be killed by an aggressive OEM even after battery optimization is allowed. That’s a soak item.
- No on-device soak in this environment.
- NBM and 0.5/0.6/0.7 visual work are not in this APK.

## Deliverables
- APK: `/workspace/radar/red-dirt-radar-0.4.1.apk`
- SHA-256: `845d3ec440cbececd8b56ea93f60e69dff36b301fa0266e9886bdae770bbe9b3`
- Source: `/workspace/radar/red-dirt-radar-source-0.4.1.txt` (+ `.zip`)
- `red-dirt-radar.apk` and the 0.4.0 / 0.3.8.1 APKs were not touched.
