# 0.7.3 notes
- VCP 34: the brief said clear-air = 31/32/35. The real KAMA volume of the field test reports VCP **34** (Message 31).
  VCP 34 is the RPG Build 23 long-pulse clear-air VCP that replaces 31 (NWS SCN 24-72 / 25-58). It was added to the set;
  without it the hint would never show in William's own case. DIAG.md has an erratum (it said 35).
- Fix 2: clipping vs fallback. MapLibre Native has no raster mask or clip layer. The only way to cut a disk out of the IEM
  tiles would be a global MapLibre HTTP interceptor that decodes, masks and re-encodes every composite PNG. That touches
  every map tile request and cannot be verified on the box, so the fallback (hide under fresh Level II) was used. The
  composite still loads when Level II is off, stale (≥ 15 min), failed or not yet loaded.
- Fix 2 path: compShown → CompositeSync.set(on = compShown…) / sync(compShown…) and the composite timer effect. That is
  the same setComposite(on = false) path as the Layers toggle, which clears the layers, the gate state and frameCount.
- Fix 5: the slot is fixed by width only (windySlotWidth(row)), with two reserved lines (wind line, note line), so the
  note never changes the height. At 360 dp and font ×1.3 a long wind line is ellipsized ("+1 h Sun 12 AM · NNW 8 …");
  at 448 dp ×1.0 and ×1.3 and at 360 dp ×1.0 the field-test line fits (asserted).
- Fix 6: "loop playing" = playing && (Level II loop of ≥ 2 frames, or the composite's own loop when Level II is off).
- Windy.hourLabel is no longer used by the screen; kept with its 0.7.0 tests.
- Fixtures: l2/kama/KAMA20261122_061745_V06 and _064435_V06 were added to fixtures-manifest.tsv (Unidata archive,
  sha256 listed; missing → skip locally, fail under -Pci, as all fixtures).
