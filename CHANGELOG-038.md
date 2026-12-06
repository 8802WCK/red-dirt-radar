# Red Dirt Radar 0.3.8 (versionCode 19)

Batched bug-fix + cleanup build on top of 0.3.7.2.

### Composite
- Keep the previous composite frame drawn for up to 3 seconds while the next one loads; don’t remove a drawn layer from the style mid-refresh.
- A missing IEM valid time no longer wipes composite layers while Level II is looping.
- If the Level II scan is a little newer than the composite valid time (≤ 20 min), show the newest composite instead of hiding.
- Don’t clear a good composite valid time when a meta fetch returns null.

### Level II loop
- Keep the 0.3.7.2 long-range grid + newest short sweep (pickLoop).
- pickEven retries an empty grid slot at “last frame − step” (helps sparse KTLX/SAILS gaps).
- Track the shown frame by scan time; play dwells on the current frame before advancing.
- Legend and header use the shown frame’s product.
- showL2 won’t blank when the next key isn’t on the GPU yet.
- Re-render-after-upload re-checks product/loop length and is cancelled on Level II restart.

### Feed / backfill
- Archive fallback only when there is no live volume yet; after 5 minutes, probe the chunks bucket again.
- History “done for target” is VCP-aware whenever Message 5 is present (SAILS).
- A backfill 404 with no bytes backs off (60 s, doubling, 10 min cap) instead of marking done; adopt the listed archive key. NEXRAD hole retries re-open history like TDWR.

### Cleanup
- Prefs module for SharedPreferences + migrations.
- One alert-live path (Alerts.live / Logic.alertLive).
