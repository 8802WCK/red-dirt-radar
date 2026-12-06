# 0.3.8 notes
Base: 0.3.7.2 (vc17). Target: 0.3.8 (vc19). Batched cleanup + 13 fixes from patched 0.3.7.3.

## Note on sources
The attachment md for the 0.3.7.3 Java patch notes was not on disk at the given path; the helper Java zip was also absent. Implemented from William’s brief of the 13 items + memory that none of it was in Kotlin yet. pickLoop from 0.3.7.2 kept.

## A) Ported fixes
1. Composite readiness gate (RadarMap): previous layer stays at full opacity ≤ COMP_READY_MS (3 s); drawn layers deferred from removal.
2. compKeep: null compValid keeps last-30-min layers (no wipe).
3. compFrameFor: scan ≤20 min ahead of compValid → minute 0.
4. restartComp: never assign null over a good compValid.
5. Play/pause follow scan time; play dwells on current frame first.
6. pickEven empty-slot retry at lastPicked − step (inside Loop.view → pickLoop).
7. Legend + header product from shown frame.
8. (dwell — see 5)
9. showL2 no-ops when key not on GPU yet.
10. onL2Uploaded re-checks prod/loopN; uploadJob cancelled in restartL2.
11. Archive fallback only when cur==null; ARCHIVE_PROBE_MS (5 min) returns to chunks.
12. Hist.doneForTarget uses targetDone whenever vcpEl is set.
13. Backfill 404: mark done only if bytes held; else backoff 60s×2 ≤10 min; adopt listed archive URL. NEXRAD hole reopen.

## B) Cleanup
- Prefs.kt: shared prefs + migrations (basemap, cfgv, track mode).
- Logic.alertLive delegates to Alerts.live for NWS properties.
- NEXRAD hole reopen (parity with tgftp).

## Tests
178 tests, 0 failed, 11 skipped. Lint 0 errors.

## Deliverables
- APK: /workspace/radar/red-dirt-radar-0.3.8.apk
- SHA-256: 8b86e85557f984403866186f2a544a76fe4ec4b59342913cbced41bb1c0a8748
- Source: /workspace/radar/red-dirt-radar-source-0.3.8.txt (+ .zip)
- Changelog: native/CHANGELOG-038.md
- Checklist: native/REVIEW-CHECKLIST.md (all items checked for this build)

## Disagreed / skipped
- Attachment `98ce0fee…md` was not on disk; Java helper zip absent — implemented from the task brief.
- Archive fallback kept as “only when cur == null” (plus 5-min probe). Broadening mid-poll 404→archive reintroduced V036Sim archive-stickiness failures; the probe is the stickiness fix.
