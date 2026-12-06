# 0.7.5-r2 test and lint

## Official gate (final source)
Command: `./gradlew --stop` (no `GradleWorkerMain`), then
`./gradlew --offline -Pci --continue testDebugUnitTest lintDebug`

- Window: 1:21–1:38 AM CT (America/Chicago), Wednesday Nov 25, 2026
- Gradle: **BUILD SUCCESSFUL in 16m 45s**
- Unit tests: **611 tests, 0 failed, 0 errors, 11 skipped** (73 test classes; results in test-logs/ and app/build/test-results/testDebugUnitTest)
- Lint: **0 errors, 6 warnings, 1 hint** (lint/lint-results-debug.txt)

## First-run (not the official gate)
Targeted `testDebugUnitTest` of V075Test, V075r2Test, V075AndroidTest, V074Test, V074r2Test, V074r3Test: 70 completed, 1 failed (`speedChip1ShowsActualFrameMsAt50`, missing Text key on the chip). Fixed in source, that class rerun passed, then the official full gate above.

## 0.7.5 official gate (historical, already disclosed)
592 tests, 4 failed, 11 skipped; lint 0/6/1; BUILD FAILED; four post-gate fixes; no second full run. Those four tests pass in this gate.

## No loosened asserts
The 0.7.5 VEL same-call assert was a weakening and has been replaced with `L2.floorFor` tests. `V074Test.versionIs074` now requires `versionCode >= 34` (this build is 35). `V075Test.versionIs075` requires exactly 35.
