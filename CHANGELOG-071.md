# 0.7.1 beta (vc31)
- **Nearest radar from GPS, tightened.** "Auto: nearest to my location" (already on by default) now ignores rough (> 5 km) or old (> 30 min) location fixes, so a stale fix can't jump you to the wrong radar. Switching still needs a radar that's at least 10 km and 15 % closer, at most once every 10 minutes.
- Without location permission or a fix, the app stays on the last radar you used (then your last manual pick, then KTLX).
- Your manual pick is remembered separately.
- TOKC is never chosen automatically; you can still pick it by hand.
- versionCode 31, versionName 0.7.1.
