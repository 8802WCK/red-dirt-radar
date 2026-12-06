# 0.3.7.1 notes (started $(date +'%-I:%M %p %Z' 2>/dev/null || date))
Base: 0.3.7 (vc15). Target: 0.3.7.1 (vc16). Claude hold-off review — all items.
## Done
1. BLOCKER: filter only when m==REF; VEL/SW unfiltered under LONG.
2. loopFrames() shared by renderLoop + poll (step/span/holes); sig includes tdwrScans.
3. compFrameHold bounded to COMP_HOLD_MS=10min; hideComposite always blanks; comments fixed; removed holdComposite flag.
4. compKeep: mapped + next only (not +/-1), hard cap mapped+1; test proves tighter than +/-1 on dense 90-min set.
5. LONG+REF keeps newest any-range sweep as live frame.
6. Report uses log.lines() (200) + frames/step/compValid/keep/device; rapid toggle only for ALL; Elvis removed; evening L2Live replay test.
- 10:07 PM MST release+bundle done SHA 6978e6e2… lint 0/17/1. ALL DONE.
