# 0.5.0 notes (vc27): Smooth radar. Source only, no APK

Started Fri Nov 13 2026, 5:30 PM CT, on top of 0.4.5 (which Claude is reviewing in parallel; diff.patch is against the
0.4.5 source zip so 0.4.5 fixes can be folded in). Not in this build: Windy layers, 3D, radar switching by GPS.

## What Smooth does (Smooth.kt)
Per pixel, the value is a bilinear blend of the 2 × 2 gates around it (range × azimuth), then coloured with the same
table as Classic. Rules:
1. The nearest gate decides whether the pixel is drawn, exactly as Classic: below threshold, range folded, hidden by the
   colour table (REF < 5 dBZ), masked by the interference filter, or outside the sweep → Classic's pixel. So Smooth
   draws exactly the pixels Classic draws (asserted on synthetic and real sweeps); nothing is smoothed into empty gates.
2. Only filled, unmasked, visible neighbours take part (weights renormalised): edges are not dragged toward "no data".
3. VEL / SRV: neighbours more than ½ Nyquist away from the nearest gate are left out (8 m/s window if a radial has no
   Nyquist). A fold (jump ≈ 2 × Nyquist) is never blended into a false zero line; strong real shear stays crisp.
4. The result is a weighted average of the gates used: no new extremes, no sign change the gates don't have → no
   invented couplets.
5. Azimuth neighbours come from the radials sorted by azimuth (wrap at 0/360 handled). Radials > 1.5 nominal spacings
   apart (missing radials, sector edges) are not bridged. r2: a radial less than ¼ nominal spacing away (a duplicate or
   an overlap radial at the start/end of a sweep, e.g. 0.02° from its neighbour) is skipped and the next radial on that
   side is the partner, so overlap radials no longer leave an unsmoothed spoke. KTLX/TOKC have none (outputs unchanged).
6. The tap readout is unchanged: it reads the real gate (L2.sampleGate).
- Same tiles, same geometry cache as Classic (GeoLut gains 1 byte/pixel for the position inside the 0.1° azimuth bin,
  allocated only when Smooth runs). JVM timing, full KTLX REF layout, warm: Classic ~80 ms, Smooth ~100 ms.
- On the map: the 250 m core tile uses MapLibre's bilinear (GPU) filtering for smoothed REF / SW, so zooming in stays
  smooth and locked to the map. VEL / SRV keep nearest filtering even in Smooth so the GPU never blends colours across
  a fold or shear line. Outer tiles were already bilinear in Classic (unchanged).

## The GL route (NOTES-045 said: try plain Kotlin GL first). Evaluated, not used for drawing
- An own GL renderer can only reach the screen two ways without the NDK: (a) a GL overlay view on top of MapView, kept
  in step with the camera by hand, or (b) an offscreen shader that renders the tiles and reads them back.
- (a) can't be kept exactly in step with MapLibre's camera during pan/zoom/fling from Kotlin (one frame behind at best,
  visible as the radar swimming over the map), and it would have to re-implement looping, crossfade, opacity and the
  composite gate that already work on MapLibre layers.
- (b) is doable (the shader can compute the radar geometry itself in highp float, metre-level error), but every frame
  still goes back to the CPU as a ~16 MB read-back into a bitmap for MapLibre, it adds a GL thread and context to manage
  (context loss, driver bugs), and it buys little: Classic is ~80 ms per full frame on the JVM because the geometry is
  cached, and Smooth is ~100 ms.
- Neither can be run on the box (no GPU, no EGL in Robolectric), so either would reach William's phone untested.
- Chosen: value smoothing in Kotlin (fully tested here, same speed class as Classic) + GPU bilinear display filtering
  by MapLibre itself (stays locked to the map by construction). Smooth needs no GPU feature, so (r2) the GPU check no longer gates it. If 0.6+ wants
  GPU-side work (e.g. Windy-style particles), CustomLayer + NDK is the path (D5 decision unchanged).
- Flag for Claude/William: this is a deliberate deviation from "GL first"; push back if a hand-synced overlay is wanted.

## Smooth / Classic and fallbacks
- Layers → "Radar look": Smooth (default) / Classic. Note under it says what is drawing and why.
- r2 (Claude rec. 2): Smooth depends only on the user's pick and the session fallback (`RenderMode.decide(want,
  fallback)`). The GPU check is not an input, does not run when Smooth is picked, and Level II no longer waits for it
  (0.5.0 waited up to 3 s). Reason: Smooth is plain Kotlin + MapLibre filtering, and a driver crash inside the probe would
  have crashed every launch with Smooth (the default) picked.
- Session fallback (RadarVm): a smooth draw that throws (incl. out of memory) is drawn again in Classic immediately
  (no lost frame) and switches Smooth off until the app restarts; so do 3 full-resolution smooth draws in a row over 2.5 s.
  r2 (Claude MF-1): only the draw call is timed (also on the FallbackRenderer path); fetch, dealias, SRV and bitmap
  building are not, so a slow dealias / SRV step never switches Smooth off. The rest of that pass draws Classic; the
  re-pass re-draws only the frames that were drawn Smooth (r2: frames already drawn Classic are reused, signature
  s=false).
- The render signature carries s=true/false, so toggling re-draws the loop; frames carry `smooth`.
- Diagnostic report: render line names the renderer (Smooth / CPU); new "radar look=… · note" line.
- Advanced → "GPU check (diagnostics)", default off: opt-in diagnostic for a future GPU renderer; the answer goes in the
  diagnostic report only.

## Checked, works unchanged by design
Looping and crossfade (frames are the same image sources), site switches (geometry cache per site), refresh, network
failures (no new network), composite (not drawn by L2 renderers), tap readout (raw gate), map pan/zoom (geo-referenced
tiles; map rotation stays disabled as before), GL context loss (no new GL context in the drawing path; MapLibre owns
its own; the GPU check's context is destroyed after use).

## Known limits
- Phone-only: the look itself, smoothness while zooming, speed on the Pixel (the 2.5 s guard is the safety net), the opt-in GPU
  check answer on the Pixel, the Layers switch and notes.
- MapLibreHost / RadarMap.setL2CoreLinear only compile on the box.
- At deep zoom VEL / SRV show the 250 m core pixels (nearest filtering, by rule 3's intent).
- P0-2 unchanged (90 / 8 / 204, locked).
