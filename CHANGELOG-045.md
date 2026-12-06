# Red Dirt Radar 0.4.5 (versionCode 26)

Source only (no APK in this step; build Sunday Nov 15 after review). Same package and keystore.
Radar switching by state, or switching to the nearest site by GPS, is NOT in this build.

## What a user will notice
- On Android 13+, the app asks once for notification permission at startup (after the location question) if storm warnings are on.
- Warning notifications have a proper status-bar icon. Loud warnings (tornado, etc.) show their text on the lock screen.
- The map keeps its position when Android re-creates the screen, and frees memory when the phone is low on it.
- Layers → Advanced → "GPU check" (off by default): tests whether this phone can do 0.5's smoother radar. The result shows in Share diagnostics. Nothing else changes.

## Groundwork (no UI, nothing downloads yet)
- Map seam: MapController talks to the map only through interfaces (MapPort / MapHost / LoopSink), tested with fakes.
- GRIB2 decoder + NOAA HRRR/GFS .idx byte-range fetcher (single fields, a few MB instead of 100+ MB files), checked against ecCodes on real NOAA fields.
- Network budget for those downloads: caps per minute/hour/day, 60 MB per hour, backoff after failures, off switch = zero requests.
- D5 NDK: decided against for now (see NOTES-045.md).

## Fixes and polish (Claude's parked list)
- Seen-alerts state is committed to disk before a notification is posted (one synchronous write).
- Interference-filter cluster width is now 3° (TDWR unchanged at 3 radials; super-res 6 radials). Real-data results identical.
- 3 dB boundary tests, quiet test skips now say why, the views-count assert made real, 512 MB / targeted logs re-run with output.

## Tests
- New: V045Test (7), V045AndroidTest (4), V045MapSeamTest (7), V045GribTest (7), V045NetTest (11) = 36.
- Full -Pci: 308 total, 297 passed, 0 failed, 11 skipped (the same 11 live/probe tests). Lint: 0 errors, 5 warnings, 1 hint (was 0/6/1).
