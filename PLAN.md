# Red Dirt Radar (formerly "OKC Radar Native") — phase plan (written Oct 31, 2026)
Estimates are focused agent build time on the box, plus 1 round of on-phone feedback from William, since the box emulator does not boot.

## Phase 1 (this build, v0.1.0): DONE, NOT YET RUN ON A DEVICE
MapLibre map; Esri Topo / Imagery+labels / Street / Dark+labels / OpenTopoMap basemaps; GPS follow + nearest NEXRAD (incl. CO);
site picker; IEM n0q 7-frame loop; ridge N0B/N0S; opacity; NWS alerts (state + neighbors, zone fallback) tappable; SPC D1; status ages in CT.

## Phase 1.1: on-device fixes (0.5–1 day)
Fix whatever the first Pixel run shows: layer order, tile flicker during loop, touch targets, insets.

## Phase 2: native Level II — v0.2.0 milestone DONE (Nov 1 2026)
Done: Kotlin Archive II/Msg31 decoder (bzip2 via commons-compress), real-time chunk feed (unidata-nexrad-level2-chunks, 10 s poll) with archive-file fallback, REF/VEL/SW/ZDR/CC, tilt picker, 9 georeferenced MapLibre ImageSource tiles (250 m/px core ±256 km, 800 m/px ring to ±460 km), tap readout, IEM site tiles as fallback. Remaining after 0.2.0 → see 2.1 and the roadmap below.

## Phase 2.1 — v0.2.1 DONE (Nov 1 2026, 11:15 PM CT; not yet run on a device)
- Level II loop: last N volumes (Off/6/8/10, default 8) of the selected product + tilt; history from the archive bucket via HTTP Range, downloaded only up to the selected tilt (~3 MB/volume, 8 MB cap, newest first), live prev/cur from chunks. Newest frame 250 m/px, older frames 500 m/px. Per-frame cache keyed by volume + product/tilt/dealias/motion. Play/pause shared with the composite loop, a scrub slider, frame time + k/N in the header.
- Dealiasing: phase-coherence noise mask → azimuthal + radial continuity unfold from the smoothest low-|v| radial → 3×5 consistency passes → region-merge of fold regions → VAD-mean sanity offset. Synthetic test 44% → 99.98% correct; Moore 20 May 2013 0.5° jumps > Vn 668 → 197.
- SRV: V − storm motion · radial unit vector, dealiased first. Storm motion = Bunkers right-mover from GFS 925–400 hPa (Open-Meteo, cached 1 h), or manual direction/speed.
- Header: compact pill chips that wrap (FlowRow), status/error lines wrap up to 3 lines (no ellipsis), "Alerts …" while the first load is in flight. Alerts load runs off the main thread, 8 parallel zone fetches, failures not cached.

## El Reno 31 May 2013 case study (Nov 1 2026, 11:30 PM CT) — findings
Data: 16 KTLX archive volumes 22:42–23:51Z (VCP 212), 3 KFDR volumes, run through our own decoder/dealias/SRV in test-only `ElRenoCaseTest` (no app change). Overlays: NWS OUN damage contour + per-minute tornado positions (ElRenoTornadoPath_final.kmz), I-40/US-81 from OSM. Images: /workspace/radar/l2-verify/elreno/.
- What the data shows: hook + debris ball on the NWS track from 6:10 PM CDT; CC TDS (CC < 0.80 with Z ≥ 40 dBZ) at 6:19 (53 gates), 6:24 (91), 6:28 (95), 6:33 (178), 6:37 (95); min CC 0.21; TDS centroid 0.3–0.9 km from the NWS position. At 6:28 the debris signature sits on I-40.
- Bug 1 (dealias, extreme velocity): `regionFix` mean-shift treats a tornado couplet boundary as a fold boundary and can shift a region by +2Vn twice → bogus +150 kt "outbound" streak at 6:05 PM CDT (117 gates > 2Vn; KTLX_dealias_artifact_230523.png). Prototype in test `DA.kt` (L1 boundary cost + magnitude penalty) cuts that to 89 gates and fixes the probed gates, with no regression on Moore/El Reno jump counts — needs more work before it ships.
- Bug 2 (rendering): VEL/SRV palette saturates at ±70 kt, so 80 kt and 160 kt look identical. Raw velocities at Nyquist 55 kt are aliased in the core (raw ΔV capped at ~2Vn = 110 kt).
- Gap: a naive whole-sweep max-shear detector false-alarms on dealias errors 149–156 km away; detection must be gated (REF, range, persistence, dealias QC, TDS co-location).
- Range folding: 0% folded gates within 10 km of the tornado (VCP 212 / SZ-2) — not an issue here, but the UI must still flag purple RF over a cell.
- Motion: extrapolating the NWS track with the previous 5-min motion misses the 10-min position by 2.4–9.5 km; speed varied 4–42 mph and the tornado turned north toward I-40 at ~6:19. A single motion arrow would have been dangerously wrong for drivers on I-40.

## Roadmap after v0.3.6 (William, Nov 2 2026: 3:43 PM CT alerts before Windy; 4:07 PM CT order from Claude's 0.3.6 spec) — in this order
Data rule unchanged: public NOAA/NWS data only (Open-Meteo only as a mirror of NOAA models), no proprietary feeds, no scraping Baron or News 9.
1. **Cleanup** (1–2 days; scope narrowed Nov 2 2026 6:22 PM CT): (a) ONE alert parser — Data.Alerts.live / Logic.alertLive
   (drop Cancel, replacedBy, expires < now) used by collection, warningsAt and stormWarnings today; fold them into one parse
   step; (b) ONE place for prefs and their migrations (track mode, layer switches, site, loop settings; showAlerts/showSpc stay
   NOT persisted: warnings are on at every launch, for safety); (c) D2 report bundle (About → "Send report": snapshot +
   state.json, share sheet only on tap); plus dead v0.3.x code, remaining source-grep tests (T1), the 17 lint issues (14 UseKtx).
   NO file splitting yet (RadarMap/RadarVm/MainActivity stay as they are until after the soak).
   **Before Cleanup: 1–2 h soak on William's phone** (see "Soak checklist" under v0.3.6.1; 0.3.7 adds items 9–11).
   **Also in Cleanup (deferred from Claude's 0.3.6.2 review, Nov 2 2026 8:25 PM CT):**
   - item 1: short-range scans: a thin range ring at the frame's range plus "short-range scan (89 km)" in the header when
     L2Frame.rangeKm < 150; optional TDWR REF setting "long-range scans only" (~6 min apart, same coverage) vs "all scans".
   - item 2: mostly done in 0.3.7 (Unidata URLs for v0362/v037 .bz2; small files vendored). Re-run make_manifest.py if
     hashes drift.
   - the NEXRAD side of 0.3.6.2's C4 (backfill ignores `hole`) stays as is: its holes come from archive lag and the archive
     listing is re-read on every backfill anyway.
2. **Background warning alerts + saved locations** (2–3 days, spec U1 / old Phase 5): Tornado / Severe Thunderstorm / Flash
   Flood Warning notifications with the screen off for Yukon and saved locations (home, work, family), from api.weather.gov
   alerts (WorkManager ≥ 15 min plus a foreground "storm mode" with 1–2 min polls on severe days); no notification for an alert
   already shown; notification opens the map on the polygon. NOT started in 0.3.6.
3. **GPU shader renderer** (3–4 days; was "smoothed RadarScope-style imagery"): polar gates as one texture per frame + colour
   LUT in a MapLibre CustomLayer fragment shader, bilinear range/azimuth "Smooth" toggle, instant product swaps. Removes the
   9 bitmaps per frame (O1) and the CPU re-raster on demotion (O5).
4. **Windy-style layers** (4–6 days): wind particles from HRRR (CONUS, hourly, 3 km) with GFS beyond 18–48 h; overlays for
   temperature, gusts, rain rate/accumulation and CAPE; a forecast timeline scrubber (times in CT) driving every overlay. Source:
   NOAA NOMADS/AWS HRRR + GFS GRIB2 (byte-range subsets via .idx) or Open-Meteo's NOAA HRRR/GFS endpoints; strict request budget
   and an off switch with zero calls when off. GPU particles in a GL layer (reuses step 3's GL plumbing).
5. **Cross-sections from the Level II volume** (2–3 days): draw a line → vertical REF/VEL slice from all tilts of the current
   volume (4/3-earth beam height), tap readout, saved with the loop frame time.
6. **Full 3D storm view** (4–6 days): volume → 3D grid → isosurfaces (30/50/60 dBZ) and velocity colouring, orbit/tilt.
Also proposed (P2 in the spec, not scheduled): O2 NEXRAD data saver (Message 5 VCP → stop after the last target-tilt sweep),
O3 MB/hour in the header + 6 frames on metered networks, O4 retire without re-decoding, O5 2×2 downsample on demotion,
O6 R8 shrinking, U5 TDWR speckle filter (only if D1 points there).

## v0.3.8 — batched cleanup + 0.3.7.3 port, Nov 9 2026 (versionCode 19)
Port of the 13 phone-patched 0.3.7.3 fixes into Kotlin, plus Prefs / alert-live / NEXRAD hole-retry cleanup.
Keeps 0.3.7.2 pickLoop. See NOTES-038.md and CHANGELOG-038.md.

## v0.3.7.2 — pre-soak fix, Nov 9 2026 (versionCode 17; not yet run on a device)
Claude review of 0.3.7.1: fold must-fix 1–2 (and cheap 3–5) before the phone soak.
1. pickLoop: long-range grid + newest short outside 0.6-step rule (poll + renderLoop share it); REF-only filter kept.
2. hideComposite uses COMP_HIDDEN (0.001), not opacity 0.
3. compFrameHold via COMP_HOLD_MS match (not r.frame); same tol in mapped-only compKeep.
4. Dropped all-or-nothing neighbor preload; comment/test match mapped-only.
5. Short-range ring/note only for REF (suppress TDWR VEL/SRV/SW and high NEXRAD tilts).

## v0.3.7.1 — hold-off fix, Nov 8 2026 (versionCode 16; not yet run on a device)
Claude review of 0.3.7: hold off William's phone until finding 1 is fixed. All six items addressed.
- **Blocker**: long-range filter only for REF (VEL/SW never have >=1000 gates). Test tokcVelSrvSwStillHaveFramesUnderLongDefault.
- **High**: Logic.loopFrames used for renderLoop and for gridStep/span/holes (was unfiltered → short loop + false tgftp retries).
- **Medium**: compFrameHold only within 10 min; otherwise hide. Comments match code.
- **Medium**: preload = mapped + next newer only (not +/-1); cap mapped+1. Tradeoff: back-step may wait on a cold layer.
- **Suggestion**: LONG mode keeps newest complete sweep of any range as the live frame (range ring if short).
- **Low**: fuller diagnostic report; evening L2Live replay test; rapid toggle hidden under LONG; Elvis removed.

## v0.3.7 — beta, Nov 8 2026 (versionCode 15; not yet run on a device)
Source: William "get some things fixed and optimized" + second phone video ~8:42 PM CT Nov 2 (TOKC 10-frame loop,
red marks on 2/4/6/8, composite blank on some frames, header stuck on 1/10 while slider moved). Replayed Unidata
2026/11/03 TOKC 02:xx UTC (fixtures/l2/v037).
- **Composite flash (item 1)**: 0.3.6.3's mapped-only preload could leave the next composite layer unloaded at play time;
  hideComposite blanked the background under 89 km frames. Now: compKeep includes ±1 neighbors; syncComp uses
  compFrameHold (keep last frame); holdComposite while looping so hideComposite is a no-op.
- **Alternating red marks (item 2)**: not reproduced with complete Unidata files (pickEven at 4 min has no gaps). Likely
  false marks while the loop was still downloading, and/or 0.3.6.2 hole bugs. Gap marks and gap notes are hidden while
  l2Loading != null. Default TDWR mode is **Long-range only** (~417 km, ~6 min): removes the short-range wedge flash;
  "All scans" remains available.
- **Header/slider desync (item 3)**: frame index from l2Idx (same as the slider); pausedScan set in the slider callback.
- **Claude item 1**: dashed range ring + "short-range scan (N km)" header when rangeKm < 150.
- **D2**: Layers → About → "Share diagnostic report" (Android share sheet, user-initiated; Data log + versions).
- **Fixtures**: v0362/v037 TOKC .bz2 rows now have Unidata URLs; small companions vendored.
- **Optimize**: newest-frame dwell 2 s (was 1.5). Loop speed Slow/Normal/Fast already present.
- **Deferred to later Cleanup**: single Prefs store/migrations file; fold alert parsers into one parse step (filters already
  shared); NEXRAD side of C4.

## v0.3.6.3 — pre-soak release, Nov 2 2026 (versionCode 14; not yet run on a device)
Source: Claude's review of 0.3.6.2 (8:25 PM CT: diagnosis holds, fine for the soak), pre-soak items only.
- **Item 3, composite preload**: 0.3.6.2 drew every composite layer at COMP_HIDDEN (10–19 layers fetched and kept on the GPU,
  10–19× tiles per pan). Now layers exist only for the frames compFrameFor maps the loop's Level II scans to
  (Logic.compKeep, ≤ 1 per Level II frame); a frame no scan maps to any more has its layer and source removed. Without the
  Level II loop: the composite's own 30-min loop (7 frames). Test V0363Test.preloadingLayersAtMostOnePerL2Frame.
- **Item 5, gap log + desync**: one Data-log line whenever the gap list or grid step changes ("loop: gaps …; step m:ss; N
  frames h:mm …", gaps touching the live pair marked). renderLoop now publishes l2Frames, loopGridStep and loopGaps together
  from one computation (Logic.Loop.view); 0.3.6.2 updated loopGridStep only at the end of a poll (pre-backfill list) and
  never on a site switch. With tonight's TOKC files the step stays 240 s, so this desync does not explain William's 3/5/7
  marks (replay: 0 differing UI updates); the log is how the soak will catch it. Tests gapOrStepChangeIsLogged,
  marksUseTheStepOfTheFramesShown.
- **Item 6**: setComposite does not show the newest composite while the Level II loop plays (syncComp picks the frame).
- **Item 4 safety net**: on each new composite time one z3 tile of the timestamped layer is fetched; if it fails (IEM: 503
  for a time it does not have) or is blank while the relative tile has echoes, the newest frame uses the relative layer
  (comp_m0_<bust>) and the Data log says so. At 8:27 PM CT the newest timestamped time answered 200 at once.

## v0.3.6.2 — fix release, Nov 2 2026 (versionCode 13; not yet run on a device)
Source: William's 6:47 PM CT video (TOKC REF 0.5°, 9-frame loop 6:16–6:46 PM CT; frames 3/5/7 red-marked and skipped then
shown; 5/9 and 7/9 a small wedge with no composite). Replayed against the real tgftp TOKC files from 2026-11-03 00:10–00:55 UTC
(fixtures/l2/v0362) with an injectable clock (V0362Replay).
- **Wedge is not a partial sweep**: TOKC frames 2–8 are the complete 0.48° Doppler cuts (360 radials, 592 gates = 89 km);
  without the composite under them they look like a wedge. Guard added anyway: a frame needs >= 340 radials covering >= 340
  distinct 1° azimuths (Level2.fullSweep), and pickCut/sweepsNear use it.
- **Missing composite**: setComposite tore down and re-added every comp layer on each new composite (relative URLs + bust), and
  hidden frames sat at opacity 0, where MapLibre requests no tiles and cancels in-flight ones. Now: comp layers keyed by absolute
  IEM USCOMP-N0Q time (Logic.compLayers), diffed (kept layers keep their tiles), hidden at COMP_HIDDEN = 0.001 so they keep loading.
  0.3.6.1's longer composite span did not fix this.
- **Rollover race**: a tgftp file is kept growing after the next file appears until no new bytes and either the last fetch
  failed or 60 s have passed (PREV_SETTLE_MS); before, the tail of the previous file could be frozen.
- **Hole retries really fetch**: backfill(hole=) reopens finished history files whose 10-min span overlaps the hole.
- **Range replies**: Logic.rangeBody — a 206 must start at the requested byte, a 200 is sliced at it.
- Tests: V0362Test (real files; rollover and hole-retry tests fail on 0.3.6.1 logic), V0362Replay stress, V0362RenderTest
  (before/after picture of frame 5/9 in /workspace/radar/l2-verify/v0362).
- Not reproduced: the red slider marks at 3/5/7 (data replay shows l2Frames complete at 6:46); watch for it in the soak.

## v0.3.6.1 — fix release, Nov 2 2026 (versionCode 12; not yet run on a device)
Source: William's 6:22 PM CT order (Claude's follow-up review of the 0.3.6 bundle). Item-by-item status is in the CHANGES
section of red-dirt-radar-source-0.3.6.1.txt.
- **Cancelled alerts**: alerts query adds status=actual&message_type=alert,update; client drops Cancel, anything with a
  replacedBy, and expires < now in collection, warningsAt and stormWarnings (test: saved NWS alerts capture updated 1:33 PM CT, v034/alerts_ok.json: 8 raw SVR features → 1 live warning).
- **Watch outline**: dissolved only when every zone has loaded (until then per-zone outlines, "outline loading" in long-press);
  warning and watch zones fetched first, ahead of the 60-zone cap; failed zone fetches retried once; watches grouped by VTEC
  (e.g. TO.A.0701) across offices so a watch split between OUN and TSA is one outline.
- **Loop gaps**: newest interval is a gap only above 2.0 steps (interior 1.5); "retrying" is shown only when holes() holds that
  gap, otherwise "waiting for data".
- **Composite** layers now cover the whole loop (up to 90 min; IEM relative tiles to 55 min, timestamped USCOMP tiles beyond).
- **Taps** open the alert sheet only for warnings; watches/statements/SPC are in the readout and long-press.
- **Data saver / loop history (Q1, Q2, Q4–Q7)**: Message 5 (VCP) is parsed and decides which cuts are kept (radial-30 elevation
  must agree within 0.5°, else measured value wins with a warning; median-of-30 fallback REJECTED: KTLX 0.9° cut's first 30
  radials have median 0.77°); the prev volume is pulled only through its last target-tilt cut (13 of 55 chunks); an unfinished
  NEXRAD volume keeps an archive URL so it can be completed; the volume behind prev is built from chunks; near() = 15 s.
- **Claim corrections** (0.3.6 bundle): F5 is really 2 GPU uploads per scan (the newest frame is re-rendered at half resolution
  with a new key when it is demoted; the 0.3.6 test measured L2Live ids only; fix waits for O5 / GPU renderer); the Warnings
  switch is NOT remembered (on at every launch, for safety; the 0.3.6 text was wrong); KEEP_DECIDE comment reworded.
- **Tests**: V0361Test (17). Full -Pci run: 138 tests, 127 passed, 11 skipped (live-network only), 0 failed. Lint: 0 errors.

### Soak checklist (1–2 h on William's phone before Cleanup)
1. GPU memory with a 10-frame loop (Android Studio profiler or `adb shell dumpsys meminfo com.william.radar.nativeapp`, Graphics
   line) at start, 30 min, 60 min: flat, not climbing.
2. Do taps hit fill-opacity-0 polygons (statements/watches with no fill)? Tap inside a watch away from its outline: readout
   should list it; alert sheet should NOT open.
3. Watch outline vs SPC's watch map (spc.noaa.gov/products/watch/) for the same watch number: same shape, no holes.
4. Resume after 30+ min with the screen off, on TOKC and on KTLX: header log lines ("chunks: stale; start at volume N" /
   "jumped to volume N"), loop fills back in without red gap marks staying.
5. MB per hour on cellular (Android Settings → Network → app data usage, before/after one hour of looping).
6. (0.3.6.3) TOKC loop, 3–4 passes: does any composite frame stay blank under a Level II frame?
7. (0.3.6.3) When red marks appear on the slider: open the header → "Data log" right away and screenshot it (the
   "loop: gaps …; step …; N frames …" lines say which scans the loop had).
8. (0.3.6.3) Right after the "Comp" chip time changes: is the newest composite frame blank? (Data log says
   "composite …: newest frame from IEM latest layer" if the timestamped tile was missing.)
9. (0.3.7) TOKC with default Long-range only: any composite blank/flash over 3–4 passes? Switch to All scans once and
   confirm the range ring + "short-range scan" note on 89 km frames.
10. (0.3.7) Drag the slider while paused: header yellow time and bottom time must match the thumb (N/M and clock).
11. (0.3.7) Red marks should not appear while "loading k/n" is showing; after the loop is full, screenshot Data log if they do.

## v0.3.6 — reliability release, Nov 2 2026 (versionCode 11; not yet run on a device)
Source: Claude's review of the 0.3.5 bundle (3:42 PM CT) and his written spec (4:07 PM CT, authoritative). Every spec ID and
its status is in the CHANGES section of red-dirt-radar-source-0.3.6.txt. Highlights:
- **Loop data (F1–F5, F8, F10)**: typed HttpError; a TDWR live pair gone from dir.list or older than 60 min is dropped (no more
  404 on every poll after a long pause); NEXRAD volumes leaving the live pair become loop history (chunks up to the last
  target-tilt sweep, no archive re-download); after a pause NEXRAD jumps to the newest volume; backfill span = (n−1) grid steps
  + ½ step of the grid actually used; frame ids are per scan (no re-upload at rollover); loop holes > 1.5 steps are retried
  (≤ 1/min, ≤ 5 tries) and drawn as red marks on the slider; NEXRAD uses all sweeps near the tilt (SAILS) like TDWR.
- **Found while testing**: the first radial's elevation (antenna still moving) decided whether a cut was kept, so the 0.9°
  sweep of VCP 35 was held as if it were 0.5° → cuts are kept/dropped after 30 radials. The T5 pause simulation found four
  more (refetch counted after failed requests, no prev after cold start/jump → hole while the archive lags, failed prev pull
  counted as refetch, an unfinished volume dropped after a pause and downloaded again).
- **UI (F6, F7, F9, S1, U2–U4)**: composite follows the Level II player (one clock); Tracks chip opens an Off/Smart/All menu,
  saved only when chosen (one-time migration back to Smart), 12 dp clearance; alert classes (warnings 3 dp; watches one
  dissolved 1 dp outline at 55 %, no fill, own "Watches" switch, default on; statements 1 dp 50 % no fill, own switch); paused
  slider stays on its scan; Smart and auto-site hysteresis.
- **Diagnostics (D1, D3)**: long-press lists every drawn layer under the finger + Level II sample + composite frame time; a
  200-line data-event log (last 20 in the header details). D2 (report bundle) not built.
- **Tests (T1–T5)**: V036Test (one+ test per fix), V036SimTest (hours of polling on a virtual clock with archive lag, pauses
  and injected 404/503/timeouts), V036RenderTest (watch before/after → /workspace/radar/l2-verify/v036/); fixtures-manifest.tsv
  + ./gradlew fetchTestData (sha256-checked public NOAA files); missing fixtures skip locally and fail with -Pci; live-network
  tests only with -Plive.

## v0.3.5 — review bundle Nov 2 2026 (versionCode 10; not yet run on a device)
William's Pixel test of 0.3.4 at 2:05 PM CT (TOKC): loop pacing good; three issues.
- **Light-blue dashed fans with Tracks: All**: the 0.3.4 APK has no blue or dashed storm layer (dex check: no #50c8ff, no
  storm_fcpt; the 0.3.3 APK has both). What All mode did draw: a 1.25 dp, 55 % white forecast line *plus* 15/30/45-min ticks
  for every other cell from zoom 8 — a cluster of those over blue/green echoes reads as light-blue dashed fans. Now All adds only
  one 1 dp, 40 % white line per extra cell (no ticks, no casing); significant cells unchanged. V035Test.trackStyleAudit fails on
  any dash array, blue/non-white storm line colour, or tick layer for All. Other candidates if it persists: NWS statement
  polygons (Special Weather Statements were active over central OK 1:31–2:30 PM CT) and TDWR low-dBZ cyan speckle.
- **1:55 → 2:05 PM jump**: upstream is fine — NWS tgftp TOKC has 0.5° sweeps every ~1 min 1:38–2:19 PM CT except 1:59
  (the 195609 file); the even 4-min grid on the full data never leaves more than 6.0 min. Ours: after a poll pause longer than one
  TDWR file (app backgrounded / screen off), L2Live made the stale live file the new `prev`, so the skipped 1:56–2:01 file was
  neither live nor backfilled (backfill only fetched files older than `prev`). Without that file the grid gives exactly
  …1:51, 1:55, 2:05. Fix: `prev` is always dir.list's second-newest file; files leaving the live pair are kept as loop history
  (no second download — v0.3.4 also dropped and re-fetched the old prev at every rollover). Test: simulated tgftp pause/resume
  gives …1:55, 2:00, 2:05; two more rollovers, 0 bytes refetched.
- **First-run default**: fresh install → Smart (pref trackMode absent, storms absent). 0.3.3 users with storm tracks off → Off.
  Now one function, Logic.Tracks.initialMode, with tests. Showing All means the chip was tapped (Smart → All; it is remembered).

## v0.3.4 "Red Dirt Radar" — BUILT Nov 2 2026 (versionCode 9; not yet run on a device)
APK: /workspace/radar/red-dirt-radar.apk (= red-dirt-radar-0.3.4.apk), SHA-256 4b1a415d5fb00cebb1e9c876d2f474f48b9bd3cb00316a5174c226eccdbd3d8a, same release key, same applicationId
(com.william.radar.nativeapp, so it installs over 0.3.3). The okc-radar-native*.apk files stay as backups.
William, after v0.3.3: "a lot smoother but the storm tracks and blue lines make it very hard to decipher". RadarScope at
1:29 PM CT showed ~6 cells: a white ring, one thin white forecast line with short ticks, no past tracks, no labels, warnings as bold outlines.
- **Rename**: launcher label, About text, README and bundles say "Red Dirt Radar". Name check (web, Nov 2): reddirtradar.com is a
  Texas-country concert-discovery site; no radar/weather app or trademark by that name found.
- **Tracks: Smart (default)** (Logic.Tracks): a cell gets a forecast track only if it matters, using NWS data only:
  TVS/ETVS or a mesocyclone tied to it (by storm id, else nearest cell ≤ 6 km), max dBZ ≥ 55 (from the STI "DBZM HGT" rows,
  newly decoded), inside a Tornado/Severe Thunderstorm Warning polygon, or a ≥ 45 dBZ core within 40 km (25 mi) of you.
  Scored TVS 1000 > ETVS 800 > meso 400+20·rank > tornado warning 300 > severe warning 200 > dBZ 100+5/dB > near ≤ 200; top 5.
  Today's dense scene (TOKC 1:23 PM CT, 15 cells): Smart → X0, O1, L0, N1, A1. KTLX 1:20 PM CT, 19 cells → 5.
- **Minimal styling** (RadarMap): white 1.75 dp forecast line (0.9 opacity) over a faint 3.5 dp dark casing, 45 min only, short
  perpendicular ticks at 15/30/45 min, no per-point dots, no blue dashes; 5 dp ring + centre dot; past track off by default
  (Layers → "Past tracks", faint 1.25 dp, last 30 min). Labels only from zoom 9.5. Warnings: 3 dp outline, no fill (fill kept at
  opacity 0 so taps still hit); other alerts 1.5 dp with a 6% fill.
- **Declutter**: below zoom 8 only significant cells are drawn; from zoom 8 the others show as 2.5 dp dots.
- **Off / Smart / All**: a "Tracks: Smart" chip on the map (bottom right) cycles the mode; also chips in Layers; remembered
  (pref trackMode; an old "storms = off" maps to Off). All adds faint tracks for every cell from zoom 8. TVS/ETVS/meso
  markers are always drawn while tracks are on. Layers lists the tracked cells and why.
- **"1:20 PM CT 1/2" with newest 1:25 PM** (root cause): cold start / site switch / app restart. The loop was built from the
  first poll's frames, then the Level II backfill (6–9 archive or TDWR files, ~14–17 MB) downloaded everything before the loop
  re-rendered once; the "loading loop" note sat inside the collapsed header. Live probe (V034LiveProbe, opt-in LIVE_L2=1):
  TOKC 3 frames → 10 over 5.0 s / 17.3 MB on the box; KTLX 1 → 10 over 2.6 s / 13.5 MB — far longer on cellular.
  Not a grid bug. Fix: frames render progressively as each file lands (L2Live.backfill onFile), and the header shows
  "loading k/n…" instead of "i/n" until the loop is full.
- Tests: 88 unit tests, 0 failures, 2 opt-in skips (tokcLatency, V034LiveProbe); lint 0 errors / 13 warnings. V034Test (DBZM decode, ranking/cap, today's real scene, minimal GeoJSON, wiring, before/after renders →
  /workspace/radar/l2-verify/v034/).

## v0.3.3 — BUILT Nov 2 2026, 1:12 PM CT (versionCode 8; not yet run on a device)
APK: /workspace/radar/okc-radar-native.apk (= okc-radar-native-0.3.3.apk), SHA-256 c3af52bb3b5e1468a15c10d2bc9bf4117a3b8a091e0965e4fd74e10f036da8c2, same release key. 81 unit tests, 0 failures, 1 opt-in skip (live tokcLatency). 0.3.2 kept as okc-radar-native-0.3.2.apk.
William's live test next to RadarScope: the loop "is moving so fast" and the pacing is "way off". Root causes found:
1. **The loop covered ~9 min, not ~40 min.** v0.3.2 took the last n scans. TOKC sends ~1-min 0.5° sweeps in hazardous mode, so 10 frames were 1:00 apart (12:52 PM–1:01 PM CT today), with uneven gaps of 0.6–1.3 min. The TDWR backfill also stopped once it had n+1 sweeps.
2. **The newest frame was cut short.** The player was keyed on the frame-list size. A new sweep changed the size and restarted the loop at frame 1, which cut the 1.8 s dwell ("10/10 jumps right back to 1/10").
3. **Frames blended.** MapLibre's style-wide 300 ms default paint transition likely softened every cut.
Fixes:
- **Even grid** (Logic.Loop.pickEven): targets are newest-anchored wall-clock multiples of the step. The default is 4.5 min for KTLX and TOKC (~40 min over 10 frames). Each target takes the nearest scan within ±step/2, and frames are never closer than 0.6 step. Extra scans are dropped, nothing is duplicated, and a target with no scan is skipped, so a data hole shows as a hole.
  On fast scanners (TOKC ~1 min) the step snaps to a whole number of scan intervals (Logic.Loop.stepFor), rounded to 15 s, to avoid 4/5-min aliasing. On slow cadences (clear air) it widens to the scan interval. Older frames stay stable as new sweeps arrive, so no re-render or re-upload churn.
  TOKC has an optional "rapid" 2-min grid. The frame count stays 6/8/10. The TDWR backfill now continues until the sweeps cover (n-1) × step.
- **Pacing** (Logic.Loop.schedule): the speeds are Slow 900, Normal 500 (default) and Fast 300 ms/frame, and the choice is remembered. The newest frame holds max(1.5 s, frame time); the first frame holds ≥ 800 ms.
  Time-proportional pacing scales each frame by gap ÷ the loop's median gap, clamped 0.75–1.5×. On an even loop every frame shows for exactly the frame time.
- **Player** (MainActivity): no longer restarts when frames arrive. It follows the shown scan time (Logic.Loop.follow), so the newest dwell completes.
- **Hard cuts by default**: style.transition = 0 ms. An optional crossfade (Settings, off by default) sets only the Level II raster-opacity transition to min(250 ms, frame/2). The one-upload-per-frame slots from v0.3.2 are unchanged.
Today's public data (TOKC_20261102_180811–185610, KTLX20261102_181017–185758):
- TOKC v0.3.3 frames: 12:23, 12:27, 12:31, 12:35, 12:39, 12:43, 12:47, 12:51, 12:55, 1:01 PM CT. Gaps are 3.9–4.1 min, then 6.0 to the newest sweep, which arrives on its own schedule.
- KTLX: 12:19 PM–12:58 PM CT, with gaps of 4.1–4.6 min.
- One Normal cycle is ~6.5 s (v0.3.2: 7.65 s for 9 min of weather).
- Clips: /workspace/radar/l2-verify/v033/tokc_v032_vs_v033.{mp4,gif} and ktlx_v033.{mp4,gif}. These are offline JVM renders paced by the real schedule; they are not a phone screen recording.
Tests: V033Test (uneven TDWR → even grid, the video case of a 1-min crawl followed by a leap, NEXRAD volumes all kept, stability as sweeps arrive, pacing schedule, player follow, media export).
Still to do on a device: compare side by side with RadarScope, check that the hard cuts look clean, and check the crossfade on the Pixel GPU.

## v0.3.2 — BUILT Nov 2 2026, 1:49 AM CT (versionCode 7; not yet run on a device)
APK: /workspace/radar/okc-radar-native.apk (= okc-radar-native-0.3.2.apk), SHA-256 4c393b2ae9f0765b41f780bd61905ccc88c46bf213154bb469b2792292a967e9, same release key. 74 unit tests, 0 failures, 1 opt-in skip (live tokcLatency). 0.3.1 kept as okc-radar-native-0.3.1.apk.
External review (Claude) findings, each checked against the real source, reproduced in V032Test, then fixed:
1. **Alert z-order (real):** features were written most-severe-first, so watches/advisories painted over tornado warnings. Now `Alerts.collection` writes lowest priority first and sets `z` (Logic.alertZ: TOR 6 > SVR 5 > FFW 4 > other warnings 3 > watches 2 > advisories 1 > statements 0); `fill-sort-key` and `line-sort-key` = z on both alert layers. The header pill still lists most-severe-first.
2. **Loop re-upload (real):** every 650 ms step called setImage on 9 tiles. Now each loop frame gets its own image-source slot (`l2_<slot>_<tile>`), uploaded once when it enters the loop (Logic.L2Slots planner); stepping changes only raster-opacity. A new volume costs 1 upload into the freed slot. Cost: GPU memory holds every loop frame (up to 10).
3. **Storm motion (real):** v0.3.1 used an equal-weight average of 925–400 hPa winds with shear mean(500,400) − 925 hPa, no surface wind and no terrain height. Now it is Bunkers et al. (2000): 0–6 km AGL non-pressure-weighted mean wind, shear (5.5–6 km mean) − (0–0.5 km mean), 7.5 m/s to the right. The profile is GFS 10 m wind + 1000–300 hPa winds with geopotential heights minus model elevation, with below-ground levels dropped. Verified on the OUN 2013-05-31 18Z sounding: the pressure-weighted mode matches MetPy 1.7.1 `bunkers_storm_motion` to 1e-4 m/s, and the default mode matches a numpy reference. On that sounding the v0.3.1 estimate was 2.0 m/s off (25.6 kt vs 21.6 kt).
4. **Cancellation (real):** `Net.call` ties every OkHttp call to its coroutine, so a cancel aborts the socket. A hung server test went from 4.1 s (blocked until the read timeout) to 0.22 s. `RadarVm.foreground` is now @Volatile.
5. **Render cost (real; v0.3.1 exact geometry):** a per-site, per-tile geometry LUT (Float ground range + azimuth bin, ~6 B/px, ~40 MB for both layouts, LRU of 18 tiles) is filled lazily during the first render. Pixels within 0.002 gate of a gate edge are recomputed exactly, so output is bit-identical to v0.3.1 (0 of 13.48 M px differ). JVM, 9 tiles: REF full 141 ms → 59 ms warm (first frame per site 300 ms); VEL full 116 → 47 ms.
Still to do on a device: confirm the timing and GPU memory of a 10-frame loop on the Pixel, and that the alert sort key renders as expected.

## v0.3.1 — BUILT Nov 2 2026, 1:03 AM CT (versionCode 6; not yet run on a device)
APK: /workspace/radar/okc-radar-native.apk (= okc-radar-native-0.3.1.apk), SHA-256 b24641a0ecc9f7813dee61b11b51ad920250306682df76ff7ffb40947f9eefb5, same release key. 63 unit tests, 0 failures, 1 opt-in skip (live tokcLatency).
- Header: one slim glass line (health dot · site · product/tilt · yellow displayed-frame time + i/n · age or "newest h:mm (age)" · ▾).
  Warning-at-your-location / TVS / MESO pills sit in the bar. Tap opens details (chips plus full, wrapping notes); it closes on tap or after 8 s unless "Keep open" is on (remembered).
  Health: green = all fresh; yellow = any feed stale or missing; red = radar older than 2× its cadence limit, or failed. The radar limit = max(6, median gap + 4) min.
- Loop: the 41-min TOKC loop was real. In clear-air/monitor mode TOKC sends ONE 0.5° scan per ~6-min tgftp file, so 8 frames ≈ 42 min.
  The loop now uses every distinct 0.5° scan (TDWR hazardous mode repeats about every 1 min; NEXRAD SAILS repeats too), capped to the last 60 min.
  The details panel explains the cadence (Logic.loopNote). The yellow time is always the frame on screen (header and slider).
- Map space: header collapsed by default; bottom panel translucent with a 32 dp slider; map credits/logo sit above the measured panel.
- Dark basemap: OpenFreeMap "dark" vector style (free incl. commercial, no key, attribution "OpenFreeMap © OpenMapTiles Data from OpenStreetMap"), bundled as assets/ofm_dark.json.
  City labels are brightened and drawn ABOVE radar. It is the default once (pref baseMig 31) and can be toggled in Layers. CARTO dark was rejected (it now needs an API key).
- Radar opacity: 100% on the dark map (own pref), 75% on light maps. Color table unchanged (same LUT as the verify renders, 5 dBZ floor).
- Storm tracks: black casing plus 3.5-wide lines, bigger cells/points, and cell-ID labels.
- Renders (l2-verify/v031): compare_norman_old_vs_new.png, map_old/new.png (MapLibre GL JS, tools/v031_render), and header_*.png (Robolectric HeaderRenderTest).
- Caveats: the OFM style and label-over-radar ordering are verified only in GL JS, not on MapLibre Android. SwiftShader drew 'nearest' raster resampling as black, so the renders use linear (the app is unchanged).

## v0.3.0 — BUILT Nov 2 2026, 12:29 AM CT (versionCode 5; not yet run on a device; box emulator does not boot)
APK `/workspace/radar/okc-radar-native.apk` (= okc-radar-native-0.3.0.apk), SHA-256 10a2cf6c0d15774159ca27f46dd4686369d5f6fcc5e405085de8ea3efd86dbfa, same release cert (b273a575…0d0c24). 0.2.1 backed up as okc-radar-native-0.2.1.apk.
- Dealias fix (El Reno 23:05 gate: >2Vn gates 117 → 1, 0 within 10 km of the track), ±140 kt VEL/SRV scale, TOKC TDWR (estimated Nyquist, scan-end→decoded 28–37 s measured).
- Independent review fixes: nearest-centre 0.1° azimuth index (no dropped radials, no rotation); WGS-84 geodesic + 4/3-earth beam geometry (≤ 8 m vs geodesic to 400 km, was 8.9 km); corrupt-record resilience (skip, resync, length sanity, ⚠ in stats line); harness + Hard.kt stress run as unit tests.
- NWS Level III 58 STI tracks (past + NWS forecast), 61 TVS/ETVS, 141 MD mesocyclones drawn for the selected site; tap for motion. Products > 20 min old are not drawn (KTLX STI/TVS/MD were last issued Oct 31 7:07 PM CT at build time while TOKC's were current).
- **ETA/cone NOT shipped**: cross-validated on 2023-02-27 and 2024-04-28 Oklahoma cases the 80 % cone covered only 69–88 % (miss distance) and 59–94 % (timing), 53–70 % jointly, below the ≥ 80 % bar. Eval: /workspace/l3/eval/eta_eval.py + eta_eval.json.
Next: (a) ETA needs a better motion model than SCIT straight-line (e.g. our own tracking on Level II with turn/speed-change detection) and ≥ 5 more archived cases before it can be re-tested; (b) on-device check of the storm layers and the ⚠ status; (c) render speed (geodesic per pixel: 9 tiles 104 → ~230 ms single-thread on the box).

## v0.3.0 — original request (approved top priority, William, Nov 1 2026)
Ranked by life-saving value:
1. **"You are in the path" + ETA to my GPS and towns** (3–4 days): NWS Level III 58STI storm tracks + 61TVS + 141MD from tgftp (`SL.us008001/DF.of/DC.radar/DS.58sti/SI.ktlx/sn.last`, also SI.tokc — verified 200 OK). Draw the cone, not just a line (widen with forecast time; flag erratic/turning cells when consecutive motions differ > 30° or speed doubles). Alert when my GPS (or a saved location) is in the cone or a NWS warning polygon, with ETA in CT. Driver mode: big text, sound, and "roads affected: I-40 between X and Y".
2. **Auto rotation/TDS markers** (2–3 days): TDS = CC < 0.80 & Z ≥ 40 dBZ cluster co-located (≤ 2 km) with a dealiased cyclonic couplet; plus TVS/MD from Level III. Persist ≥ 2 scans before marking; tap shows ΔV, CC min, age.
3. **TOKC TDWR site** (2 days): tgftp `data/radar/nexrad_level2/TOKC/TOKC_YYYYMMDD_HHMMSS.bz2` is a plain Archive II `AR2V0008` file with bzip2 LDM records (the ".bz2" name is misleading); our parser already decodes it (TokcProbeTest: 14 cuts, REF 0.48° to 417 km/300 m gates, VEL/SW to 88 km/150 m gates, 1° radials). To do: Nyquist reads 0 → read it from the TDWR VCP/radial data or derive; dealias must handle low Nyquist; files arrive ~every 6 min with ~3–4 min latency. Level III TDWR (DS.180z0 / DS.182v0 SI.tokc) also available.
4. **Past + future radar on one timeline** (2 days): loop frames → now → forecast frames (cell-track extrapolation from 58STI/our tracks first; later nowcast). Clear "forecast" styling.
5. **Multi-location alerts** (1–2 days): home, work, family, plus live GPS; per-location warnings, path ETA, and notifications.
6. **Dealias hardening + extended velocity palette** (1–2 days): ship the regionFix fix after more cases; ±140 kt palette; hatch "aliasing uncertain" gates.
Data rule: public, keyless NWS/NOAA only — no proprietary feeds, and no scraping Baron or News 9.

## Later (approved, not now)
7. MyRadar-style smooth loops: crossfade between frames + motion-interpolated in-between frames (optical flow or storm motion), GPU rendering at 60 fps.
8. "HD" smoothed display: bilinear/bicubic reflectivity smoothing with soft edges, alongside raw Level II.
9. Dark minimal basemap option (Hi Def look).

## Beat RadarScope — roadmap
Where RadarScope wins today and how we close it, in order of value for William:
1. **Storm-tracking cursor with ETA** (1–2 days): drag a track line on a cell (default direction = storm motion), project positions at +15/30/45/60 min, list towns/roads crossed with ETAs (CT), and "arrives Yukon at 11:42 PM CT". Track from two loop frames by tapping the same cell twice.
2. **Progressive sweep rendering** (1–2 days): draw the current tilt radial-by-radial as chunks arrive (allowPartial cuts, sweep "wiper"), so data shows 30–60 s earlier than RadarScope's per-sweep updates. SAILS/MESO-SAILS re-scans become extra frames.
3. **GL shader renderer** (3–4 days): upload gates as a polar texture (R16/R8) + colour LUT texture, render in a MapLibre CustomLayer / GL overlay with a fragment shader; smooth option (bilinear in range/azimuth), instant product/palette swaps, 60 fps loop with no bitmap re-renders, much lower memory than 9 bitmaps × N frames.
4. **Cell tracks, hail and meso markers** (3–5 days): free sources: NWS/IEM NEXRAD Level III attribute products (storm-tracking NST, hail NHI, mesocyclone NMD, TVS NTV) from unidata-nexrad-level3 S3 — decode, draw cell IDs, forecast track dots, hail size icons, meso/TVS markers with tap details. Fallback: our own cell identification on REF (≥ 40 dBZ blobs + centroid tracking across loop frames) and a rotation-track product from dealiased azimuthal shear.
5. **Lightning** (research 0.5 day, then 1–2 days): no truly free keyless real-time ground network; candidates: GOES-16/19 GLM flash data on public NOAA S3 (noaa-goes19, ~20 s latency, free, keyless) rendered as flash-extent dots/density; Blitzortung only if terms allow app use. Be honest about latency/coverage in the UI.
6. **3D / cross-section** (3–5 days): draw a line → vertical cross-section of REF/VEL from all tilts of the current volume (beam height with 4/3 earth model); then a simple 3D isosurface view (GL), and echo tops / VIL derived products.
7. **Dual-pol + derived extras** (2 days): hydrometeor class (Level III HHC), KDP, rotation track, hail-size estimate; per-product palettes and user palette import (RadarScope .pal compatible).
8. **Multi-site mosaic + auto-site switching** (2 days): seamless KTLX/KINX/KVNX/KFDR blending at edges; auto-pick nearest radar with data.
Then the remaining app phases below (Windy, forecast, alerts, widget) — those are where we go beyond RadarScope.


### Original plan
Kotlin bzip2 (port of the JS decoder) and Archive II/Msg31 parser, run on coroutines with progressive Range downloads from the unidata S3 bucket.
Products: REF/VEL/SRV/CC/ZDR plus tilts.
Render as a polar texture with an OpenGL ES fragment shader, through a MapLibre CustomLayer or a GL overlay synced to the camera.
Add tap-to-read and a 1/3/5 loop.
Biggest risk: the MapLibre custom-layer API and GL sync. Unit tests use recorded KTLX/KPUX volumes.

## Phase 3: Windy mode (2–3 days)
(Order superseded Nov 2 2026: Windy comes after background warning alerts and the GPU renderer; see "Roadmap after v0.3.6".)
Open-Meteo grid with the exact v1.0.2 rules: about 110 pts max, wind plus 1 overlay variable, forecast_hours 24 then lazy full, 1 h cache (memory + disk),
one request in flight, backoff 60/120/300 s, a self-imposed budget of 400/min, 2,500/h and 7,000/day, and an on/off toggle with zero calls when off.
GPU particles through a GL layer, plus the color overlay as a raster image source.

## Phase 4: point forecast + timeline (1–2 days)
One single-location request, cached 15 min. Compose bottom sheet with an hourly strip, sunrise/sunset and moon. The model timeline drives the overlay.

## Phase 5: background severe-alert notifications (2–3 days)
(Nov 2 2026: moved up: next feature after 0.3.6 + cleanup, with saved locations; see "Roadmap after v0.3.6".)
WorkManager polling of NWS alerts for the last known location and state, every 15 min (the OS minimum).
Optionally a foreground "storm mode" service that polls every 1–2 min with a persistent notification, plus de-duplication and notification channels.
Needs POST_NOTIFICATIONS and background-location consent. This is not an official warning source; WEA/NOAA radio still matter.

## Phase 6: home-screen widget (1–2 days)
A Glance widget showing the nearest-site latest composite thumbnail, the active warning count and color, and SPC risk, refreshed every 15–30 min.

## Phase 7: polish (ongoing)
Settings screen, offline caching of basemap tiles for the Colorado hunt (ToS permitting; OpenTopoMap and Esri restrict bulk download), and crash reporting.

Total to feature parity with the WebView app: roughly 10–16 working days of agent effort, plus device test rounds.
