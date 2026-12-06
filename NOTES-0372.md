# 0.3.7.2 notes
Base: 0.3.7.1 (vc16). Target: 0.3.7.2 (vc17). Claude review — must-fix 1–2, cheap 3–5.

## Done
1. MUST FIX: Logic.pickLoop — long-range grid then append newest short outside spacing; shared by poll + renderLoop. REF-only filter preserved for VEL/SRV/SW. Test newestLongRangeKeptWhenShortFollows (8:40 present at 8:42).
2. MUST FIX: hideComposite → COMP_HIDDEN (0.001).
3. CHEAP: compFrameHold uses compFrameFor tolMs=COMP_HOLD_MS (not r.frame); syncComp updated.
4. CHEAP: dropped neighbor preload; compKeep = mapped with COMP_HOLD_MS; comment/test match.
5. CHEAP: shortRangeNote/Ring keyed on REF (+ TDWR long-range / NEXRAD el < 1.5°).

## Tests / deliverables
- testDebugUnitTest -Pci: 169 tests, 158 passed, 0 failed, 11 skipped.
- lintDebug: 0 errors, 17 warnings, 1 hint.
- APK: /workspace/radar/red-dirt-radar-0.3.7.2.apk (cp -n; red-dirt-radar.apk untouched).
- SHA-256: c9506d508356cdcf0e8420052b3d1fd78cd6757ecccd88d1739ade1d18e6b1c6
- Source: red-dirt-radar-source-0.3.7.2.txt (+ .zip).
- Disagreed: none. Skipped: none.
