# Red Dirt Radar 0.6.0 beta (versionCode 28, versionName "0.6.0") — source only

## 1. Cold-start loop fix (William: "No loop when the app starts, it's blank")
- Cause (diagnosed on the TOKC replay, diag-051): the first Level II pass downloads the whole loop while holding
  `l2Lock` (minutes on a slow phone network). When the map asked for frames again (bitmaps already dropped), the
  re-draw job waited for the lock, so the map kept an old frame. Meanwhile the player was stepping through the
  partial list, and the header hides the n/10 counter while loading. Together that showed "an old 3:05 frame, no
  counter, newest 3:15".
- `RadarVm.pendingAgain`: `onL2Uploaded` sets it, and the per-file pass already running inside the lock re-draws the
  frames at once (`renderPassLocked`). It no longer waits for the end of the backfill.
- The player stays on the NEWEST frame while the first loop is downloading (`Logic.Loop.playerIdle`). The screen shows a
  clear "Loading loop k/n · showing newest" row with a progress bar. The scrubber is hidden until the loop is complete.

## 2. Smoother, RadarScope-like loop
- Frame times: Slow 1.5 s, Normal 1.0 s, Fast 0.6 s. The newest frame holds for 3 s (`Logic.Loop.SPEEDS`, `DWELL_MS`).
- Crossfade without a dip: the new frame fades in over the whole fade, and the old frame fades out starting at half
  of it (`fadePlan`). Fade length is ≤ 400 ms and ≤ half a frame.
- Each step changes the opacity of only the 2 slots involved (`L2Slots.opacityPlan`). Before, all 10+ layers changed
  on every step (pan/zoom jank during the loop).
- Scrubber: continuous thumb (no steps), frame = the nearest index (`scrubIndex`). Hard cuts while dragging (no fade
  queue), and the fade comes back when you let go.

## 3. Soft edges + honest Smooth/Classic label
- Layers → Radar look → Edges: **Soft** (default) / **Sharp (exact gates)**. Soft uses bilinear coverage of the
  drawable gates with a smoothstep alpha (0.35–0.65). Echo edges and holes become smooth curves instead of bin
  stair-steps. Inside the echo the colour equals sharp Smooth. VEL folds are never blended, and range-folded areas
  are kept.
- Soft is part of the render signature (`e=soft|sharp`). A failing soft draw falls back to Classic like Smooth does,
  and the signature then says `e=sharp/s=false`.
- Smooth chip: "Smooth (off for now)" when the session fell back to Classic. The diagnostic line says soft or sharp.

## 4. Windy beta (Layers → Beta, off by default): HRRR surface wind + one field, not the full forecast set
- HRRR 10 m wind arrows above the radar (shaft + head, coloured by speed in kt) on a 45 km lattice within ±700 km of the selected site.
  Grid-relative HRRR winds are rotated to the earth (NCEP α = n·(lon − LoV)).
- Optional field under the radar: None / 2 m Temperature (°F colours) / surface CAPE (clear under 100 J/kg).
- Uses the 0.4.5 groundwork: `.idx` byte ranges (`IdxFetcher.fetchLatest`), the newest run with a fallback to the
  previous one, and `NetBudget` (off = no request; per-minute/hour/day caps; 60 MB/hour).
- One download per HRRR run, about 5–8 MB with a field and about 3 MB for arrows only. A fallback run is retried at
  most every 15 min. Checks run every 10 min while the app is in front.

## 5. 3D BETA: vertical cross-section (Layers → Beta, off by default)
- ✂ button, then tap A and B on the map. The section downloads the site's newest FULL volume once (NEXRAD: Unidata
  Archive II, today or yesterday; TDWR: the newest complete tgftp file). The volume is reused for 10 min.
- The current product (REF/VEL/SRV/SW) is drawn from all tilts, 0–15 km, with 4/3-earth beam heights. Between two
  tilts ≤ 3 km apart the value is linear. Elsewhere only inside a beam (½ of 1°), so there is no invented data. Folds
  are not interpolated. Out of memory shows as a message instead of a crash.

## Version
- versionCode 28, versionName "0.6.0" (numeric: old lineage tests parse it). It is called "beta" in the docs and UI.

## r1 (Chief of Staff review: PASS, no must-fix; William approved folding in the should-fix items)
1. Turning 3D off now clears the cross-section result and the cached full volume (≈ 45 MB) and cancels a running
   section (`RadarVm.clearCrossSection`, MainActivity effect on the 3D toggle; also closes the section sheet).
2. Network on Dispatchers.IO: `XVolume.fetch` (listing + download; the parse stays on the caller = Default) and the
   Windy loader's .idx / range requests (GRIB decode and drawing stay on Default). Injectable `io` for tests.
3. `RadarMap.setWindy` recycles the previous temp/CAPE field bitmap after MapLibre has copied the new one, and the
   current one when the layer is removed (`Handoff`: never the current bitmap, never the same object twice).
4. The 5 GRIB2 test fixtures (HRRR UGRD/VGRD/TMP, GFS UGRD/PRMSL; 7.95 MB) are now vendored in
   app/src/test/fixtures-vendored/grib/ so the source zip runs the Windy tests on its own; fixtures-manifest.tsv
   marks them "vendored" (sha256 unchanged, original NOAA URL + byte range kept in the note).
5. Wording: "Windy beta" (UI toggle "Windy beta: HRRR wind arrows (+ temp or CAPE)", docs).

## r2 (Claude review of r1: REQUEST CHANGES on #1 and #2; #3–#5 and two minors also done)
1. **(must) Windy layer order.** Placement now lives in `MapOrder` (MapPort.kt), and RadarMap uses it for every
   overlay add. The order is: windy_field < comp_* < site < l2_* < windy_arrows < alerts.
   - The field goes under the lowest radar layer, or under the arrows when there is no radar layer.
   - Composite, site and Level II layers are anchored at or below the arrows. Before, the IEM site layer and the
     fallback went under the alerts, which put them above the arrows.
   - So the temp/CAPE field never covers the radar or the arrows, whichever loads first.
2. **(must) 3D off during the parse.** The volume is kept local and cached in the same Main `post {}` that publishes
   the result. That block never runs once the job is cancelled, so `clearCrossSection()` can't be undone by a parse
   that finishes late. `xsVol` is written on Main only and is `@Volatile`. `ensureActive()` runs after the fetch.
3. **Late HRRR run.** When the grids on hand ARE the previous run, only the newest run's .idx is tried. On a 404 the
   grids are kept and marked as a fallback (no re-download). The retry happens at most every 15 min.
4. **No double loop draw.** The upload job returns without drawing when a pass that ran meanwhile already consumed
   `pendingAgain`, whether that was the backfill's per-file pass or the poll. The normal re-request still draws every
   requested frame, exactly once.
5. **Windy grid cache.** Decoded u/v/field grids are kept per run + field, independent of the site. A site change
   only rebuilds the arrows and image, with no download. Turning Windy off clears the grids
   (`WindyLoader.clear`, generation-guarded against a load still running).
- **Minor (done, one line each + test):**
  - The cross-section fold check uses the smaller Nyquist of each tilt pair, computed once instead of per column.
  - A Windy site or field change clears the old arrows at once, so a failed load doesn't leave the last site's
    arrows on the map.
- **Minor (parked):** `XVolume.newestArchiveKey` reads only the first S3 listing page (≤ 1000 keys, no `IsTruncated`
  / continuation). On a very busy day "newest" could be hours old. The section sheet shows the scan time.

## Build pass (Claude r2: approve; optional #4 edge case and Chief of Staff note folded in)
- Loop re-request: if a pass took a queued "draw again" and then stopped early (no frames yet, SRV still waiting for a storm motion, or the draw failed), the request is put back so the next pass still draws.
- Windy: changing the field or place now invalidates any load still running for the old one, so it can't overwrite the new field's grids.
- Windy request counter is thread-safe (AtomicInteger).
- Doc comment moved to GeoImage where it belongs (no code change).
