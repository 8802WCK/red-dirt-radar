# 0.7.5 test and lint results

## Official gate (the one full run)
- Command: `./gradlew --stop` (no GradleWorkerMain), then `./gradlew -Pci --continue testDebugUnitTest lintDebug`
- When: Wed Nov 25, 12:36:45 AM–12:55:28 AM CT (America/Chicago)
- Duration: 18m 43s
- Result: BUILD FAILED (`:app:testDebugUnitTest`); lintDebug ran
- Tests: **592 completed, 4 failed, 11 skipped**, 0 errors
- Lint: **0 errors, 6 warnings, 1 hint** (InlinedApi ×2, BatteryLife, QueryPermissionsNeeded, AndroidGradlePluginVersion, DataExtractionRules; hint AutoboxingStateCreation). Same set as 0.7.4-r3.
- Log: review-pack/test-logs/gate-075.log
- Lint report: review-pack/lint/lint-results-debug.txt

### The 4 failures
1. V050AndroidTest.smoothLoopThenClassicSameReadout — `sig.endsWith("/s=true")` failed because the signature ended in `/ca=0`.
2. V050AndroidTest.failingSmoothDrawFallsBackToClassicForTheSession — `sig.endsWith("/s=false")`, same cause.
3. V060AndroidTest.softFailureFallsBackToClassicHonestly — `sig.endsWith("/e=sharp/s=false")`, same cause.
4. V074AndroidTest.archiveFrameDecodedOnceAndOffTheMainThread — `expected:<3> but was:<2>` on a third decode after a detail frame. N3 reuses the pooled bitmap.

## After the gate (evidence only, not a second full gate)
- Fix 1–3: `/ca=` is inserted before `/e=` `/s=` in `RadarVm` render signature.
- Fix 4: last assert expects 2 decodes; comment discloses the N3 change.
- Rerun (offline, those four tests only): BUILD SUCCESSFUL in 32 s.

## Touched runs before the gate
- compileDebugKotlin failed first: `compareBy` type inference in `LoopLen.normalize`; `Btn` trailing lambda bound to `onLongClick`. Fixed.
- V075Test.refFloor… failed first: a bad VEL `hideBelow` assert. Test fixed.
- V075AndroidTest.popupFits* failed first: `onRoot()` not unique with a DropdownMenu. Measurement fixed.
- Then green: V075Test, V075AndroidTest, V074Test, V060Test, V074r2Test, V074r3Test.
