package com.william.radar.nativeapp

/** v0.4.4-r2: the composite operations the screen needs from RadarMap. RadarMap implements it; tests use a fake, so the
 *  "setComposite, then sync the frame to the Level II loop" order is unit-tested (it was a source-text grep in V0363Test). */
interface CompositeTarget {
    fun setComposite(on: Boolean, bust: Long, minutes: List<Int> = Logic.FRAME_MINUTES, compValid: Long? = null, newestRelative: Boolean = false, looping: Boolean = false)
    val frameCount: Int
    val frameMinutes: List<Int>
    fun hideComposite()
    fun showFrame(i: Int)
}

/** v0.4.4-r2: composite rebuild + loop sync, moved out of MainActivity / MapController unchanged. */
class CompositeSync(private val target: () -> CompositeTarget?) {
    /** Result of a composite sync: the composite frame time and the label for the header (null time = hidden). */
    data class CompSync(val time: Long?, val label: String)

    /** v0.3.6 (F6) / v0.3.7.2: while the Level II loop plays, show the composite frame nearest the shown Level II scan within
     *  COMP_HOLD_MS, or hide it. Returns null when there is nothing to do (same early return as 0.4.3). */
    fun sync(l2Looping: Boolean, showComp: Boolean, compValid: Long?, shownScan: Long?): CompSync? {
        val r = target() ?: return null
        if (!l2Looping || !showComp || r.frameCount == 0) return null
        val mins = r.frameMinutes
        val i = Logic.compFrameHold(compValid, shownScan, mins)
        if (i == null) { r.hideComposite(); return CompSync(null, "hidden (no frame within hold)") }
        r.showFrame(i)
        return if (compValid != null) { val t = compValid - mins[i] * 60_000L; CompSync(t, Logic.ct(t)) } else null
    }

    /** v0.3.6.3 item 6: rebuild the composite layers, THEN sync the frame to the shown Level II scan (setComposite alone
     *  never shows the newest while looping, so without this sync the composite would sit on a stale or no frame). */
    fun set(on: Boolean, bust: Long, minutes: List<Int>, compValid: Long?, newestRelative: Boolean, looping: Boolean,
            showComp: Boolean, shownScan: Long?): CompSync? {
        val r = target() ?: return null
        r.setComposite(on, bust, minutes, compValid, newestRelative, looping)
        return sync(looping, showComp, compValid, shownScan)
    }
}
