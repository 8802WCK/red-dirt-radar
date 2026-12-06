package com.william.radar.nativeapp

/** v0.4.4 (dead-code gap): the old candidate-list helper Logic.loopFrames was only used by tests, so it moved here
 *  unchanged. The app's one frame-selection path is Logic.pickLoop (guarded by V044Test.wipeBugGuard...). */
object TestLoop {
    /** Candidate list (long-range + optional newest short), as Logic.loopFrames did in 0.3.7–0.4.3. */
    fun loopFrames(frames: List<Triple<String, Volume, Cut>>, mode: Int, m: Int, tdwr: Boolean): List<Triple<String, Volume, Cut>> {
        if (!tdwr || mode != Logic.TDWR_SCANS_LONG || m != L2.REF) return frames
        val long = frames.filter { Logic.tdwrLongRange(it.third, L2.REF) }
        val extra = frames.maxByOrNull { it.third.t1 }?.takeIf { !Logic.tdwrLongRange(it.third, L2.REF) }
        return if (extra == null) long else (long + extra).sortedBy { it.third.t1 }
    }
}
