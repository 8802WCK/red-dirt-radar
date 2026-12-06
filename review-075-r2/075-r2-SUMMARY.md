# 0.7.5-r2 summary

Review zip of 0.7.5 (litterbox 0kr5ey.zip, versionCode 34) went to Gemini and Claude. Both said **Verdict: not ready**, same blocker: `liteSig` omitted `/ca=`. This r2 folds every item from both reviews, raises versionCode to 35, and runs one clean full gate on the final source. No APK.

## Blocker
Toggling "Show clear-air returns" only redrew the newest 10 (detail) frames. Archive frames (`liteSig` without `/ca=`) were reused stale. Default 14-frame loop: 4 archive frames; 75-frame loop: 65. Snow flashed at the archive/detail boundary. Fix: `caTag` is part of `liteSig` (REF only). Test: `V075r2Test.togglingClearAirRerendersDetailAndArchiveFrames`.

## Official gate
`./gradlew --stop`, no `GradleWorkerMain`, then one `./gradlew --offline -Pci --continue testDebugUnitTest lintDebug` on the final source.

- **1:21–1:38 AM CT (America/Chicago), 16m 45s, BUILD SUCCESSFUL.**
- **611 tests, 0 failed, 11 skipped.**
- **Lint 0 errors, 6 warnings, 1 hint** (same families as 0.7.5: InlinedApi ×2, BatteryLife, QueryPermissionsNeeded, AndroidGradlePluginVersion, DataExtractionRules, AutoboxingStateCreation; plus 1 hint).

## First-run (before the official gate)
A targeted run of the new / updated tests (`V075Test`, `V075r2Test`, `V075AndroidTest`, `V074Test`, `V074r2Test`, `V074r3Test`) was 70 tests, 1 failed: `speedChip1ShowsActualFrameMsAt50` could not read `SemanticsProperties.Text` on the FilterChip itself. Fixed by walking child nodes. That class was rerun and passed. Then the official full gate ran on that source and was clean. No assert was loosened.

## Disclosures
- versionCode is now **35** (was 34 on the 0.7.5 review zip and on 0.7.4 r1–r3).
- Saved 10 → 14; saved 100 or 200 → 75; Off stays Off.
- The 0.7.5 VEL check compared `colorOf(vel, 0f)` with `colorOf(vel, 0f, null)` (the same call twice). That weakening is gone; `L2.floorFor` is tested instead.
- The 0.7.5 official gate had 4 failures (sig suffix `/ca=0`, and N3 decode count 3→2). Those were fixed after that gate with no second full run. They are in this tree and passed this gate.
- No APK. No D/E/F/G, no 3D. Keystore not read or touched.

## Mapping
Every Gemini and Claude finding is mapped to its fix and test in `README-FOR-CLAUDE.md`.
