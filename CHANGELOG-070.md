# Red Dirt Radar 0.7.0 beta (versionCode 30) — source only, no APK

Built Nov 21 2026 on top of 0.6.1 final (vc29). Scope: William's Nov 16 list.

## Added
- **Windy wind for hunting:** the bottom panel now has a forecast-hour slider (HRRR +1 to +18 h, each hour labelled with its Central time). There is also a wind and gust line for where you are, and a tap anywhere adds the wind and gust there. Example: "Wind Sat 7 AM CT (HRRR +5 h): from SSW (203°) 12 kt, gusts 21 kt". Surface gust (HRRR GUST) is optional; a run without it says "gust n/a".
- **3D storm view, on demand (tornado threats only):** a "3D" button appears only after a tap inside a Tornado Warning, or within 10 km of an NWS TVS/ETVS. It also appears at the top of the tornado-warning sheet. Pressing it downloads one full volume and shows:
  - the storm's reflectivity in 3D within 25 km, with turn and tilt sliders and ≥ 20 / 35 / 50 dBZ chips
  - echo tops
  - a cross-section through the storm along its motion
  
  Closing the sheet frees everything. The always-on "3D (beta)" switch and the ✂ two-tap tool are gone.
- **Light data** (Layers → Data use: Auto / Always / Off). Auto turns it on for metered, Data Saver, or weak (< 1.5 Mbps) connections. While it is on:
  - each new NEXRAD volume is read only through the tilt on screen
  - Level II polls every 30 s instead of 10 s
  - the forecast budget drops to 20 MB/h
  - with Data Saver, a weak signal or "Always", the loop loads 6 frames
- **Disk cache:**
  - Loop backfill reads from the NEXRAD archive bucket are kept on the phone (≤ 160 MB, 12 h). A relaunch rebuilds the loop with no backfill download.
  - HRRR messages per run and hour are kept too (≤ 120 MB, 6 h), so scrubbing back to an hour or relaunching costs no download until the next HRRR run arrives (the store is keyed by run, so a new run downloads its hours again).
- **Diagnostic report:**
  - a "last 15 min" data rate next to the session average (the session figure includes the cold-start backfill)
  - a light-data line
  - a loop-disk-cache line

## Changed
- **Smoother, faster rendering:**
  - The core tile is drawn in one row band per CPU core (4–8); it was 4 bands before.
  - The long side tiles are drawn in 2 bands.
  - The pixels are identical. On the box JVM a full frame went from 28 to 22 ms (Classic) and from 35 to 25 ms (Smooth).
- **Race fixed:** each tile's pixel array is now allocated before its bands start. This closes a latent race where two bands of a brand-new tile could each allocate their own array and lose rows on a site's first frame.
- versionCode 30, versionName 0.7.0.

## Not in this build
- The 7–200 frame loop setting. See NOTES-070.md: it is not safe on the current frame design, and the numbers and a plan for the next build are there.

## 0.7.0 beta r1 (still vc30, source only; Claude's review of 0.7.0 beta)
- **Wind hour slider stays put.** It shows whenever Windy is on. Moving to a new hour keeps the last arrows and the wind readout on screen while the hour loads; the label says "(showing +N h)" until it arrives. Hours already on the phone load from disk even when the hourly budget is used up.
- **Budget refusals retry on time.** "Windy paused" now says when it will try again and retries then (e.g. when the oldest download leaves the hourly window), instead of waiting a fixed 10 minutes.
- **Downloads aren't thrown away.** Each forecast message is saved as soon as it arrives, so a refusal partway through an hour keeps what was already downloaded. Gust is fetched last and a refused or missing gust just shows "gust n/a".
- **Light data no longer flips on and off.** A weak connection turns it on below 1.5 Mbps and off only at 3 Mbps or more, and an automatic change is held for 3 minutes. Data Saver and your own Light data setting still apply at once.
- **Data Saver is noticed straight away** (no need to wait for a network change).
- **3D drag is lighter.** Only the newest view is drawn; older draws stop partway.
- Cache clean-up at start-up moved off the main thread.
- Comment fix in Storm3D (90° looks east).

## 0.7.0 beta r2 (still vc30, source only; Claude's review of r1)
- **Light data starts right away on a weak connection at launch** (r1 waited up to 3 minutes), and a short signal drop no longer turns it off.
- **Hours already viewed open even when the data limit is nearly used up,** with "gust n/a" if their gust was never downloaded.
- **The 3D view turns while you drag** (r1 only updated when your finger paused); still one drawing at a time.
