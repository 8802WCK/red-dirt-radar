# Red Dirt Radar 0.4.0 (versionCode 21)

Places and background warning alerts, built on the 0.3.8.1 baseline (vc20). Same package and keystore. Official NWS `api.weather.gov` only.

## New
- Saved places (home / work / family, up to 8) in the Layers sheet: save map center or current location, jump, remove.
- Background tornado (and optional severe / flash-flood) warning alerts with the app closed: WorkManager every 15 minutes when quiet; a short storm-mode foreground service (~90 s polls, 45 min hold) when a warning or Tornado Watch is near.
- Loud Tornado Warning notifications (DND bypass). Same alert ID does not re-ring; same-VTEC replacement is a silent refresh.
- Strict off switch: Warning alerts off cancels work and the storm service.
- Recovers after reboot and after an app update.
- Android 14+ notification permission, with a note if it is denied. Background location is optional.

## Folded from 0.3.8.1
- Archive listed-key adoption test (`V040Test.archiveKeyAdoption`).
- Header time and N/M follow the frame actually shown (`AlertWatch.uiFrameIndex`).
- Fresh-eyes notes in NOTES-040.md.

## Tests
- V040Test: places, polygon match, cancel/replaced/expired, dedupe, VTEC refresh, optional SVR/FFW, watch-without-notify, area neighbors, uiFrameIndex, seen round-trip, archive-key adoption, version.
- Existing suite re-run including `V038Test.tokcAllMomentsLongAndAll`.
- WorkManager initialized via `Configuration.Provider`; default initializer removed (lint). HeaderRenderTest is the net.
