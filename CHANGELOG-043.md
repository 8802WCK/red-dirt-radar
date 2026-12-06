# Red Dirt Radar 0.4.3 (versionCode 24)

One build on 0.4.2. Same package and keystore. Three jobs in the same APK: blank isolated Level II interference spokes, fix two 0.4.2 alert bugs, and check the “smooth like the previous version” request.

## Fixes
- Isolated interference radials (one to three adjacent, filled most of the way out, empty neighbors after near range) are blanked on all Level II sites and moments. Default on; no Layers toggle. Real storms, squall lines, and echo next to a spoke are kept.
- On the live TOKC 9:11 PM CT Nov 11, 2026 volume from William’s video, the 301–302° reflectivity spoke is in the raw file and is removed (~1.85% of gates; 2 radials). KTLX 0.5° REF replay: 0.0% removed. Filter cost ~1.4–2.1 ms.
- VTEC office-key year comes from the end time, not the begin time (NWS writes `000000T0000Z` begin on updates). Fallback: begin, then sent/effective year. Real SVR #980 12:59 PM CT update does not re-ring.
- Silent re-post runs only when this exact message’s own notice was taken down. After an upgrade, the older notice is gone immediately (no re-post every 90 s poll).
- On resume, if the battery exemption is on and storm mode is still inside its 45-minute hold, the storm service is started again.
- Loop dwell/crossfade and raster resampling were compared from 0.3.6.x through 0.4.2: no smoothness regression. Timing, default-off 250 ms crossfade, and the composite gate were left alone. GPU Smooth stays a 0.5 item.

## Tests
- V043Test (16 cases), including six alert tests that use the real NWS update VTEC format (`000000T0000Z` begin). Those six failed on unfixed 0.4.2; with only the year fix the three re-post tests still failed; with both fixes all six passed.
- V042 late-year fixture: only the end time was adjusted; the assertion is still `.2027`.
- V038Test.tokcAllMomentsLongAndAll re-run in the official suite.
