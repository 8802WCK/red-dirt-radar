# Red Dirt Radar 0.7.8 — Plain-English Summary for William

**Status:** Delta review zip built and tested (no APK yet, waiting on Gemini and Claude reviews as requested).

## What changed in 0.7.8
1. **Fixed the loading-loop bug from your video (`bug-1128.mp4`):**
   - Frames always play in strict time order while loading.
   - Header count stays anchored to the real total (for example `14/14` instead of jumping `6/8`, `1/9`, `8/12`).
   - All 14 frames — including the oldest 3 archive frames (`1/14`, `2/14`, `3/14`) — are now reachable with the slider, and the header bar, slider, and scrub label always match.
   - Replaced the tiny header chevron character that clipped into a stray `"-"` with a clean vector chevron.
2. **Faster loop start:**
   - Long loops (21+ frames) now start playing right away in time order while the non-weather filter finishes cleaning up older archive frames in the background (detailed newest frames stay filtered immediately).
3. **Nearest radar to map center:**
   - Added a one-tap `"⌖ <ICAO>"` pill on the map (and a button in the Sites sheet) to jump to the radar closest to where you're looking, plus an optional `Auto: Map` mode with border hysteresis so it won't flip back and forth near radar boundaries. Manual pick and `Auto: GPS` still work as before.
4. **Compact, organized settings menu:**
   - Grouped the old long Layers scroll into 5 compact collapsible cards (`Radar & Loop` open by default; `Overlays & Map`, `Alerts & Places`, `Data & Beta`, `Diagnostics & About` collapsed with one-line summaries).
5. **Frame-count quick control next to Play:**
   - Added a compact frame-count button (`14f ▾`) right next to Play in the bottom bar, plus a clearly labeled **Loop frame count** section in Settings.

## Test & lint gate
- Full clean `-Pci` run: **670 tests** (**659 passed**, **0 failed**, **0 errors**, **11 live-network skipped**), **0 lint errors** (6 warnings, 1 hint — same as 0.7.7).
- **6 revert proofs** run and all 6 confirmed RED before restoring.
