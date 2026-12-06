# 0.3.6.3 notes (started 8:26 PM CT)
Order: Claude pre-soak items 3,5,(6),(4 net); defer 1,2,C4-NEXRAD to Cleanup. Base = 0.3.6.2 (APK 5b79c680…).

- read code. Plan: item3 compKeep (layers only for frames L2 maps to) + preload opacity; item5 renderLoop posts frames+step+gaps together, gap/step log line; item6 skip showFrame while looping; item4 probe newest archive tile (503 when missing, verified) → relative m0. Probe test for stale step first.
- probe (deleted after): replay mimicking RadarVm UI state (l2Frames replaced on every renderLoop incl. onFile,
  loopGridStep only at poll end, computed before backfill). Desync is REAL in code, but with tonight's files the step is
  stable at 240 s, so 0 of ~900 UI updates had different marks → not the cause of William's marks. Fix anyway.
  (Fresh marks seen only early in the loop from an 18:08→18:16 hole in the fixture set, not at 18:46.)
- code done (not yet compiled): Logic (Loop.view, Loop.GapWatch, COMP_HIDDEN, compKeep, compOpacity,
  compProbeTiles, EMPTY_TILE, compNewestFallback, compLayers newestRelative), RadarMap (setComposite looping/newestRelative,
  shownId), MainActivity (compKeep → setComposite), RadarVm (compNewestRel + newestCompMissing probe; renderLoop publishes
  frames+step+gaps, loopGapsFor + gapWatch; end-of-poll uses shownStep). versionCode 14 / 0.3.6.3. V0362 version test relaxed.
  Found: loopGridStep was never reset on a site switch (TOKC 240 s step kept while KTLX clear-air 10-min frames load → marks).
- compiled; V0363Test 6/6 + V0362Test 7/7 pass. Next: check Unidata 11/03 TOKC (item 2), PLAN.md, full suite, release.
- 8:34 PM CT item 2: Unidata has no 2026/11/03/TOKC yet; 2026/11/02 235637 _V08+_V08_MDM matched byte-for-byte → that manifest row swapped. Others stay '-'.
- 8:35 PM CT PLAN.md: 0.3.6.3 section, deferred items under Cleanup, soak checks 6–8. Next: full suite.
- 8:39 PM CT full -Pci: 153 tests, 142 pass, 0 fail, 11 skip (live/probe). Release next.
- 8:41 PM CT release: SHA 7dd19fcf59a60c9e2cb344885a856564d4c58c0a5a6d64505e5f763b277c7acf, cert b273a5…0c24, vc14 0.3.6.3, lint 0 err/16 warn/1 note, 16 other APKs unchanged. Bundle next.
- 8:41 PM CT bundle done (make_0363.py/changes_0363.md), secret scan passed. ALL DONE.
