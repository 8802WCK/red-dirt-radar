package com.william.radar.nativeapp

import org.junit.Assert.*
import org.junit.Test

/** v0.4.5: version, the GPU feasibility rule (item 2), and the parked items that are pure logic: the 3 dB excess boundary
 *  of the interference mask, the spoke cluster width in degrees, and the startup notification prompt. */
class V045Test {
    /** v0.5.0: was versionIs045 (exact 26 / 0.4.5); the exact check moved to V050Test.versionIs050 (0.4.4 precedent). */
    @Test fun versionIs045OrLater() {
        assertTrue("versionCode ${BuildConfig.VERSION_CODE} must be ≥ 26", BuildConfig.VERSION_CODE >= 26)
        val (a, b, c) = BuildConfig.VERSION_NAME.substringBefore('-').split('.').take(3).map { it.toInt() }
        assertTrue(BuildConfig.VERSION_NAME, a > 0 || b > 4 || (b == 4 && c >= 5))
    }

    // ------------------------------------------------------------------ GPU feasibility (item 2)
    private val pixel = GpuProbe.Caps(3, 2, "Mali-G715", 8192, highpFragment = true, colorBufferFloat = true)

    @Test fun gpuRuleAcceptsAModernPhoneGpu() {
        val v = GpuProbe.decide(pixel)
        assertTrue(v is GpuProbe.Verdict.Ok)
        assertEquals("GPU: OK for smoothed radar · Mali-G715 · GLES 3.2 · max texture 8192 · float targets", v.line)
        assertTrue(GpuProbe.decide(pixel.copy(colorBufferFloat = false)) is GpuProbe.Verdict.Ok)
        assertTrue("exactly the needed size is enough", GpuProbe.decide(pixel.copy(maxTextureSize = GpuProbe.NEED_GATES)) is GpuProbe.Verdict.Ok)
    }

    @Test fun gpuRuleRejectsEachMissingCapability() {
        fun no(c: GpuProbe.Caps?) = GpuProbe.decide(c).let { assertTrue("$c → $it", it is GpuProbe.Verdict.No); (it as GpuProbe.Verdict.No).reason }
        assertEquals("no OpenGL ES context", no(null))
        assertEquals("OpenGL ES 2.0; needs 3.0", no(pixel.copy(glesMajor = 2, glesMinor = 0)))
        assertEquals("max texture 1831 < 1832", no(pixel.copy(maxTextureSize = 1831)))
        assertEquals("no highp float in fragment shaders", no(pixel.copy(highpFragment = false)))
        assertTrue(no(pixel.copy(renderer = "Google SwiftShader")).startsWith("software renderer"))
        assertTrue(no(pixel.copy(renderer = "llvmpipe (LLVM 15)")).startsWith("software renderer"))
        assertTrue(GpuProbe.decide(null).line.endsWith("CPU renderer stays"))
        assertEquals("GPU: check off (Layers → Advanced)", GpuProbe.Verdict.NotRun.line)
    }

    @Test fun gpuProbeRunsOnceAndSurvivesAFailingProbe() {
        GpuProbe.resetForTest()
        var n = 0
        val a = GpuProbe.verdict { n++; throw IllegalStateException("EGL lost") }
        assertTrue("a crashing probe is 'not suitable', not a crash", a is GpuProbe.Verdict.No)
        assertSame(a, GpuProbe.verdict { n++; pixel }); assertEquals("probed once per process", 1, n)
        GpuProbe.resetForTest()
        assertTrue(GpuProbe.verdict { pixel } is GpuProbe.Verdict.Ok)
        GpuProbe.resetForTest()
        // on the box (plain JVM, android.jar stubs) there is no EGL: the real probe returns null, never throws
        assertNull(GpuProbe.probe())
        GpuProbe.resetForTest()
    }

    // ------------------------------------------------------------------ parked: startup notification prompt
    @Test fun notificationPromptAtStartup() {
        assertTrue(Logic.askNotifyAtStart(33, warnOn = true, canNotify = false, alreadyAsked = false))
        assertTrue(Logic.askNotifyAtStart(35, true, false, false))
        assertFalse("below Android 13 there is no runtime permission", Logic.askNotifyAtStart(32, true, false, false))
        assertFalse("alerts off: don't ask", Logic.askNotifyAtStart(35, false, false, false))
        assertFalse("already granted", Logic.askNotifyAtStart(35, true, true, false))
        assertFalse("asked once already: never nag", Logic.askNotifyAtStart(35, true, false, true))
    }

    // ------------------------------------------------------------------ parked: 3 dB boundary + cluster width in degrees
    /** Synthetic REF cut: [nAz] radials evenly spaced, 800 gates × 250 m; [dbz] gives the value (null = empty). */
    private fun cut(nAz: Int, dbz: (ri: Int, g: Int) -> Float?): Cut {
        val c = Cut(1); val ng = 800
        c.complete = true; c.kept = true; c.momentNames += "REF"; c.maxGates[L2.REF] = ng; c.addEl(0.5f)
        for (ri in 0 until nAz) {
            val d8 = ByteArray(ng) { g -> dbz(ri, g)?.let { v -> (66 + 2 * v).toInt().toByte() } ?: 0 }
            val moms = arrayOfNulls<Moment>(L2.MOMENTS.size); moms[L2.REF] = Moment(ng, 0, 250, 2f, 66f, d8, null)
            c.radials += Radial(ri * 360f / nAz, if (nAz == 720) 1 else 2, 0L, 0, 0f, moms)
        }
        return c
    }
    private fun visible(c: Cut, ri: Int, gates: IntRange): Int { val mo = c.radials[ri].moms[L2.REF]!!; val mk = L2.spikeMask(c, L2.REF)
        return gates.count { mo.filled(it) && !mk.masked(ri, it) } }

    /** A spoke on one radial from 30 to 200 km over a 30–100 km field of weaker echo on every radial (so the spoke's
     *  neighbours are filled there and only the excess rule can mask it); beyond 100 km the neighbours are empty. */
    private fun excessCut(nAz: Int, spoke: Int, excess: Float, base: Float = 20f) = cut(nAz) { ri, g ->
        when { ri == spoke && g in 120 until 800 -> base + excess; g in 120 until 400 -> base; else -> null } }

    @Test fun excessRuleBoundaryAtExactly3dB() {
        for (nAz in listOf(360, 720)) {
            val spoke = nAz * 300 / 360
            // 2.5 dB: under the rule — the 30–94 km stretch (neighbours filled) stays; the empty-neighbour far part goes
            val c25 = excessCut(nAz, spoke, 2.5f)
            assertEquals("$nAz radials, +2.5 dB: 30–94 km kept", 256, visible(c25, spoke, 120 until 376))
            assertEquals("$nAz radials, +2.5 dB: beyond 102 km masked", 0, visible(c25, spoke, 408 until 800))
            // 3.0 dB: exactly at SPIKE_EXCESS_DB (≥) — masked along with the rest of the spoke
            val c30 = excessCut(nAz, spoke, 3.0f)
            assertEquals("$nAz radials, +3.0 dB: masked from 30 km", 0, visible(c30, spoke, 120 until 800))
            val c35 = excessCut(nAz, spoke, 3.5f)
            assertEquals("$nAz radials, +3.5 dB: masked", 0, visible(c35, spoke, 120 until 800))
            // the weaker field around it is never touched
            for (c in listOf(c25, c30, c35)) assertEquals("$nAz: neighbours untouched", 280, visible(c, spoke + 1, 0 until 800))
            assertEquals("SPIKE_EXCESS_DB unchanged", 3.0f, L2.SPIKE_EXCESS_DB)
        }
    }

    @Test fun clusterWidthIsInDegrees() {
        assertEquals("TDWR 1° radials: 3 (same as 0.4.4)", 3, L2.spikeMaxCluster(1.0f))
        assertEquals("super-res 0.5°: 6 radials = 3°", 6, L2.spikeMaxCluster(0.5f))
        assertEquals(1, L2.spikeMaxCluster(2.0f))
        fun spokeCut(nAz: Int, width: Int) = cut(nAz) { ri, g -> if (ri in 200 until 200 + width && g in 40 until 800) 40f else null }
        fun maskedFar(c: Cut, width: Int) = (200 until 200 + width).sumOf { ri -> 680 - visible(c, ri, 120 until 800) }
        // 0.5° super-res: a 2°-wide spoke (4 radials) was NOT a candidate in 0.4.4 (cap 3 radials); now it is masked
        assertEquals("0.5°: 4-radial (2°) spoke masked", 4 * 680, maskedFar(spokeCut(720, 4), 4))
        assertEquals("0.5°: 6-radial (3°) spoke masked", 6 * 680, maskedFar(spokeCut(720, 6), 6))
        assertEquals("0.5°: 7 radials (3.5°) is too wide → kept", 0, maskedFar(spokeCut(720, 7), 7))
        // 1° TDWR: unchanged — 3 radials masked, 4 kept
        assertEquals("1°: 3-radial spoke masked", 3 * 680, maskedFar(spokeCut(360, 3), 3))
        assertEquals("1°: 4-radial spoke kept (as 0.4.4)", 0, maskedFar(spokeCut(360, 4), 4))
    }
}
