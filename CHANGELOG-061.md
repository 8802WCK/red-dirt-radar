# 0.6.1 (source for review; no APK)

From William's 0.6.0 phone video (TOKC REF 0.5°, Windy arrows on, Smooth soft, loop Normal) and "Not great".

## 1. Wind arrows readable over the radar
- What the video really shows: frame by frame, the arrows ARE drawn above the radar (zoomed in they sit crisply on
  top of the green echoes). Zoomed out they were 2–4 px pale-blue dashes, the same colour as the light-blue radar
  returns, so over the composite near Dallas/Shreveport they vanished and looked "under".
- Arrows now have a dark outline (a casing line under them) and a readable size at every zoom (see 2).
- Every radar and Windy layer is now added through one anchored insert (OverlayStack) that only ever uses an anchor
  that exists, then checks the real layer list. This matters because MapLibre does not fail on a missing anchor: it
  silently puts the layer on top of everything. If the order is ever wrong anyway, the Windy layers are moved back on
  top of the radar and the diagnostic report counts it ("overlay order repairs N").

## 2. Arrows thinned by zoom
- Arrows are laid out about 50 dp apart on screen at every zoom (was a fixed 45 km grid: ~11 dp apart at zoom 4).
- Length 14–42 dp by speed; calm (< 2 kt) not drawn. At most 1,681 arrows around the camera.
- Rebuilt only when the camera stops and the zoom moved half a step or the map moved 8+ arrow spacings; built from the
  HRRR grids already in memory, no new download.

## 3. Readout follows the loop
- A tap keeps its point; the Level II value and its scan time are taken from the frame on screen as the loop plays
  (was frozen at the frame tapped). One gate lookup per frame change, nothing per crossfade tick.

## Version
versionCode 29, versionName 0.6.1.

## r1 (Chief of Staff: PASS, three small cleanups folded in at William's request)
- Arrow rebuilds after a zoom or pan no longer re-make and re-upload the 640 KB temperature/CAPE image; it is sent only
  when it really changes (new HRRR run, field or place) or the map is rebuilt.
- The camera position read by the Windy background job is marked @Volatile.
- Each layer operation reads the map's layer list once at the start and once for the order check at the end (was twice
  per layer: 18 reads for a 9-tile Level II frame, now 2).

## 0.6.1 final (Claude's minor items, folded in before the build)
- Wind arrows: the lattice is laid out in Web Mercator (screen) space and each arrow is sized at its own latitude, so arrows have the same spacing and length on screen from the Gulf to Canada at low zoom (r1 used the camera latitude: ~24 % bigger near Canada, ~9 % smaller on the Gulf at z4).
- Wind arrows zoomed in: minimum ground spacing 3 km (HRRR native, was 9 km), so ~50 dp holds down to about z10.5 (was ~144 dp at z10, ~580 dp at z12). Built from the cached grids, no new downloads.
- WindyLoader no longer builds the unused fixed 45 km arrow layout on every load; `Out.arrows` builds it lazily if anything asks.
- OverlayStack.batch checks/repairs the layer order only after a successful operation; a throwing operation propagates its own exception.
- The overlay-order diagnostic clears its last violation once the order is verified good.
