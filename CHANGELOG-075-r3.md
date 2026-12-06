# 0.7.5-r3 changelog (versionName 0.7.5, versionCode 35; no APK)

## App code
- **LoopPlayer.kt (new):** `LoopPlayerState` and `LoopPlayerEffect`, the Level II loop player that used to live inline in MainActivity.
  - `idxNow` (holdScan during composition) feeds the wanted frame, the decode-ahead frame, the header and the slider (S1).
  - `reset()` clears `shownScan` (S2).
  - `scrubTo` writes `shownScan` (N1); `pausedScan` is deleted.
  - `playerPark(hasLoop, resumed)` is called with a `resumed` input (S3).
  - The newest-frame hold is skipped while loading (`dwellMsFor`).
- **MainActivity.kt:**
  - Uses `LoopPlayerState` / `LoopPlayerEffect`, `playBarBtn` and `LoopOffAndHint`.
  - `Btn` gains a TalkBack name (`desc`) and a long-press label.
- **Controls.kt:**
  - `playBarBtn`:
    - "Play loop" / "Pause loop".
    - Long-press label "Choose number of frames".
    - No long-press with Level II off (S9, N4).
  - `LoopCountMenu` rows:
    - Read "$n frames" (", TDWR shows 25") with selected state.
    - Rows are at least 48 dp; width cap 320 dp, 2 lines.
  - `LoopOffAndHint`: the single Layers Off chip + hint composable (S4/S6).
  - Speed chips scroll sideways.
- **Logic.kt:** `dwellHeading()` uses `Locale.US` (N2).
- **RadarVm.kt:**
  - `@Volatile clearAir`, read once per render pass. That one value feeds the frame label and both colour tables (S7).
  - Test seams (read-only counters/flags): `restarts`, `pollTicks`, `uploadAtLock`/`uploadDone`, `xsDone`, `arrowsDone`, `s3dDrawDone`, `drawnHook`, `beforeDraw`.

## Tests
- **New:**
  - `V075r3AndroidTest`: 5 tests on the real `LoopPlayerEffect` with a virtual clock.
  - `V075r3Test`: S7 mid-pass flip for archive and detail draws.
- **Rewritten:** `V075AndroidTest` (26 tests):
  - Real font scale through `RuntimeEnvironment.setFontScale`.
  - Popup row height, clipping, width and per-scale height cap.
  - ×2.0 taller than ×1.0.
  - TalkBack names, labels and selected state.
  - Chips scroll at ×1.0/1.3/2.0.
  - Hint wraps.
  - Loading row not clipped.
- **`V075r2Test`:**
  - The toggle test now has real 10 dBZ data and compares archive pixels.
  - The VEL test uses a restart counter, with no sleep.
  - The prepend test uses `LoopPlayerState`.
- **`V075Test`:** comma-locale heading.
- **Sleeps → completion signals** in V060Android, V061Android, V070Android, V070r1Android, V074r1Vm and V074r2.
  - V070r1's mid-draw close now really closes mid-draw.
  - The TestIdle comment is corrected.
- **Revert proofs:** 26 reverts, all red (`revert-proofs/`).
