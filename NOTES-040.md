# 0.4.0 notes
Base: 0.3.8.1 (vc20) stays the stable baseline. This build is 0.4.0 (vc21): saved places and background warning alerts, plus the parked 0.3.8.1 follow-ups. Same package and same keystore. Public NOAA/NWS data only.

## What you'll see
- In the Layers sheet, a new **Places & warning alerts** block (no extra chrome on the map).
- A **Warning alerts (screen off)** switch, on by default. Turn it off and the app stops the background checks and the storm-watch service.
- An optional switch for Severe Thunderstorm and Flash Flood Warnings (also on by default). Tornado Warnings always ring when the main switch is on.
- Buttons to **Save map center** or **Save my location**. You can name a place (the first suggestions are Home, then Work). Up to 8 places. Tap a place to jump there; Remove deletes it.
- A Tornado Warning that hits the phone or a saved place should make a loud notification, even with the app closed. Tapping it opens the map on the warning. The same alert is not announced twice. An update that keeps the same VTEC number refreshes quietly.
- When a warning or a Tornado Watch is near, a quiet "storm watch" notice can stay up while the app checks more often (about every minute and a half, for 45 minutes after the last hit).
- The yellow header time and the N/M frame count should now stay in step with the picture on the map (the old lag behind the loop counter is fixed).

The radar loop itself is still the 0.3.8.1 behavior. This build does not add forecast layers, Smooth, or storm views.

## How to set up places and alerts
1. Install `red-dirt-radar-0.4.0.apk` over 0.3.8.1 (same app, just a newer version). Keep 0.3.8.1 around if you want to go back.
2. Open the Layers sheet.
3. Leave **Warning alerts (screen off)** on, or turn it on.
4. Allow notifications when the phone asks. If you skip that, the app will not crash, but you will not hear warnings; a note in the sheet tells you to allow them.
5. Location all-the-time is optional. If you only allow location while the app is open, saved places and the last fix from when the app was open are still watched. A brand-new phone location may wait until you open the app again.
6. Pan the map to a house or workplace and tap **Save map center**, or stand there and tap **Save my location**.
7. To stop every background alert check, turn **Warning alerts** off. That is the strict off switch.

## Decisions you locked in (Nov 11, 2026, Central Time)
These are no longer "recommended defaults." They are what you chose, and the roadmap Page was updated in place to match:

1. No helper server, $0, phone-only data, with a strict off switch for anything network-heavy.
2. The Smooth switch ships in 0.5 with GPU radar.
3. Storm cut and 3D are one **storm views** milestone. The roadmap is 0.4 Places & alerts, 0.5 GPU radar + Smooth, 0.6 forecast layers, 0.7 storm views.
4. The full forecast set goes in 0.6, and any layer that clutters the radar is dropped or deferred.

NBM (the official-style blend) is still later, once HRRR, RRFS, and GFS feel right. That one was left as the earlier recommendation.

Roadmap Page: https://cursor.com/canvas/store-3de4ffab-af42-4175-bc57-175ac81f24df/c12c58c7-2eee-4d40-b2b3-90702436a3f1

## Parked 0.3.8.1 items folded in
- Archive-key adoption test: added and **tested** (`V040Test.archiveKeyAdoption`).
- Header time lag behind the loop counter: fixed (`AlertWatch.uiFrameIndex` follows the key actually shown) and **tested**.
- Adversarial / fresh-eyes notes: in the section below.

## Test results (this box, Nov 11, 2026, evening, Central Time)
- Unit tests `-Pci`: **205 total, 194 passed, 0 failed, 11 skipped**. The 11 skips are the usual live-network / probe tests (not run without `-Plive`).
- Lint: **0 errors, 24 warnings, 1 hint**. Warnings are mostly existing UseKtx / Gradle / backup-attribute notes, plus more SharedPreferences.edit sites from the new prefs. No new lint errors.
- First full test run caught a real bug: `HeaderRenderTest` crashed because WorkManager was not initialized under Robolectric. Fixed (see below), then the full suite passed, then lint + the signed APK were built.

Version tests that said "0.3.x" or exactly 0.3.8.1 / vc20 now also accept 0.4.x / versionCode ≥ 20. That is a lineage check only. No behavioral assertions were loosened.

## Test checklist (honest)

### Unit-tested on this box
- [x] Version is 0.4.0 / versionCode 21 (`V040Test.versionIs040`)
- [x] Place store: add, name, JSON round-trip, cap at 8, reject bad coords (`placeStoreRoundTripAndCap`)
- [x] Watch points include GPS + saved places (`pointsIncludeGpsAndPlaces`)
- [x] Yukon, OK polygon hits Home and misses Tulsa (`polygonMatchYukonNotTulsa`)
- [x] Cancelled, replaced, and expired alerts are not notified (`cancelReplacedExpiredNotHits`)
- [x] Same alert ID does not ring again (`dedupeSameIdDoesNotRering`)
- [x] New ID with the same VTEC is a silent refresh and cancels the old notification (`sameVtecUpdateIsSilentRefresh`)
- [x] Severe / flash-flood warnings can be turned off; Tornado Warnings stay loud (`svrAndFfwOptional`)
- [x] Tornado Watch can start storm mode without a notification (`tornadoWatchStartsStormModeWithoutNotification`)
- [x] Area query includes Oklahoma plus neighbor states (`areaParamIncludesNeighbors`)
- [x] Header frame index follows the shown key (`uiFrameIndexFollowsShownKey`)
- [x] Seen-alert list round-trips (`seenRoundTrip`)
- [x] Archive listed key is adopted when a held URL drifted (`archiveKeyAdoption`)
- [x] TOKC REF, VEL, SRV, SW loops in Long-range and All scans, from fixtures (`V038Test.tokcAllMomentsLongAndAll` — passed again in this suite)
- [x] KTLX chunk replay / other existing loop and composite tests (re-run, all passed)
- [x] Header render under Robolectric after the WorkManager fix (`HeaderRenderTest.renderHeaders`)

### Not tested (on a phone, or as a live storm)
- [ ] **TOKC velocity near an OKC storm** — still open, on purpose. Not run, not closed.
- [ ] Live TOKC REF / VEL / SRV / SW on the Pixel 11 XL Pro (unit fixtures only)
- [ ] Live NWS warning against a real polygon while the screen is off for 30+ minutes
- [ ] Tap a notification and land on the warning shape, on the phone
- [ ] Warning update and cancel, on the phone
- [ ] No-repeat of a live alert already shown, on the phone
- [ ] Reboot (and app-update) recovery of the background worker, on the phone
- [ ] Battery after a quiet night and a storm night
- [ ] Notification permission denied, and background-location denied, on the phone (code paths exist; not device-checked)
- [ ] The off switch actually stops WorkManager and the storm service on the phone
- [ ] Header time vs loop counter on a live looping session on the phone

## Soak-test when you have the APK
- Keep 0.3.8.1 as the rollback build.
- Save Home (Yukon or wherever you are) plus one or two other places.
- Leave alerts on, allow notifications, optionally allow location all the time.
- Leave the app closed for 30+ minutes and see that quiet hours stay quiet.
- When a real warning (or a good test case) happens: ring, update, cancel, tap-to-map, no double ring.
- Reboot once and confirm checks come back.
- Flip the off switch and confirm the checks stop.
- On TOKC, walk REF / VEL / SRV / SW in Long-range and All. The velocity-near-OKC storm check stays on your list until you see a real cell.

## Fresh-eyes / adversarial notes
- WorkManager on a custom `Application` must implement `Configuration.Provider`, and the default initializer must be removed from the manifest (lint requires it). Without that, Robolectric (and any process that disables the default initializer) crashes at startup. `AlertBg` also fails soft if WorkManager cannot start, so a WorkManager problem should not take down the radar screen. `HeaderRenderTest` is the regression net.
- Background location is optional on purpose. Denied means saved places + last fix only. The UI says so. A warning at a brand-new GPS point can be late until the app is opened.
- Notification permission denied: no crash, no sound. The sheet tells you to allow it.
- Alerts without a polygon (zone-only) are skipped in the background. Most Tornado / Severe / Flash Flood Warnings have a polygon; a zone-only one could be missed until the in-app map refresh.
- Same alert ID does not re-ring. A replacement with a new ID and the same VTEC refreshes silently and cancels the old notification.
- A failed poll retries and does **not** clear the seen list, so a network blip should not re-blast an alert you already got.
- Quiet cadence is 15 minutes (Android's periodic-work floor). A new warning can be several minutes late until storm mode is on. Storm mode starts on a notify-able warning or a Tornado Watch, holds 45 minutes, and polls about every 90 seconds. OEM battery killers can still delay or stop that; that is a soak item, not something a unit test can prove.
- `BOOT_COMPLETED` needs an exported receiver. It is limited to boot and app-update. Worth keeping an eye on.
- Storm mode uses a short `specialUse` foreground service with a written reason. Some phones or future Play policy may still fuss at it.
- Tornado Watches start storm mode but do not notify, so we do not cry wolf.
- Turning **Warning alerts** off cancels the periodic work, the one-shot work, and the storm service.

## Known limits
- This is still not an official warning source (same disclaimer as before).
- No helper server. Alert fetches are phone-only, official `api.weather.gov`, with the existing Red Dirt Radar User-Agent.
- Zone-only warnings (no polygon) are not background-notified.
- Max 8 saved places.
- 0.5 / 0.6 / 0.7 visual work is not in this APK.
- Not soaked on the Pixel yet.

## What could not be done here
- No on-device install or live-storm check in this environment.
- The TOKC velocity-near-OKC storm check is left open.
- NBM was not decided; still recommended for later.

## Deliverables
- APK: `/workspace/radar/red-dirt-radar-0.4.0.apk`
- SHA-256: `b95efa79aa841df201e4cb3e9bb688039ec56686b865b424af7032ae44941b2c`
- Source: `/workspace/radar/red-dirt-radar-source-0.4.0.txt` (+ `.zip`)
- 0.3.8.1 APK and `red-dirt-radar.apk` were not touched.
