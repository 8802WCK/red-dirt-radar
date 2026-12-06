# Red Dirt Radar 0.4.1 (versionCode 22)

One fix-build after Claude’s 0.4.0 review (decompiled APK + scan/decide on the JVM). Built on 0.4.0. Same package and keystore.

## Fixes
- Office-qualified VTEC for warning dedupe (`KOUN.TO.W.0012`). Norman #12 and Tulsa #12 both ring. Watch dissolve still uses the office-less key.
- Threat tags on SeenEntry; RADAR INDICATED→OBSERVED and CONSIDERABLE→CATASTROPHIC ring loud again.
- Background alerts use `/alerts/active?point=lat,lon` per point (max 9). Zone-only warnings and watches are no longer skipped.
- Seen kept 24h. Cancel a notification only after 2 missed polls, or if expired/cancelled/replaced. Failed or non-200 is no information.
- StormService start failures are recorded; Layers shows “storm mode blocked.” One-time ignore-battery-optimization prompt plus a button.
- Button opens the Tornado channel settings, with a line to turn on Override Do Not Disturb.
- getCurrentLocation (API 30+) with timeout; last-known used only if newer than 30 minutes.
- poll() is single-flight (Mutex shared by the worker and StormService).

## Tests
- V041Test (16 cases). V040Test still passes. V038Test.tokcAllMomentsLongAndAll re-run.
