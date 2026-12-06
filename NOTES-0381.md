# 0.3.8.1 notes
Base: 0.3.8 (vc19, Claude hold). Target: 0.3.8.1 (vc20). Fix-build for the composite gate double-draw and related hold items.

## MUST FIX
1. **Comp gate double-draw** — Extracted `Logic.CompGate`. Gate only when the new layer was created < 3 s ago; **never while looping**. `replaceRaster` stamps `createdAt`. Loop steps and wrap show exactly one full-opacity composite.
2. **Orphans / stuck-visible** — `tick` removes orphan layers when gated id ∉ keep. `hide` and `setComposite(on=false)` clear deferred + shown + gate (including off-while-looping).
3. **Chunks→archive** — Fall back after `FAIL_TO_ARCHIVE=3` consecutive chunk failures regardless of `cur`. Probe lists **and GETs one chunk**. Failed probe sets `archiveSince = clock()`. Stickiness: healthy chunks stay on chunks (see below).
4. **COMP_AHEAD** — Deleted the 20-min ahead rule (F6). `compFrameHold` / `COMP_HOLD_MS` unchanged. Reverted `V036Test.compFrameFor` (+6 min → null).

## SHOULD FIX
5. **SAILS bytes** — Full-SAILS `doneForTarget` only when `holeExtending` or `retired`. Normal backfill stops after the first complete 0.5° cut (0.3.7.x behavior).
   - Estimate: first-cut ~1.5 MB × 9 hist ≈ **13.5 MB**; full-SAILS ~4 MB × 9 ≈ **36 MB**; **Δ ≈ 22 MB** per cold SAILS backfill (bounded by 8 MB/vol cap).
6. **pickEven** — Empty-slot retry only for `k == 0`. V035 hole-repro asserts a real `Logic.Loop.gaps` hole (> 1.5 steps); with k==0 retry the jump is ~7 min (1:55→2:02), not the old 10-min 1:55→2:05.
7. **showL2 no-blank** — `RadarMap.displayedL2Key` is the key actually shown; MainActivity header/legend/readout follow `mapShownKey` / `l2Shown`.
8. **Prefs** — `siteProd` read before `ensureCfgv` so cfgv<2 → N0B migration lives. Removed unused `Prefs.markBaseMigrated`.

## TESTS
- `V0381Test`: CompGate (no double-draw while looping, orphans, hide, off-while-looping, cold-only gate); archive N-fail fallback; probe GET + archiveSince reset; stickiness; 404 backoff log delay; play dwell; version; no COMP_AHEAD; pickEven k==0.
- `ktlxChunksReplayFillsLoop` actually replays real chunks via FakeBuckets + `Fix.require`.
- Restored: V035 hole gap assert; V0363 `keep.size == mapped.size`; V036Sim 10 s budget; V036Test.compFrameFor +6 min null.

## Why the sim got 2.5× slower (and the fix)
TDWR three-hour sim spent ~24 s/seed: ~3 s Synth setup (50 files × 360 radials × bzip2) plus ~21 s of poll/backfill re-parsing those fat volumes. NEXRAD seeds were already ~6 s. Raising the budget hid the cost; it did not fix it.

**Cause:** oversized synthetic TDWR radials (360) relative to what the gap/refetch invariants need (cut times only), compounded by the sim computing holes but **not passing `hole=` into `backfill`** (extra backfill walks with no reopen).

**Fix:** TDWR sim uses 72 radials (same cut times/els); sim passes `hole=` like RadarVm. TDWR seeds now ~0.7–0.9 s; NEXRAD unchanged ~6 s; 10 s budget restored. Assertions not weakened.

## NEXRAD stickiness (item 3) — how the sim still passes
`FAIL_TO_ARCHIVE` requires **3 consecutive** chunk-poll failures. V036SimTest’s `Flaky` injects ~2% faults with `failRun < 2` gating, so consecutive runs of 3 are rare. On success `chunkFails` resets to 0. Healthy chunks therefore stay in `mode == "chunks"`; archive bytes stay near the lag-only path. `nexradStickinessWhileHealthy` in V0381Test locks that in.

## Nits
- Backoff log prints the delay actually used (`wait`), not the doubled next value.
- Bundle README names V038Test / V0381Test.
- NOTES-0381 + CHANGELOG-0381 in the bundle.
- `Prefs.markBaseMigrated` removed.

## Disagreements / notes for Claude
- V035 gap number: restored a **real gap assertion** (`gaps().isNotEmpty()` and `> 1.5` steps). The literal `>= 9.5` min no longer holds with k==0 retry (fills 2:02 → ~7 min jump). Asserting 9.5 would force removing the k==0 retry Claude also required.
- Did not re-soak on a phone (hold was “before the soak”); CompGate unit tests + TOKC/KTLX fixture tests cover the opacity invariant.

## Deliverables
- APK: `/workspace/radar/red-dirt-radar-0.3.8.1.apk`
- Source: `/workspace/radar/red-dirt-radar-source-0.3.8.1.txt` (+ `.zip`)
