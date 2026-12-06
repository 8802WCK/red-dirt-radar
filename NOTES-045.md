# 0.4.5 notes (vc26). Source only, no APK

Started Fri Nov 13 2026 (Central time). APK build is Sunday Nov 15, and only after Claude's review passes and William says go.
Not in this build: radar switching by state, or switching to the nearest site by GPS (not approved).

## Files
- MapPort.kt (new): `MapPort` (every map operation the screen uses; extends CompositeTarget), `MapHost` (view + lifecycle +
  start), `LoopSink` (what the controller needs from RadarVm), `MapTap`. No MapLibre type anywhere in these.
- MapController.kt: talks only to MapHost / MapPort / LoopSink. `MapLibreHost` holds the 0.4.4 getMapAsync setup unchanged.
  start() runs once; ON_DESTROY drops the port and ignores later calls; onLowMemory / onSaveInstanceState forwarded.
  RadarMap implements MapPort, RadarVm implements LoopSink.
- Grib2.kt (new): GRIB2 edition 2 decoder. Grids 3.0 (lat/lon) and 3.30 (Lambert conformal); packing 5.0 (simple), 5.2 and 5.3
  (complex, spatial differencing order 1/2, missing-value modes 0/1/2); bitmaps; product templates 4.0–4.15 (header fields
  only). Anything else throws Grib2.Unsupported, and broken data throws Grib2.Malformed. Nothing is guessed.
- ModelData.kt (new): `GribIdx` (.idx parse / select / merge into byte ranges), `RangeSource`, `NoaaHttp` (Range request,
  must answer 206 with a matching Content-Range; a 200 would be the whole file and is refused), `IdxFetcher`
  (fetch the named fields; each message checked GRIB…7777; a run not published yet (404) falls back one run), `NoaaModels`
  (HRRR/GFS file names on the NOAA Open Data AWS buckets, run selection).
- NetBudget.kt (new): the forecast-data budget (below).
- GpuProbe.kt (new): GPU feasibility check (below).
- Not wired to any screen: Grib2 / ModelData / NetBudget have no caller in the app yet (0.6 groundwork). Nothing downloads.

## GPU path (scope item 2)
- Off by default. Layers → Advanced → "GPU check (for the smoother radar coming in 0.5)". When on: once per app start, on a
  background thread, a throwaway 1×1 offscreen OpenGL ES 3 context reads GLES version, renderer, max texture size,
  fragment highp, float render targets; then the context and surface are destroyed. Draws nothing; rendering unchanged.
- Rule (GpuProbe.decide, unit-tested): GLES ≥ 3.0, max texture ≥ 1832 (one super-res sweep, no tiling), highp floats, and not a
  software renderer. The result line goes into the diagnostic report ("Share diagnostics").
- Fresh-eyes fix: the probe does not call eglTerminate (the default display is shared with MapLibre's GL surface).

## D5 NDK: decided, not set up
- Decision: no NDK in 0.4.5. Reasons: (1) the only native need would be MapLibre's CustomLayer, which only takes a native
  pointer; (2) 0.5 tries the Kotlin route first: a GLES 3 polar-texture shader drawn in a GLSurfaceView/TextureView overlay,
  or as image tiles, which needs no C++; (3) the GPU check above tells us on the real Pixel whether that route is even possible;
  (4) the NDK is not installed on the box, and adding a native toolchain to a release build with no code using it is risk for
  nothing. Revisit only if, in 0.5, an overlay cannot stay locked to the map camera during pan/zoom. Then CustomLayer
  (NDK) is the fallback.

## W-5 network budget (scope item 4)
- NetBudget.Limits.FORECAST: 20 requests per minute, 200 per hour, 1200 per day, 60 MB per hour; one request at a time;
  after a network failure back off 60 s → 120 s → 300 s (a 404 = "not published yet", not a failure); off switch = zero
  requests (the block is never called). Starting numbers for William to change: 60 MB/h ≈ 12 HRRR 10 m wind fields.
- Byte cap is checked against what was actually received in the last hour; the first request of an hour always may go
  (so one large field can't lock the budget forever).
- Radar, alerts and SPC traffic do not go through it (unchanged).

## GRIB2 checks
- Real fields (fixtures/grib, byte ranges of the real NOAA files, listed in fixtures-manifest.tsv): HRRR 2026-11-12 12z f01
  TMP 2 m (5.3), UGRD/VGRD 10 m (5.0); GFS 0.25° 12z f003 PRMSL and UGRD 10 m (5.3). Compared with ecCodes 2.50.0
  (grib2_reference.json, written by tools/grib/make_reference.py, box-only): grid, count, min/max/mean and 38 sample points
  with their lat/lon (Lambert and 0.25°), plus a nearest-grid-point lookup at Yukon, OK. The .idx files are vendored (small text).
- Synthetic: a test-side GRIB2 encoder covers simple packing, bitmap, complex packing orders 0/1/2, missing modes 0/1/2,
  negative differences, and every malformed/unsupported case.

## Parked items folded in
- 3 dB boundary: synthetic spokes at excess 2.5 / 3.0 / 3.5 dB on 360 and 720 radial cuts (V045Test.excessRuleBoundaryAtExactly3dB).
- Cluster width in degrees: SPIKE_MAX_CLUSTER_DEG = 3°: TDWR (1°) stays 3 radials, super-res (0.5°) now 6 (was 3).
  Real data unchanged: 305 real cuts 0 masked, TOKC spike counts, KTLX replay 0.0%, P0-2 90/8/204 all identical to 0.4.4 r2
  (diffed against xml-044-r2). Prove-both: the test fails with the 0.4.4 3-radial rule (prove-045/045-prove-cluster-on-044-rule.log).
- setSeen before notify: setSeen already ran first, but apply() is async. Now seen list + storm hold + poll time are ONE
  synchronous commit (Prefs.commitPoll) before any notice is posted. If the write fails, the notice is still posted
  (missing a warning is worse than a repeat).
- POST_NOTIFICATIONS: asked once at startup on Android 13+ when warnings are on and not allowed, after the location prompt
  (one dialog at a time). Logic.askNotifyAtStart + Prefs.notifyAsked.
- MapView onLowMemory (activity onLowMemory, and onTrimMemory at RUNNING_CRITICAL or BACKGROUND+) and onSaveInstanceState
  (camera restored on activity re-creation).
- Alarm polish: warning notices use a proper status-bar icon (ic_stat_alert); loud notices show on the lock screen
  (VISIBILITY_PUBLIC), others PRIVATE; storm-mode notice icon ic_stat_radar.
- Quiet skips: every assume now carries a reason (V030VerifyTest, V034LiveProbe, V035Test ×4, HeaderRenderTest).
- The empty 512 MB / targeted logs: re-run without -q (prove-045/045-oom-check-512m-V044.log, -i).
- Tautological views counter in ktlxSailsRendersAllProducts: replaced by a list of real checks; asserts count, distinct
  views, drawn > 0, sampled > 0, values non-empty.

## Known limits
- On the box (no GPU, no phone): MapLibreHost and RadarMap only compile; the real GPU probe, onTrimMemory/save-state wiring,
  the startup notification prompt, new icons, lock-screen visibility and storm mode are not exercised.
- P0-2 unchanged: 204 misfolded VEL gates on 8 of 90 sweeps (locked).
- GRIB2: no JPEG2000/PNG packing (5.40/5.41), no grids other than 3.0/3.30. HRRR/GFS 0.25° don't need them.
