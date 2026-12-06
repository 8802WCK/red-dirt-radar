# 0.3.6.2 progress notes (TOKC alternating holes / wedges, William video 6:47 PM CT Nov 2 2026)

Dates: brief said 2026-11-02 00:10–00:55 UTC; correct is **2026-11-03 00:10–00:55 UTC** (= 6:10–6:55 PM CT Nov 2).

## Findings
- Real tgftp files saved in fixtures/l2/v0362/tgftp. Replay (V0362Replay) through L2Live/pickEven/holes/backfill reproduces
  William's 9 frames exactly at 18:46:50 CT; data layer gives no partial frames/gaps (V0362Replay stress runs, 0 anomalies).
- "Wedge" = NOT a partial sweep. Frames 2–8 are TDWR 0.48° Doppler cuts (#6/#14/#22): complete, 360 radials, but only
  592 gates = 89 km. Echoes within 89 km tonight are a W–NW arc. Frames 1 & 9 are the long-range #1 cut (417 km).
  With the composite missing underneath, an 89-km frame looks like a wedge.
- Composite drop: (1) setComposite removed + re-added ALL comp layers on every new composite (~5 min; relative -mNNm?_=bust
  URLs all change); (2) MapLibre doesn't request tiles for opacity-0 raster layers and ABORTS in-flight tile requests when a
  layer is hidden (maplibre-native render_raster_layer.cpp passes=None at opacity 0; tile_pyramid.cpp → setNecessity
  Optional; tile_loader_impl.hpp makeOptional → request.reset()). A frame shown 650 ms whose tiles take longer never
  loads → blank composite, pass after pass, until a lucky pass. 0.3.6.1's extended layers (30–90 min) do NOT fix it (more layers).
- Red marks/skip at 3/5/7: not reproduced from data. gapMarks draws between frames when l2Frames briefly lacks scans.
- Code defects found + fixed: rollover marks prev ended immediately (frozen partial tail); HoleRetry backfill was no-op
  (doneForTarget true once total set); Net.range didn't check Content-Range start / 200 at offset.

## Done (code)
- Level2.kt: MIN_AZ_COVER=340, azCover, fullSweep; sweepsNear/pickCut use fullSweep.
- L2Live.kt: Vol.rolledAt, PREV_SETTLE_MS=60s, prev grows after rollover until settled; FILE_SPAN_MS; backfill(hole=) reopens hist files near hole.
- Data.kt/Logic.kt: Logic.rangeBody; Logic.compLayers/compArchiveTiles/CompLayer (absolute-time comp layers).
- RadarMap.kt: setComposite diff (no teardown), COMP_HIDDEN=0.001 for hidden comp frames; rasterLayersShown threshold.
- RadarVm.kt: passes hole to backfill. build.gradle versionCode 13 / 0.3.6.2. V0361 version test relaxed.
- Tests: V0362Test (7 pass; rollover + holeRetry tests verified to FAIL on 0.3.6.1 logic), V0362Replay (harness + stress), V0362RenderTest.
- IEM tiles 00:30Z z9 in fixtures/l2/v0362/iem.

## Next
- [x] V0362RenderTest → l2-verify/v0362/frame5_{before,after,compare}.png (7:40 PM CT)
- [x] full -Pci suite: 147 tests, 136 pass, 0 fail, 11 skip (7:46 PM CT)
- [x] manifest rows (v0362) added; [x] PLAN.md section
- [x] release: SHA 5b79c6803d6a91f0581b48a7d5a0a91578232d03d004429dd220e129c2b00f20, cert b273a5…0c24, vc13 0.3.6.2, lint 0 err 16 warn 1 note, other APKs unchanged
- [x] bundle: red-dirt-radar-source-0.3.6.2.zip (711d4752…) + .txt (f1abf1dd…), 87 files, secret scan passed. ALL DONE 7:48 PM CT
- release build 7:45 PM CT (before-SHAs in /tmp/apk_before.sha)
- bundle step 7:48 PM CT (make_0362.py, changes_0362.md in /workspace/radar/tools/bundle); fetchFixtures handles url '-'
