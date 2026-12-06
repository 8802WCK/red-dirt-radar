# Red Dirt Radar 0.4.2 (versionCode 23)

One fix-build after Claude compiled the real 0.4.1 AlertWatch.kt on the JVM and found upgrade follow-ups re-ringing. Built on 0.4.1. Same package and keystore.

## Fixes
- Upgrades compare against the highest threat already announced for that office-and-year VTEC, not the first saved message. Follow-up OBSERVED statements stay quiet; a later CATASTROPHIC upgrade still rings.
- An upgrade cancels older notifications for the same warning (same as the refresh path).
- Severe Thunderstorm and ordinary Flash Flood upgrades use the warning channel, not the Tornado channel. Only a Flash Flood Emergency (flashFloodDamageThreat CATASTROPHIC) is loud — a changeable judgment call. Tornado Warnings stay loud.
- After two missed polls cancel a notice, a still-in-force warning is re-posted silently once.
- VTEC office key includes the year from the begin time (e.g. KOUN.TO.W.0012.2026). Watch dissolve stays office- and year-less.
- Fused location provider on Android 12+; fix age uses elapsedRealtimeNanos.
- "Storm mode blocked" clears on resume once the battery exemption is on.
- RadarApp one-shot poll uses ExistingWorkPolicy.KEEP, not REPLACE.
- Alert HTTP timeouts are 10s connect / 15s read. Radar timeouts unchanged.
- Battery-settings intent is try/catch with a fallback to general battery / app settings.
- Tornado channel ID / alarm-sound type was not changed (optional later; needs a new channel ID).

## Tests
- V042Test (8 cases). Four must-fix repros (plus the year-key test) failed on unfixed 0.4.1 and passed after. V040Test and V041Test still pass. V038Test.tokcAllMomentsLongAndAll re-run.
