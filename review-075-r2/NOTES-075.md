- 00:24 0.7.5 START (William GO: A play-during-backfill, B Omega popup 7/14/21/30/50/75 default 14, C 15 dBZ floor + toggle, H N1-N4 + aheadWanted). No APK. No 100/200 unless already in use — dropping from CHOICES, disclose.

0.7.5 CODE (Nov 25, ~00:30 CT): A+B+C+H applied in source. versionName 0.7.5, versionCode left at 34 (disclose; APK later).
- A: playerIdle ignores loading; LaunchedEffect(playing, hasLoop) only; schedule dwellMs=0 while l2Loading != null.
- B: LoopLen.COUNTS 7/14/21/30/50/75, DEFAULT 14, saved 10→14 special, 100/200→75. Play long-press opens LoopCountMenu. Off stays a Layers chip. Speeds stay in Layers; chips use frameMsFor (N1).
- C: Prefs.showClearAir default false; L2.refFloor 15 vs 5; lut/sig include floor; Layers toggle; Legend starts at the floor.
- H: N1 labels, N2 V050 idleUntil nanoTime, N3 LitePool.bitmap shown-key reuse, N4 decodeAheadNow after destroy, Gemini aheadWanted clear above withContext.
Disclosures to carry: V060/V074/V074r2 expectations updated to the new spec (not loosened). 100/200 dropped from chips. versionCode 34.
Tests added: V075Test, V075AndroidTest (popup 448/360/320). No APK. Next: touched tests, then one full gate.

0.7.5 GATE (Nov 25 00:36:45–00:55:28 CT): ONE full -Pci --continue testDebugUnitTest lintDebug after ./gradlew --stop (no GradleWorkerMain). 18m 43s. BUILD FAILED.
592 tests, 4 failed, 11 skipped. Lint 0 errors, 6 warnings, 1 hint.
Failures: V050×2 and V060 softFailure — sig ended with /ca=0, broke endsWith(/s=...). V074AndroidTest archiveFrameDecodedOnce — N3 reuse expected 3 got 2.
AFTER GATE (no second full gate): moved /ca= before /e=/s=; updated V074 Android last assert to 2 (disclose). Those 4 tests BUILD SUCCESSFUL in 32 s alone.
Touched first-run (before gate): compile (normalize type, Btn param order); V075Test bad VEL assert; V075AndroidTest onRoot two windows. Then green.
Disclosures: vc34, 10→14, 100/200 dropped, playerIdle/V060/V074/V074r2 expects, N3 decode count. No APK. No keystore.
Zip next: /workspace/radar/red-dirt-radar-0.7.5-for-claude.zip
0.7.5 ZIP /workspace/radar/red-dirt-radar-0.7.5-for-claude.zip 18,032,009 B sha256 364aac1770c3080ce1d188d473083de041da40a56aab44e47bb11664e87fb504 (343 entries, no keystore/build/apk/collectr/fixtures data); litterbox https://litter.catbox.moe/0kr5ey.zip (72h) downloaded back: SHA MATCH. william-summary-0.7.5.md written. 0.7.5 source review DONE (gate had 4 failures, fixed after, no second full gate, no APK).

0.7.5-r2 START (William pasted review, verdict not ready). Fix blocker liteSig /ca=, should-fix prepend jump / loading text / speed-chip scroll / pause on !resumed, nits 260dp menu + /ca= only for REF + drop unused loopLoading + V075 Android tests (font 1.5, tdwr, long-press Play). No APK, vc 34. One clean full gate (a second full gate only if the first fails).

0.7.5-r2 CODE (Nov 25, ~1:10–1:21 AM CT): Folded every Gemini + Claude finding before the gate.
Blocker: liteSig includes caTag (REF only). holdScan even while playing; playerPark on !resumed; Loading k/n · playing; dwellHeading 1.5 s; speed chips scroll; hint on its own line; LoopCountMenu 48 dp / 320 dp wrap; Role.Button + "Frame count"; l2LoopLast + Prefs.loopLast + restoreFromOff; L2.floorFor at both lut sites and the legend; loopLoading deleted; TestIdle.until (nanoTime) in the listed Android/VM tests; versionCode 35.
Tests: V075r2Test (toggle detail+archive, VEL no rerender, prepend without tick, playerPark); V075Test floorFor / dwellMsFor / Off restore / loading label / vc 35; V074Test vc >= 34; V075AndroidTest positionOnScreen, real 360/320 Config, font 1.3/2.0, long-press + short-tap, speedChip1 150, hint, persist last count.
First-run (before official gate): 70 tests, 1 fail (speedChip1 Text key on chip) — fixed with textOf, class rerun passed.
No APK. No D/E/F/G. Keystore not touched.

0.7.5-r2 GATE (Nov 25 1:21–1:38 AM CT): ONE full -Pci --continue testDebugUnitTest lintDebug after ./gradlew --stop (no GradleWorkerMain) on the FINAL source. 16m 45s. BUILD SUCCESSFUL.
611 tests, 0 failed, 11 skipped. Lint 0 errors, 6 warnings, 1 hint.
No second full gate. No assert loosened (0.7.5 VEL same-call weakening replaced with floorFor tests).
Zip: /workspace/radar/red-dirt-radar-0.7.5-r2-for-claude.zip 18,081,760 B sha256 eedf901b9691b0198843f5308d531287de81d8042c99356a7f2ac57b772c99bb (349 entries, no keystore/build/apk/collectr; fixtures-vendored kept as in 0.7.5 so reviewers can run tests); litterbox https://litter.catbox.moe/4r22i2.zip (72h) downloaded back: SHA MATCH. william-summary-0.7.5-r2.md written. 0.7.5-r2 source review DONE (official gate clean, no APK).
