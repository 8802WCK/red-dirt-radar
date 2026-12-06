# 0.7.5 (source only, versionName 0.7.5, versionCode left at 34)

William's GO, Nov 25 12:23 AM CT. Scope is exactly A + B + C + H. No APK. No first-frame-early (D), no cached loop (E), no chrome clean-up (F), no parallel backfill (G), no 3D.

## A. Play while the loop is still loading
- `Logic.Loop.playerIdle` now ignores `loading`. Once two frames are on the list, the player runs even while the header still says "loading k/n".
- `LaunchedEffect` keys are `playing` and `hasLoop` only, so finishing the download does not restart the player.
- While `l2Loading != null`, `schedule` is called with `dwellMs = 0`, so the newest frame uses the normal step, not the 1.5 s hold. After the wanted length is in, the 1.5 s hold applies again.
- 0.6.0–0.7.4 stayed on the newest frame for the whole backfill. That was the main reason a short loop felt stuck until "10/10".

## B. Radar Omega-style frame-count popup
- Long-press Play opens a compact popup: 7, 14, 21, 30, 50, 75. A short tap still plays or pauses.
- Default is 14 (was 10).
- A saved 10 (the 0.7.4 default) maps to 14, not the nearest chip (7). Disclose.
- 100 and 200 were dropped from the chips. A saved 100 or 200 maps to 75. Disclose.
- Off (newest only) is still a Layers chip, not in the popup. A saved Off stays Off.
- TDWR is still capped at 25 (`LoopLen.forSite`).
- Slow / Normal / Fast stay in Layers. Chip labels show the actual `frameMsFor` step (N1), not the base ms, so a 50-frame loop at Normal reads "150 ms".
- Layout tested at 448, 360 and 320 dp.

## C. Clear-air floor (the "snow")
- Level II REF hides returns below 15 dBZ by default.
- Layers toggle "Show clear-air returns (below 15 dBZ)" restores the 5 dBZ floor.
- The choice is persisted (`Prefs.showClearAir`, default false).
- The legend starts at the floor in use. Toggling re-renders (the floor is in the frame signature).
- VEL, SRV and the other products are unchanged.

## H. Backlog from the 0.7.4-r3 reviews
- N1: speed chip labels use `frameMsFor` (see B).
- N2: `V050AndroidTest.idleUntil` uses `System.nanoTime`, still with the same 120 s bound, so a box pause cannot eat the wait the way wall-clock did on the r2 gate.
- N3: `LitePool.bitmap` returns the already-shown bitmap when the key matches, so Play/Pause mid-step does not decode again.
- N4: after destroy, tests call `decodeAheadNow` so the `destroyed` guard is reached (`showL2Frame` still returns at `map == null`).
- Gemini r3: `aheadWanted` is cleared above `withContext(decodeOn)` so a cancel mid-decode cannot leave a stale want.

## Version
- versionName `'0.7.5'`. versionCode left at **34** until an APK is built (same as r1–r3 of 0.7.4). Disclose.

## Tests whose expectations were updated (not loosened)
- `V060Test`: player runs once two frames exist, even while loading.
- `V074Test.loopLengthChoicesAndUpgrade`: new chips, 10→14, 100/200→75, tie at 40→30.
- `V074Test.versionIs074`: still vc34; name is `atLeast("0.7.4")` (exact 0.7.5 is in `V075Test`).
- `V074r2Test.playDuringBackfill`: with Play on, the loop must advance off the newest frame during the load (the old pin was "newest every time").
