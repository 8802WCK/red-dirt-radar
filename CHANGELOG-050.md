# Red Dirt Radar 0.5.0 (versionCode 27)

Source only (no APK). Same package and keystore. Built on 0.4.5 (diff.patch is against the 0.4.5 source zip).
Not in this build: Windy layers, 3D, radar switching by GPS.

## What a user will notice
- Smooth radar (RadarScope-style), the new default: REF, VEL, SRV and SW are blended between gates instead of drawn as
  blocks. Storm edges, holes, range-folded (purple) areas and velocity folds stay exactly where Classic draws them;
  velocity is never blended across a fold, so no fake couplets or zero lines.
- Layers → "Radar look": Smooth / Classic. It needs no special graphics (r2). If Smooth ever fails or is too slow, the app switches to Classic for the session on its own.
- Tapping still shows the real gate value.

## Under the hood
- Smooth.kt: the smoothing rules, Smooth renderer, Smooth/Classic decision, slow-draw guard, fallback renderer.
- Map: core tile bilinear (GPU) filtering for smoothed REF/SW; VEL/SRV stay nearest.
- (0.5.0 r1 ran the GPU check by itself and waited up to 3 s for it; removed in r2, see below.)
- GL drawing route evaluated and not used (reasons in NOTES-050.md).

## Tests
- New: V050Test (18), V050AndroidTest (3) = 21.
- Changed: the twelve old `versionIs…` lineage checks ("0.3.x or 0.4.x") now use a numeric "this version or later" compare (Ver.kt), each at its own version, so they stay strict and pass on 0.5.0; V045Test.versionIs045 → versionIs045OrLater.
- Full -Pci: 329 total, 318 passed, 0 failed, 11 skipped (the same 11 live/probe tests). Lint: 0 errors, 5 warnings, 1 hint (unchanged from 0.4.5).

## r2 (Claude review of 0.5.0), still 0.5.0 / vc27
- MF-1: the slow-draw guard times only the draw call (plain and FallbackRenderer path); a slow dealias / SRV step can no
  longer switch Smooth off. Tests: slow dealias/SRV (VEL and SRV, 3 s step, guard at 2.5 s × 1) keeps Smooth; slow draw
  still switches it off. The slow-dealias test fails on the 0.5.0 timing (checked by reverting the line).
- Rec. 2: Smooth no longer depends on the GPU check. No 3 s startup wait, no automatic check; the check stays an opt-in
  Advanced diagnostic (default off). `RenderMode.decide(want, fallback)`.
- Rec. 3: overlap / duplicate radials (< ¼ nominal spacing from the neighbour) are skipped when choosing the azimuth
  partner. Real KTLX/TOKC Smooth output identical to r1 (284 tile CRCs, all 0.5° sweeps, REF/VEL/SRV/SW).
- Cosmetic: MainActivity comment back on its line; Logic.kt GPU wait block removed; on a fallback, frames already drawn
  Classic in that pass are reused instead of drawn again.
- Tests: V050Test 19 (+1), V050AndroidTest 5 (+2); changed assertions describe the new behaviour (see MF-RESPONSE.md).
- Full -Pci (r2): 332 total, 321 passed, 0 failed, 11 skipped (same 11 live/probe tests). Lint: 0 errors, 5 warnings, 1 hint (same issues as 0.4.5 / 0.5.0).

## Build pass (Claude approved r2; non-blocking items folded in), 0.5.0 / vc27
- N1: Prefs.smoothRadar KDoc no longer says Smooth needs the GPU check.
- N2: MainActivity: prefs saved by one effect (gpuCheck, smoothWant); the GPU probe runs from its own effect keyed on
  gpuCheck only, so Smooth/Classic toggles never re-run it with the diagnostic on. Test: V050Test.gpuProbeEffectKeysOnTheDiagnosticSwitchOnly (source check; fails on the r2 MainActivity).
- N3: RadarVm.renderFrame comment says a Classic redraw after a smooth failure is timed but never recorded (intended).
- Optional faster guard tests: not done (a 200 ms limit with one strike would sit near real Robolectric draw times and risk a flaky false trip; the 2.5 s tests stay).
