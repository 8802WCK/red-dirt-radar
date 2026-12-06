# Red Dirt Radar pre-review checklist (mandatory before any zip goes to William)
Set Nov 25, 2026 after repeated Claude/Gemini catches.
1. Every new/changed test: revert its fix, run, see RED, restore. Record in README table.
2. Tests must exercise production code/composables, never a copy of app logic.
3. No "fits" checks that can't fail (Compose bounds children); assert scroll ranges, overflow, real sizes.
4. Font-scale tests use RuntimeEnvironment.setFontScale, not LocalDensity (popups ignore it).
5. No wall-clock/sleep waits deciding pass/fail; use completion signals / test dispatchers.
6. Every assert change anywhere disclosed (diff tests vs previous release and grep for changed asserts).
7. Locale-safe formatting (Locale.US) for UI numbers.
8. TalkBack: contentDescription on icon buttons, long-press labels, selected state.
9. Shared mutable state read across threads snapshotted once per pass (@Volatile).
10. Review pack: diffs include new test files; include test-result XML/HTML with counts.
11. Gate: touched tests, ./gradlew --stop, no GradleWorkerMain, ONE full -Pci --continue testDebugUnitTest lintDebug. Disclose every first-run failure.
12. Never touch keystore. No APK until William says both reviews passed.
13. Any reviewer finding the checklist missed -> add it here.
14. Diff EVERY removed/changed assert line vs previous release (both diffs) and cross-check against README disclosure list before claiming nothing loosened.
15. Snapshot ALL render settings (clearAir, filterOn, dealias) once per pass.
16. A default-ON feature that alters what the user sees must be tested on real-data volumes for the safety-critical case (tornado/hail) before review.
17. Layout tests use worst-case real strings, never best-case.
18. Any state or UI that changes while data is loading needs a test of the sequence of states (frame order, counts, slider range, progress bars agree).
19. Copy/text changes are diffed too (diff old vs new strings).
20. Whenever a LaunchedEffect reads a state guard (like loading or resumed), verify that guard is in its LaunchedEffect keys and tested across true -> false transitions.
21. Any change to when playback starts must be tested with the loaded prefix below, at and above the play threshold, and with older frames prepended while playing (no jump, no re-park on newest, wrap dwell unchanged).
22. A loop that plays while frames are still being added must keep every pass start pinned (and its frame time based on the played window) until the fill ends; test two passes with a prepend between them, a prepend during the newest-frame dwell, and the first wrap after the load ends.
23. Anything shown before the network answers (a saved loop) must be keyed by site, product, tilt AND every render setting, versioned, written atomically with a checksum, pruned by time on read, and tested with zero network, a damaged file, another version and a product switch.
24. A change to how much of a volume is downloaded must be checked against a full parse of a real file: the same sweep decoded gate for gate, the bytes measured, and no refetch on the next poll.
25. (0.7.15) Every wait loop in a test is bounded by a deadline. A revert-proof run hung 23 min on `while (maxIn < 4) delay(1)` once the revert made the condition impossible.
26. (0.7.15) Before writing "revert proof" or "test added", confirm the file exists and the XML shows it ran (`tests="N"`). A heredoc inside a shell call that was rejected for bad arguments was never written, and a filtered gradle run then reported "No tests found".
27. (0.7.15) A contract change (e.g. CachedRange hit now returns the whole held prefix) means grepping all callers and tests of the old contract; each changed assert gets listed before/after.
28. (0.7.15 r2, Claude) A test of concurrent fetches must include a failure partway through and a fetch that blocks without being cancellable, not only `delay()`.
29. (0.7.15 r2, Claude) Phone-checklist log lines must still be on screen at the step that reads them.
30. (0.7.15 r2, Claude) Nothing new runs before the first render unless the render needs its result.
31. Any in-memory cache or buffer that unit tests bypass must be run in the heap proof.
32. A per-feed "first" or once-only flag must be reset or re-checked across a same-site `restartL2`.
33. Every "fixed" claim in a README or GATE.md must cite the diff hunk (file and hunk in the delta patch) that contains it, and the claim is checked against the patch before the zip is built; a post-gate edit is applied by a script that asserts the file changed (not only that the anchor matched).
34. A full gate covers exactly the tree it ran on: GATE.md records a SHA-256 of the source tree, and any edit after the gate (even one line) voids it and needs a new gate. Every claim, including a post-gate one, needs a test that fails when the fix is reverted. The heap proof runs with the real writer (Caches.l2Writer) and the real CachedRange.
35. (0.8.0) A revert-proof mutation that does not compile proves nothing: the revert script flags "COMPILE/RUN ERROR" (no test XML) and the mutation is redone so it compiles (0.8.0: 3 of 41 first mutations broke a smart cast).
36. (0.8.0) A real-data alert fixture must be an original `messageType: Alert` message (a Cancel or Update is correctly not alerted and makes the test meaningless); record the NWS source, sent time and area in the test.
37. (0.8.1, Claude H4 / Gemini D2) A "corrupt input" test must feed REAL corrupted bytes (e.g. flipped bytes inside a real bzip2 block of a real archive) through the real parser, not a hook that throws; a hook can prove a code path that real data never reaches.
38. (0.8.1, Claude H2 / Gemini H2) Every age, ETA, horizon or "stale" figure is computed from NOW (product/fix age taken off) and tested at age 0 and at an age larger than the event; nothing that already happened may be reported as coming.
39. (0.8.1, Claude H1) Any output that depends on where the user is (storm timer, alerts, radar choice) needs a range check against the data's source and a test with a place outside that range.
40. (0.8.1, Claude M5) A value rounded before it is sent to an outside service (NWS point = 5 decimals) is re-checked locally with the SAME rounded value; test with a point whose rounding crosses an edge.
41. (0.8.1) A repro test is written and run RED on the old tree before the fix (kept as evidence), then the fix turns it green.
42. (0.8.1, Claude H3 / Gemini) Stored text that contains relative time ("in 12 min") goes stale; store absolute times and build the words at draw time, and re-stamp when fresh data confirms the same result.
43. (0.8.1, Gemini) A once-only/pending flag cleared at the start of a pass must be restored on every exit path (plan failure, exception, cancellation); test each exit path.
44. (0.8.1) A test removed or replaced (e.g. a manifest-attribute check replaced by a behavioural one) is listed in CHANGED-ASSERTS with its replacement and why.
45. (0.8.2, Claude r2 H1) If a line is worded at draw time, something real must also DRAW it later: test the real redraw path (alarm → receiver → RemoteViews text, with the app closed), not only the wording function called with a future "now".
46. (0.8.2, Gemini r2 M1) A "fresh/stale" stamp may only move when the underlying DATA changed (new volume, new ETA), never on a write triggered by unchanged data; test the same data again after more than the stale limit.
47. (0.8.2) A Compose effect that saves or redraws is keyed on a stable signature of what changed, not on text that ticks every minute; test that tick-only changes cause no Prefs write and no redraw.
48. (0.8.2, Gemini r2 M3) Every "go away" path (places removed, no fix, widget removed, toggle off) has a test that the stored value / alarm / dot is cleared, not left as a ghost.
49. (0.8.2, Gemini r2 L2) A flag cleared before a suspending call must be restored on cancellation too: set the "restore me" marker BEFORE the first suspension point and test the CancellationException path.
50. (0.8.2, Gemini r2 L3) A README/CHANGED-ASSERTS claim about what a test does or does not assert is grepped against the test tree before it is written.
51. (0.8.2) A revert proof's mutation must make the guarded case actually fail: the negative-fromMin guard needed -20 (not -5, which truncates to index 0) to go RED.
52. (0.8.2) Compose test hosts stack siblings: wrap in Column when a test checks relative positions.
53. (0.8.3, Claude r3 H1) A special case ("new cell on the place = now") must be evaluated BEFORE the general winner is picked, not only in the "no result" branch; test it with the general case present (line + new cell on the place, line + new cell far away).
54. (0.8.3, Claude r3 M1) Every branch that computes a stored absolute time is checked for dependence on "now" (an "already here" branch returned a value that moved every minute); test the key at two different "now"s for each branch, and compare stored times at the display resolution (minute), not the millisecond.
55. (0.8.3, Gemini r3 M1b) A stamp that means "data age" is kept whenever the data (volume) is unchanged, even if the verdict derived from it changes.
56. (0.8.3, Claude r3 M2) A staleness limit is derived from the producer's cadence / the app's own trust limit (STORM_STALE_MS), asserted equal to it, and measured from the data's own time (volume), not the write time.
57. (0.8.3, Claude r3 S1) A scheduled redraw must change the visible words when it fires (a passed ETA says "was due"); a test fires the real alarm and reads the text.
58. (0.8.3, Claude r3 S4/S5) A prompt or placeholder is never marked "old", schedules no alarm, and is not stored before the thing it stands in for (the first location attempt) has resolved.
59. (0.8.3, Gemini r3 M2) Every resource a widget leaves behind (alarm, thumbnail) is removed in onDisabled and tested; a "allow one more write" flag also triggers the write when the data is already loaded.
60. (0.8.3) Where a test needs a private path, add a minimal internal seam and say so in CHANGED-ASSERTS; what the seam cannot prove (the real thumbnail file from a real loop) is stated, not implied.
