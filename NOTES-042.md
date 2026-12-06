# 0.4.2 notes
Base: 0.4.1 (vc22). This is the one fix-build from Claude’s 0.4.1 review: 0.4.2 (vc23). Same package and same keystore. Public NOAA/NWS data only. 0.3.8.1 is still the long-term stable radar baseline; 0.4.1 is the previous alerts build if you need to compare.

## What you’ll see
The radar loop is unchanged. Alert setup is the same as 0.4.1 (battery exemption and Tornado channel “Override Do Not Disturb”). The important change is what happens *after* a warning has already rung: follow-up statements on the same warning stay quiet unless the threat actually goes up, and a Severe Thunderstorm or ordinary Flash Flood upgrade no longer plays the Tornado alarm.

## Each fix

1. **Follow-ups after an upgrade stay quiet.** 0.4.1 compared a new statement to the *first* saved message for that warning (often the original RADAR INDICATED one), so every later OBSERVED update rang loud again. 0.4.2 compares against the highest threat already announced for that office-and-year VTEC. Repro on Tornado Warning #88: RADAR INDICATED = loud, OBSERVED = loud, later OBSERVED updates = silent, then a CATASTROPHIC upgrade = loud.
2. **An upgrade takes down the older notification.** The refresh path already cancelled the previous notice; the upgrade path now does the same, so you should not see RADAR INDICATED and OBSERVED sitting side by side.
3. **Severe Thunderstorm and Flash Flood upgrades use their own warning channel**, not the Tornado alarm. **Judgment call (you can change this):** only a Flash Flood Emergency (`flashFloodDamageThreat` CATASTROPHIC) uses the loud Tornado channel. A Tornado Warning is still always loud on first notice and on a real threat upgrade.
4. **A cancelled notice can come back silently.** If two missed polls take the notification down, and the warning is still in force when the feed returns, it is posted again once, silently (no second alarm). The “already seen” list is still kept 24 hours.

## Cheap items also in this build
- The warning dedupe key now includes the VTEC year (for example `KOUN.TO.W.0012.2026`). Event numbers reset on January 1, so year-less keys could collide. The map still merges a two-office watch into one outline (that key stays office- and year-less).
- On Android 12+ the app prefers the fused location provider. Fix age is measured with `elapsedRealtimeNanos` (time since boot), not the wall clock.
- If you allow the battery exemption, **Storm mode blocked** clears when you come back to the app, instead of waiting for the next successful storm start.
- The one-time poll at process start uses KEEP, not REPLACE, so starting the app (or WorkManager starting a process) does not kick off a wasted extra round of up to 9 requests if a poll is already queued.
- Alert calls use a shorter timeout (10 seconds to connect, 15 seconds to read). Radar download timeouts are unchanged (15 / 30 seconds).
- Opening battery settings is wrapped in try/catch. If a phone has no “ignore battery optimizations” screen, it falls back to the general battery settings, then to app settings, instead of crashing.

**Not done, left as an option:** the Tornado channel still plays its sound as a notification sound, not an alarm sound. Switching that would need a *new* channel ID, because Android will not change the sound type on an existing channel. If you ever do it, do it before you turn on Override Do Not Disturb on the current channel. The loud notices are already marked as alarms, so they may already get through Bedtime mode; this would only be a backup.

## Setup steps (battery and DND)
1. Install `red-dirt-radar-0.4.2.apk` over 0.4.1 (same app). Keep 0.3.8.1 if you want a radar-only rollback.
2. Open Layers → Places & warning alerts, and leave **Warning alerts** on.
3. Allow notifications if asked.
4. When the battery-optimization screen appears (once), allow it. If you skipped it, tap **Allow background checks**.
5. Tap **Tornado warning sound settings** and turn on **Override Do Not Disturb**.
6. Saved places still work the same. Location all-the-time is still optional.
7. **Before you trust the alerts**, open this URL in the phone’s browser and confirm it returns a list of alerts (`FeatureCollection`) rather than an error:

   `https://api.weather.gov/alerts/active?point=35.506,-97.747&status=actual&message_type=alert,update`

   Every background check now depends on that URL working.

## NWS URL check (this box, evening of Nov 11, 2026, Central Time)
Fetched with a proper User-Agent (app-style contact string, same family as `RedDirtRadar/…`):

- `https://api.weather.gov/alerts/active?point=35.506,-97.747&status=actual&message_type=alert,update` — HTTP 200, `type: FeatureCollection`, `features: []` (quiet at Yukon at check time). Title was “Current watches, warnings, and advisories for 35.506 N, 97.747 W”.
- The app’s own URL uses five decimal places (`point=35.50600,-97.74700`) with the same `status` and `message_type` params. That URL also returned HTTP 200, FeatureCollection, 0 features. The app’s URL and params match what was intended; the extra zeros do not change the point.

Please still open the first URL in the *phone’s* browser once, as in step 7. A box fetch is not the same as the phone’s network.

## Test results (this box, evening of Nov 11, 2026, Central Time)
- Official unit tests + lint + release APK, one batched `-Pci` run: **229 total, 218 passed, 0 failed, 11 skipped**. The 11 skips are the usual live-network / probe tests (need `-Plive`).
- Lint: **0 errors, 33 warnings, 1 hint**. The extra warnings vs 0.4.1 are mostly Kotlin “use KTX” nits on the new battery-settings fallback. The sideloaded-app `BatteryLife` warning on `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` is still there, as agreed.
- `V038Test.tokcAllMomentsLongAndAll` (TOKC REF, VEL, SRV, SW in Long-range and All) passed again.
- **Prove both:** `V042Test` was run against a copy of the unfixed 0.4.1 `decide()` first (7 tests at that point): **6 failed, 1 passed**. The four must-fix repros all failed, as required, plus the year-key test and the 0.4.2 version check. `pointUrlMatchesOfficialParams` already passed, because the URL did not change. After the patch, all 8 `V042Test` cases passed (a later fix-age test was added and its clock math was corrected so “now” is after the sample timestamp), and the existing `V040Test` / `V041Test` cases still passed.
- No behavioral asserts were loosened. The 0.4.0 / 0.4.1 version tests are now 0.4.x / higher-versionCode lineage checks. VTEC fixture expected keys were updated to include `.2026` (that is a new required value, not a weaker assert).

## What was and wasn’t tested on a phone
**Tested here (unit tests and a box HTTP fetch, not a phone):** items 1–4, the year key, point-URL formatting, elapsed-nanos fix age, the official NWS FeatureCollection response from this network, TOKC fixture loops, and the earlier 0.4.0 / 0.4.1 alert tests.

**Not tested on a phone:**
- The Tornado #88 follow-up sequence, upgrade-cancels-old-notice, SVR/FFW channel vs Flash Flood Emergency, or silent restore after a flaky two-miss cancel — all proven in unit tests only
- Fused location on Android 12+, and fix age after a reboot (elapsed time since boot resets; a stored fix is then treated as stale, which is the safer choice)
- Clearing **Storm mode blocked** after you allow the battery exemption
- The battery-settings fallback on a phone that has no “ignore optimizations” screen
- KEEP vs REPLACE for the one-shot poll (whether process start still avoids an extra round)
- The shorter alert timeouts on bad cell data
- Override Do Not Disturb / Bedtime mode on a real Tornado channel
- Live point-query alerts against a real NWS warning or watch
- Opening the NWS point URL in the *phone’s* browser (done from this box only)
- Reboot, 30+ minutes screen-off, tap-to-polygon, battery overnight
- **TOKC velocity near an OKC storm** — still open, not run

## Phone / soak list
- **Open the NWS point URL above in the phone’s browser** and confirm it is a FeatureCollection, not an error, before you trust background alerts.
- After install, allow battery optimization and turn on Override Do Not Disturb for the Tornado channel. Confirm **Storm mode blocked** clears when you return to the app after allowing the exemption.
- On a real warning: first RADAR INDICATED should ring; OBSERVED should ring once; later OBSERVED statements should stay quiet; a CATASTROPHIC / Tornado Emergency upgrade should ring again, and the older notice should come down.
- A Severe Thunderstorm or ordinary Flash Flood upgrade should use the warning sound, not the Tornado alarm. A Flash Flood Emergency (if you ever get one) will use the loud channel — that is the judgment call above.
- If the feed blips and a notice disappears, confirm a still-in-force warning comes back once without ringing again.
- Leave the app closed 30+ minutes; confirm quiet hours stay quiet and a real warning still arrives.
- On TOKC, walk REF / VEL / SRV / SW in Long-range and All. The velocity-near-OKC storm check stays on your list.

## Fresh-eyes: what this could break
- **One-time re-ring after install:** 0.4.1 saved keys without a year (`KOUN.TO.W.0012`). 0.4.2 looks for `KOUN.TO.W.0012.2026`. If a warning is still in force when you upgrade the app, the first poll may treat it as new and ring once. After that, the new key is what is stored.
- After a reboot, elapsed-nanos age resets, so a stored phone fix is treated as stale until a new fix. Saved places are still watched.
- KEEP means a process start will not replace a one-shot poll that is already queued. Turning alerts off still cancels work; turning them back on can enqueue again.
- Shorter alert timeouts can fail sooner on a very slow cell link; a failed point still marks the poll incomplete, so notices are not cancelled on a partial failure. Radar downloads still use the longer timeouts.
- Putting a Flash Flood Emergency on the Tornado channel is a judgment call. An ordinary Flash Flood upgrade stays on the warning channel.
- The Tornado channel ID and sound type were left alone, so existing Override Do Not Disturb settings should still apply.
- Same-office VTEC updates are still silent unless the threat goes above the highest level already announced.
- A cancelled warning’s notification may still linger until a second quiet poll (~15 min in quiet hours, closer to 3 minutes in storm mode) unless the feed clearly marks it cancelled, expired, or replaced.

## Known limits / not fixed
- Still not an official warning source.
- Battery and DND still need a one-time human tap. We cannot flip Override Do Not Disturb from the app.
- Storm mode can still be killed by an aggressive OEM even after battery optimization is allowed. That’s a soak item.
- No on-device soak in this environment.
- Alarm-sound channel ID was not changed (see the option above).
- NBM and 0.5/0.6/0.7 visual work are not in this APK.

## Deliverables
- APK: `/workspace/radar/red-dirt-radar-0.4.2.apk`
- SHA-256: `42d93a45abab24b625cdf5f6081d4b98db2113e0eacf8adce923e1bd89998d33`
- Source: `/workspace/radar/red-dirt-radar-source-0.4.2.txt` (+ `.zip`)
- `red-dirt-radar.apk` and the 0.4.1 / 0.4.0 / 0.3.8.1 APKs were not touched.
