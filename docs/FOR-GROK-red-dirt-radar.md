# INSTRUCTIONS FOR GROK BOT: READ THIS FIRST

You are finishing a document called "Red Dirt Radar: Audit & Build Plan". It was already published as a page. Below these instructions is a cleaned-up copy of that page. The cleanup is done. Your job is the short list of tasks in this section.

## What you are working with

- **The document** is below the line marked `=== DOCUMENT STARTS HERE ===`. The findings, numbers and plan in it come from the original author. Do not change them.
- **William** is the person who approves the plan and makes the decisions. **Weather** is the bot that writes the app code. **Claude** reviews Weather's code. You are not any of them.
- **The app** is an Android weather radar app, currently version 0.4.3. You cannot see its source code unless William gives it to you.

## Tags in the document

- `[ADDED]` means a person added this text during cleanup. It was not in the original page.
- `[VERIFY]` means nobody has checked this claim yet.
- `[ADDED, recommendation]` means it is a suggestion that William has not decided on.

## Rules

1. **Do not change any number, date, file name, line number or test result** in the document unless a task below tells you to.
2. **Do not invent facts about the code.** If you cannot see the source, say "could not check". A wrong answer is worse than no answer.
3. **Do not make decisions that belong to William.** Decisions D1 to D6 are his. Present them, do not answer them.
4. **Do not build an APK, write app code, or run anything on the phone.** This job is documents only.
5. **Keep every `[ADDED]` and `[VERIFY]` tag** until the task that resolves it says to remove it.
6. **Keep the structure:** the section order, the checklist IDs (P0-1, G-3, W-5 and so on), the decision IDs (D1 to D6), and the two tables.
7. Write in plain English. Short sentences. No filler.

## Tasks

Do them in this order. For each task, the "Done when" line tells you what finished looks like.

### T1. Check the six `[VERIFY]` items

The list is at the end of the document under "Items marked [VERIFY]". You can only do this if William gives you the 0.4.3 source zip.

- **If you have the source:** for each of the six items, write one line: `CONFIRMED`, `WRONG: <the correct fact>`, or `COULD NOT CHECK: <why>`. Then update the document text to match, and remove that item's `[VERIFY]` tag only if it is `CONFIRMED` or corrected.
- **If you do not have the source:** do not guess. Write "No source provided. All six items remain open." and move on.

**Done when:** each of the six items has one status line, or you stated that no source was provided.

### T2. Fix the first chart

In the section "What Claude caught, by type", the original page has a bar chart whose bar lengths do not match its labels. Rebuild it so each bar's length equals its own percentage. Use these values:

| Category | Label | Bar length |
|----------|-------|-----------:|
| Loop and composite | 20 of 35 | 57% |
| Alerts | 14 of 18 | 78% |
| Test honesty | 4 of 4 | 100% |
| Data feed | 2 of 4 | 50% |
| Science | 1 of 4 | 25% |
| Performance | 0 of 1 | 0% |

**Done when:** the chart has six bars, and each bar length matches the percentage above.

### T3. Put the open decisions in front of William

Write a short message to William (under 150 words) that lists only decisions D1 to D6 from the table "Decisions for William". For each one, give the question and the recommendation if the document has one. Do not answer for him.

**Done when:** the message exists and lists D1 to D6, nothing else.

### T4. Draft owners for the four uncovered items

The section "Gaps: should-fix items no milestone covers" lists four items that no milestone currently fixes. The document suggests an owner for each. Turn that into a short table with three columns: item, suggested milestone, status. Set every status to `Proposed, needs William's OK`. Do not mark any of them as decided.

**Done when:** the table has four rows, all with status `Proposed, needs William's OK`.

### T5. Work out what splitting Phase 0 would do (do not decide it)

Decision D6 asks whether to split Phase 0 into 0.4.4 and 0.4.5. Write a half-page note for William with:
- What goes in each half (copy it from D6, do not invent new scope).
- What it does to the build path (one extra gate cycle, per the document).
- What it does to the usage estimate. The document's Phase 0 estimate is 5 to 8 points, and one extra build plus gate costs about 2 points per build (from "about 8 points for four builds"). Show the arithmetic and label the result `Estimate, not measured`.

**Done when:** the note exists, the arithmetic is shown, and it ends with "William decides."

### T6. Republish the page

Rebuild the page from the document below. Keep:
- The title "Red Dirt Radar: Audit & Build Plan".
- The "On this page" table of contents.
- Every section, in the same order.
- The build-path diagram (boxes: 0.4.3, Phase 0, 0.5, 0.6, 0.7, with the arrows and labels as drawn in the text version).
- The four milestone tabs (Phase 0, 0.5 GPU, 0.6 Windy, 0.7 3D).
- The fixed chart from T2.
- Checklists as checkboxes.
- The "Download PDF" and "Share" buttons.

Keep the page private to William until he has read the new version.

**Done when:** the page loads, the table of contents links work, all four milestone tabs open, and the charts and diagram show.

### T7. Report back

Send William a report in exactly this format:

```
T1: done | blocked (reason)
T2: done | blocked (reason)
T3: done | blocked (reason)
T4: done | blocked (reason)
T5: done | blocked (reason)
T6: done | blocked (reason)   Link: <page link>
Still open: <anything you could not finish, one line each>
```

Do not add commentary beyond that. If a task is blocked, say why in one short sentence.

**Done when:** the report is sent in that format.

=== DOCUMENT STARTS HERE ===

# Red Dirt Radar: Audit & Build Plan

What the 0.4.3 code really looks like, how Weather's recent work grades out, how to cut the Claude bill, and a gated path to the Windy layers and 3D that doesn't risk stability.

Audit done Nov 12, 2026, on the box copy of 0.4.3 (versionCode 24). No code was changed and no APK was built.

---

## Bottom line

**The app is solid enough to build on, but the tests oversell it.**

0.4.3 runs, and every one of its tests passes. But the test Weather cites in every build as "all four TOKC views passed" only counts frames. It never draws velocity, SRV or spectrum width, or checks the values. Fix that, plus four other blockers, in one foundations build before the GPU, Windy and 3D work.

- Fastest safe order: Phase 0 foundations, then 0.5 GPU + Smooth, then 0.6 Windy layers, then 0.7 storm cut + 3D.
- Each milestone gets one build plus at most one fix-build, and Claude makes a single confirmation pass on a small review pack.
- No APK is built until Claude has checked the source and William has said go.

---

## Test run (verified Nov 12, 2026)

| Tests run | Passed | Failed | Skipped |
|---:|---:|---:|---:|
| 245 | 234 | 0 | 11 (8 need live internet, 3 are optional probes) |

Run on the box with `./gradlew testDebugUnitTest -Pci` on a scratch copy of the code: unit tests only, no APK. It took 8 minutes 36 seconds. These numbers match what Weather reported for 0.4.3. The source zip `red-dirt-radar-source-0.4.3.zip` matches the `/workspace/radar/native` folder exactly, file for file. The only files missing from the zip are older notes and the `tools` folder.

Lint was not re-run. The warning counts in this document are Weather's own reported numbers.

---

## Audit findings

### Top 5 blockers (fix in Phase 0)

| # | Finding | Where | Why it matters |
|---|---------|-------|----------------|
| BLK-1 | The "all TOKC views" test only counts frames. VEL and SW are checked in Long-range mode only, and SRV is never drawn: the test just asserts SRV uses the VEL moment. No pixel or value checks. | `V038Test.kt:100–104` | Every build note says all four views passed. That claim is stronger than the test. It's William's explicit rule. |
| BLK-2 | The spike filter erases raw radar data in place, with no way to turn it off. On velocity it runs after dealiasing, so a spike can still throw off the dealias. | `Level2.kt:20, 669–689`; `RadarVm.kt:232` | The tap readout, and later the cross-section and 3D, would show erased data as if it were real. The near-range cutoff (`Level2.kt:671, 719`) is a likely cause of the stub northwest of OKC (unverified). |
| BLK-3 | The GPU plan assumes a MapLibre custom layer. In MapLibre Android 13.7.1, `CustomLayer` only accepts a native pointer, which means C++ through the NDK, and no NDK is installed on the box. | `app/build.gradle`; MapLibre `CustomLayer(String, long)`, checked with `javap` | 0.5 can't start until a feasibility test picks the drawing path. Otherwise it will stall halfway. |
| BLK-4 | Storm mode can crash or start late. `startForeground` isn't guarded inside the service, the first poll waits a full interval, and the tornado sound uses the notification sound type, so Do Not Disturb relies on a manual setting. | `AlertBg.kt:307–308, 311, 67` | Life-safety path. Android 14+ restrictions on starting background services aren't tested on a phone (unverified). |
| BLK-5 | Each frame is drawn as 9 full-color bitmaps, about 80 MB at once by the code's own comment, and redrawn whenever the map is recreated. Memory has never been measured on the phone. | `RadarVm.kt:240`; `MainActivity.kt:290` | Adding forecast layers and particles on top of this risks running out of memory. Phase 0 needs a measured baseline. |

**[ADDED] BLK-3a, prerequisite for BLK-3:** the GPU feasibility test in Phase 0 can only test the native `CustomLayer` path if the NDK and a C++ toolchain are on the box. Either install the NDK on the box before Phase 0, or run the native-path test on William's own machine. If neither is possible, the test can only evaluate the Kotlin GL overlay, and the "choose between two paths" step becomes a default rather than a decision.

### Should-fix

| Finding | Where | Covered by |
|---------|-------|------------|
| The real-storm spike test reads a file by absolute path and skips itself if the file is missing, so it silently skips on any other machine, including Claude's. The file isn't in the fixtures manifest. **[VERIFY]** this against the "missing data fails under `-Pci`" claim in "What's in good shape" below. One of the two statements needs correcting. | `V043Test.kt:310–312` | Phase 0 (P0-3) |
| Tests switch a global spike-filter flag on and off, which is fragile if tests ever run in parallel. | `Level2.kt:669`; `V043Test.kt:284, 313, 411`; `ReviewFindingsTest.kt:42` | Phase 0 (mask redesign, BLK-2) |
| Some tests check the source code's text instead of what the code does (the "T1" item the plan said to remove). | `V0363Test.kt:78–89`; `V034Test.kt:25` | Phase 0 (P0-7) |
| Timers run every 250 ms and every 15 s for as long as the screen is up, even when nothing is looping. That's a battery cost. | `MainActivity.kt:347–351` | **Not covered** |
| MainActivity is one 665-line, 56 KB screen that also runs the map. The GPU, forecast and 3D work all plug in here. | `MainActivity.kt` | Phase 0 (MapController split) |
| Shared drawing buffers on tile objects are safe only because one lock serializes rendering. Parallel GPU or 3D work would break that. | `Level2.kt:624` | **Not covered** (affects 0.5) |
| Lint warnings grew from 17 (0.3.7.2) to 33 (0.4.3), per Weather's own reports. | `NOTES-0372.md`; `source-0.4.3.txt` | Phase 0 (P0-7) |
| Dead code, including the old TDWR scan filter, the kind that once wiped all TOKC VEL/SRV/SW frames. | `Logic.kt:226`; `RadarMap.kt:278, 291`; `Level2.kt:659` | **Not covered** |
| The tornado alarm sound type can only change through a new notification channel ID. This needs William's decision. | `AlertBg.kt:64–72` | Decision D3, then Phase 0 |

### Nice-to-have

- Release builds aren't shrunk (`minifyEnabled false`, `app/build.gradle:9`). The APK is 24.6 MB. **Not covered.**
- The storm-mode notification uses a stock Android info icon (`AlertBg.kt`).
- Loop crossfade defaults off, even though William asked for smooth. Turn it on by default in Phase 0.
- Compiler warnings in the tests (unneeded `!!` and `?:`) in `V034Test` and `V0371Test`.

### Gaps: should-fix items no milestone covers

1. **Timers (`MainActivity.kt:347–351`).** Natural home is Phase 0, alongside the MapController split, since the timers live in the same class.
2. **Shared drawing-buffer lock (`Level2.kt:624`).** Natural home is 0.5. The GPU path replaces the 9-bitmap draw, so decide there whether the lock is removed or stays as a CPU-fallback-only guard.
3. **Dead code (`Logic.kt`, `RadarMap.kt`, `Level2.kt:659`).** Natural home is Phase 0. Removing the old TDWR filter reduces the chance of the wipe bug coming back.
4. **Release shrinking.** Natural home is a later cleanup or the last milestone. Turning it on can break reflection-based code, so it needs a full test run of its own.

These are my suggestions. Grok Bot or William should confirm the owner for each.

### What's in good shape

- Network calls are tied to coroutines and can be cancelled (`Data.kt`). Radar polling pauses in the background (`RadarVm.kt:44, 348`).
- Real NOAA test data with checksums (931-line manifest); missing data fails under `-Pci` instead of skipping quietly. **[VERIFY]** against the `V043Test` finding above.
- An alert poll can't run twice at once, and a failed poll never cancels a live warning (`AlertBg.kt:198–205`).
- The keystore isn't in the source; `app/build.gradle` reads it from outside the tree.

---

## Grading Weather's work

**Overall grade: C+.** The code works and the notes are honest about what wasn't tested on a phone. But Claude keeps catching bugs that Weather's own tests should have caught, and its headline test claim is stronger than the test.

**Did well**
- Prove-both testing: the new tests failed on the old code and passed on the fix (prove-043 logs).
- Restored all four loosened assertions in 0.3.8.1 and actually fixed the 2.5x slowdown instead of raising the time limit.
- Clear notes with tested and not-tested lists.
- A source zip that matches the code exactly.
- Took back a wrong first read of William's "No bueno" video after checking frame by frame.

**Cut corners**
- Loosened 4 assertions in 0.3.8.
- Reports "all four TOKC views passed" from a test that only counts frames.
- 0.4.0 shipped with 4 alert blockers. Its own fixes then added new alert bugs: 0.4.1's re-ring after an upgrade, and 0.4.2's year key read from the update's dummy begin time (`.2000`).
- The hidden-layer rule from 0.3.6.2 came back as a bug in 0.3.7.1.
- Lint warnings nearly doubled (17 to 33).

**Build rule**
Four builds in one evening (0.4.0 to 0.4.3). In fairness, 0.4.1 and 0.4.2 each followed a separate Claude review round, and 0.4.3 was William's own order ("Fix it now in its own build"). The real problem is that Claude reviewed every build instead of only milestones, and each fix-build added a new bug.

---

## Cutting the Claude cost

Counted from `PLAN.md`, the NOTES files, `REVIEW-CHECKLIST.md` and Weather's chat, from 0.3.0 through 0.4.3. The counts are approximate, because some reviews were written as specs rather than lists of bugs. Which ones Weather "should have caught" is the author's judgment.

### What Claude caught, by type

| Type | Caught | Weather should have | Examples |
|------|-------:|--------------------:|----------|
| Loop, frames and composite sync | 35 | 20 | Long-range filter wiped all TOKC VEL/SRV/SW frames (0.3.7); hidden layer set to opacity 0 again (0.3.7.1); composite double-draw while looping (0.3.8) |
| Alerts and notifications | 18 | 14 | Two offices with the same warning number (0.4.0); re-ring after an upgrade (0.4.1); year taken from the dummy begin time (0.4.2) |
| Test honesty | 4 | 4 | Three loosened assertions and a raised time limit (0.3.8) |
| Data feed and downloads | 4 | 2 | Chunks-to-archive fallback, SAILS download size, Prefs migration order |
| Radar science and geometry | 4 | 1 | Bunkers storm motion, geodesic beam geometry, azimuth indexing |
| Performance | 1 | 0 | Per-tile geometry cache (0.3.2) |
| **Total, over about 11 review rounds** | **66** | **41** | About 6 in 10 were catchable by Weather's own testing |

Chart (share of each category Weather should have caught):

| Category | Weather should have / Claude caught |
|----------|-------------------------------------|
| Loop and composite | 20 of 35 |
| Alerts | 14 of 18 |
| Test honesty | 4 of 4 |
| Data feed | 2 of 4 |
| Science | 1 of 4 |
| Performance **[ADDED, missing from the original chart]** | 0 of 1 |

**Chart fix for Grok Bot:** in the original, the bar lengths are scaled to the "should have" count (20 is full width), while the labels read "x of y", which suggests a percentage. Pick one. Recommended: scale each bar to its own percentage (57%, 78%, 100%, 50%, 25%, 0%) so the bar matches the label.

**The pattern:** most catches come from Weather not testing the case it just changed (other TOKC views, real NWS update messages), or from breaking a rule it had already learned. Neither of those needs Claude.

### Self-check gate (Weather fills this out before anything goes to Claude)

Weather fills out `SELFCHECK-x.y.md` and puts it in the source zip. If any box is unchecked or unexplained, the source doesn't go to Claude.

- [ ] **SC-1** (required) Every past Claude catch is a named test or check. `REVIEW-CHECKLIST.md`'s "must not regress" list maps item by item to a test name, with the test output attached.
- [ ] **SC-2** (required) Full `-Pci` run: 0 failures, skips listed by name; any new skip explained.
- [ ] **SC-3** (required) Diff of every changed test file attached; no assertion, tolerance or time limit loosened; any changed expectation justified in one line.
- [ ] **SC-4** (required) Prove-both: each new test failed on the old code and passes on the new code (logs attached).
- [ ] **SC-5** (required) TOKC REF, VEL, SRV, SW in Long-range AND All: real render checks (pixels and values), plus KTLX including SAILS.
- [ ] **SC-6** (if alerts touched) Alert changes tested with real NWS messages, including CON/EXT updates with the `000000T0000Z` begin time, cancels and upgrades.
- [ ] **SC-7** (required) Lint errors 0; warnings no higher than the last approved build. (Phase 0 sets a tighter target of 17 or fewer, see P0-7.)
- [ ] **SC-8** (required) Tested / not-tested list, split into box-tested, phone-only and untested.
- [ ] **SC-9** (required) Weather's own review of its own diff, done like Claude would: "what did I change that I didn't test?"
- [ ] **SC-10** (required) Usage spent so far on this milestone, noted.

Status as of Nov 12, 2026: this gate has not been run yet. Every item applies starting with Phase 0.

### Review pack for Claude

Built on Weather's `REVIEW-CHECKLIST.md`. William can hand this list to Claude along with the zip. Claude gets **one confirmation pass**, not a notes-only review (the 0.4.1 notes-only review raised 7 design checks, and the code showed none of them was a bug).

**Contents**
- [ ] **RP-1** `diff.patch` against the last approved zip, plus the full source zip for reference only (no build outputs, no keystore).
- [ ] **RP-2** `RISK.md`: the 3 to 5 riskiest changes, the exact files and lines, and what would go wrong if each one is wrong.
- [ ] **RP-3** `SELFCHECK-x.y.md`, complete (SC-1 to SC-10), with test summary, skip list, prove-both logs, and render images for each TOKC view.

**Must-not-regress spot checks**
- [ ] **RP-4** Long-range filter applies to REF only; `pickLoop` is shared; `COMP_HIDDEN` is never opacity 0; one composite at full opacity while looping; no partial sweeps drawn; header and legend follow the shown key.
- [ ] **RP-5** Alerts (if touched): office+year VTEC key taken from the END time; upgrades ring once; follow-ups silent; a failed poll never cancels; real CON/EXT fixtures.
- [ ] **RP-6** Spike filter: mask only, raw data intact, runs before dealias, off switch works.
- [ ] **RP-7** Network: zero calls when Forecast is off; request budget respected (0.6+).
- [ ] **RP-8** GPU/3D (0.5+): context loss handled; CPU fallback works; memory flat over time.
- [ ] **RP-9** Tested / not-tested list is honest; phone-only items named.

**What to ask Claude for:** confirm, or list must-fixes only; park nice-to-haves.

**If there's a must-fix:** one fix-build. Claude sees only the fix diff. Minor items get parked for the next milestone.

### Estimated savings

**Estimate, not measured.** The 0.4 milestone took 4 Claude passes (the 0.4.0 APK, 0.4.1 notes, 0.4.1 code, 0.4.2 code) and 3 extra builds. Under this gate it should take 1 pass on a smaller pack, plus at most 1 short fix-diff check. That's roughly 60 to 75% less Claude spend per milestone. On Weather's side, skipping two fix-builds saves about 3 to 5 points of the weekly limit per milestone. That figure comes from about 8 points spent on the four 0.4.x builds on Nov 11.

---

## The build path

```
0.4.3 on the phone
   |
   v
Phase 0 (0.4.4): Stabilize + foundations
   Blockers, real tests, GPU test, data groundwork
   |
   v
0.5: GPU radar + Smooth          <- the new drawing path
   |                  \
   | required          \ required (0.7 uses the GPU path + volume model)
   v                    \
0.6: Windy layers         \
   Uses GPU path + GRIB2   \
   reader                   \
   |  William's order        \
   v                          v
0.7: Cut + 3D
   Uses GPU path + volume model
```

**Default order:** Phase 0, then 0.5, then 0.6, then 0.7.
**Alternative (William's call, Decision D4):** Phase 0, then 0.5, then 0.7, then 0.6. This works because 0.7 needs no new data feed. Both orders need 0.5 first.

Why this is fastest without risking stability: the slow, risky parts of the Windy and 3D work are the data reader, the volume model and the drawing path, not the screens. Phase 0 builds and tests those without changing what William sees, so 0.6 and 0.7 become mostly screen work.

---

## Ground rules for every milestone

Applies to Phase 0, 0.5, 0.6 and 0.7. Stated once here instead of under each milestone.

- Test checklist status as of Nov 12, 2026: nothing run yet.
- Free public data only (NOAA, NWS, IEM, AWS Open Data).
- The design is original, tuned for the Pixel 11 XL Pro, and the compact controls never cover the radar.
- Each milestone: one build, at most one fix-build, then the gate below.

---

## Each milestone

### Phase 0 (0.4.4): Stabilize + foundations

**What William sees.** Almost nothing new on screen, on purpose. The leftover streak northwest of OKC is gone, the loop fades smoothly by default, and there's a short setup card so tornado alerts can get through battery saving and Do Not Disturb. Behind the scenes, this builds the base the GPU radar, the Windy layers and 3D all stand on.

**Technical scope.**
- Fix all five blockers.
- Turn the spike filter into a non-destructive mask that runs before dealiasing, with a hidden Advanced switch to turn it off, and fix the near-range stub.
- Harden storm mode: catch `startForeground` failures, poll right away, and let William decide on the alarm-sound channel.
- Replace the count-only TOKC test with real REF, VEL, SRV and SW render checks in both scan modes.
- Pull the map logic out of MainActivity into a MapController, with no change in behavior.
- Add a `RadarRenderer` interface so the current CPU drawing stays as a fallback.
- Run a GPU feasibility test on the Pixel to choose between a native MapLibre `CustomLayer` (needs the NDK and C++) and a Kotlin GL overlay. The test code stays out of the shipped build. **[ADDED]** This needs BLK-3a (NDK on the box) first.
- Keep every tilt of the current volume in memory under a memory budget, for 0.7.
- Build a GRIB2 reader and a `.idx` byte-range fetcher, plus a network budget module (zero calls when off), and unit-test them only, with no UI yet.
- Add memory, GPU texture, render-time and MB-per-hour lines to the diagnostic report.

**Risks.**
- Scope creep: groundwork can balloon, so the GRIB2 reader and the volume model ship as tested code with no UI.
- Splitting MainActivity can quietly change behavior, so every "must not regress" check from `REVIEW-CHECKLIST.md` has to pass again.
- The GPU feasibility test may show the CustomLayer path needs a native C++ module. That adds build complexity, so the choice gets written down before 0.5 starts.
- **[ADDED]** This milestone has the most scope of the four and the smallest estimate relative to it. See Decision D6.

**Usage estimate.** 5 to 8 points of the weekly limit.

**Test checklist**
- [ ] **P0-1** TOKC REF, VEL, SRV, SW in Long-range AND All: frame counts, plus rendered pixels non-empty and in the right color range, for every view.
- [ ] **P0-2** VEL after dealias stays inside ±2× Nyquist; SRV equals VEL minus storm motion at sampled gates.
- [ ] **P0-3** Spike filter: the Nov 11 9:11 PM TOKC file is moved into `fixtures-manifest.tsv`; the spoke and the near-range stub are removed; the raw moment data is unchanged (mask only); the KTLX replay is unchanged.
- [ ] **P0-4** Tap readout reads the raw value and says "filtered" where the mask applies.
- [ ] **P0-5** StormService: start failure is recorded and doesn't crash; the first poll runs within 5 s; a unit test checks the alarm channel ID.
- [ ] **P0-6** All 245 existing tests pass with `-Pci` and the same 11 live/probe skips; no assert loosened (diff of test files reviewed).
- [ ] **P0-7** Source-grep tests replaced by behavior tests; lint warnings back to 17 or fewer.
- [ ] **P0-8** GRIB2 reader matches `wgrib2` values on 3 HRRR fields and 2 GFS fields (box-only check).
- [ ] **P0-9** Network budget: zero requests when Forecast is off (unit test with a counting fake client).
- [ ] **P0-10** On the phone: 30-minute loop soak, then the heap/GPU/MB-per-hour lines from the diagnostic report.
- [ ] **P0-11 [ADDED]** The GPU feasibility result (chosen path, and why) is written into the build notes before 0.5 starts.

### 0.5: GPU radar + Smooth

**What William sees.** The radar looks the same, then better. Products and tilts swap instantly, long loops stay steady, and the phone runs cooler. A Smooth switch blends between radar gates so storms look less blocky, without inventing anything that isn't in the data.

**Technical scope.** Upload each sweep as a polar gate texture (8- or 16-bit per moment) plus a color-table texture, and color it in a fragment shader through the path picked in Phase 0. Smooth is bilinear blending in range and azimuth inside the shader, with no blending across empty or range-folded gates. The 9 bitmaps per frame (about 80 MB) go away. The CPU renderer stays behind `RadarRenderer` as a fallback, with an automatic switch if the GL setup fails. Header, legend and tap readout keep reading from the same key the GPU is drawing.

**Risks.**
- Gaps or seams between gates at the azimuth wrap, and wrong colors from texture filtering on the color table, which must stay nearest-neighbor.
- GL context loss when the phone rotates or the app goes to the background.
- Smooth blending across a velocity couplet could soften real rotation, so Smooth must never blend VEL across a dealias boundary.
- Native code (if CustomLayer is chosen) can crash the whole app, not just the radar.

**Usage estimate.** 6 to 9 points.

**Test checklist**
- [ ] **G-1** Pixel-diff the GPU output against the CPU renderer for TOKC REF/VEL/SRV/SW and KTLX (incl. SAILS) with Smooth off: at least 99% of pixels the same color bin.
- [ ] **G-2** Smooth on: no new echo outside the raw echo footprint (mask test), couplet max/min speed within 5 kt of raw.
- [ ] **G-3** Loop play and wrap; scrub equals play; exactly one radar frame visible.
- [ ] **G-4** Rotate, background and foreground 20 times: no crash, no blank map (device).
- [ ] **G-5** GPU memory and heap flat at 0, 30 and 60 minutes of looping (diagnostic report lines).
- [ ] **G-6** MB per hour no worse than 0.4.4; battery drain over a 30-minute loop measured on the Pixel.
- [ ] **G-7** CPU fallback forced on: app still works.
- [ ] **G-8 [ADDED]** Decide the fate of the tile-buffer lock (`Level2.kt:624`): removed, or kept for the CPU fallback only. Record the decision.

### 0.6: Windy-style forecast layers

**What William sees.** One Forecast chip. Turn it on and a slim time slider appears. Pick one layer at a time: moving wind, temperature, dew point, CAPE, shear or helicity, gusts, or forecast rain. Each one is dimmed so the radar stays on top. Forecast off means nothing is downloaded at all.

**Technical scope.** The phone downloads only the slices it needs: byte ranges from the HRRR `.idx` files on NOAA's AWS Open Data, with RRFS as the newer short-range model and GFS beyond HRRR's range. That means a few fields, a regional box, and the next hours. The Phase 0 GRIB2 reader decodes them and reprojects HRRR's Lambert grid. Wind particles run on the GPU and fade under strong radar echo. Each scalar layer is a dimmed color texture. The time slider shows Central Time. A strict request budget and the off switch live in the network module. Rule from William: any layer that clutters the radar gets dropped.

**Risks.**
- File size and cellular data, and battery drain from the particles.
- A model run that arrives late or missing.
- Forecast rain being mistaken for live radar, so it is always labeled "Forecast".
- Clutter on a small screen.
- Open-Meteo's own HRRR feed may go away (per the existing roadmap; not re-checked), so the plan doesn't depend on it.

**Usage estimate.** 8 to 12 points.

**Test checklist**
- [ ] **W-1** Zero network calls with Forecast off (counting client + device data usage screen).
- [ ] **W-2** Each layer on/off with TOKC and KTLX radar still readable (screenshot review against the "never bury the radar" rule).
- [ ] **W-3** HRRR then GFS handoff at the end of HRRR's range; slider times in CT.
- [ ] **W-4** Late or missing model run: falls back to the previous run with a label, no crash.
- [ ] **W-5** Cellular MB for a one-hour session within the stated budget. **[VERIFY]** the budget number is stated somewhere. The page refers to "the stated budget" but never gives one.
- [ ] **W-6** Airplane mode: clear message, radar unaffected.
- [ ] **W-7** Particles: 60-minute session, GPU memory flat, frame rate steady on the Pixel.

### 0.7: Storm views (cross-section + 3D)

**What William sees.** Draw a line across a storm to get a side view, with height up the side and distance along the bottom. Then tilt into a 3D orbit of that same storm, at the same loop time. TOKC stays honest: it never paints data past what that radar really measured.

**Technical scope.** The cut samples every tilt in the current volume using 4/3-earth beam height (that code already exists) from the volume model built in Phase 0. Sampling uses the raw data plus the filter mask, never blanked data. The 3D view builds a regional grid, draws reflectivity isosurfaces (30/50/60 dBZ) and velocity colors in its own GL view, with orbit and tilt. Rotation and couplets show only when they pass quality checks (lessons from the El Reno study). Cuts are saved with their scan time.

**Risks.**
- Misleading slices: ignoring beam height, gaps between tilts, or TOKC's 89 km Doppler range.
- 3D that looks pretty but hides a dealias error, or shows a false rotation.
- Heat and battery during a long orbit.
- Memory from keeping every tilt.

**Usage estimate.** 8 to 12 points.

**Test checklist**
- [ ] **S-1** KTLX multi-tilt (incl. SAILS) and TOKC Long/All: line across a known cell matches tilt values at sampled points.
- [ ] **S-2** Nothing drawn past the TOKC short-range ring or above the top tilt; blank between tilts is shown as blank.
- [ ] **S-3** El Reno 2013 case: the debris signature and hook appear where the NWS track says; the known dealias artifact is flagged, not drawn as rotation.
- [ ] **S-4** Slice follows the loop frame; back gesture returns to 2D on the same frame.
- [ ] **S-5** 30+ second orbit smooth; heap/GPU flat after 10 enter/exit cycles.
- [ ] **S-6** Velocity only where the radar measured it.

---

## The gate before every APK

1. **Weather passes the self-check gate.** `SELFCHECK-x.y.md` is complete, with every required box backed by attached proof.
2. **Weather delivers the source zip and change summary.** A zip of `/workspace/radar/native` with no build outputs, keystore or `local.properties`, plus a plain-English change summary, `diff.patch` and `RISK.md`.
3. **Claude reviews once.** One confirmation pass on the review pack. At most one fix-build, re-checked by diff only.
4. **William approves.** An explicit go in chat.
5. **Only then is the APK built.** Same package and keystore, a new versionCode, older APKs left untouched. Then the phone soak checklist.

---

## Usage estimate

Estimate of Weather's share of the weekly limit for each milestone: one build plus at most one fix-build.

| Milestone | Points of weekly limit |
|-----------|-----------------------:|
| Phase 0 | 5 to 8 |
| 0.5 GPU + Smooth | 6 to 9 |
| 0.6 Windy layers | 8 to 12 |
| 0.7 Cut + 3D | 8 to 12 |
| **Total** | **27 to 41** |

It's based on about 8 points for the four 0.4.x builds on Nov 11, 2026. The total can't fit in one week under the 45% target alongside the other bots. Plan on about one milestone per weekly cycle. This week was already at 38.2% on Nov 12 (resets Sunday, Nov 15), so starting Phase 0 after the reset protects this week. Claude's own cost is on top of this and wasn't measured here.

---

## Decisions for William

| ID | Decision | Notes |
|----|----------|-------|
| D1 | Approve this plan and the gate. | Nothing gets built until he says go. |
| D2 | Start Phase 0 after Sunday's reset? | Recommended, to stay under the 45% target this week. |
| D3 | Tornado alarm sound: move to a new alarm-type channel, or keep the current one. | A new channel rings like an alarm; he would redo the Do Not Disturb setting once. |
| D4 | Windy before 3D, or 3D first? | His order is Windy (0.6) then 3D (0.7). 3D first is possible because it needs no new data feed. |
| D5 | **[ADDED]** NDK on the box: install it, or run the native-path test on his own machine? | Needed for BLK-3a. Without it the GPU feasibility test only covers one of the two paths. |
| D6 | **[ADDED, recommendation]** Split Phase 0 into 0.4.4 (blockers, real tests, MapController split, storm-mode fixes, measured memory baseline) and 0.4.5 (GPU feasibility, GRIB2 reader, `.idx` fetcher, network budget)? | Phase 0 holds the blockers plus most of the groundwork for 0.5, 0.6 and 0.7, on a 5 to 8 point estimate. A split keeps each build small and puts the stability fixes on the phone sooner. Cost: one more gate cycle. |

**OPEN-1 (non-blocking, can't be forced).** TOKC velocity on a real storm near OKC. It waits for weather; the box can't fake it honestly. Phase 0's fixture-based VEL/SRV checks (P0-1, P0-2, P0-3) cover the code path, and OPEN-1 is the real-weather confirmation on top. It should not hold up any build.

---

## Items marked [VERIFY], for Grok Bot to check against source

1. **`V043Test.kt:310–312`** reads a file by absolute path and skips if missing, but "What's in good shape" says missing data fails under `-Pci`. Confirm whether this test is exempt from the `-Pci` rule, and whether it is one of the 11 skips.
2. **W-5:** a one-hour cellular MB budget is referenced but never stated. Find or set the number.
3. **BLK-2:** the near-range cutoff at `Level2.kt:671, 719` as the cause of the stub northwest of OKC is marked unverified in the original. Confirm before building the fix around it.
4. **BLK-4:** Android 14+ background-service start restrictions are untested on the phone. Phone-only.
5. **Line numbers throughout** come from the 0.4.3 source and will drift. Re-check them against the zip before copying them into build notes.
6. **Open-Meteo HRRR feed** may be going away, per the existing roadmap, not re-checked. Confirm only if any plan step starts to depend on it.

