# Red Dirt Radar `0.7.8` (`versionCode 38`) — Delta Review Pack

**PLEASE SORT ALL REVIEW FINDINGS INTO TWO SECTIONS:**
1. **Blockers & Must-Fix** (safety, correctness, broken UI/controls, regressions, test integrity)
2. **Nice-to-Have** (polish, minor refactors, future suggestions — deferred so 0.7.8 does not spin into an extra build round)

No APK has been built for `0.7.8` yet (`Review zip before the APK as usual`). This is a **delta review zip** containing only files changed or added since `0.7.7`, plus the unified diff (`review-pack/diff/source-0.7.7-to-0.7.8.patch`), revert proofs, test XMLs, lint report, and Checklist (`PRE-REVIEW-CHECKLIST.md`, now items 1–18).

---

## 1. Clean Gate & Verification Numbers

- **Gate command:** `./gradlew --offline -Pci --continue testDebugUnitTest lintDebug` (after `./gradlew --stop`, confirmed zero `GradleWorkerMain`, logged in `review-pack/gate-078.log`)
- **Unit tests (JUnit XML, 79 files):** **670 total**, **659 passed**, **0 failed**, **0 errors**, **11 skipped** (live-network/probe tests skipped under `-Pci`)
- **Lint (`review-pack/lint/lint-results-debug.xml`):** **0 errors**, **6 warnings**, **1 hint** (identical warning/hint counts to 0.7.7: 6 warnings, 1 hint)

### First-Run Failures & Aborted Gate Disclosure (Checklist #11)
1. Initial compile failure in `SettingsSheet.kt` (`smoothFallbackUi: Boolean` -> `String?`), fixed before tests ran.
2. `V076Test.versionIs076r2` failed on `37` / `"0.7.7"` after bumping `0.7.8` (`38`); updated to `>= 37` / `Ver.atLeast(..., "0.7.7")` (disclosed in Assert Audit).
3. New `V078Test.kt` / `V078AndroidTest.kt` first run hit `Site` parameter order, `V076Test` clock alignment, `MapController` `Dispatchers.Unconfined` (`limitedParallelism` unsupported), and missing post-decode `waitForIdle()`.
4. `V078Test.scope1_fastStartPlaysInOrderThenNonWeatherFillsBehind` caught a real bug in our initial Scope 1 code (`RadarVm.kt:641` checked `id in nwBatchKeys` instead of `fid in nwBatchKeys`, so background Phase 2 never marked frames `nw=1`). Fixed to `fid in nwBatchKeys`.
5. First full gate (`gate-078-aborted-1.log`): `V074r1VmTest.loopCapRecomputedFromMeasuredImagesAndResetWhenOff` caught a real Scope 1 bug where Phase 2 called `lv.restore(...)` without clearing `lv.restoreWanted = false` after `lv.backfill(...)` and placed `pollTicks.incrementAndGet()` after the Phase 2 `while` loop; fixed by incrementing `pollTicks` right after Phase 1, clearing `lv.restoreWanted = false` inside Phase 2's `l2Lock`, and adding `triedNw` to prevent infinite retries on unrestorable stubs.
6. Second full gate (`gate-078-aborted-2.log`) caught 3 test failures + 2 new `InlinedApi` lint warnings:
   - `MainActivity.kt` lacked `Build.VERSION.SDK_INT >= 33` / `>= 29` guards on `onRequestNotify` / `onRequestBgLoc` -> restored guards (0 new lint warnings).
   - `V074r3Test.unpauseOnAnArchiveFrameStartsDecodeAheadAtOnce` matched old `LaunchedEffect(rm, l2Wanted?.key, l2On, l2Frames, playing)` (which caused the Scope 0 bug) -> updated regex to `LaunchedEffect(rm, l2Wanted?.key, l2On, playing, uploadSeq)`.
   - `V074r3Test.opacitySliderMarksTheUserSettingOnceForLightMaps` searched `MainActivity.kt` for `"Slider(opacity,"`, which moved to `SettingsSheet.kt` -> updated to verify both `SettingsSheet.kt` and `MainActivity.kt`.
   - `V074r2Test.playDuringBackfill200Frames` started its post-load static-key playback loop (`keys` vs `sc.shownKeys`) while Scope 1 Phase 2 was still swapping `L2Frame.key`s in the background -> updated `playDuringBackfill` settle condition to wait for `vm.l2FilterLoading == null` before the post-load playback pass (still proves Play during backfill before load finishes).

---

## 2. What Changed Per Scope Item

- **Scope 0 (TOP PRIORITY — William's `bug-1128.mp4` video):**
  - `MainActivity.kt`: Removed `l2Frames` from `showL2Frame`'s `LaunchedEffect` key (`LaunchedEffect(rm, l2Wanted?.key, l2On, playing, uploadSeq)`) so backfill prepends never cancel an in-flight `isLite` decode (`frames 1–3` were unreachable at `4/14`); unified `displayIdx`, `l2Shown`, `Slider`, `scrubLabel`, and `HeaderState` onto one consistent frame list and index (`AlertWatch.uiFrameIndex`).
  - `RadarVm.kt`: `l2Loading` now updates atomically inside `renderLoopBody`'s `post {}` from the published `l2Frames.size` (removed stale `pendingFrames` count); enforced chronological `sortBy { it.scan }` before publishing; gated mid-pass `toDraw >= 3` partial publishes on `l2Loading == null`.
  - `Logic.kt`: Added `Logic.uiHeaderFrame(displayIdx, loadedCount, loadingTarget)` so during loading (`>= 2` frames) the header keeps the target denominator (`14`) anchored and maps newest loaded frame to `14/14` instead of fluctuating `6/8 -> 1/9 -> 8/12`.
  - `Header.kt`: Replaced `10.sp` `"▾"`/`"▴"` text on `TAG_HEADER_CHEVRON` (which clipped into a stray `"-"`) with a crisp `10.dp` vector `Canvas` stroke chevron (`clearAndSetSemantics {}`).
- **Scope 1 (Faster loop start with background filter fill-in):**
  - `RadarVm.kt`: For `REF` loops `>= fastStartMinFrames` (`21`) with `hideNonWeather = true`, Phase 1 renders the 10 detail frames with `nw=1` (safety-filtered immediately) and archive frames fast with `nw=0` (`fastStartDeferNw`) so playback starts in time order right away (~15 s instead of ~25 s at 200 frames). Phase 2 fills in `nw=1` behind in batches of 8 (`l2FilterLoading`, `triedNw`, `nwBatchKeys` matched on `fid`), clearing `lv.restoreWanted = false` after each batch.
  - `MainActivity.kt` / `Header.kt`: Surfaces `"cleaning clutter x/n"` in `HeaderState.notes` while `l2FilterLoading != null`.
- **Scope 2 (Nearest radar to map center):**
  - `Logic.kt` & `Prefs.kt`: Added `Logic.SiteAuto` (`OFF`, `GPS`, `MAP`), `Logic.autoMapSite(...)` with border hysteresis (`MAP_SITE_MIN_KM = 15.0`, `MAP_SITE_FRAC = 0.85`, `MAP_SITE_HOLD_MS = 5_000L`), `Logic.mapNearestCandidate(...)`, and `Prefs.autoMapSite` / `Prefs.setSiteAutoMode` (mutually exclusive `Manual` / `Auto: GPS` / `Auto: Map`).
  - `MainActivity.kt`: Updated `mapCenter` in `setOnCameraIdle` and ran `autoMapSite` when `Auto: Map` is active; added `"⌖ <ICAO>"` pill (`testTag("mapNearestBtn")`, `48.dp` touch height, TalkBack `contentDescription`) and `"sites"` sheet `Manual` / `Auto: GPS` / `Auto: Map` chips + `"Nearest to map center (<ICAO>)"` button.
- **Scope 3 (Compact, organized settings menu):**
  - `SettingsSheet.kt` (new file) + `MainActivity.kt`: Replaced the long inline `"layers"` column with 5 compact collapsible `SettingsSection` cards (`Radar & Loop` expanded by default; `Overlays & Map`, `Alerts & Places`, `Data & Beta`, `Diagnostics & About` collapsed with live status summaries).
- **Scope 4 (Frame-count quick control next to Play + labeled settings entry):**
  - `Controls.kt` & `MainActivity.kt`: Added `frameCountBarBtn` (`"14f ▾"`, `testTag("frameCountBtn")`, `contentDescription = "Loop frame count: 14 frames"`) directly next to `playBarBtn` in `BottomBar` opening `LoopCountMenu`.
  - `SettingsSheet.kt` & `Controls.kt`: Added clearly labeled `"Loop frame count"` (`TAG_SETTINGS_FRAME_COUNT`) section with horizontally scrollable `Off` + `7/14/21/30/50/75` chips.

---

## 3. Checklist Items 1–18 & Prior Bug-Class Check

- Added **Checklist Item 18** to `/workspace/radar/PRE-REVIEW-CHECKLIST.md` and `PRE-REVIEW-CHECKLIST.md`: *"Any state or UI that changes while data is loading needs a test of the sequence of states (frame order, counts, slider range, progress bars agree)."*
- Confirmed prior 0.7.6/0.7.7 bug classes remain green:
  - Default-on safety features tested on real tornado/storm volumes (`V076Test` Moore/El Reno/KTLX, `V078Test` detail frames always `nw=1` in Phase 1).
  - Worst-case strings at `320 dp × 2.0` font (`V078AndroidTest.scope0_headerChevronVectorNoDanglingDashAt320Font20`, `scope3_and_scope4_compactSettingsSectionsAndLoopFrameCount`, `priorRegressions_staleRadarOnlyAndWorstCase320Font20Header`).
  - TalkBack semantics (`TAG_HEADER_BAR` radar-only `"stale data"` + `"Expanded"`/`"Collapsed"`, `TAG_HEADER_CHEVRON` `Canvas` with null Text semantics, `TAG_FRAME_COUNT_BTN`, `mapNearestBtn`).
  - `V078AndroidTest.scope0_loadingSequenceAndAll14FramesIncludingLiteReachable` tests the exact loading sequence (`8 -> 12 -> 14`) and scrubbing all the way left to `0` (`isLite` frame `1/14`).

---

## 4. Assert Audit vs `0.7.7` (Checklist #6 & #14)

| File & Line | `0.7.7` Assert / Behavior | `0.7.8` Assert / Behavior | Reason |
|---|---|---|---|
| `V076Test.kt:26-27` | `assertEquals(37, VERSION_CODE)` / `"0.7.7"` | `>= 37` / `Ver.atLeast(..., "0.7.7")` | Version bumped to `38` / `"0.7.8"`. |
| `V074r3Test.kt:140` | Regex `LaunchedEffect(rm, l2Wanted?.key, l2On, l2Frames, playing)` | Regex `LaunchedEffect(rm, l2Wanted?.key, l2On, playing, uploadSeq)` | Scope 0 removed `l2Frames` from `showL2Frame` key (keeping `playing` so unpause still triggers decode-ahead). |
| `V074r3Test.kt:189-195` | Searches `MainActivity.kt` for `"Slider(opacity,"` | Verifies `Slider(opacity,` -> `onOpacityDone` in `SettingsSheet.kt` and `opUser` write in `MainActivity.kt` | Scope 3 extracted settings sheet UI from `MainActivity.kt` into `SettingsSheet.kt`. |
| `V074r2Test.kt:137` | Waits for `l2Loading == null && pollTicks > tickAtChange` before post-load loop check | Also waits for `vm.l2FilterLoading == null` before post-load static-key check | Scope 1 Phase 2 replaces archive `L2Frame.key`s in background after `l2Loading == null`; still asserts `playingWhileLoading`, `advancedWhileLoading`, and full-loop playback. |

---

## 5. Revert Proofs (`review-pack/revert-078/`, all 6 RED + byte-identical restore)

| ID | File & Reverted Fix | Target Test | Result |
|---|---|---|---|
| `01` | `Logic.kt`: disable `uiHeaderFrame` target denominator anchor | `V078Test.scope0_loadingSequenceMonotonicAndLoadingMatchesPublishedFrames` | **RED** |
| `02` | `Header.kt`: revert `Canvas` chevron back to `10.sp` `"▾"`/`"▴"` `Text` | `V078AndroidTest.scope0_headerChevronVectorNoDanglingDashAt320Font20` | **RED** |
| `03` | `RadarVm.kt`: revert `fid in nwBatchKeys` back to `id in nwBatchKeys` | `V078Test.scope1_fastStartPlaysInOrderThenNonWeatherFillsBehind` | **RED** (timeout) |
| `04` | `Logic.kt`: remove border hysteresis in `autoMapSite` | `V078Test.scope2_mapCenterNearestHysteresisAndPrefs` | **RED** |
| `05` | `SettingsSheet.kt`: default `openMap = true` instead of collapsed `false` | `V078AndroidTest.scope3_and_scope4_compactSettingsSectionsAndLoopFrameCount` | **RED** |
| `06` | `Controls.kt`: break `frameCountBarBtn` TalkBack `contentDescription` | `V078AndroidTest.scope4_frameCountQuickControlNextToPlayOpensMenu` | **RED** |
