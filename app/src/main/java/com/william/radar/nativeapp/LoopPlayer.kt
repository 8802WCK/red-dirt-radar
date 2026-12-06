package com.william.radar.nativeapp

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/** 0.7.5-r3 (Gemini + Claude r2 reviews S1/S2/S3/N1): the Level II loop player, pulled out of MainActivity so the screen
 *  and its tests run the same code (0.7.5-r2's tests drove a copy of the screen logic, which had a better effect order
 *  than the app). MainActivity uses [LoopPlayerState.idxNow] / [wanted] / [ahead] / [scrubTo] and [LoopPlayerEffect]. */
@Stable class LoopPlayerState {
    /** The player's index into the frame list (−1 = idle / newest). */
    var idx by mutableIntStateOf(-1)
    /** The scan time on screen. Compose state so a new frame list can retarget [idx] in the same composition. */
    var shownScan by mutableStateOf<Long?>(null)
    /** 0.7.12: true once a load has run; skips the extra 1.5 s newest dwell right when loading flips true -> false. */
    var afterLoad by mutableStateOf(false)
    /** 0.7.13-r2 (Claude F1(b)): while older frames fill in behind a playing loop, every pass starts at this scan (where
     *  the loop started) instead of the oldest frame present, which moves earlier with each prepended batch (the
     *  rejected 0.7.10 "each pass starts somewhere else"). Cleared when the fill ends: the next wrap goes to 1/N. */
    var passStart by mutableStateOf<Long?>(null)

    /** S1: the index to draw in THIS composition: retargeted by scan time, so a backfill prepend never asks the map for
     *  an older frame for one commit (0.7.5-r2 drew from the stale [idx] and fixed it one effect later). */
    fun idxNow(scans: List<Long>): Int = if (idx >= 0) Logic.Loop.holdScan(idx, shownScan, scans) else -1
    fun <T> wanted(frames: List<T>, scans: List<Long>): T? = Logic.Loop.wantedFrame(frames, idxNow(scans))
    fun <T> ahead(frames: List<T>, scans: List<Long>, playing: Boolean): T? = Logic.Loop.aheadFrame(frames, idxNow(scans), playing)

    /** N1: the scrubber writes the shown scan (0.7.5-r2 wrote a `pausedScan` nothing read, so a list refresh during a
     *  drag could snap the thumb back). */
    fun scrubTo(i: Int, scans: List<Long>) { idx = i; shownScan = scans.getOrNull(i) }

    /** S2: idle (no loop: station switch, Level II off, list shrank under 2) forgets the shown scan too, so the next
     *  loop starts on its newest frame, not mid-loop. */
    fun reset() { idx = -1; shownScan = null; passStart = null }

    /** One player step over [scans]: after a load completes with no scrubbed scan, start immediately at 1/N (oldest)
     *  since the user already watched newest during loading; otherwise stay on the shown scan (or newest), then advance. */
    fun tick(scans: List<Long>, first: Boolean, filling: Boolean = false): Int {
        val i = if (first && afterLoad && shownScan == null) {
            afterLoad = false
            0
        } else {
            afterLoad = false
            val cur = Logic.Loop.follow(shownScan, scans).takeIf { it >= 0 } ?: (scans.size - 1)
            when {
                first -> cur
                filling && passStart != null && cur == scans.lastIndex -> Logic.Loop.follow(passStart, scans).coerceAtLeast(0)
                else -> (cur + 1) % scans.size
            }
        }
        // the oldest frame present when the fill-time play began (not the newest frame it resumes on)
        passStart = if (filling) (passStart ?: scans[0]) else null
        idx = i; shownScan = scans[i]
        return i
    }
    /** 0.7.13-r2: frames actually played per pass (the pinned window while filling), so frame time follows the window,
     *  not the growing list (a pinned 10-frame window must not speed up to long-loop timing once the list passes 25). */
    fun playedFrames(scans: List<Long>, filling: Boolean): Int {
        val ps = passStart
        return if (filling && ps != null) scans.size - Logic.Loop.follow(ps, scans).coerceAtLeast(0) else scans.size
    }

    /** A new frame list: keep the index on the shown scan (also while playing). */
    fun follow(scans: List<Long>) { if (idx >= 0) { val i = Logic.Loop.holdScan(idx, shownScan, scans); if (i != idx) idx = i } }
}

/** The player's effects. [resumed] false parks the player (S3: through [Logic.Loop.playerPark]) without resetting the
 *  index; no loop resets it ([LoopPlayerState.reset]). Frame time comes from [speedMs] / [stepMs]. 0.7.11: while
 *  [loading] the player is idle on the newest frame ([Logic.Loop.playerIdle]). 0.7.13: MainActivity passes
 *  [Logic.Loop.loadHold], so [loading] is true only below the play prefix. */
@Composable fun LoopPlayerEffect(st: LoopPlayerState, scans: List<Long>, playing: Boolean, hasLoop: Boolean, resumed: Boolean,
                                 speedMs: Long, stepMs: Long, loading: Boolean, resetKey: Any? = null, filling: Boolean = false) {
    val scansNow = rememberUpdatedState(scans)
    val speedNow = rememberUpdatedState(speedMs); val stepNow = rememberUpdatedState(stepMs); val loadingNow = rememberUpdatedState(loading); val fillingNow = rememberUpdatedState(filling)
    LaunchedEffect(resetKey) { if (resetKey != null) { st.reset(); st.afterLoad = loadingNow.value } }
    // 0.7.11 / 0.7.12: [loading] is a key: the player parks on newest while loading, then starts immediately at 1/N
    // (oldest) when loading flips true -> false (while keeping the 1.5 s dwell at the wrap each cycle).
    LaunchedEffect(playing, hasLoop, resumed, loading) {
        if (loading) st.afterLoad = true
        if (Logic.Loop.playerIdle(hasLoop, loading)) { if (loading || scansNow.value.isEmpty()) st.reset(); if (!loading) st.afterLoad = false; return@LaunchedEffect }
        if (Logic.Loop.playerPark(hasLoop, resumed)) return@LaunchedEffect
        var first = true
        while (isActive && playing) {
            val times = scansNow.value; if (times.size < 2) { delay(250); continue }
            val fill = fillingNow.value
            val i = st.tick(times, first, fill); first = false
            val ms = Logic.Loop.schedule(times, Logic.Loop.frameMsFor(st.playedFrames(times, fill), speedNow.value), stepNow.value,
                dwellMs = Logic.Loop.dwellMsFor(loadingNow.value))[i]
            delay(ms)
        }
    }
    LaunchedEffect(scans) { st.follow(scans) }
}
