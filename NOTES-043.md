# 0.4.3 notes
Base: 0.4.2 (vc23). This is one build: 0.4.3 (vc24). Same package and same keystore. Public NOAA/NWS/IEM data only. 0.3.8.1 is still the long-term stable radar baseline.

William’s “No bueno” video after 0.4.2 was not a crash. It was the long laser spoke on TOKC reflectivity, northwest from Oklahoma City, sitting on every frame of the loop. This build blanks that kind of interference. It also fixes two real alert bugs from Claude’s 0.4.2 review, and it answers the “make it smooth like the previous version” request.

## What you’ll see
Level II looks the same as 0.4.2, except isolated interference spokes (like that TOKC beam) should be gone. The loop still hard-cuts between frames unless you turn on **Crossfade between frames** in Layers. Warning setup is the same as 0.4.2 (battery exemption and Tornado channel “Override Do Not Disturb”). Updates to a warning that is already in effect should no longer ring again just because NWS wrote a zero begin time, and a notice you swipe away should not keep coming back every check.

## Each fix

1. **Filter the interference spoke.** Before a cut is drawn, the app looks for one to three adjacent radials that stay filled most of the way out, while the radials on either side drop off after near range. Those isolated runs are blanked. It is on for every Level II site (TDWR and WSR-88D) and every moment (REF, VEL, SRV, SW). There is no Layers toggle — adding one was not compact enough, so it is just on. Real storms, squall lines, and a blob of rain next to a spoke are kept; only the isolated stretch is removed.

   On the actual 9:11 PM CT Nov 11, 2026 TOKC volume from the video (03:11 UTC Nov 12), the raw file has a nearly full 301–302° spoke (1,388 filled gates on the longest radial). The filter removed 2,091 gates on those two radials (113,069 → 110,978, about 1.85%). A short stub remains inside about 100 km, because the neighboring radials were also filled there — that part is not a lone spoke. The long beam out toward Kansas is gone. Velocity and spectrum width on that same volume did not have an isolated long run, so those moments were unchanged. Storm-relative velocity is drawn from the velocity moment, so it gets the same filter.

   On a normal KTLX 0.5° reflectivity replay, **0.0%** of gates were removed. The filter itself took about 1.4–2.1 ms; drawing the nine tiles after that was about 56 ms, in the same ballpark as before.

   Before/after pictures (not in the source zip; they use the live volume):
   - `/workspace/radar/videos/tokc-spike/before-031139.png`
   - `/workspace/radar/videos/tokc-spike/after-031139.png`
   - `/workspace/radar/videos/tokc-spike/before-031139-closeup.png`
   - `/workspace/radar/videos/tokc-spike/after-031139-closeup.png`

2. **VTEC year comes from the end time, not the begin time.** 0.4.2 put the year in the warning key from the VTEC begin time. Once a warning is already in effect, NWS writes the begin as `000000T0000Z` on every update (CON, EXT, and so on). The original then got a key ending in `.2026` and the first update got `.2000`, so the app treated it as a new warning: it rang loud again and left the old notice up. 0.4.3 takes the year from the VTEC *end* time (the original and its updates share that). If the end is also zeros, it falls back to the begin year, then to the year in the `sent` or `effective` time.

   The saved real NWS Severe Thunderstorm Warning #980 was replayed: the 12:54 PM CT original rings once; the 12:59 PM CT update (`000000T0000Z` begin, same 7:45 PM CT end) must not ring. The saved fixture already had `replacedBy` filled in from a later snapshot, so the test copies the features and strips that, to replay them as they were issued.

3. **Re-post silently only when *this* notice was taken down.** After an update or upgrade, the older message stays marked “taken down” for 24 hours. 0.4.2 asked “is *any* related message taken down?” and then re-posted the current notice on every poll (about every 90 seconds in storm mode). A notice you swiped away kept coming back, and an OBSERVED notice could sit beside the next update for two more checks. 0.4.3 re-posts only when *this exact message’s* own notice was the one taken down. After an upgrade, the older notice is cancelled immediately (that path was already in 0.4.2; the tests now lock it down with the real update VTEC format).

4. **Optional: restart storm mode on resume.** If you come back to the app, the battery exemption is on, and storm mode is still inside its 45-minute hold, the background checker is started again. This is the cheap follow-up from the review.

## “Smooth like the previous version”
William asked for the loop *and* the picture to be as smooth as they were before. We compared loop playback (frame dwell, pacing, crossfade, frame swap, hold on the newest frame) and image drawing (linear vs nearest resampling, smoothing, render resolution, composite tile zoom) from the 0.3.6.x line through 0.4.2, and earlier where the files were still around.

**There was no code regression to restore.** What you have now is what 0.3.8.1 already had:

- Newest-frame dwell has been 2 seconds since 0.3.7 (it was 1.5 seconds before that). Oldest-frame hold is 800 ms. The even time grid is still 4.5 minutes (2 minutes if you turn on the TDWR rapid option). Changing those would break the loop timing tests, and they were not the “previous version” look.
- Crossfade is still optional and still off by default (250 ms when you turn it on), with the same Layers wording: “off = hard cuts like RadarScope.” That has been the default since at least 0.3.4. We did not turn it on for everyone.
- Level II tiles are unchanged: the 250 m/pixel core uses nearest-neighbor; the eight coarser 800 m/pixel rings use linear. That was already true in 0.3.8.1.
- The IEM continental composite (the wide view over the Dakotas and Minnesota) is still served as tiles with a max zoom of 12. MapLibre already resamples those with linear filtering. The blocky look at that zoom is the resolution of the national composite itself, not a switch to nearest-neighbor in 0.4.x. We left the composite gate alone.

GPU Smooth (a bilinear polar shader) is still a 0.5 roadmap item, not in this APK. If the loop feels jumpy, try the Crossfade toggle in Layers — that is the smoothness control that already exists.

## Tests
- `V043Test` (16 cases): version lineage, six alert tests that use the real NWS update VTEC format (`000000T0000Z` begin), eight spike-filter tests, plus the live TOKC volume test (skipped if the volume file is not on disk).
- **Prove both:** the six alert tests were run against unfixed 0.4.2 `Data.kt` / `AlertWatch.kt` first: **all 6 failed**. With only the year fix (0.4.3 `Data.kt`, still the 0.4.2 re-post line): the three year/SVR #980 tests passed, and **the three re-post tests still failed**. With both fixes: **all 6 passed**. Logs are in `/workspace/radar/prove-043/`.
- The V042 late-year case still expects `.2027`. Only that fixture’s *end* time was changed to `270101T0200Z` so the year comes from the end; the assertion itself was not loosened.
- Official unit tests + lint + release APK are one batched `-Pci` run. Counts are in the Test results section below. `V038Test.tokcAllMomentsLongAndAll` is part of that suite.
- No behavioral asserts were loosened. 0.4.x version tests stay lineage checks (versionCode at or above the then-current build, version name `0.4.…`). `ReviewFindingsTest.renderedBeamIsWhereTheGeodesicSaysAtAllRanges` paints one long radial to check placement; the new filter would blank that probe, so the test turns the filter off. The geodesic assertions themselves are unchanged.

## Test results (this box, evening of Nov 11, 2026, Central Time)
- Official unit tests + lint + release APK, one batched `-Pci` run: **245 total, 234 passed, 0 failed, 11 skipped. The 11 skips are the usual live-network / probe tests (need `-Plive`).
- Lint: **0 errors, 33 warnings, 1 hint.**
- `V038Test.tokcAllMomentsLongAndAll` is included in that suite.
- Live TOKC filter and KTLX numbers are in “Each fix” above.
- Prove-both is in “Tests” above.

## What was and wasn’t tested on a phone
**Tested here (unit tests and a saved live volume, not a phone):** the TOKC spoke in the raw 9:11 PM CT file and that the filter removes it (before/after pictures on this box), the synthetic spike / storm-keep cases, KTLX 0.0% gate count, VTEC end-year and the SVR #980 replay, re-post-only-own-notice, upgrade cancels immediately, and the official suite.

**Not tested on a phone:**
- Whether the spoke is gone in the live loop on the device (the unit test used the same volume William’s video showed)
- Crossfade on a real loop, or how the composite looks over the northern Plains on a phone
- A live NWS CON/EXT update with `000000T0000Z` begin (proven with the saved #980 product and fixtures)
- Swiping a notice away and confirming it does not return every 90 seconds
- Storm mode restart on resume while still inside the 45-minute hold
- Reboot, 30+ minutes screen-off, tap-to-polygon, battery overnight
- **TOKC velocity near an OKC storm** — still open, not run

## Phone / soak list
- Install `red-dirt-radar-0.4.3.apk` over 0.4.2 (same app). Keep 0.3.8.1 if you want a radar-only rollback, and keep 0.4.2 if you want to compare alerts.
- On TOKC at Long-range reflectivity, confirm the northwest laser spoke is gone and that real echoes around OKC are still there. Walk VEL / SRV / SW too.
- If you want a smoother loop, turn on **Crossfade between frames** in Layers; leave it off for the same hard cuts as 0.3.8.1 / RadarScope.
- Open the NWS point URL in the phone’s browser and confirm it is a FeatureCollection, as in the 0.4.2 notes, before you trust background alerts.
- On a real warning: the first notice should ring; the first CON/EXT update with a zero begin time should not ring, and the old notice should come down right away. A later real threat upgrade should still ring.
- Swipe a still-in-force notice away and confirm it does not keep coming back on every storm-mode check. After a flaky two-miss cancel, it should come back once, silently.
- Come back to the app with the battery exemption on while storm mode is still in its hold, and confirm background checks are running.
- Allow battery optimization and Override Do Not Disturb for the Tornado channel if you have not already.
- Leave the app closed 30+ minutes; confirm quiet hours stay quiet and a real warning still arrives.

## Fresh-eyes: what this could break
- A very narrow, almost radial storm (a single 1° beam of real echo out to long range, with empty neighbors) could be treated as a spoke and blanked. Ordinary cells, lines, and even a storm sitting next to a spoke were kept in the tests. The filter looks at fill beyond 30 km and only clusters up to three radials, so a wide area of rain is not removed.
- A short stub of the TOKC spoke can remain near the radar, where neighbors were also filled. That is intentional.
- The VTEC key year now comes from the end time. A warning already stored from 0.4.2 under `.2000` (from a zero begin) would not match `.2026` and could ring once after upgrade, then store the new key. Originals already stored as `.2026` keep matching.
- Restarting storm mode on every resume, while the hold is still active and the exemption is on, should only start the service again if it was killed. It should not start a second overlapping checker (start is meant to be safe to call again).
- We did not change loop timing, default crossfade, tile resampling, or the composite zoom. If a future build adds GPU Smooth, that is 0.5, not a silent change here.

## Known limits / not fixed
- Still not an official warning source.
- Battery and DND still need a one-time human tap.
- Storm mode can still be killed by an aggressive OEM even after battery optimization is allowed.
- No on-device soak in this environment.
- Alarm-sound channel ID was not changed.
- GPU Smooth / NBM / 0.5–0.7 visual work are not in this APK.
- TOKC velocity-near-OKC stays open.
- The live TOKC volume and the before/after PNGs are not in the source zip (large raw radar data).

## Deliverables
- APK: `/workspace/radar/red-dirt-radar-0.4.3.apk`
- SHA-256: `10cfe5e3a7567f13f4bf45fb019488624b050d9a44d2c666f05e7d49c421d2f5`
- Source: `/workspace/radar/red-dirt-radar-source-0.4.3.txt` (+ `.zip`)
- `red-dirt-radar.apk` and the 0.4.2 / 0.4.1 / 0.4.0 / 0.3.8.1 APKs were not touched.
