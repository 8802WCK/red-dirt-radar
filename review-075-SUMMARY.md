# 0.7.5 summary (for review)

William's GO, Nov 25 12:23 AM CT. Scope is exactly **A + B + C + H**. No APK. versionName `0.7.5`, versionCode left at **34** (disclose; same as 0.7.4 r1–r3 until an APK is built).

## What changed
See CHANGELOG-075.md. Short form:

- **A.** The loop plays once two frames exist, even while the header still says "loading k/n". The 1.5 s newest-frame hold is skipped until the wanted length is in (`dwellMs = 0` during load).
- **B.** Long-press Play opens a compact Radar Omega-style popup: 7, 14, 21, 30, 50, 75. Default 14. Saved 10 → 14 (special, not nearest 7). 100 and 200 dropped; a saved 100 or 200 maps to 75. Off stays a Layers chip. Slow/Normal/Fast stay in Layers; labels use `frameMsFor` (N1). TDWR still capped at 25. Popup layout tested at 448 / 360 / 320 dp.
- **C.** Level II REF hides below 15 dBZ by default. Layers toggle "Show clear-air returns (below 15 dBZ)" restores 5 dBZ and is persisted (`Prefs.showClearAir`, default false). The floor is in the render signature, before `/e=` `/s=`, so existing signature pins still match.
- **H.** N1 labels, N2 `V050AndroidTest.idleUntil` uses `nanoTime` (same 120 s bound), N3 `LitePool.bitmap` reuses the shown key, N4 destroy test calls `decodeAheadNow` so the `destroyed` guard is reached, Gemini r3 `aheadWanted` is cleared above `withContext`.

Out of scope (as agreed): D first-tilt early show, E persist last loop, F chrome clean-up, G parallel backfill, Omega 3D.

## Gate (the one full run)
- Before the run: `./gradlew --stop`; `pgrep -af GradleWorkerMain` empty.
- **ONE** full `./gradlew -Pci --continue testDebugUnitTest lintDebug`, 12:36:45–12:55:28 AM CT, **18m 43s**, **BUILD FAILED** (the test task; lint ran).
- **592 tests, 4 failed, 11 skipped.** Lint **0 errors, 6 warnings, 1 hint** (same ids as 0.7.4-r3).
- The four failures and the fixes after the gate (no second full gate) are in §First-run failures.

## Tests whose expectations were updated (not loosened)
- `V060Test.playerRunsOnceTwoFramesExistEvenWhileLoading` (was `coldStartPlayerHoldsNewestWhileLoading`).
- `V074Test.loopLengthChoicesAndUpgrade` (new chips, 10→14, 100/200→75).
- `V074Test.versionIs074`: still vc34; name is `atLeast("0.7.4")`. Exact 0.7.5 is in `V075Test`.
- `V074r2Test.playDuringBackfill`: with Play on, the loop must advance off the newest frame during the load (old pin was "newest every time").
- After the gate: `V074AndroidTest.archiveFrameDecodedOnceAndOffTheMainThread` last assert: N3 reuses the pooled bitmap after a detail frame (2 decodes, not 3).

## First-run failures
### Before the gate (touched runs)
1. `compileDebugKotlin`: `LoopLen.normalize` needed `compareBy<Int>`; `Btn`'s trailing lambda bound to `onLongClick` because that parameter was last. Fixed (onClick last again).
2. `V075Test.refFloorHidesClearAirByDefaultAndToggleRestoresFive`: a bad assert that `colorOf` on VEL ignores a passed `hideBelow=15f`. The API honors `hideBelow`; production only passes it for REF. Test fixed, no production change.
3. `V075AndroidTest.popupFits*`: `onRoot()` is not unique when a `DropdownMenu` is open (two windows). Measurement switched to the requested width in px. Then passed.

Touched tests after those fixes (before the gate): V075Test, V075AndroidTest, V074Test, V060Test, V074r2Test, V074r3Test — all green.

### The official gate (4 failed)
1–3. `V050AndroidTest.smoothLoopThenClassicSameReadout`, `V050AndroidTest.failingSmoothDrawFallsBackToClassicForTheSession`, `V060AndroidTest.softFailureFallsBackToClassicHonestly`: the render signature was appended with `/ca=0`, so `sig.endsWith("/s=true")` / `"/s=false")` / `"/e=sharp/s=false")` failed. **Fix (after the gate, no second full gate):** `/ca=` is now inserted before `/e=` `/s=`. The three tests pass when rerun alone (32 s evidence run).
4. `V074AndroidTest.archiveFrameDecodedOnceAndOffTheMainThread`: expected a third decode when showing the same archive frame after a detail frame; N3 correctly reused the pooled bitmap (`expected 3 but was 2`). **Fix:** the last assert now expects 2. Disclose: expectation updated, not loosened. Passes on the same evidence run.

No assert was loosened. No keystore was read or touched.
