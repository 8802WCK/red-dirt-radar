# 0.7.2 beta (vc32): Sun & Moon card (William, Nov 21 10:42 PM via Weather)

## What it is
- A **☀ button** in the bottom row opens a compact sheet (≈ 230 dp tall at Pixel 11 Pro XL size, 448×997 dp; tested ≤ 240 dp). No permanent space is used on the map.
- **Sun tab:** 24-hour dial (midnight at top, clockwise; gold arc = sunrise→sunset, thin arc = civil twilight, white dot = the sun's position now), first light, sunrise, sunset, last light (civil twilight, −6°), daylight length, and **Legal shooting hours (OK)**.
- **Moon tab:** moonrise, moonset ("none today" when there is none), phase name, % illuminated.
- **Windy slider tie-in:** when the slider hour's valid time is outside that day's shooting hours, the label gets "· outside shooting hrs" and turns amber (MainActivity.kt:532).

## Math (SunMoon.kt, all on the phone, offline)
- Sun: NOAA solar position (the NOAA Solar Calculator's Meeus formulas). Moon: Schlyter's lunar elements + main perturbations.
- Rise/set = altitude crossing of the standard horizon: sun −0.833°, civil −6°, moon 0.7275·parallax − 0.5667° (USNO/Meeus). Searched in 10-min steps over the LOCAL day (midnight→midnight in the device zone, so 23 h / 25 h DST days work) and refined to < 1 s.
- Phase name: the principal phase (New/First Quarter/Full/Last Quarter) on the local day its moment falls in, else Waxing/Waning Crescent/Gibbous from the illumination at local noon. USNO's own `curphase` field uses a different rule on quarter days (e.g. it says "Waxing Crescent" on the First Quarter day), so the tests check the principal-phase date against USNO `closestphase` and the waxing/waning word otherwise.
- Times are in the device time zone (`ZoneId.systemDefault()`).

## Where it is computed (SunMoon.place, SunMoon.kt:150)
Usable GPS fix (0.7.1 filter: ≤ 5 km, ≤ 30 min) → last stored fix → the current radar site (itself last used / manual pick, Prefs.startSite). Note: the stored "last fix" is whatever the phone last reported, which may itself be a rough fix; for sun/moon times a 20 km east–west error moves times by under a minute.

## Shooting hours (ODWC, checked Nov 21 2026)
wildlifedepartment.com Big Game Regulations, "Shooting Hours": "One-half hour before official sunrise to one-half hour after official sunset." OAC 800:25-7-50(2) (deer) says the same. Saved: prove-072/odwc/big-game-regulations.html. The rule is the big-game rule; other seasons (e.g. waterfowl, turkey) and some public lands have their own hours, so the card says "(OK)" and does not claim more. Rule unchanged from the brief.

## Reference data
USNO API rstt/oneday for 35.5067 N, 97.7625 W, raw JSON in prove-072/usno/ and app/src/test/resources/usno/: every day of March and November 2026, Jun 21, Dec 21, Oct 31 (CST, tz=-6), plus Mar 8, Nov 1 and Jun 21 with dst=true. USNO's dst=true applies one offset to the whole day, so for Mar 8 it shows a 00:04 "DT" moonrise that is really 23:04 CST on Mar 7; the tests use the CST tables converted to Chicago time for the moon on DST days.

## r1 (Claude's 0.7.2 review)
- Display: `SunMoon.hm` rounds to the nearest minute (USNO convention); `shootingHours` returns whole minutes, start = ceil(rise − 30 min), end = floor(set + 30 min). `inShootingHours` (the slider mark) uses that same rounded window.
- Slider: `Controls.kt WindyHourSlider`: slider full width; hour label + amber note on one always-present, one-line, ellipsized line below (so neither width nor height changes mid-drag). Costs one 12 sp line (~16 dp) of height versus 0.7.2.
- Place labels: fresh rough fix → "your approximate location" (the fix is used); stale fix or stored fix → "last known location".
- Bottom row: `Controls.kt BottomBar` measures each label with the real text style and font scale; if all fit their weighted share it is the 0.7.2 layout, otherwise each button is at least its label width and the row scrolls sideways.
- r1 regen: `SunDay.daylightMs` uses the rounded rise/set (`roundMin(set) − roundMin(rise)`), so the printed daylight always equals printed sunset − printed sunrise.

## r2 (Claude's r1 review, Claude's patch applied unmodified)
- `riseMin` / `setMin`: nearest minute, except within 6 s (`GUARD_MS`) of a half minute, where sunrise rounds up and sunset down (the model is within ~5 s of USNO, so the coin-flip days go toward the shorter window). `SunDay.riseShown` / `setShown` are what the card prints; `shootingHours` = riseShown − 30 min … setShown + 30 min; `daylightMs` = setShown − riseShown.
- On the 64 USNO days: printed sunrise ≠ USNO on 3 days, sunset on 5 (each 1 min, always toward the shorter window); start early 0, end late 0; window = printed rise − 30 / set + 30 on all 64.
- Windy line: label (weight 1, fill = false, ellipsized) + the amber note as a separate unweighted Text (`windyNote`), so the note is never cut.
