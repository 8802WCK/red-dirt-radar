# 0.4.4 build notes (vc25) — source step, no APK

## What changed in code
- Level2.kt: `SpikeMask` per cut and moment (BitSet rows, memoized, synchronized), `L2.spikeMask(c, m)`; 0.4.3's in-place blanking (`filterInterference`, global `spikeFilter`, `resetSpikeFilter`, `Moment.blank`) removed. New REF-only rule: a stretch is spoke-dominated if its neighbors are ≤ 20% filled OR its median excess over the stronger side neighbor is ≥ 3 dB (`SPIKE_EXCESS_DB`); masked stretches ≥ 40 km. `dealias(c, mask)`, `deriveVel(…, filter)` (mask from the raw cut, before dealias), `render/renderDirect(…, filter)`, `sampleGate` + `GateSample` (raw value + masked).
- RadarRenderer.kt (new): `RadarRenderer` interface, `CpuRenderer` = the 0.4.3 parallel tile split. Diag.kt (new): heap/texture/render/data lines. Data.kt: `Net.rxBytes`.
- RadarVm.kt: `filterOn` in the render signature, renderer + meter, `liveFactory` seam (tests), `readoutText` adds " (filtered)", `diagLines()`.
- AlertBg.kt: `CH_TOR = "tornado-alarm"` (USAGE_ALARM, bypass DND), `retireOldTornadoChannel`, `startForegroundSafely`, `tornadoBypassesDnd`; StormService first wait `AlertWatch.firstPollDelayMs`, CancellationException rethrown; `pollLocked` records `lastPollAt`.
- Prefs.kt: stormStartError, lastPollAt, spikeFilter, loopFade (one-time migration fadeMig=44), setupCardDone; KTX `edit {}`.
- MapController.kt (new): MapView + lifecycle, map setup, loop upload, showL2, composite sync, gate tick. MainActivity keeps UI state. Timers: 15 s clock only while resumed, 250 ms tick only while `gatePending`.
- Logic.kt: `CompGate.afterSet` (decision RadarMap.setComposite uses), `CompGate.needsTick`, `Timers`, `setupCardShown`; `filterTdwrScans`/`loopFrames` removed (loopFrames → test TestLoop.kt).
- Lint cleanup: KTX `edit {}`, `toUri`, `toColorInt`; obsolete SDK<23 check; `mipmap-anydpi-v26` → `mipmap-anydpi` (minSdk 26).
- app/build.gradle: vc25 / 0.4.4; unit-test JVM `maxHeapSize = '2g'` (the real-data checks ran out of the default 512 MB late in the full suite; app unaffected).

## Fixtures
- Vendored (app/src/test/fixtures-vendored, url `vendored` in fixtures-manifest.tsv): l2/ktlx/KTLX20261101_193422_V06 (moved from test resources; identical to S3), l2/tokc-spike/TOKC_20261112_031139.bz2 and _030539.bz2 (William's spoke volumes). Required via `Fix.require` (fail under -Pci).

## Known limits (honest)
- P0-2: 8 of 90 real VEL sweeps have dealias misfolds above 2 × Nyquist (204 gates; same on 0.4.3). Locked by count, not fixed — dealiaser work.
- TDWR VEL is unfolded by the radar; the app passes it through (checked); the 2 × Nyquist bound does not apply to it.
- The TOKC mask leaves 1–7 faint gates per spoke radial within 30–65 km (other radials p95: 7–9).
- On a phone, `stopSelf` after a failed `startForeground` might still trip Android's "did not call startForeground" check on some versions — phone-only.
- HeaderRenderTest still uses the deprecated `createComposeRule` (pre-existing; the v2 API changes dispatcher timing).
- Main-code Kotlin compiler warnings (unnecessary `!!`, deprecated LocalLifecycleOwner) are pre-existing and left alone.

## r2 (MF-1..MF-5 + seam)
- Diag.Meter.start(bytes) / started; RadarVm creates its meter with start(Net.rxBytes) (MF-1).
- AlertBg.recordStormStartFailure(ctx, now, e) shared by startForegroundSafely and StormService.start; StormService.start takes an injectable `launch` (default ContextCompat.startForegroundService). Logic.stormStartNotice(err); MainActivity shows it whenever non-empty (MF-2).
- CompositeSync.kt: CompositeTarget interface (setComposite/frameCount/frameMinutes/hideComposite/showFrame), RadarMap implements it; CompositeSync.sync = the old MapController.syncComp body, CompositeSync.set = setComposite then sync. MapController.comp; MainActivity calls mc.comp.set / mc.comp.sync. RadarMap.setComposite defaults now come from the interface (same values).
- V044Test: exact agreement (assertEquals sampled/agree), assertEquals 305 cuts, 90 sweeps, 8 dirty, 204 gates, 4/4 SAILS, Nov 1 non-empty, views counted; new meterBaselineAtStart, stormStartNoticeWheneverRecorded, compositeSetThenSync. V044AndroidTest: callerSideStartFailureIsRecorded, meterStartsWhenViewModelIsCreated.
- Excess rule, exact behavior (MF-4): per ~8 km chunk, median over the run's filled gates of (own − max of the two side neighbors); a gate with both side neighbors empty counts +∞, so the chunk passes once more than half its filled gates have both neighbors empty.
- OOM (Claude's question): the r1 first full run's Gradle log kept only `java.lang.OutOfMemoryError` per test, no stack (XML results were overwritten by the next run). First failure: V044AndroidTest.publishesStepWithFramesNoFalseGaps, then 9 V044Test tests. r2 rerun of V044Test + V044AndroidTest alone at 512 MB: 27/27 pass, 0 OOM, so it is cumulative heap use across the whole suite in one test JVM, not one leaking test. 2 GB heap kept (test-only).

## Parked for the next batched build (Claude's r2 confirmation nits, Nov 12 2026)
- prove-044/r2-oom-check-512m.log and r2-targeted.log are 0 bytes (those runs used `gradlew -q`, which prints nothing on success). The "27/27 pass at 512 MB" claim therefore has no log in the pack. Rerun without -q and attach the test XML, or drop the claim.
- V044Test.ktlxSailsRendersAllProducts: the `views` count assert can't fail (it counts the loops it sits after). The sweep-count asserts before it do the real work. Replace it with a check that each renderCheck actually ran (e.g. count returned Checks), or remove it.
- P0-2 ratchet (intended): the exact 90/8/204 asserts will fail when the dealiaser is fixed; update the numbers in that build.
