# Red Dirt Radar 0.4.4 (versionCode 25)

Source only (no APK in this step). Same package and keystore.

## Changes
- Interference filter is now a non-destructive mask built before dealiasing. The TOKC 301–302° spoke and the 30–100 km stub 0.4.3 left are gone beyond 30 km (the filter never acts inside 30 km); real storms are untouched (0 gates masked in 305 real cuts). Off switch in Layers → Advanced. Tapping a hidden spot shows the raw value marked "(filtered)".
- Tornado warnings ring on a new alarm-type channel (`tornado-alarm`, alarm audio). The old channel is removed once no notice is showing on it. Override Do Not Disturb must be turned on once for the new channel (setup card in Layers).
- Storm mode: a blocked foreground start is recorded and shown instead of crashing; first check within 2 s.
- Diagnostic report: memory, GPU textures (n/a on the CPU renderer), render times, data use per hour.
- Crossfade between loop frames on by default (once; a later choice is kept). Newest-frame dwell unchanged.
- Internals: MapController split out of MainActivity; RadarRenderer interface with the CPU renderer behind it; UI timers run only when needed; dead code removed; lint 33 → 6 warnings.

## Tests
- V044Test (15) and V044AndroidTest (7) new; source-grep tests replaced by behavior tests. Full -Pci: 267 total, 256 passed, 0 failed, 11 skipped.

## r2 (after Claude's confirmation pass)
- MF-1: the diagnostic data-rate meter starts when the view model is created, so one Share after the 30-minute soak gives MB/h.
- MF-2: a storm-mode start refused from the background (StormService.start) is recorded like a service-side failure, and Layers shows "Last start failure: …" whenever one is recorded.
- MF-3: tests assert the numbers the notes quote (305 cuts, 90 sweeps / 8 / 204 gates, 4 SAILS REF and VEL sweeps, non-empty Nov 1) and exact render-path agreement; no loop can pass by running zero times.
- Seam: composite rebuild + loop sync moved into CompositeSync (RadarMap implements CompositeTarget) with a fake-map test.
- VEL dealiasing is only partly fixed (P0-2): 204 misfolded gates on 8 of 90 real sweeps, same as 0.4.3, locked by count.
