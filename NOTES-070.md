# 0.7.0 beta — notes (Nov 21 2026)

Source only (no APK; William, Nov 21 12:23 AM CT: "Let's get the next beta available"). Base: 0.6.1 final (vc29).

## Scope item by item

### 1. Radar smoothing: "more optimized and smoother" (DONE, look unchanged)
- `Bands` in RadarRenderer.kt sets the row bands per tile for both Classic (CpuRenderer) and Smooth/Soft (SmoothDrawer):
  - The core 2048 × 2048 tile is split into one band per core, between 4 and 8.
  - The 255 × 2048 side tiles are split in 2.
  - Every row is still drawn by exactly one task with the same maths, so the pixels are identical. `V070Test.bandsDrawTheSamePixelsFaster` checks every tile, Classic and Smooth, against the 0.6.1 split.
- **Timing** (box JVM, 8 cores, median of 5):

  | Renderer | 0.6.1 split | 0.7.0 split |
  |---|---|---|
  | Classic | 28 ms | 22 ms |
  | Smooth | 35 ms | 25 ms |

  Phone gains will differ (big/little cores). Measure on the phone in the diagnostic report: "Render: last …".
- **Fresh-eyes fix:** `Bands.prepare` allocates each tile's pixel array before the bands start. `L2.render` and `Smooth.render` allocate it lazily, so on a tile's first frame two bands could each make their own array and drop the other's rows. This was latent since 0.4.4 for the 4 core bands. The same pixel test uses fresh layouts every time.

### 2. Windy wind for deer hunting (DONE)
- **Hour slider:** `WindyLoader.load(field, lat, lon, fh)` takes fh 1..18 (`Windy.MAX_FH`).
  - The grids are cached per field and hour.
  - Each (run, hour, message) goes through a disk store (`Caches.windy`), so scrubbing back or relaunching costs no download while the same HRRR run is current. A new run (hourly) is a new key, so its hours download again (`V070Test.forecastHoursLoadWithGustAndComeBackFromDisk`).
  - The slider applies on release.
  - The hour is not remembered across launches: it starts at +1 h.
- **Point readout:** `Windy.point` and `Windy.pointText` give the earth-relative 10 m wind (HRRR grid-relative winds are rotated), a 16-point compass, and the surface gust. Checked on the real HRRR 12z f01 fixtures (`V070Test.pointWindAndGustFromRealHrrr`).
- **GUST is optional:**
  - It is not in `Out.missing`, so the 0.6.x request and missing-list tests are unchanged.
  - A run without it says "gust n/a".
  - That answer is cached too, so it is not asked again.
- **Readouts:**
  - Bottom panel: "At you: …" (needs location), plus the tap readout line.
  - Layers text explains the slider.
- **New fixture:** `grib/hrrr-20261112-12z-f01-GUSTsfc.grib2` (1,281,780 bytes, sha256 de9eaeb8…14fae2; manifest line added).

### 3. Loop length 7–200 frames (LEFT OUT, honestly)
Not safe in one build on the current frame design. Here are the numbers (current design, per frame):

| Loop | GPU (newest full 26 MB + older half-res 8.2 MB each) | Heap history (2–5 MB/volume raw + cuts) | Cold-start download (~1.5–2 MB/frame) |
|---|---|---|---|
| 7 frames | ~75 MB | ~15–35 MB | ~9–14 MB |
| 10 (today's max) | ~100 MB | ~20–50 MB | ~14–17 MB (0.6.1 measured) |
| 50 frames | ~430 MB | ~100–250 MB | ~75–100 MB |
| 200 frames | ~1.66 GB | ~400 MB–1 GB | ~300–400 MB |

The phone's heap limit was 268 MB (0.6.1 diagnostic report). So 50 frames would risk OOM in the heap and GPU memory pressure, and 200 is impossible without a different frame design.

The next-build design (multi-day; it is the most fragile area, pickLoop/backfill/hist):
- **Light frames:** an old frame keeps only a reduced bitmap (e.g. 512 px, about 1 MB) and drops its source volume. Its tap readout is limited to the rendered colour.
- **Progressive loading,** newest first. Frames are rendered and their data discarded as they arrive, with a frame budget set by memory.
- **Disk-backed frame store:** this build's disk cache already keeps the downloads, and the next step stores the rendered frames.
- **Light data caps the loop length.**

### 4. 3D only on demand for tornado storms (DONE)
- **When it is offered:** `Storm3D.offer(tvsKm, alertEvents)` is true for a NWS TVS/ETVS within 10 km of the tap, or a tap inside a Tornado Warning. When the TVS is that close it becomes the centre. Nothing downloads before "3D" is pressed.
- **The view:** `RadarVm.storm3d`:
  - Fetches the newest full volume, reusing the 0.6.0 cross-section cache (10 min). It is still written only in the Main post step, and xsVol is still @Volatile.
  - Builds the scene: REF gates ≥ 20 dBZ within 25 km, 4/3-earth heights, ≤ 300 k points.
  - Draws a CPU image (480 × 360, painter's order) with turn and tilt sliders and 20/35/50 dBZ chips, plus a cross-section ±25 km along the storm motion (W→E without a motion).
- **Closing the sheet:** `clearStorm3d` drops the scene, image, section and the full volume.
- **Removed:**
  - the "3D (beta)" Layers switch
  - the ✂ button
  - the two-tap pick
  
  `Prefs.xsBeta`, `Logic.XsPick` and `RadarVm.crossSection` stay (their 0.6.x tests still run), but they are not reachable from the UI.
- **Tests:**
  - synthetic storm: tops, cylinder, no other storm, bounded points, empty, no position
  - render: turn, tilt, threshold
  - the El Reno 2013 KTLX volume, centred on the biggest low-level core, at 124 km: 34.6 k points, 20 dBZ top 15.3 km, 50 dBZ top 8.3 km, scene 14 ms and view 14 ms on the JVM
  - the VM flow: reuse, re-draw without download, clear, re-download after close, failure

### 5. Parked items
- **Light data** (DONE). See the CHANGELOG for its effects.
  - On the real KTLX volumes 40–43 (live chunks), light mode read 4,972 kB against 14,901 kB normal (33 %). Every volume still produced its 0.5° frame and the feed still rolled over (`V070Test.lightModeReadsLessAndStillRollsOver`).
  - The tilt chips still list the VCP's tilts (VCP Message 5). A volume without Message 5 is read in full, which is the old behaviour.
- **Disk cache for the L2 backfill** (DONE).
  - `CachedRange` over `DiskCache` covers archive-bucket URLs only, because those objects never change. The tgftp TDWR files grow, so they are never cached.
  - Relaunch on the real KTLX Nov 2 files: first launch made 5 range downloads (7.5 MB), relaunch made 0 (`V070Test.relaunchBackfillComesFromDisk`).
- **The 876.8 MB/h:**
  - The meter is "since start", so a short session is dominated by the cold-start backfill (~15 MB in the first minute). The report now also shows "last 15 min" (`V070Test.recentRateIsTheSteadyStateNotTheColdStart`).
  - **Steady-state estimate (KTLX precip mode, ~13 volumes/h at ~3.7 MB):**

    | Mode | Level II | Windy |
    |---|---|---|
    | Normal | ~49 MB/h | ~6–8 MB/h at one forecast hour, capped at 60 MB/h |
    | Light | ~16 MB/h | capped at 20 MB/h |

    Clear-air mode is about half.

## Data and memory summary
- **Normal loop of 7 frames:**
  - cold start ~9–14 MB, then ~49 MB/h live
  - a relaunch within 12 h re-uses the backfill from disk (0 MB)
  - GPU ~75 MB
- **Light data:**
  - loop 6 frames, cold start ~8–12 MB
  - live ~16 MB/h (33 % of normal per volume)
  - forecast ≤ 20 MB/h
- **3D:** while the sheet is open, the full volume (~45 MB heap, as in the 0.6.0 cross-section), plus ≤ 4.8 MB of points and a 0.7 MB image. All of it is freed on close.
- **Windy:** decoded grids grow by ~7.6 MB (gust). Disk caches together use up to 280 MB in the app's cache folder, which Android may clear.

## Already done in 0.6.1 r1/final (verified, not re-done)
| Item | Where | Test |
|---|---|---|
| MainActivity field image re-upload | WindyPush | V061Test.windyPushSendsTheFieldOnlyWhenItChanges, V061AndroidTest.cameraRebuildKeepsTheSameFieldImage |
| RadarVm windyView @Volatile | — | V061Test.windyViewIsVolatile |
| MapPort double layer-list read | OverlayStack.batch | V061Test.aBatchReadsTheLayerListTwice, cachedListMatchesTheRealListInsideABatch, repairRunsAtTheEndOfABatch, aThrowingBatchIsNotMaskedAndNotRepaired |
| Windy cancel counter and requests thread safety | `gen` under synchronized; `AtomicInteger req` (verified in source) | V060Test.inFlightLoadOfOldFieldCannotStoreAfterInvalidate |

All passed in the 0.7.0 full run.

## r1 (Claude review of 0.7.0 beta)
- **#1 slider / refusal.** `RadarVm.configureWindy` keeps `windyOut` and `windyArrows` when only the hour changed (same site/field/model); a site or field change still clears both at once (0.6.0 r2 rule). The slider block in MainActivity is `if (windyBeta)`; its label comes from `Windy.hourLabel` and says which hour is on screen. On `NetBudget.Denied` the loop waits `Windy.retryWaitMs(retryAtMs)` (Bytes: first byte in the window + 1 h; Rate: the rate window; Off: the 10-min poll) and the status shows the retry time in CT. Cached hours never touch the budget (fetchStored needs nothing).
- **#2 partial hours.** `IdxFetcher.fetch(optional, onMessage)`: ranges holding only optional wants (gust) are fetched last; a refusal on one of them goes to `Result.refused` instead of failing the hour. `onMessage` stores each message as its range arrives. A refused gust is *not* marked absent, so the next load of that hour asks again; an absent gust is marked so it is never re-asked.
- **#3 hysteresis.** `LightData.Tracker`: weak below 1,500 kbps, strong again only at ≥ 3,000 kbps; automatic changes are held 3 min from the last change (MainActivity re-decides when the hold ends). A change of mode or of Data Saver applies at once.
- **#4 3D drags.** `storm3dView` stores the newest request; one drawer coroutine renders the newest and drops older ones. `Storm3D.render(cancelled)` polls every 4,096 points. (Superseded by r2 below: a newer position no longer stops a draw; only closing does.)
- **NetWatch** (new) wraps the default-network callback plus an `ACTION_RESTRICT_BACKGROUND_CHANGED` receiver (registered not-exported, main Looper), unregistered on dispose.
- **Caches.init** creates the stores at once and trims on a low-priority daemon thread.
- **Limits:** a refused gust shows n/a until the hour is loaded again (next run or a slider move back); automatic light-data changes can lag up to 3 min; the "showing +N h" readout is the previous hour's wind until the new hour arrives.

## r2 (Claude review of r1)
- **#1/#2 unknown network.** `LightData.Tracker.decide` treats `net == null` in Auto as "no reading": it returns the last Auto decision (or "network unknown" before any) and records nothing, starts no hold and drops a held change. So at launch the first real network (≈ 0.3 s later) applies at once, during the backfill, and a signal drop keeps the cap. The hold still counts from the last real change. A mode change with no network known still applies at once.
- **#3 saved hour, refused gust.** In `fetchStored`, when only optional messages (the gust) are missing and the budget refuses, even the inventory, the saved hour is returned with "gust n/a" (refused, asked again later). A missing required message still surfaces the refusal.
- **#4 3D drag.** The drawer no longer stops a render because a newer position is waiting; it stops only when the job is cancelled (sheet closed / new storm). Each render finishes and is shown, then the drawer takes the newest position (positions in between skipped). One render at a time (counter `s3dMaxActive`). Test with a 40 ms render and 50 drag events 10 ms apart: 11 renders, 11 shown, 10 during the drag, max 1 at once.
