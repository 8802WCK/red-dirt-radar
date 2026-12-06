# 0.3.7 notes (started 9:05 PM MT / 10:05 PM CT Nov 8 2026)
Base: 0.3.6.3 (vc14). Target: 0.3.7 (vc15).
Video evidence: Nov 2 ~8:42 PM CT, TOKC REF 0.5°, 10-frame 8:07–8:42/43, red marks on 2/4/6/8, composite blank on some frames, header stuck on 1/10 8:07 while slider moved.
Clock on box is America/Denver; app times stay CT.
## Findings (10:20 PM CT Nov 8 / 9:20 PM MT)
- Unidata now has 2026/11/03 TOKC; downloaded 11 volumes for 8:07–8:43 PM CT window into fixtures/l2/v037/tgftp.
- Each volume: #1 = 417 km surveillance, then #6/#10/#14/#18/#22 = 89 km Doppler (~1 min). Volumes ~6 min apart.
- Full-data pickEven (n=10, step 240s) at 8:42: NO gaps. L2Live replay through the evening: marks always [].
- Alternating marks not reproducible with complete files. Likely (a) transient holes while loop still loading
  (progressive fill leaves every-other grid slot empty → red marks), and/or (b) William was on 0.3.6.2 with
  rollover/hole bugs. Fix: suppress gap marks while l2Loading != null; default TDWR to long-range-only.
- Composite flash after 0.3.6.3: compKeep only mapped frames; switching to a not-yet-loaded layer (or hideComposite)
  blanks the background under short-range 89 km frames → hard flash. Fix: hold last composite; preload ±1 neighbor.
- Header stuck: indexOf(l2Shown) + pausedScan only in LaunchedEffect. Fix: use l2Idx directly; set pausedScan in slider callback.
- 9:18 PM MST code: items 1–4 + D2 share + dwell 2s; V037Test 4/4. Next: fixtures + full suite + release.
- 9:33 PM MST full suite 157/0 fail/11 skip. Release build.
- 9:35 PM MST release+bundle done. SHA d8297e5e… lint 0 err/17 warn/1 note.
