# 0.6.1 notes: how it was checked

## #1 layer order, root cause
- Looked at the video frames at full resolution (1344 × 2992): zoomed in, the arrows are drawn crisply over green
  echoes (so above the radar); zoomed out, the arrows near the radar are tiny pale-blue dashes that blend with the
  light-blue low-dBZ colours. No frame shows radar clearly covering an arrow that would otherwise be visible.
- Checked MapLibre Native's source (main): addLayerBelow with an id not in the style inserts at the end (top), no
  error (Collection::add, index() = size()). The 0.6.0 anchors always existed, so this did not happen in 0.6.0, but
  nothing guaranteed it. OverlayStack + MapOrder.anchor now guarantee it and check the result.
- Honest limit: the order tests drive OverlayStack with RadarMap's call sequence on a model of MapLibre's insert
  rules; RadarMap itself (MapLibre native) cannot run in unit tests and the box emulator does not boot. The order on
  the phone is checked on the phone (and the diagnostic report line).

## #2 arrows by zoom
- Windy.View (camera rounded down to 0.5 zoom; spacing from the latitude rounded to 2° so panning does not move the
  lattice), Windy.lattice (snapped to multiples of the spacing), Windy.viewArrows (same GeoJSON as before).
- WindyLoader.Out now carries the decoded u/v grids (the same objects the loader already caches), so a rebuild
  needs no request. RadarVm.windyCamera is called from MapLibre's camera-idle listener.
- Tests on the real HRRR fixtures: median nearest-arrow distance 45–56 dp at zoom 4, 5, 6.6, 8; lengths 14–42.5 dp;
  calm hidden; ≤ 1681 arrows; spacing stops at 9 km zoomed in; no request for any zoom (loader + VM).

## #3 readout
- Logic.Inspect keeps the tap point, the storm sample and the layer list; text(frameKey) samples only when the key
  changes. MainActivity shows readout (other messages) or the inspect text; every other readout message clears it.
- Real-VM test: each frame of the recorded TOKC loop gives a readout with its own scan time, one sample per frame.

## Not changed
- Arrow colours, the field image, loop timing, crossfade.

## Phone-only checks
See the review pack's PHONE-CHECKS.

## r1 cleanups and how they were tested
- **Field image (Chief of Staff #1):** MapPort.setWindy split into setWindyArrows / setWindyField; WindyPush (pure)
  sends the field only when it is a different GeoImage object (the loader makes a new one only for a new run, field or
  place) or the map port changed. Tests: V061Test.windyPushSendsTheFieldOnlyWhenItChanges (fake port), V061AndroidTest
  .cameraRebuildKeepsTheSameFieldImage (real VM: zoom rebuild keeps the same image, 1 field upload; new place = new
  image, 2nd upload).
- **@Volatile windyView (#2):** V061Test.windyViewIsVolatile (reflection).
- **Layer-list reads (#3):** OverlayStack.batch: one read at the start, the cached list updated by each insert
  (MapLibre puts the layer right under its existing anchor) and by removed() (RadarMap.dropLayer), one real read for
  the order check/repair at the end. Every RadarMap layer operation (composite, site, Level II, Windy arrows, field) is
  one batch. Safety net: an anchor missing from the style (exists check, one getLayer) re-reads the list first.
  Tests: aBatchReadsTheLayerListTwice (9 tiles = 2 reads), cachedListMatchesTheRealListInsideABatch,
  staleCacheNeverHandsMapLibreAMissingAnchor (fails with the safety net disabled: mutation-check-stale-anchor.log),
  repairRunsAtTheEndOfABatch; the 0.6.1 sequence tests now go through batches like RadarMap and still pass.

## 0.6.1 final (Claude minors)
- `Windy.View.spacingDp` = max(50 dp, 3 km at the camera latitude rounded to 2°); `lattice()` = square grid of `spacingDp` in Web Mercator world dp (512·2^z), snapped to multiples of the spacing, ±VIEW_N, |lat| ≤ 85. `spacingKm` is now derived (spacingDp × kmPerDp at the camera) for diagnostics/tests.
- `viewArrows` uses `kmPerDp(arrow lat, zoom)` per arrow. `needsRebuild` measures the pan in Mercator dp (> 8 spacings).
- `WindyLoader.Out(arrows: String?, …, place)` — `arrows` is a lazy getter (`fixedBuilt` for tests); loader passes null + place. Test/fallback constructors that pass a string are unchanged.
- `OverlayStack.batch`: `try { body() } catch { cache = null; throw }` then `check()`. `check()` sets `lastViolation = emptyList()` when the order is good. Inspect.text() cache left as is (optional per Claude).
- Mutation check (prove-061-build/mutation-check-r2.log): camera-latitude sizing and check-in-finally each fail the new tests.
