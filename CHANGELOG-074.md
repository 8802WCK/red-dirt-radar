# 0.7.4 beta (vc34): Claude's 0.7.3 review, the 7–200 frame loop, the moon tab, an optimization pass, and two bugs from William's 0.7.3 field video
Approved by William on Nov 23, 2026. Source only (no release APK, keystore untouched).

## Claude's three fixes
a. On the archive fallback, the composite gets one extra scan interval of grace before Level II counts as stale. Before this, it blinked back between two archive files. This applies to the composite only; the site tiles keep the 15 min rule. (Logic.compL2Fresh)
b. The commanded angle is printed only when it is within 0.25° of the measured mean. 0.7.3 allowed 0.5°, which could print a neighbouring tilt's angle. (Logic.EL_LABEL_TOL)
c. The Tracks menu no longer reopens by itself after a loop starts and stops. The pill now owns its menu state, so the menu goes away with the pill. (Controls.TracksPill)

## Claude's suggestions
- The composite is hidden under fresh Level II only in clear-air VCPs (31/32/34/35), where it drew the staircase. It is never hidden under a TDWR such as TOKC. (Logic.compVisible(…, vcp, tdwr))
- Tilt chips use the commanded angles (Message 5). For KAMA they are now the same on every volume, [0.5, 0.9, 1.3, 1.8, 2.4, 3.1, 4.5]. In 0.7.3 the measured chip read 0.4 on some volumes and 0.5 on others. A saved 0.4 still selects the 0.5 chip. (L2Live.commandedTilts, Logic.selectedTilt)
- The slider-fills-its-area assert is back (V072AndroidTest.assertSliderFills).
- "Your approximate location" is used only for a fix within 25 km. A rougher fix, or a stored fix that rough, falls through to the next choice. The stored last fix now carries its accuracy; a fix stored by 0.7.3 has no accuracy and is treated as usable, as before. (SunMoon.place, Prefs.lastFixAcc)

## Loops of 7 to 200 frames
- The loop chips are 1 (off), 7, 10, 25, 50, 100 and 200. A help line gives the time span and the first-load size, for example "200 → ~15 h · first load ~170 MB".
- A saved 6 or 8 becomes 7, so an upgrade never downloads more than before. The default for new installs is 10.
- With light data on, loops are capped at 50.
- **Detail tier:** the newest 10 frames are exactly the 0.7.3 frames.
- **Archive tier:** every older frame is drawn once into a single 640² Classic tile over ±460 km, then kept as a compressed palette image (real images are 5–23 kB). Its volume is then reduced to a metadata stub.
- The map streams archive frames through ONE image slot, using a reused bitmap.
- Archive images are bounded by a budget of heap/8, clamped to 16–64 MB. The loop is shortened if the images would not fit, and the header notes this.
- Archive volumes are read only through their first sweep, in 400 kB Range pieces.
- Long loops play faster: one pass takes about as long as a 25-frame loop, with a minimum of 100 ms per frame.
- The tap readout on an archive frame says it is an archive frame.
- Measured on the box (V074HeapProofTest, 206 synthetic full-size KTLX volumes over two days):
  - At 200 frames (190 archive, 3.2 MB of images): peak +123 MB and retained +107 MB, with 9 history volumes decoded.
  - The 0.7.3 design (every frame a decoded detail frame) at only 25 frames: peak +142 MB and retained +123 MB, about 4.9 MB per frame (roughly 980 MB at 200).

## Moon tab
The moon tab shows the phase disc, the phase name, the illumination now, whether the moon is up or down now, moonrise, moonset, and the next full and new moon. It uses the same Schlyter math as before. Phase times were checked against USNO (12 phases, worst 9.5 min). Illumination is within 0.6 points at local noon.

## Optimization
- **Decoder pooling:** a shared pool of up to 3 buffers. On 5 real volumes, allocation fell from 1593 MB to 738 MB.
- **Light data:** archive-tier volumes are read through their first sweep only. That is 1.50 MB → 0.80 MB per loop volume, −47 %.
- **Disk cache:** every archive byte goes through the 0.7.0 disk cache. After a moment or tilt change, compacted volumes are restored from the cache first.

## Field bugs from William's 0.7.3 video (KAMA, Nov 23)
1. **Wind line.** "+1 h Mon 9 PM · SSE 10 …" overlapped the loop scrubber and its frame dots, and was cut off.
   - The wind controls are now their own card, with a dark scrim, a line above a full-width slider, and a 6 dp gap above the scrubber.
   - The line wraps instead of being cut. The card reserves the worst-case number of lines for the current width and text size, so its height never changes while you drag.
   - Tested at 448 and 360 dp, at text size ×1.0 and ×1.3: no overlap, the text is never cut, and the card height is fixed (V074AndroidTest.windLineNeverOverlapsOrTruncates*).
2. **Header age.** On an older frame, the header printed only the newest scan's time and age, so it never said how old the frame on screen was.
   - It now always prints the age of the frame on screen ("1 h 12 min old").
   - On an older frame it then adds "· newest 9:12 PM (5 min old)".
   - Both states are tested at 4 sizes (V074AndroidTest.headerAgeBothStates*).

## 0.7.4-r1 (vc34 / 0.7.4 kept): Claude's 0.7.4 review + a second independent review
Full mapping (each item → file:line → test): RESPONSE-TO-CLAUDE-074.md in the review pack.
- **A. Dates on old frames.** The header time and the scrubber label print the date once a frame is ≥ 12 h old (a 200-frame clear-air loop reaches ~30 h back).
- **B. TDWR is never compacted.** tgftp keeps a short window and is not disk-cached, so a compacted TDWR volume could not be read again. TDWR loops stop at 25 frames, and the chip help says so.
- **C. SRV motion is not part of the archive signature.** A motion change redraws the 10 detail frames only. Before, it re-read and redrew the whole long loop.
- **D. The Level II disk cache follows the loop:** max(160 MB, 1.8 MB × frames), so 360 MB at 200 frames.
- **Second review, HIGH:**
  - Archive frames are decoded off the main thread, and not again while the same frame stays on screen.
  - A restored volume gets its tier back (read in full in the detail tier).
  - The loop history byte count is a live sum (it went negative before).
- **Second review, MEDIUM/LOW:**
  - The memory cap is worked out again once real archive image sizes are measured. Level II off resets it, and the header notes a shortened loop.
  - No blank map at the archive → detail step.
  - Level II off and app close free the archive bitmap/pixels and the map's archive texture.
  - An empty past-day listing is never cached.
- **Optimizations:**
  - A long loop's frame list goes to the screen every 5 backfill files.
  - The disk cache lists the store only when over budget (or for the age sweep).
  - LiteImage: a run fast path, and a reused Deflater/Inflater/index array.
  - Archive-step setCoordinates/setProperties are skipped when unchanged.
  - DecodePool is best fit; data block names are matched on bytes.
- **Found during r1:**
  - A switch to another product or tilt no longer holds the old loop plus ten new frames' bitmaps at once (REF → VEL at 200 frames: +208 → +157 MB peak).
  - The wind card's line reserve is the laid-out line height (at 320 dp ×2.0 it grew 9 dp).
- **Nits:**
  - windyLines counts wrapped lines at the real width.
  - "loading k/n" while restoring.
  - pastDays waits 30 min after 00:00 UTC.
  - Moon key column 80 dp; next phase recomputed each minute.
  - No "·" on the amber note when it has its own line.
  - A rough fix never replaces a good stored fix.
  - KTX createBitmap (lint UseKtx).

## 0.7.4-r2 (source only, vc34 / 0.7.4 kept; no APK): William's 0.7.4 KAMA video (Nov 24, 4:01 AM CT)
- **"Radar vanishes when Play is tapped during loading": not reproduced; frame-by-frame the radar never goes blank.**
  - In the clip the pause icon (⏸, playing) shows in every frame, so Play is never tapped.
  - For the first 2 s Level II is not on screen yet: there is no legend and no Level II scrubber, and the "Tracks: Smart" pill marks the composite loop. The IEM composite loop plays instead, with grey <5 dBZ clear-air speckle and radial interference spikes.
  - At 2.0 s the first Level II frame lands: a green dot, the REF 5–75 dBZ legend, and the spikes are gone (spike filter).
    - The composite steps aside under fresh Level II in a clear-air VCP (the 0.7.4 rule from Claude's 0.7.3 review).
    - Level II REF starts at 5 dBZ.
    - So the grey speckle disappears; only the storms stay. That change is what read as "blank".
  - From "loading 2/10" to "10/10" the newest Level II frame (3:55 AM) stays on screen, by design since 0.6.0: the player holds the newest frame while the loop loads.
  - The clip ends about 0.3 s after the load completes.
- **Tests that Play during the backfill never blanks** (V074r2Test).
  - They use the real RadarVm, L2Live and MapController with the screen's own rules, plus a fake map that keeps RadarMap's GPU-slot rules.
  - Play is tapped at "loading 2/…", then paused and played again half way, on 10-frame and 200-frame loops.
  - At every step a frame is on screen and it is the newest. Playback after the load shows every frame, never blank.
- **Header while loading (real, from the video).** "loading 10/10… 5 min old" plus "clear-air · ~7 min scans" pushed the hint and ▾ onto a third line.
  - The scan-spacing hint is now hidden while the loop loads (the loop is not playing yet) and comes back when it completes: Header.kt.
  - Tested: ≤ 2 header lines at loading 2/10, 10/10, 37/200 and 200/200, at 448 dp ×1.0/×1.3, 360 dp ×1.0/×1.3 and 320 dp ×1.0.
- The screen's frame choice is now one tested function, Logic.Loop.wantedFrame, used by MainActivity. Behaviour is unchanged.
- **RadarScope pacing (William's side-by-side, Nov 24).** 0.7.4 stepped 1 frame a second, held the newest frame 3 s, and held the oldest at least 800 ms.
  - Now Normal is 300 ms a frame (Slow 600, Fast 180; the existing Layers speed chips) and the newest frame is held 1.5 s, with no extra hold on the oldest: Logic.Loop SPEEDS / DWELL_MS / FIRST_MS. The saved speed index is kept, so a saved Normal now plays at 300 ms.
  - Long loops still step faster (frameMsFor): 200 frames at Normal = 100 ms a frame.
- **Decode ahead for archive frames.** While an archive frame shows, the next one is decoded into a second pool bitmap (LitePool two slots, MapController.decodeAhead, Logic.Loop.aheadFrame), so the step to it only hands over a bitmap. It costs one more 640² bitmap and pixel array (~3.3 MB), freed with the pool.
- **Crisper gates.** The eight outer Level II tiles are now drawn nearest-neighbour; they were bilinear since 0.3.2. The Smooth core tile keeps its bilinear filter (RenderMode.tileLinear).
- **Radar opacity.** The dark map (the default) was and stays 100 %. The light maps default to 90 % (was 75 %). 0.7.4 wrote its 75 % default back on every start, so an untouched 75 % moves to 90 % once; a value set with the slider is kept (Prefs.opacityLight, "opUser").
- **Not done (optional, skipped):** dimming the wind arrows during playback.

## 0.7.4-r3 (source only, vc34 / 0.7.4 kept; no APK): answers Gemini's and Claude's reviews of r2 (Nov 24)
- **Speed chips on long loops (Claude M1, Gemini #5).** frameMsFor's floor now scales with the chosen speed: max(80 ms, 100 ms × speed / Normal, speed × 25 / n). That gives Slow > Normal > Fast at every loop length.

  | Frames | Slow | Normal | Fast |
  |---|---|---|---|
  | ≤ 25 | 600 | 300 | 180 |
  | 50 | 300 | 150 | 90 |
  | 100 | 200 | 100 | 80 |
  | 200 | 200 | 100 | 80 |

  Fast is held at 80 ms instead of Claude's 60 ms until archive setImage is measured on the Pixel. V074Test.longLoopsPlayFaster now pins the values with SPEEDS and checks the ordering at 10 / 25 / 50 / 100 / 200. The stale KDoc is fixed.
- **Decode-ahead across the loop wrap (Claude M2, Gemini #2).** The newest (detail) frame now decodes archive frame 0 ahead during its 1.5 s hold. A detail frame as the next frame cancels and forgets the decode ahead. pacedPass runs two passes and asserts that every archive step on pass 2 is served from the decode ahead.
- **Release races (Gemini #1, Claude L1.2).** There is now a pool generation:
  - releaseLite() bumps it first;
  - LitePool.bitmap / prefetch with an older generation do nothing (no allocation);
  - showL2Frame drops a decode that was released while it ran (no recycled bitmap reaches the map, no decode ahead is launched);
  - ON_DESTROY cancels the decode-ahead scope.
- **The main thread never takes the pool's monitor for the decode ahead (Claude L1.1).** The wanted key (aheadWanted) is kept in MapController.
- **Decode-ahead jobs run one at a time, in launch order (Claude L1.3):** decodeOn.limitedParallelism(1).
- **Unpause on an archive frame (Gemini #3).** `playing` is now a key of the frame effect, so the decode ahead starts at once.
- **Pool counters are @Volatile (Gemini #4).**
- **Opacity slider (Gemini #6, Claude nit).** "opUser" is written once, in onValueChangeFinished, and only for the light maps.
- **V050AndroidTest.slowDrawStillTripsTheGuard (Claude, Gemini #7).** The assertion message now carries l2Frames.size, each frame's sig suffix, l2Loading, smoothFallback, l2Status and log.last(10). The 120 s wait is unchanged.
- **Tests:** V074r3Test (9 new). Updated: V074Test.longLoopsPlayFaster, V074r2Test.pacedPass (two passes, a stricter hit assert), V050AndroidTest (message only).
