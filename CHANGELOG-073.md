# 0.7.3 beta (vc33): fixes from William's Stratford, TX field test of 0.7.2 (Nov 22, 2026)
Source of every item: prove-072-field/DIAG.md (video of 0.7.2 on KAMA plus real KAMA Level II and IEM composite tiles).
1. Header and feed chip print the VCP commanded angle (Message 5) instead of the measured mean. The same 0.48° tilt no
   longer flips between "0.4°" and "0.5°". (Logic.elLabel, L2Frame.cmdEl)
2. The IEM national composite is hidden while fresh Level II (< 15 min old) is on screen, and comes back when Level II is
   off or stale. The feed chip says "Comp standby". This removes the blocky grey staircase (a neighbouring radar's
   clear-air returns inside the mosaic). FALLBACK, not a clip: MapLibre raster layers have no mask, so the composite
   cannot be cut to the Level II disk without rewriting tiles. (Logic.compVisible, Logic.l2Fresh)
3. One wind line instead of two: "+1 h Sun 12 AM · NNW 8 G16 kt", with the time printed once. The tap readout keeps the
   long form. (Windy.windLine)
4. The amber "outside shooting hrs" note shows only within 2 h of the legal window's dawn or dusk edge, not all night.
   (SunMoon.outsideNearEdge)
5. The wind controls are one row again: the slider plus a fixed-width label slot (half the row, ≤ 240 dp). The slider
   never resizes (Claude's MUST 2), and the row is 32 dp instead of 60 dp. (WindyHourSlider, windySlotWidth)
6. The "Tracks" pill is hidden while a loop plays and when tracks are off. Layers still switches tracks.
   (Logic.Tracks.pillVisible)
7. A tiny grey "clear-air · ~9 min scans" hint shows in the header for clear-air VCPs 31/32/34/35. The minutes come from
   the loop grid step. (Logic.clearAirHint, HeaderState.hint)
No radar decoding, frame selection, rendering, layer order or network code changed.
