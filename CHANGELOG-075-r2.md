# 0.7.5-r2 (source only, versionName 0.7.5, versionCode 35; no APK)

Folds every Gemini and Claude finding on the 0.7.5 review zip (both Verdict: not ready, same liteSig /ca= blocker). Scope stays A + B + C + H plus these review fixes. No D/E/F/G, no 3D, no APK.

## Blocker (Gemini + Claude)
- `liteSig` now includes `caTag(prod)` (`/ca=0|1` only when the product is REF). Toggling "Show clear-air returns" invalidates archive stubs and restores them from disk at the new floor. The default 14-frame loop has 4 archive frames (DETAIL is 10); a 75-frame loop has 65. Without this, those frames stayed on the old floor and snow flashed at the archive/detail boundary.

## Should-fix
- **Gemini: backfill prepend while playing.** `shownScan` is Compose state. `LaunchedEffect(l2Frames)` always runs `Logic.Loop.holdScan` when an index is live, even while playing, so prepending older frames does not jump `l2Wanted` backward between player ticks.
- **Gemini + Claude 2: loading label.** Header is `Loading k/n` or `Loading k/n · playing` (`loopLoadingLabel`). It no longer says "· showing newest".
- **Claude 2: hold heading.** Layers heading is `Logic.Loop.dwellHeading()`: `"Loop speed (newest frame held 1.5 s)"` (`%.1f` of `DWELL_MS / 1000.0`). The player uses `dwellMsFor(loading)` (0 while loading, 1500 after).
- **Gemini + Claude 12: speed chips scroll.** `LoopSpeedChips` has `Modifier.horizontalScroll`, same as the other chip rows.
- **Gemini: pause the L2 player in the background.** `LaunchedEffect(playing, hasLoop, mc.resumed)`; when `!mc.resumed` the effect returns without resetting `l2Idx` (`playerPark`).

## Claude 3–13
- **3.** "long-press Play to change" sits on its own wrapping line under the Off chip (`TAG_LOOP_HINT`).
- **4.** Popup-fit tests use `positionOnScreen.x + width <= screenPx`. `popupFits360*` run under `@Config(qualifiers = "w360dp-…")`. Font 1.3 and 2.0 are exercised. A long-press of the real `BottomBar` Play opens the menu; a short tap toggles play and does not open the menu.
- **5.** `L2.floorFor(prod, showClearAir)` is the single rule at `RadarVm` lut sites and the MainActivity legend. Tests: 15 for REF by default, 5 when shown, null for VEL/SRV/SW/ZDR/RHO. The 0.7.5 VEL check compared `colorOf(vel, 0f)` with `colorOf(vel, 0f, null)` — the same call twice. That weakening is disclosed and replaced.
- **6.** `versionCode` is 35. `V074Test.versionIs074` requires `>= 34`. `V075Test.versionIs075` requires exactly 35 and name 0.7.5.
- **7.** Compose test `speedChip1ShowsActualFrameMsAt50` reads the chip label (150, not 300). The hold-skip test is renamed `playerDwellMsForSkipsTheHoldWhileLoadingThenAppliesAfter` and calls the same `dwellMsFor` + `schedule` path the player uses.
- **8.** Shared `TestIdle.until` (nanoTime) replaces the wall-clock waits in V044Android, V060Android, V061Android, V070Android, V070r1Android, V074r1Vm (`runUntil`), V074r3 (`waitFor`), V074HeapProof, and the 0.7.5 V050 nanoTime helper.
- **9.** Play is `combinedClickable(role = Role.Button, onLongClickLabel = "Frame count", …)`.
- **10.** Popup rows are `heightIn(min = 48.dp)`; menu cap is `widthIn(max = 320.dp)`; label may wrap 2 lines so "✓ 75 (TDWR 25)" is not clipped at large font.
- **11.** Off then on restores the last picked count (`l2LoopLast` + `Prefs.loopLast` + `LoopLen.restoreFromOff`), not 14.
- **13.** Unused `loopLoading` local is deleted.

## `/ca=` only for REF
`caTag` is empty on VEL/SRV/SW/ZDR/RHO, so toggling clear-air on those products does not force a re-render (`caAffects` also requires REF).

## Version
versionName `'0.7.5'`. versionCode **35** (was 34 on the 0.7.5 review zip and on 0.7.4 r1–r3).
