# Red Dirt Radar 0.3.8.1 (versionCode 20)

Fix-build after Claude held 0.3.8. Composite gate no longer double-draws while looping; orphan/stuck composite layers cleared; chunks feed falls back to archive after 3 consecutive failures with a real chunk probe; COMP_AHEAD 20-min rule removed (F6); SAILS full download limited to hole retries; pickEven empty-slot retry only at k==0; UI follows the L2 key the map actually shows; Prefs cfgv→N0B migration order fixed.

## Fixes
- CompGate: gate only for cold layers, never while looping; orphans removed on tick; hide/off clears deferred
- L2Live: FAIL_TO_ARCHIVE=3; probe GETs a chunk; archiveSince reset on failed probe
- COMP_AHEAD deleted; hold remains COMP_HOLD_MS via compFrameHold
- Hist.doneForTarget: full SAILS only on hole/retired; normal backfill first 0.5° cut
- pickEven retry k==0 only
- displayedL2Key drives header/legend/readout
- Prefs.siteProd before ensureCfgv; markBaseMigrated removed
- Backoff log prints delay used

## Tests
- V0381Test (CompGate + archive/probe/stickiness/backoff/dwell)
- Restored V035 hole, V0363 exact keep, V036Sim 10 s, V036Test.compFrameFor
- ktlxChunksReplay actually replays chunks
