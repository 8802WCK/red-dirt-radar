# 0.6.0 beta r2: what was and wasn't tested (plain)

SOURCE ONLY. No APK was built and nothing was signed. The keystore was not touched, read or printed.

## Tested on the box (JVM / Robolectric, full `./gradlew --offline -Pci testDebugUnitTest`)
- **Totals:** 364 tests, 353 passed, 0 failed, 11 skipped. The 11 skipped are the same live-network / probe tests as
  in 0.5.0. New tests: V060Test (25) and V060AndroidTest (6).
- **Lint** (`--offline -Pci lintDebug`): 0 errors, 6 warnings, 1 hint. These are the 0.5.0 issues plus one new
  "newer Gradle 9.9.1 available" warning. That warning comes from lint's version database, not from the code.
  - The Gradle cache wipe had removed the lint tool jar, so the first offline lint failed. Its log is kept as
    `lint-offline-attempt1-cache-missing.log`.
  - One online lint run re-fetched it (`lint-online-cache-fill.log`). The offline run was then repeated, and that
    is `lint.log`.
- **Cold start**
  - Robolectric on the recorded TOKC loop: a test holds the poll's lock, the map asks for released frames again, and
    the pass already running re-draws them (new frames, same scans). The upload job stays blocked meanwhile.
  - The flag is consumed, so a second pass keeps the fresh frames.
  - Without the fix that pass keeps the released frames, and the test fails. Player state machine: unit tests.
- **Timing**
  - Speeds 1.5 / 1.0 / 0.6 s and the 3 s hold: the V033 pacing schedule was updated to the new numbers.
  - Fade plan (new frame fully in before the old one is half out), 2-slot opacity plan, scrub index: unit tests.
- **Soft edges**
  - Synthetic tests:
    - the interior is opaque and equals sharp Smooth;
    - edges fade;
    - every soft pixel is within one gate / one radial of data;
    - a lone gate stays visible;
    - hidden values stay hidden;
    - the VEL fold is never blended;
    - range folding is kept.
  - Real TOKC and KTLX sweeps for REF / VEL / SRV / SW: wherever soft and sharp both draw a data colour, the colours
    are identical. Soft area is 0.8–1.25 × Classic (measured 1.01–1.07). At most 3 % of sharp pixels are dropped at
    small-cell corners. All colours come from the table.
  - Through the VM: signature `e=soft`, switch to sharp, Classic ignores soft, and a failing soft draw falls back to
    Classic with the "Smooth (off for now)" chip.
  - Timing (JVM, warm, KTLX full layout): sharp Smooth about 150 ms, soft about 320 ms.
- **Windy**
  - Real HRRR 12z f01 fixtures:
    - the grid→earth rotation matches the grid axes' true bearings within 0.5° at 6 CONUS points;
    - arrow GeoJSON is valid with a German default locale (no decimal commas), speeds 0–100 kt;
    - the TEMP image covers the box;
    - colour stops are correct.
  - Loader against a fake NOAA bucket built from the fixtures (+ a synthetic .idx):
    - one .idx + one contiguous range per run, bytes counted by NetBudget;
    - same run = no request; arrows-only stops before TMP;
    - budget off = `Denied.Off` and no request;
    - a fallback run is reused for 15 min, then retried;
    - a missing CAPE is reported; 404 on both runs.
  - Through the VM: on → loads, off → cleared, and the budget refuses everything.
- **Cross-section**
  - Synthetic VCP-12-like volume: echo below the 6 km top is drawn, empty above it and below the lowest beam. Beams
    far apart leave the gap empty. 0.5° beam at 100 km = 1462 m.
  - Real El Reno supercell volume (KTLX May 31 2013 23:05 UTC, 14 tilts): REF / VEL / SRV / SW sections, and an echo
    column from about 1 km to about 13 km in the storm.
  - Archive key / tgftp pickers and the fetch's fall-back to yesterday's listing.
  - VM job: the volume is reused for 10 min, refetched after, and errors become a message.

## NOT tested (phone only: William, please check on the Pixel)
- How the loop **looks**: the crossfade feel, whether 1.0 s / 3 s feels like RadarScope, and scrubber dragging.
- **Pan/zoom jank during the loop.** Only 2 layers change per step now. The whole screen still recomposes on each frame
  step. That is a possible remaining source and can only be measured on the phone.
- **Cold start on a real slow network:** the progress row, and the newest frame showing right away.
- Soft edges on screen (MapLibre alpha blending of the tiles), and soft draw time on the phone (JVM 320 ms per full
  layout, which goes through the existing 2.5 s slow guard).
- **Windy and the cross-section on screen:**
  - layer order on screen (arrows above the radar, temp/CAPE field below it);
  - the ✂ taps;
  - the section sheet;
  - real NOAA / Unidata downloads.

  The network code paths are the 0.4.5 ones (tested with fakes). The full-volume download (NEXRAD 5–15 MB) and its
  parse memory (about 45 MB heap for one KTLX volume on the JVM) are unmeasured on the phone. An out-of-memory error
  shows a message instead of crashing.
- The MainActivity UI code (Beta section, ✂ button, sheet, loading row) compiles and passed lint. No UI test drives it.

## Deferred (beta scope kept small on purpose)
- **Windy:** animated particles (needs a MapLibre CustomLayer / GL), GFS fallback, forecast-hour slider, more fields
  (precip, gusts), and following the map viewport (the area follows the selected site).
- **3D:** a true 3D volume / isosurface view (GL), drawing the section line on the map, a dealiased VEL in the section.
  SRV in the section is ground-relative VEL (the VEL table; no storm-motion subtraction yet).
- **Radar switching** by state or nearest site via GPS: not approved, not started.

## Known limits
- The cross-section uses the newest volume on the server. That can be a few minutes older or newer than the frame on
  the map, and the sheet shows its scan time.
- Windy uses HRRR forecast hour +1 of the newest run. It is not an observation.

## r1 changes (Chief of Staff should-fix items) and how they were tested
- 3D off clears the result + cached volume and cancels a running section: V060AndroidTest.crossSectionClearedWhen3dTurnedOff
  (VM level; the Compose toggle → effect wiring itself is not UI-tested).
- Network on IO: V060Test.windyNetworkRunsOnIoDispatcher / sectionDownloadRunsOnIoDispatcher (requests run on the
  injected IO dispatcher, decoding/parse back on the caller's thread).
- Windy field bitmap recycling: the `Handoff` rule (V060Test.handoffReleasesThePreviousOnly) and on real Robolectric
  bitmaps (V060AndroidTest.windyFieldBitmapsRecycledSafely). Not tested: RadarMap itself (needs MapLibre on a phone).
  It relies on MapLibre's ImageSource copying the bitmap in setImage / its constructor, and the previous bitmap is only
  recycled after the new one was handed over. The last bitmap is not recycled on map destroy (left to the GC).
- GRIB fixtures vendored (see CHANGELOG r1 item 4). The other fixtures/ data (Level II/III, El Reno, ~180 MB) are
  still fetched by `./gradlew fetchTestData` (sha256-checked), as in every earlier pack.
- Naming: "Windy beta" = HRRR 10 m wind arrows + one optional field (temp or CAPE); not the full forecast set.

## r2 changes (Claude r1 review) and how they were tested
- **#1 layer order.** MapOrder rules are tested on a model of the style's layer list. The model applies exactly the
  anchors RadarMap uses. Scenarios:
  - cold start (Windy before Level II);
  - Level II off (site rebuilt every scan, new composite frames);
  - Level II on with composite already there (Windy added after, then more radar layers);
  - Windy off and on again.

  Each checks field < comp < site < Level II < arrows < alerts (V060Test.windyLayersOrder…, 3 tests). **Not tested:**
  real MapLibre on the phone. That needs RadarMap with a live style. The model assumes `style.layers` is bottom → top
  and `addLayerBelow` inserts right under the anchor, which is MapLibre's documented behaviour.
- **#2 3D off during the parse.** V060AndroidTest.clearDuringParseDoesNotKeepTheVolume: a fetch that blocks 1.5 s
  without suspending (stands in for the parse), cleared after 0.3 s, leaves no volume. A completed section still
  caches it. The r1 code fails this test (`.also` stored it).
- **#3 late run.** V060Test.lateRunDoesNotRedownloadTheRunOnScreen:
  - one .idx try, 0 bytes, the result is marked fallback;
  - no request within 15 min, then one retry;
  - when the new run appears it is fetched.
- **#4 double draw.** V060AndroidTest, counting draws:
  - cold start: after the lock is released, no second full-loop draw;
  - normal re-request (no backfill): every requested frame drawn exactly once, same scans.
- **#5 grid cache.** V060Test.siteChangeReusesTheDecodedGrids: no download on a site switch, the arrows equal a fresh
  build for the new site, and `clear()` forces a re-download. **Cost:** the decoded grids stay in memory while Windy is
  on (HRRR 1799 × 1059 floats ≈ 7.6 MB per field; 15–23 MB with a field). This is not measured on the phone.
- **Minor:** V060Test.foldCheckUsesEachTiltPairsNyquist, and V060AndroidTest.windyOnLoadsOffClearsAndStopsTheBudget
  (a failed load after a site change: the arrows are cleared). The S3 `IsTruncated` paging is parked (see CHANGELOG).
- **Side effect to check on the phone:** a Windy site or field change now removes the arrows for the moment the new
  set takes to build from the cache (no download), so expect a brief blink.

## Build-pass changes and how they were tested
- **pendingAgain restore** (RadarVm.renderLoop / renderLoopBody): `ag = again || pendingAgain.getAndSet(false)`; restored before the no-frames return, before the SRV-no-motion return, and in a catch around the body (rethrows). Tests: V060AndroidTest.reRequestKeptWhenThePassHasNoFrames / …WhenSrvHasNoStormMotion (motionFetch seam throws) / …WhenTheDrawThrows (renderer throws, then the upload job redraws). Mutation check: removing the three restores fails all three.
- **WindyLoader.invalidate()** bumps `gen`; RadarVm.configureWindy calls it on a field/place change (off still calls clear()). Test holds an old TEMP load inside its download (the NetBudget serialises requests, so a second load can't run concurrently), invalidates, lets it finish, then a new TEMP load must download again (4 requests) and the following one is reused. Fails with invalidate a no-op.
- **requests**: AtomicInteger; no dedicated concurrency test (a deterministic one isn't possible with the serialised budget); covered by the existing request-count assertions.
- Not testable here: real-device loop feel, memory, layer order on screen with live Windy; see the phone list.
