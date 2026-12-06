# Red Dirt Radar pre-build self-review checklist
Run before EVERY build. Batch work; only milestone builds go to Claude.

## Test every touched view
- [x] TOKC REF, VEL, SRV, SW: full loops in Long-range only AND All scans (V038Test.tokcAllMomentsLongAndAll)
- [x] KTLX (and any other NEXRAD site changed): all moments, loop fills (V038Test.ktlxChunksReplayFillsLoop + V036*)
- [x] Replay real fixtures with simulated clock (incl. 8:42 PM TOKC fixture)

## Bugs Claude/William caught before (must not regress)
- [x] Long-range filter applies to REF only (0.3.7 removed all TOKC VEL/SRV/SW frames)
- [x] Newest long-range cut stays in loop when short sweeps follow (pickLoop, 0.3.7.2)
- [x] One shared frame-selection function for poll, renderLoop, step, span, holes (pickLoop)
- [x] Hidden composite layers use COMP_HIDDEN (0.001), never opacity 0
- [x] Composite layers absolute/time-named; refresh doesn't tear them down
- [x] Composite hold bounded (COMP_HOLD_MS) and same tolerance in compKeep; scrub == play
- [x] Preload bounded; no all-or-nothing fallbacks; comments/tests match code
- [x] Cancelled / replacedBy / expired alerts not drawn
- [x] Watches dissolve only after all zones load (merge by VTEC ETN across offices)
- [x] Taps inside watches don't open the alert sheet (warnings only)
- [x] No false gap mark on newest frame; red marks hidden while loading
- [x] Partial sweeps never drawn; short-range TDWR scans not mislabeled as partial
- [x] Header/slider stay in sync with frame list (scan-time follow)
- [x] Range ring/short-range note REF only
- [x] Rollover waits for file to settle; hole retries really re-fetch
- [x] Changelog/notes claims match what the code actually does
- [x] Layer order verified only via the MapOrder enum/anchor functions, not the real adapter (0.6.0 shipped with order tests that never drove RadarMap's insert path or MapLibre's insert rules): order tests now go through OverlayStack (the insert RadarMap uses) on a model with MapLibre's exact rules (missing anchor = on top), through cold start / loop / refresh / toggles / site change / style reload; what the phone shows is still checked on the phone
- [x] Judge "drawn under" from the pixels before calling it a layer-order bug (0.6.0: arrows were on top, but pale and tiny over light-blue echoes)

## New in 0.3.8 (from patched 0.3.7.3)
- [x] Composite readiness gate: only for cold layers (<3 s since create); never while looping
- [x] null compValid does not wipe looping composite layers
- [x] No COMP_AHEAD beyond COMP_HOLD_MS (F6); hold via compFrameHold only
- [x] Never overwrite a good compValid with null
- [x] Shown frame tracked by scan time; play dwells on current frame first
- [x] pickEven empty-slot retry only for k==0 (slot next to newest)
- [x] Legend/header use shown frame's product
- [x] showL2 keeps current slot when key not uploaded yet
- [x] onL2Uploaded re-checks prod/loopN inside lock; cancelled in restartL2
- [x] Archive fallback after FAIL_TO_ARCHIVE consecutive chunk fails; probe GETs a real chunk
- [x] Hist.doneForTarget full-SAILS only on hole retries / retired; normal backfill stops at first 0.5°
- [x] Backfill 404: done only if bytes held; else 60 s doubling backoff (10 min cap); adopt listed key
- [x] Prefs module + unified alertLive; NEXRAD hole reopen like tgftp

## Build rules
- [x] Same package + keystore; never print password; cp -n; don't touch red-dirt-radar.apk
- [x] All unit tests pass, lint 0 errors


## Permanent checks from 0.3.8.1 (Claude hold of 0.3.8)
- [x] Exactly one composite layer at full opacity during loop play and on wrap (CompGate; never gate while looping)
- [x] Gate only when the new layer was created < COMP_READY_MS ago; layers in compKeep preload at COMP_HIDDEN
- [x] tickCompositeGate removes orphan layers/sources when gated id ∉ frameIds (newestRelative bust changes)
- [x] hideComposite and setComposite(on=false) clear deferredIds, shownId, gateId (no stuck-visible composite while looping)
- [x] Chunks→archive after 3 consecutive chunk failures regardless of cur; probe fetches one chunk; failed probe sets archiveSince
- [x] COMP_AHEAD ≤ COMP_HOLD_MS (or deleted); no 10–20 min-old composite under newest frame (F6)
- [x] Normal backfill stops after first 0.5° cut; full-SAILS download only on hole retries
- [x] pickEven empty-slot retry restricted to k==0
- [x] Header/legend/tap readout driven by map.displayedL2Key (the key actually shown)
- [x] Prefs.siteProd read before Prefs.ensureCfgv (cfgv<2 → N0B migration lives)
- [x] CompGate unit-tested; archive↔chunks probe / N-fail / 404 backoff / play dwell covered
- [x] V036SimTest stays under 10 s (do not raise the budget — fix the cause)
- [x] Loosened assertions restored: V035 hole gap, V0363 exact keep==mapped, V036Test.compFrameFor +6 min null


## New in 0.4.0 (vc21) — places and warning alerts
- [x] Places store: add/remove, cap 8, JSON round-trip, reject bad coords (V040Test.placeStoreRoundTripAndCap)
- [x] Points include GPS + places (V040Test.pointsIncludeGpsAndPlaces)
- [x] Polygon match: Yukon hits, Tulsa misses (V040Test.polygonMatchYukonNotTulsa)
- [x] Cancel / replacedBy / expired alerts not notified (V040Test.cancelReplacedExpiredNotHits)
- [x] Dedupe by alert ID; same VTEC is a silent refresh and cancels the old id (V040Test)
- [x] SVR/FFW optional; Tornado Warning stays loud (V040Test.svrAndFfwOptional)
- [x] Tornado Watch can start storm mode without a notification (V040Test.tornadoWatchStartsStormModeWithoutNotification)
- [x] Area param includes the site state plus neighbors (V040Test.areaParamIncludesNeighbors)
- [x] Header time / N/M follow the shown key (AlertWatch.uiFrameIndex; V040Test.uiFrameIndexFollowsShownKey)
- [x] Seen-alert list persists (V040Test.seenRoundTrip)
- [x] Archive-key adoption when a held URL drifted (V040Test.archiveKeyAdoption) — parked 0.3.8.1 item
- [x] Warning-alerts off cancels WorkManager + storm service (code path; AlertBg.cancel)
- [x] WorkManager safe under Robolectric / on-demand init (RadarApp is Configuration.Provider; HeaderRenderTest)
- [x] TOKC REF/VEL/SRV/SW Long + All re-run in this suite (V038Test.tokcAllMomentsLongAndAll)
- [ ] TOKC velocity-near-OKC storm check — stays open, not tested on a phone
- [ ] On-device: screen off 30+ min, live warning / update / cancel, tap-to-polygon, reboot, battery, permission denied, off switch


## New in 0.4.1 (vc22) — Claude review fixes
- [x] VTEC key includes the office (KOUN.TO.W.0012); Norman #12 and Tulsa #12 both ring loud (V041Test.twoOfficesSameNumberBothRingLoud). Alerts.vtecKey stays office-less so multi-office watches still dissolve as one.
- [x] Threat tags stored on SeenEntry; RADAR INDICATED→OBSERVED and CONSIDERABLE→CATASTROPHIC ring loud again (V041Test)
- [x] Background path uses /alerts/active?point=lat,lon per point (max 9). Zone-only warnings and watches (geometry:null) start storm mode / notify as appropriate (V041Test)
- [x] Seen entries kept the full SEEN_KEEP_MS (24h). Cancel a notification only after 2 missed polls, or if expired/cancelled/replaced. Failed or non-200 is no information, not empty (V041Test)
- [x] StormService start failure is written to prefs; Layers sheet shows "storm mode blocked". One-time REQUEST_IGNORE_BATTERY_OPTIMIZATIONS prompt plus a compact button. (code + UI; not device-tested)
- [x] Compact button opens Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS for the Tornado channel, with a line to turn on Override Do Not Disturb. (code + UI; not device-tested)
- [x] getCurrentLocation with timeout on API 30+; last-known / stored fix used only if newer than 30 min; missing time is stale (V041Test.fixAgeThirtyMinutes)
- [x] poll() is single-flight (Mutex shared by the worker and StormService) (V041Test.pollIsSingleFlight)
- [x] TOKC REF/VEL/SRV/SW Long + All re-run in this suite (V038Test.tokcAllMomentsLongAndAll)
- [ ] On-device: battery optimization prompt, Tornado DND override, storm mode with the app closed, stale-location behavior, live point-query alerts


## New in 0.4.2 (vc23) — upgrade re-ring and follow-ups
- [x] Upgrades compare against the highest threat already announced for that office-and-year VTEC, not the first saved message (V042Test.tornado88FollowUpAfterUpgradeIsSilentThenCatastrophicRings). Failed on 0.4.1, passed after.
- [x] An upgrade cancels older notifications for the same warning (V042Test.upgradeCancelsOlderNotification). Failed on 0.4.1, passed after.
- [x] SVR and ordinary FFW upgrades are not loud (warnings channel). Only a Flash Flood Emergency (flashFloodDamageThreat CATASTROPHIC) uses the loud channel — judgment call (V042Test.svrAndFfwUpgradeNotOnTornadoChannel). Failed on 0.4.1, passed after.
- [x] After two missed polls cancel a notice, a still-in-force warning is re-posted silently once (V042Test.afterTwoMissesStillInForceSilentRepost). Failed on 0.4.1, passed after.
- [x] VTEC office key includes the year from the begin time (V042Test.vtecOfficeKeyIncludesYear). Failed on 0.4.1, passed after.
- [x] Fix age can be measured from elapsedRealtimeNanos (V042Test.fixAgeUsesElapsedNanos). Fused provider used on API 31+.
- [x] RadarApp one-shot poll uses ExistingWorkPolicy.KEEP, not REPLACE.
- [x] Alert HTTP client is 10s connect / 15s read (Net.alertsHttp / getAlert). Radar timeouts unchanged.
- [x] Battery-settings intent has try/catch and falls back to general battery / app settings.
- [x] "Storm mode blocked" clears on resume once the battery exemption is on.
- [x] NWS point URL confirmed live (FeatureCollection). App params match. No alarm-sound channel ID change.
- [x] TOKC REF/VEL/SRV/SW Long + All re-run in this suite (V038Test.tokcAllMomentsLongAndAll)
- [ ] On-device soak: follow-up statements after an upgrade, FFE vs SVR channel, silent restore after a flaky cancel, fused location, battery fallback, KEEP one-shot

## New in 0.4.3 (vc24) — interference filter, VTEC end-year, own-notice re-post
- [x] Isolated interference radials are blanked on Level II (TDWR and WSR-88D, all moments). Default on, no Layers toggle (not compact enough). (V043Test synthetic + live TOKC)
- [x] Synthetic single, double, and mid-range spikes are removed; broad echo, squall line, and an isolated small cell are kept (V043Test)
- [x] A filled area next to a spike is kept; only the isolated stretch is blanked (V043Test.filledAreaAdjacentToSpike)
- [x] KTLX replay gate count barely changes (0.0% removed on the vendored 0.5° REF cut) (V043Test.ktlxReplayGateCountBarelyChanges)
- [x] Live TOKC 9:11 PM CT Nov 11, 2026 volume: the 301–302° spoke is in the raw file and the filter removes it (V043Test.tokcLiveSpikeRemovedIfVolumePresent; assumeTrue if the volume file is absent)
- [x] VTEC office-key year comes from the END time (group 6), not the begin time (group 5). Fallback: begin, then sent/effective year. (V043Test.vtecOfficeKeyUsesEndYearNotZeroBegin, vtecOfficeKeyFallsBackToSentWhenEndIsZeros)
- [x] Real NWS SVR #980: the 12:59 PM CT CON update (`000000T0000Z` begin) does not re-ring (V043Test.svr980UpdateAt1259DoesNotRing). Replay strips fixture `replacedBy` so the pair is as-issued.
- [x] A zero-begin update does not re-ring or leave the old notice up (V043Test.zeroBeginUpdateDoesNotReringOrLeaveOldNotice)
- [x] Silent re-post fires only when this exact message's own notice was taken down — not because an older sibling is still `noticeDown` (V043Test.silentRepostOnlyWhenThisMessageWasTakenDown)
- [x] After an upgrade, the older notice is cancelled immediately and the current notice is not re-posted every poll (V043Test.upgradeCancelsOldImmediatelyAndDoesNotRepostEveryPoll)
- [x] **Fixtures must include real NWS update-format VTEC** (`000000T0000Z` begin on CON/EXT once a warning is in effect). The six V043 alert tests use that format; SVR #980 is the saved real product.
- [x] Prove-both: all six alert tests failed on unfixed 0.4.2; with only the year fix, the three re-post tests still failed; with both fixes all six passed. Logs under /workspace/radar/prove-043/
- [x] V042 late-year fixture: only the end time was changed (`270101T0200Z`); the assertion is still `.2027`
- [x] On resume, if the battery exemption is on and storm mode is still inside its 45-min hold, StormService is started again
- [x] Loop timing, optional 250 ms crossfade (default off), L2 core NEAREST / outer LINEAR, and composite maxZoom 12 were compared from 0.3.6.x through 0.4.2 — no smoothness regression to restore; timing tests and the composite gate left unchanged
- [x] TOKC REF/VEL/SRV/SW Long + All re-run in this suite (V038Test.tokcAllMomentsLongAndAll)
- [ ] On-device: confirm the TOKC spoke is gone in the live loop; Crossfade toggle still works; a real NWS CON update does not re-ring; a swiped-away notice does not keep coming back every 90 s

## New in 0.4.4 (vc25) — render checks, filter as a mask, storm-mode hardening, MapController
- [x] TOKC REF/VEL/SRV/SW in Long-range AND All (Nov 3 2026 tgftp storms), through the app's own loop pick: oldest/middle/newest frame drawn; pixels non-empty, every pixel a color of that product's table, ~400 pixels/view: render path equals reference sampler (L2.sampleGate, same color table — not independent truth), asserted exactly (r2), with value ranges (V044Test.tokcRendersAllProductsLongAndAll)
- [x] KTLX incl. SAILS (Apr 28 2024, 4 × 0.5° REF and 4 VEL sweeps, assertEquals in r2) and Nov 1 2026 (non-empty asserted): REF/VEL/SRV/SW render checks, every sweep drawn counted (V044Test.ktlxSailsRendersAllProducts)
- [~] P0-2 VEL ≤ 2 × Nyquist after dealias: holds on 82 of 90 real 0.5° VEL sweeps; 8 sweeps carry 204 known misfolded gates (pre-existing, same counts on 0.4.3) locked so they cannot grow; r2 asserts exactly 90 sweeps, 8 with misfolds, 204 gates. TDWR radar-unfolded cuts are passed through unchanged (checked). (V044Test.velWithin2NyquistOnAllRealVolumes)
- [x] SRV = dealiased VEL − storm motion along the beam at every 5th gate, within the two 0.5 m/s code roundings (V044Test)
- [x] Interference filter is a mask: raw moment data unchanged (SHA-256 of every gate before/after), mask built before dealias, masked gates NaN in the unfold, derived VEL cut shares the raw cut's mask (V044Test.velMaskBeforeDealiasAndOffSwitch, tokcSpokeAndStubMasked)
- [x] TOKC 9:05 and 9:11 PM CT Nov 11: spoke AND 30–100 km stub gone (902–1213 visible gates ≥ 30 km → 1–7, below the 95th percentile of all other radials); 0.4.3 left 14 (fails the same check). Fixtures vendored + in fixtures-manifest.tsv (Fix.require, -Pci fails if missing)
- [x] Real storms untouched: 305 cuts (KTLX, SAILS, El Reno KTLX/KFDR, TOKC Nov 3), 62 M filled gates, 0 masked; r2 asserts exactly 305 cuts (V044Test.realStormsUnchangedByMask)
- [x] No global filter flag: render/sampleGate/deriveVel take `filter`; Layers → Advanced ▸ "Interference filter" (saved, default on, part of the render signature)
- [x] Tap readout = raw value + " (filtered)" on masked gates (V044Test.readoutShowsRawValueAndFiltered)
- [x] Tornado channel: NEW id `tornado-alarm`, USAGE_ALARM, bypass DND requested; old `tornado` channel deleted only when no notice is showing on it; DND buttons open the new id (V044AndroidTest)
- [x] startForeground guarded: failure recorded (time + exception) and shown in Layers + diagnostic report, service stops instead of crashing (V044AndroidTest.startForegroundFailureIsRecordedNotACrash)
- [x] Storm mode first poll in 2 s, or one storm interval after a poll < 15 s old (V044Test.stormFirstPollWithin5s)
- [x] One-time setup card (battery + DND) at the top of Layers; hides when both are done or dismissed (V044Test.setupCardOnlyWhenSomethingIsLeft)
- [x] Diagnostic report: heap, GPU textures (n/a on CPU, with estimate), render times, MB/h (V044Test.diagnosticLines; V044AndroidTest VM test)
- [x] MapController split + RadarRenderer/CpuRenderer: CpuRenderer output = L2.render tile for tile (V044Test.cpuRendererIsTheOldPath); RadarVm replay test publishes frames + step together, no false gap marks (V044AndroidTest.publishesStepWithFramesNoFalseGaps)
- [x] Timers: 250 ms tick only while a composite gate is pending (skipped ticks proven no-ops over 3000 random steps); 15 s clock only while resumed (V044Test.gateTickOnlyWhenNeeded)
- [x] Dead code removed (Moment.blank, geoLutCount, filterTdwrScans, Logic.loopFrames → test helper, RadarMap.layerOrder/visibleStormLayers); wipe guard: TDWR Long keeps VEL/SW frames (V044Test.tdwrLongKeepsVelAndSwFrames)
- [x] P0-7: source-text grep tests replaced (V0363Test, unused V034/V035 helpers); test compiler warnings in V034Test/V0371Test fixed; lint 0 errors, 6 warnings (was 33)
- [x] Crossfade on by default (one-time migration fadeMig=44, later choice kept); 2 s newest-frame dwell unchanged (V044AndroidTest)
- [x] Full -Pci suite: 267 total, 256 passed, 0 failed, 11 skipped (the usual live/probe tests). No assertion, tolerance or time limit loosened (V043Test.versionIs043 became V043Test.versionIs043OrLater, exact check moved to V044Test.versionIs044)
- [x] r2 MF-1: data-rate baseline taken when RadarVm is created (Diag.Meter.start), so the first Share after a soak has MB/h (V044Test.meterBaselineAtStart, V044AndroidTest.meterStartsWhenViewModelIsCreated)
- [x] r2 MF-2: caller-side storm start failure (StormService.start) records the reason too; Layers shows "Last start failure: …" whenever one is recorded, not only while blocked (V044AndroidTest.callerSideStartFailureIsRecorded, V044Test.stormStartNoticeWheneverRecorded)
- [x] r2 seam: composite rebuild then loop sync in one call (CompositeSync.set over a CompositeTarget that RadarMap implements); fake-map test checks the order and that the rebuild never shows the newest while looping (V044Test.compositeSetThenSync). Replaces the dropped V0363Test grep for the CompositeSync side; MainActivity's single call to it is not run on the box
- [ ] On-device: storm mode with the screen off for 30+ min (90 s cadence held? first-poll delay after a watch starts it; wake lock only if it stalls — William's decision 1); alarm channel sound + DND override after upgrade, old channel removal, storm-mode start failure path on Android 14/15, first poll timing, setup card, crossfade default, MapController parity, diagnostic lines after a 30-min soak (P0-10)

## New in 0.4.5 (vc26): map seam, GPU check, GRIB2 + .idx fetcher, network budget, parked items
- [x] Version 0.4.5 / 26 (V045Test.versionIs045); V044Test.versionIs044 → versionIs044OrLater (same precedent as 0.4.4)
- [x] Map seam: MapController's API has no MapLibre types (reflection check); lifecycle forwarding + refresh on return; start once; ON_DESTROY drops the port and later calls are no-ops; upload/showL2/composite sync go through MapPort; trim levels (V045MapSeamTest, 7 tests, fakes). MapLibreHost/RadarMap only compile on the box
- [x] GPU check off by default, behind Layers → Advanced; pure rule tested (GLES 3, texture ≥ 1832, highp, no software renderer); probe once per process, survives a throwing probe; Robolectric (no EGL) gives "not suitable", no crash (V045Test, V045AndroidTest). No eglTerminate (shared display)
- [x] GRIB2: synthetic encoder tests for 5.0, bitmap, 5.2/5.3 orders 0–2, missing modes 0/1/2, negative diffs; malformed/unsupported throw; 5 real NOAA fields equal ecCodes 2.50.0 (grid, n, min/max/mean, 38 points, Yukon OK nearest point) (V045GribTest)
- [x] .idx: real HRRR (170 lines) and GFS (743) inventories parse; sub-messages share a range; spans merge only adjacent/within gap; fetcher downloads exactly the wanted ranges and checks GRIB…7777 and byte counts; newest-run 404 → previous run (V045NetTest)
- [x] Budget: off = zero calls; per-minute/hour/day caps; byte cap; backoff 60/120/300 s, none after a 404; single flight (6 concurrent callers, max 1 in flight); switching off afterwards refuses with no request started (V045NetTest)
- [x] D5 NDK: decided no for 0.4.5, reasons in NOTES-045.md; nothing installed
- [x] 3 dB boundary at 360 and 720 radials: 2.5 kept, 3.0 and 3.5 masked (V045Test.excessRuleBoundaryAtExactly3dB)
- [x] Cluster width 3° (V045Test.clusterWidthIsInDegrees; fails on the 0.4.4 3-radial rule: prove-045/045-prove-cluster-on-044-rule.log). Real data identical to 0.4.4 r2: 305 cuts 0 masked, TOKC spike counts, KTLX 0.0%, P0-2 90/8/204
- [x] Poll result committed (sync) before any notice; notice still posted if the write fails (V045AndroidTest)
- [x] Notification permission prompt rule: Android 13+, warnings on, not allowed, not asked before (V045Test.notificationPromptAtStartup); guarded by SDK check in MainActivity
- [x] Warning notice: small icon ic_stat_alert, loud = PUBLIC, others PRIVATE (V045AndroidTest.warningNoticePolish)
- [x] Quiet skips carry reasons; views-count tautology replaced by real per-view checks; 512 MB V044 check re-run without -q (27/27)
- [x] P0-2 ratchet untouched (90 sweeps, 8, 204 gates)
- [x] Full -Pci: 308 total, 297 passed, 0 failed, 11 skipped (same 11 as 0.4.4); lint 0 errors, 5 warnings, 1 hint (prove-045/)
- [ ] On-device: GPU check line on the Pixel; notification prompt order on a fresh install; lock-screen text of a loud warning; status-bar icons; map camera kept after rotation / process re-create; low-memory path; storm mode unchanged

## New in 0.5.0 (vc27): Smooth radar
- [x] Version 0.5.0 / 27 (V050Test.versionIs050); V045Test.versionIs045 → versionIs045OrLater (same precedent)
- [x] Old lineage checks (V036/0361/0362/0363/037/0371/0372/038/0381/040/041/042 versionIs…) asserted `startsWith("0.3."/"0.4.")`, which 0.5.0 fails (12 failures in the first full run, prove-050/050-full-suite-Pci-run1.log). Replaced by `Ver.atLeast(name, <that test's own version>)`: same meaning, stricter (own version, not just the minor line); Ver itself tested (V050Test.versionLineageCompare)
- [x] Smooth draws exactly the pixels Classic draws and the same range-folded pixels: synthetic (constant field with holes = identical pixel for pixel; ramp; folds; couplet; RF block; sub-5 dBZ REF; masked spoke) and real TOKC + KTLX REF/VEL/SRV/SW (V050Test)
- [x] Bilinear weights exact in range and azimuth; nearest radial keeps ≥ ½ weight; wrap at 0/360 both directions; gaps > 1.5 spacings not bridged; duplicate azimuths skipped (r2) (V050Test)
- [x] VEL fold: raw ±26 m/s fold (Nyquist 28) never blended: values stay ±26 and Smooth == Classic pixel for pixel (V050Test.velocityFoldIsNeverBlendedIntoAZeroLine)
- [x] No new extremes / invented couplets: 20 000 random points (synthetic) and 4 000 per real VEL/SRV sweep lie inside the 3 × 3 neighbourhood's range and within ½ Nyquist of the nearest gate; a ±35 m/s couplet keeps full strength (V050Test)
- [x] Below-threshold, range-folded and interference-masked gates never take part; with the filter off the spoke does blend (proves the exclusion matters) (V050Test)
- [x] Smooth actually smooths: 46–76 % of drawn pixels change on real REF/VEL/SRV/KTLX SW, 8 % on TOKC SW (asserted ≥ 5 %); staircase gains in-between colours
- [x] SmoothRenderer = Smooth.render per tile; timing printed (KTLX full layout: Classic ~80 ms, Smooth ~100 ms JVM)
- [x] Decision: Classic / session fallback / Smooth; r2: no GPU input at all (V050Test.smoothOrClassicDecision, smoothDoesNotDependOnTheGpuCheck)
- [x] Fallbacks: FallbackRenderer draws the frame with Classic on any exception or OutOfMemoryError, never on cancellation; SlowGuard 3 × > 2.5 s in a row; RadarVm with a failing smooth renderer: tried once, Classic for the session, loop re-drawn, reason in log and UI state (V050Test, V050AndroidTest)
- [x] RadarVm Smooth loop on the recorded TOKC replay: frames smooth, signature s=true, diag "(Smooth)"; switching to Classic re-draws every frame (new keys, same scans), diag "(CPU)"; tap readout text identical in both and equal to L2.sampleGate's gate (V050AndroidTest)
- [x] Map core filtering: bilinear only for smoothed REF/SW, nearest for VEL/SRV and Classic; through MapController to the port; no call after destroy (V050Test)
- [x] ~~Level II start waits for the GPU check at most 3 s~~ removed in r2 (asserted gone: V050Test.smoothDoesNotDependOnTheGpuCheck)
- [x] Smooth is the default look (V050AndroidTest)
- [x] P0-2 ratchet untouched (90 / 8 / 204); real-data outputs of the existing tests identical to 0.4.5 (Classic path unchanged)
- [x] Full -Pci: 329 total, 318 passed, 0 failed, 11 skipped (same 11); lint 0 errors, 5 warnings, 1 hint, same issues as 0.4.5 (prove-050/)
- [ ] On-device: the look on the Pixel (REF/VEL/SRV/SW, TOKC and a NEXRAD site), zooming in (core bilinear for REF), loop + crossfade, Smooth/Classic switch, the opt-in GPU check answer and the "Radar look" note, smooth draw time in the diagnostic report (guard at 2.5 s)

### 0.5.0 r2 (Claude review of 0.5.0)
- [x] MF-1: SlowGuard records the draw call only (plain + FallbackRenderer path); slow dealias/SRV (VEL + SRV) keeps Smooth, slow draw trips it (V050AndroidTest.slowDealiasOrSrvDoesNotTripTheGuard / slowDrawStillTripsTheGuard); the first fails with 0.5.0's whole-frame timing
- [x] Rec. 2: RenderMode.decide(want, fallback) has no GPU parameter (reflection), Logic.gpuPending / GPU_WAIT_MS gone, MainActivity runs GpuProbe only when the Advanced toggle is on, Prefs.gpuCheck default false (V050Test, V050AndroidTest.smoothIsTheDefaultLook)
- [x] Rec. 3: Ring.partner skips radials < ¼ nominal spacing; synthetic 720-radial sweep with 0.02° overlaps at start and end: partners, weights and blended values exact, Smooth == Classic pixels; duplicate 5/5/6 → az 6 at 0.1; all-same azimuth → none (V050Test)
- [x] Real KTLX/TOKC Smooth tiles identical to r1 (284 CRCs, scratch test, not shipped)
- [x] Fallback re-pass: no frame drawn in Classic twice (V050AndroidTest.failingSmoothDrawFallsBackToClassicForTheSession)
- [x] Cosmetics: MainActivity uploadLoop / coreFilter comments, Logic.kt askNotifyAtStart doc
- [x] Version still 0.5.0 / 27; no APK, no signing, keystore untouched

### 0.5.0 build pass (Claude r2 approval, non-blocking N1–N3)
- [x] N1 Prefs KDoc; N2 GPU probe effect keyed on gpuCheck only (V050Test.gpuProbeEffectKeysOnTheDiagnosticSwitchOnly, fails on r2 source); N3 RadarVm comment
- [x] Full -Pci + lint before assembleRelease (prove-050-build/); version 0.5.0 / 27; signing cert = 0.4.4's

### 0.6.0 beta (source only; William: "windy and 3d beta build … fix the scroll")
- [x] Cold start: pendingAgain lets the running backfill pass re-draw released frames (V060AndroidTest.releasedFramesRedrawnByTheRunningPassNotAfterTheLock fails without it); player holds newest while loading (Logic.Loop.playerIdle); loading row + progress
- [x] RadarScope timing 1.5/1.0/0.6 s + 3 s hold (V033Test schedule updated to the new numbers, same strictness); dip-free fade plan; 2-slot opacity updates; continuous scrubber, hard cuts while dragging (V060Test)
- [x] Soft edges: synthetic rules + real TOKC/KTLX REF/VEL/SRV/SW; same colour as sharp Smooth where both draw; fold never blended; RF kept; within one gate of data; soft fallback → Classic with honest chip (V060Test, V060AndroidTest)
- [x] Configure default softEdges=false keeps V050AndroidTest on the sharp path; N2 effect line untouched
- [x] Windy BETA off by default (Prefs), NetBudget gated by the toggle; rotation, arrows JSON (locale-safe), field image, loader requests/bytes/reuse/fallback on real HRRR fixtures (V060Test, V060AndroidTest)
- [x] Cross-section BETA off by default; synthetic + real El Reno KTLX volume; volume reuse 10 min; OOM → message (V060Test, V060AndroidTest)
- [x] Full -Pci: 364 total, 353 passed, 0 failed, 11 skipped (same 11); lint 0 errors, 6 warnings (0.5.0's 5 + "newer Gradle available"), 1 hint (prove-060/)
- [x] versionCode 28 / "0.6.0"; no APK, no signing, keystore untouched
- [ ] On-device: loop feel and scrubbing, pan/zoom jank during the loop, cold start on a slow network, soft edges look, Windy beta, ✂ section, phone memory for a full volume

### 0.6.0 beta r1 (Chief of Staff: PASS; should-fix items folded in with William's OK)
- [x] 3D off → clearCrossSection (job, result, cached volume) + sheet closed (V060AndroidTest.crossSectionClearedWhen3dTurnedOff)
- [x] XVolume.fetch and Windy requests on Dispatchers.IO, decode/parse on the caller (V060Test …RunsOnIoDispatcher ×2)
- [x] Windy field bitmaps recycled via Handoff after hand-over / removal (V060Test.handoffReleasesThePreviousOnly, V060AndroidTest.windyFieldBitmapsRecycledSafely)
- [x] 5 GRIB fixtures vendored, manifest "vendored", sha unchanged
- [x] "Windy beta" wording
- [x] Touched tests first (V060Test 28, V060AndroidTest 8), then ONE full -Pci + lint (prove-060-r1/)

### 0.6.0 beta r2 (Claude r1 review: request changes #1, #2)
- [x] #1 MapOrder: field < comp < site < l2 < arrows < alerts in cold-start / L2-off / L2+composite / re-enable scenarios (V060Test ×3)
- [x] #2 xsVol cached only in the Main post with the result; @Volatile; clear during parse keeps it null (V060AndroidTest.clearDuringParseDoesNotKeepTheVolume)
- [x] #3 late HRRR run: only the newest .idx tried, 404 keeps grids as fallback, no re-download (V060Test.lateRunDoesNotRedownloadTheRunOnScreen)
- [x] #4 uploadJob skips when pendingAgain already consumed; cold start no double draw; normal re-request draws once (V060AndroidTest)
- [x] #5 grids cached per run + field; site switch = no download; Windy off clears (V060Test.siteChangeReusesTheDecodedGrids)
- [x] Minors: pairwise min Nyquist in sections (V060Test); old arrows cleared on site/field change (V060AndroidTest); S3 paging parked
- [x] Existing V060 Windy loader tests unchanged and passing; touched tests first, then ONE full -Pci + lint (prove-060-r2/)

### 0.6.0 beta build pass (Claude r2 approval: optional #4 edge case; Chief of Staff gen-counter note)
- [x] Optional #4: a pass that consumed pendingAgain gives it back when it returns early: no frames, SRV with no storm motion, draw throws (V060AndroidTest.reRequestKept… ×3; all 3 fail with the restores removed, prove-060-build/mutation-check.log)
- [x] Windy generation bumped on a field/place change (WindyLoader.invalidate from configureWindy); an in-flight old-field load cannot store (V060Test.inFlightLoadOfOldFieldCannotStoreAfterInvalidate; fails with invalidate a no-op, mutation-check-invalidate.log)
- [x] WindyLoader.requests backed by AtomicInteger
- [x] GeoImage KDoc moved off MapOrder onto GeoImage
- [x] Touched tests first (V060Test 35, V060AndroidTest 13), then ONE full -Pci + lint, then assembleRelease with the existing signing config; cert checked against 0.5.0 (prove-060-build/)

### 0.6.1 (William's 0.6.0 video: arrows look under the radar, arrow dots zoomed out, frozen readout)
- [x] #1 every overlay add through OverlayStack.insert → MapOrder.anchor (always an id in the style) + order check/repair (V061Test.realOrderAfterEverySequence, radarReAddedAfterTheArrowsGoesUnderThem, orderRepairLiftsTheWindyLayersBackOverTheRadar, missingAnchorPutsALayerOnTopInMapLibre, anchorIsAlwaysALayerInTheStyle); dark casing under the arrows; repairs counted in the diagnostic report
- [x] #2 arrows in screen space: ~50 dp spacing per half-zoom step, 14 dp minimum length, calm (< 2 kt) hidden, ≤ 1681 arrows, rebuilt on camera idle only from the cached grids (V061Test arrows… ×6, V061AndroidTest.arrowsFollowTheCameraFromTheCachedGrids)
- [x] #3 readout keeps the tap point and re-samples the shown frame once per frame change (V061Test.inspect… ×2, V061AndroidTest.readoutSampledFromEachFrameCarriesThatFramesTime)
- [x] versionCode 29 / 0.6.1 (V061Test.versionIs061; V060's exact check became ≥, as older version tests did)
- [x] Touched tests first, then ONE full -Pci + lint (prove-061/); no APK

### 0.6.1 r1 (Chief of Staff PASS; three should-fixes folded in)
- [x] #1 field image sent only when it changes (WindyPush; V061Test.windyPushSendsTheFieldOnlyWhenItChanges, V061AndroidTest.cameraRebuildKeepsTheSameFieldImage)
- [x] #2 windyView @Volatile (V061Test.windyViewIsVolatile)
- [x] #3 one layer-list read per batch + one order check; stale-cache safety net; repair still covered (V061Test r1 ×4; mutation check)
- [x] Version stays 29 / 0.6.1; first touched-tests attempt logged as is (prove-061-r1/touched-tests-attempt1.log), then the rerun, then ONE full -Pci + lint; no APK

## 0.6.1 final (Claude minors)
- [x] Arrow spacing/length even across latitudes at z4 (30N/35N/48N measured in Mercator dp) — lowZoomSpacingAndLengthEvenAcrossLatitudes; existing length check now per arrow's own latitude in screen dp (bounds unchanged).
- [x] 3 km floor: z10–12 spacing test; no new requests at z10–12 (zoomRebuildsFromTheCachedGridsWithoutDownloading extended).
- [x] Fixed 45 km layout lazy; not built on load; still correct on access (V060 tests that read `.arrows` unchanged).
- [x] batch: exception propagates (same instance), no check read, no repair; next good batch repairs.
- [x] lastViolation cleared on a clean check.
- [x] Fresh eyes: lattice skips rows beyond ±85° and off-world y; lon may exceed ±180 (MapLibre wraps GeoJSON; grids sample returns null outside CONUS → no arrow). Arrow count still ≤ (2·VIEW_N+1)².

## 0.7.0 beta (vc30; source only; William Nov 16 list + parked items)
- [x] Touched views re-tested through the new band split. These all passed in the full run, now drawn by `Bands` and not the 4-band split:
  - TOKC REF/VEL/SRV/SW in Long-range only and All scans (V038Test.tokcAllMomentsLongAndAll)
  - KTLX loops (V038/V036)
  - Smooth/Soft real sweeps (V050Test, V060Test)
  
  Pixel identity against the 0.6.1 split, every tile, Classic and Smooth: V070Test.bandsDrawTheSamePixelsFaster.
- [x] Tile pixel arrays allocated before the bands start (Bands.prepare). This fixes a latent first-frame race with parallel bands.
- [x] Layer order untouched: no map layer added or moved (the 3D view is a sheet). MapOrder, OverlayStack.insert and the repair are unchanged; V061 order tests pass.
- [x] 3D cache (xsVol) still written only in the Main post step, and still @Volatile. A cancelled storm3d job cannot store it (withContext(Main) does not run once cancelled). Closing the sheet clears it (V070AndroidTest.storm3dOnDemandReusesTheVolumeAndClears).
- [x] 3D offered only for tornado threats (TVS/ETVS ≤ 10 km or a Tornado Warning under the tap); nothing is downloaded before the button (Storm3D.offer, V070Test.offerOnlyForTornadoThreats).
- [x] Points bounded (≤ 300 k, stride), cylinder respected, other storms excluded, empty and no-position cases handled (V070Test.syntheticStormSceneHasItsTopsAndStaysInTheCylinder); real El Reno volume (realElRenoSupercellIn3D).
- [x] Windy forecast hour 1..18: grids cached per field+hour; the disk store makes going back or relaunching request-free; out of range is rejected (V070Test.forecastHoursLoadWithGustAndComeBackFromDisk, V070AndroidTest.windyForecastHourAndPointWind).
- [x] GUST optional: not in `missing`; "gust n/a"; the 0.6.x Windy request-count and missing-list tests are unchanged and pass (V060Test, V061Test); runWithoutGustStillLoads.
- [x] Point wind = the rotated earth-relative u/v (same as the arrows), "from" direction, kt (pointWindAndGustFromRealHrrr); readout text and CT label (compassAndReadoutText).
- [x] Disk cache:
  - bounded by size and age, LRU, temp file + rename, failures ignored (diskCache… ×2)
  - archive bucket only; prefix + append; no holes stored; errors propagate (cachedRangeServesPrefixesAppendsAndSkipsHoles)
  - relaunch = 0 range downloads on real KTLX (relaunchBackfillComesFromDisk)
- [x] Light data: pure decision + loop cap (lightDataDecisionAndLoopCap); real KTLX live reads 33 % of the bytes and still rolls over with a frame per volume (lightModeReadsLessAndStillRollsOver); VCP tilts still listed (lightTiltsMergeVcpAngles); budget cap 20 MB/h (netBudgetByteCapFollowsLightData); VM poll/budget/report (V070AndroidTest.lightDataReachesThePollTheBudgetAndTheReport).
- [x] Threads: L2Live.light, RadarVm.lightOn and RadarVm.l2Cache are @Volatile; DiskCache is synchronized; NetworkCallback is delivered on the main Looper and unregistered on dispose.
- [x] Diagnostic report: diagLines keeps its 4 lines (V044AndroidTest); extra lines come from diagExtraLines; recent rate (recentRateIsTheSteadyStateNotTheColdStart).
- [x] Version 30 / 0.7.0 (V070Test.versionIs070). V061's exact check became ≥, as in earlier version tests.
- [x] No asserts or tests loosened, deleted or skipped. The only edit to an old test is the version check (exact → ≥), the documented precedent.
- [x] Item 3 (7–200 frame loop) left out with numbers and a plan (NOTES-070.md).
- [x] Touched tests first, then ONE full -Pci run + lint (prove-070/). The first touched-test attempt failed at Gradle dependency resolution (offline cache cold on this box) before any test ran; it is logged as is.
- [x] Keystore not touched; no APK built.

## 0.7.0 beta r1 (Claude review)
- [x] #1 slider always shown with Windy on; arrows/readout kept across hour changes; cached hours load with no request after a refusal; retry at the refusal's time (V070r1AndroidTest.refusedHourKeepsArrowsAndCachedHoursStayReachable, V070r1Test.retryWaitFollowsTheRefusal, sliderLabelSaysWhatIsOnScreen).
- [x] #2 per-message save; refused gust = gust n/a, asked again later (V070r1Test.aRefusalPartWayKeepsTheMessagesAlreadyDownloaded, aRefusedGustIsGustNaAndAskedAgainLater, fetcherWithoutOptionalsKeepsFileOrderAndFailsWhole).
- [x] #3 hysteresis 1.5/3 Mbps + 3-min hold (V070r1Test.lightDataDoesNotFlapAroundTheThreshold).
- [x] #4 3D conflation + in-loop cancel (V070r1Test.renderStopsWhenCancelled, V070r1AndroidTest.threeDDragIsConflatedAndTheDrawerNeverSticks).
- [x] Minors: Storm3D comment; "costs nothing" wording; Caches.init off main (V070r1Test.cacheCleanupRunsOffTheCallingThread).
- [x] Reflection: L2Live.light, RadarVm lightOn/l2Cache/xsVol/windyView/windyWaitMs @Volatile; WindyLoader req AtomicInteger (V070r1Test.sharedFieldsAreVolatileAndTheRequestCounterAtomic).
- [x] Data Saver toggle picked up without a network change (V070r1AndroidTest.netWatchPicksUpDataSaverAndCapabilities).
- [x] No tests loosened, deleted or skipped; no old test edited in r1. Touched tests first (128/128 passed on the first attempt), then ONE full -Pci + lint (prove-070-r1/). Keystore not touched; no APK built.

## 0.7.0 beta r2 (Claude review of r1)
- [x] #1 launch null → weak applies at once (V070r2Test.launchNullThenWeakAppliesAtOnce).
- [x] #2 weak → null → weak stays capped throughout; the hold still counts from the last real change (V070r2Test.weakNullWeakStaysCappedThroughout).
- [x] #3 saved hour with a refused gust opens with "gust n/a" and no download when the budget refuses the inventory; a missing required message still fails (V070r2Test.savedHourWithRefusedGustOpensWhenTheBudgetRefusesTheInventory).
- [x] #4 3D: renders complete during a drag, one at a time, final image = last position (V070r1AndroidTest.threeDDragIsConflatedAndTheDrawerNeverSticks, r1-only test changed on purpose, see RESPONSE-TO-CLAUDE-r2.md).
- [x] No pre-r1 test edited; no test deleted or skipped. Touched tests first: attempt 1 had 1 failure (logged); attempt 2 passed. Then ONE full -Pci + lint (prove-070-r2/). Keystore not touched; no APK built.

## 0.7.1 beta (vc31; GPS nearest radar)
- [x] Nearest math: known coords, TOKC never auto-picked, every NEXRAD nearest to itself (list edges), ties → list order, far outside the network (V071Test.nearestKnownCoordsAndTdwrNeverPicked, nearestEdgesOfTheListAndTies).
- [x] Hysteresis: midpoint jitter 200 fixes → 0 switches; just under/over both the 15 % and 10 km rules; hold 9 vs 11 min (midpointJitterNeverFlips, thresholdJustUnderAndOver).
- [x] Poor/stale fixes: 5 km / 30 min edges, unknown accuracy, unknown age, tap Auto with a poor fix (poorOrStaleFixesNeverMoveTheSite).
- [x] No permission / no fix fallback (noPermissionOrNoFixKeepsTheLastSite); Auto vs manual (autoVsManual).
- [x] Persistence: last used → manual → KTLX; manual pick then Auto then relaunch (V071AndroidTest.startSiteLastUsedThenManualThenKtlx, manualPickThenAutoThenRelaunch); Location → SiteFix (locationBecomesSiteFix).
- [x] No new permissions, no new location requests.
- [x] Version 31 / 0.7.1 (V071Test.versionIs071). V070Test.versionIs070 exact → ≥ 0.7.0 (documented precedent). No other test changed.
- [x] Touched tests first (126, all passed on the first attempt), then ONE full -Pci + lint (prove-071/). All TOKC/TDWR tests pass (2 live-network TOKC tests skipped as in every -Pci run). Keystore not touched; no APK built.

## 0.7.2 beta (vc32; Sun & Moon card)
- [x] Sun vs USNO, 64 days, all five events within 2 min (V072Test.sunMatchesUsnoEveryDay); solstices + daylight (solsticesAndDaylight).
- [x] DST: Mar 8 and Nov 1 2026 in America/Chicago, sun and moon, incl. no-moonrise on both and the neighbour days (dstChangeoverDaysInCentralTime).
- [x] Moon vs USNO, 64 days within 5 min; no-rise / no-set days; illumination ±2 %; phase (moonMatchesUsnoEveryDayIncludingNoRiseNoSet).
- [x] Shooting hours ±30 min, inclusive ends, unknown when no rise/set (shootingHoursAreHalfAnHourEachSide); ODWC rule checked and saved.
- [x] Location fallback: good fix → last fix → site; poor/stale fixes skipped (placeFallsBackFromGoodFixToLastFixToSite).
- [x] Dial angles, formatting, polar day/night (dialAndFormatting); card at Pixel 11 Pro XL size, both tabs, compact ≤ 240 dp (V072AndroidTest).
- [ ] Slider label wiring in MainActivity has no UI test (the decision `SunMoon.inShootingHours` is tested).
- [x] Version 32 / 0.7.2 (V072Test.versionIs072); V071Test.versionIs071 exact → ≥ (precedent). No other test changed.
- [x] Touched tests first (all passed first run), ONE full -Pci + lint; TOKC tests pass. Keystore not touched; no APK.

## 0.7.2 beta r1 (vc32 / 0.7.2 kept; Claude's 0.7.2 review)
- [x] MUST 1: printed times rounded to the nearest minute; shooting start rounded UP, end DOWN (SunMoon.shootingHours/hm). Printed strings vs USNO on all 64 days: sunrise ≠ on 1 day, sunset on 2 (≤ 2 asserted); every printed time within 1 min; printed shooting start never before USNO rise − 30, end never after USNO set + 30 (V072Test.printedMinutesMatchUsno).
- [x] MUST 2: slider on its own full-width line, label + amber note on one fixed line below (Controls.kt WindyHourSlider). Width and line height identical across 6 states incl. loading and "(showing +N h)" (V072AndroidTest.windySliderWidthNeverChanges).
- [x] Tolerances tightened: sun 2 → 1 min, moon 5 → 1.5 min, illumination ±2 → ±1 %, daylight ±4 → ±2 min. None loosened.
- [x] Assertion that could not fail (Mar 8 "7:51 AM") now compares the printed string with USNO's; OUTSIDE_SHOOTING check now exact.
- [x] "last known location" only for a stale fix or the stored fix; a fresh rough fix → "your approximate location" (placeFallsBackFromGoodFixToLastFixToSite, all 6 branches + boundary).
- [x] Bottom row: weighted 0.7.2 layout when labels fit (Pixel 448 dp, font 1.0, widths = weights), scrolls instead of clipping otherwise (320 dp at font 1.3 and 2.0) (V072AndroidTest.bottomBarKeepsWeightsOnPixel / bottomBarNeverClipsOnNarrowPhoneWithLargeText).
- [x] r1 regen (Claude's r1 checklist): daylight from rounded rise/set; printed daylight = printed sunset − sunrise on 64 + 3 DST days (printedDaylightEqualsPrintedSunsetMinusSunrise); hm rounding units (hmRoundsToNearestMinute).
- [x] r1 regen: slider width identical inside vs outside and panel height unchanged at 448 dp and 360 dp, font ×1.3 (windySliderSameWidthInsideOutside448Font13 / 360Font13).
- [x] r1 regen: Claude's verify-072 harness re-run on the r1 SunMoon.kt: sunrise ≠ USNO 1/64, sunset 2/64, start early 0/64, end late 0/64 (prove-072-r1/verify-072-rerun).
- [ ] The `outside` computation inside MainActivity is still not UI-tested (its pieces, inShootingHours and WindyHourSlider, are).
- [ ] On-device (after APK): card on the Pixel, slider drag across dawn/dusk, bottom row with 3D showing at large font.
- [x] Changed asserts disclosed (TEST-AND-LINT-RESULTS.md). Touched tests first, ONE full -Pci + lint. Keystore not touched; no APK.

## 0.7.2 beta r2 (vc32 / 0.7.2 kept; Claude's r1 review + patch)
- [x] Claude's red-dirt-radar-0.7.2-r2.patch read in full (5 files: Controls.kt, SunMoon.kt, SunMoonCard.kt, V072AndroidTest.kt, V072Test.kt; no build config, signing or network changes); `git apply --check` clean, applied unmodified.
- [x] Shooting window = printed sunrise − 30 / printed sunset + 30, with a 6 s guard band (sunrise up, sunset down near a half minute); card lines use riseShown/setShown; daylight from the same minutes.
- [x] Changed asserts disclosed: printedMinutesMatchUsno ≤ 2 → ≤ 3 sunrise / ≤ 5 sunset (Claude-requested; direction asserts at V072Test:165–166 and window-consistency assert at :173 added); shootingHoursAreHalfAnHourEachSide now asserts printed sunrise − 30 / sunset + 30 exactly plus guard edges; windySliderWidthNeverChanges reads label and note as two nodes.
- [x] Added here: Nov 22 spot check (Sunset 5:21 PM, shooting ends 5:51 PM) in shootingHoursAreHalfAnHourEachSide; V072AndroidTest screenshots → prove-072-r2.
- [x] Amber note is its own Text, never ellipsized: windyNoteWholeWhileDragging448Font13 / 360Font10 / 360Font13 (Claude couldn't run them; passed here first run).
- [ ] Deferred: minor 1 (≈ 25 km cap on "approximate location"): the stored last fix is the same rough fix, so falling through needs a stored-fix accuracy field; not trivial. Minors 2–4: on-device list / no action.
- [ ] On-device (after APK): card today Sunset 5:21 PM / shooting ends 5:51 PM; slider drag across dawn/dusk at large font; bottom row with 3D showing (and no scroll hint at 320–360 dp).

## 0.7.3 beta (vc33; William's Stratford field test, DIAG.md)
- [x] Fix 1 commanded angle: Logic.elLabel (Message 5 within VCP_TRUST, else measured); header and feed chip; real KAMA volumes 0.483/0.440 → both "0.5°" (V073Test.realKamaVolumesPrintOneTilt).
- [x] Fix 2 composite hidden under fresh Level II (fallback; clip not possible with MapLibre rasters). Same off path as the toggle (setComposite(on=false)); Logic.l2Fresh / compVisible tested; CompositeSync with compShown tested (V073Test.compositeSyncHonoursCompShown). Layer order untouched; "Exactly one composite layer while looping" unchanged when shown.
- [x] Fix 3 one wind line (Windy.windLine), time once; no wind when another hour is on screen.
- [x] Fix 4 note only within 2 h of dawn/dusk (SunMoon.outsideNearEdge); edges ±1 min tested at Yukon and Stratford; midnight off.
- [x] Fix 5 one row + fixed slot; slider width and row height constant over every label/note state at 448/360 dp, ×1.0/×1.3 (V072AndroidTest updated + V073AndroidTest). Changed asserts disclosed (pack TEST-AND-LINT-RESULTS.md).
- [x] Fix 6 Tracks pill rule tested (Logic.Tracks.pillVisible); Tracks still in Layers.
- [x] Fix 7 clear-air hint for 31/32/34/35 (34 added: KAMA real data), hint whole at 448 and 360 ×1.3.
- [x] TOKC REF/VEL/SRV/SW Long + All re-run in the full suite (V038Test.tokcAllMomentsLongAndAll). No radar decode/render code changed.
- [x] Touched tests first (first completed run: 5 failures, disclosed), then ONE full -Pci + lint. Keystore not touched; no APK.
- [ ] On-device: composite gone under live KAMA/KTLX and back when Level II is off; wind row at large font; pill appears when paused.


## 0.7.4 beta (vc34; Claude's 0.7.3 review, 7–200 frame loop, moon tab, optimization, William's 0.7.3 field video)
- [x] (a) Composite grace on the archive fallback: + one scan interval, composite only (Logic.compL2Fresh; V074Test.compositeGraceOnArchiveFallbackOnly).
- [x] (b) elLabel tolerance 0.25° (Logic.EL_LABEL_TOL; V074Test.elLabelToleranceIsQuarterDegree + V073Test edge, disclosed).
- [x] (c) Tracks menu never reopens after the loop (TracksPill owns its state; V074AndroidTest.tracksMenuDoesNotReopenAfterTheLoop).
- [x] Composite hidden only in clear-air VCPs 31/32/34/35, never under TDWR/TOKC (V074Test.compositeHiddenOnlyInClearAirNexrad).
- [x] Tilt chips = commanded angles; real KAMA volumes give identical chips (V074Test.tiltChipsUseCommandedAnglesOnKama); a saved measured tilt selects the nearest chip (selectedTilt).
- [x] Slider-fills-its-area assert restored (V072AndroidTest.assertSliderFills).
- [x] Approximate location ≤ 25 km; stored fix carries accuracy (V074Test.approxLocationCappedAt25Km).
- [x] 7–200 frames: detail 10 + archive tier; archive images within heap/8 budget; decoded volumes ≤ detail + 2; 200 frames held on the box with peak/retained heap measured vs the 0.7.3 design (V074HeapProofTest).
- [x] Archive frames stream through ONE map slot (V074AndroidTest.archiveFramesStreamThroughOneSlot); tap readout on an archive frame (archiveFrameTapReadout).
- [x] Data: archive tier reads first sweep only, measured on real KTLX (V074Test.archiveVolumesReadOnlyTheirFirstSweep); compaction/restore (compactAndRestoreArchiveVolumes).
- [x] Moon tab: phases vs USNO ≤ 15 min, illumination ≤ 5 points (V074Test.moonPhasesMatchUsno); tab whole at 448 ×1.0 and 360 ×1.3 (V074AndroidTest.moonTab448Font10 / moonTab360Font13).
- [x] Decoder pooling measured before/after on 5 real volumes (V074Test.pooledDecoderAllocatesFarLess; identical output: pooledDecoderGivesTheIdenticalVolume).
- [x] Field bug 1: wind card never overlaps the scrubber or its dots, never cut, fixed height, 448/360 dp × 1.0/1.3 (V074AndroidTest.windLineNeverOverlapsOrTruncates*; one line on the Pixel: windCardIsOneLineOnThePixel).
- [x] Field bug 2: header always states the on-screen frame's age, plus the newest scan on older frames; both states at 448/360 × 1.0/1.3 (V074AndroidTest.headerAgeBothStates*).
- [x] TOKC views re-run in the full suite (V038Test.tokcAllMomentsLongAndAll) and composite-under-TDWR rule tested.
- [x] Changed asserts disclosed (TEST-AND-LINT-RESULTS.md). Touched tests first, ONE full -Pci + lint. Keystore not touched; no APK.
- [ ] On-device (after APK): 200-frame loop on the Pixel (memory, playback speed, archive-frame look); wind card and header against the field video; moon tab.

## 0.7.4-r1 (vc34 / 0.7.4 kept; Claude's 0.7.4 review + second review)
- [x] A: date on frames ≥ 12 h old, header and scrubber (V074AndroidTest.headerAgeBothStates* with a 20 h frame; V074r1Test.scrubberPrintsTheDateOnceAFrameIs12HoursOld).
- [x] B: TDWR never compacted, loop capped at 25, help line (V074r1VmTest.tdwrProductSwitchKeepsItsFramesWhenTgftpMovesOn on real TOKC; V074r1Test.tdwrLoopsAreCappedAndTheHelpLineSaysSo).
- [x] C: SRV motion change keeps the archive tier (V074r1VmTest.srvMotionChangeKeepsTheArchiveFrames).
- [x] D: disk cache sized to the loop (V074r1VmTest.diskCacheFollowsTheLoopLength; V074r1Test.diskCacheIsSizedToTheLoop).
- [x] T1 retained(200) − retained(10) ≤ 20 MB; T2 REF → VEL at 200: peak, decoded ≤ detail + 2, bytes re-read; T3 V073 pins (V074HeapProofTest, V073AndroidTest).
- [x] Second review HIGH 1–3, MEDIUM 4/8, LOW 11, OPT 12–16 (V074r1SecondReviewTest, V074r1VmTest, V074AndroidTest map-seam tests).
- [x] Nits (V074r1Test, V074AndroidTest 320 dp ×2.0, moon one-line).
- [x] First-run failures disclosed (RESPONSE-TO-CLAUDE-074.md, TEST-AND-LINT-RESULTS.md). Touched tests first, ONE full -Pci + lint.
- [ ] Phone: tier-boundary blink (fade-in vs hard hide), header age vs scrubber offset wording, 200-frame loop feel.
