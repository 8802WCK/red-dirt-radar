package com.william.radar.nativeapp

import android.os.Looper
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** v0.5.0: Smooth / Classic through the real RadarVm on the recorded Nov 3 TOKC tgftp loop: frames drawn Smooth when
 *  asked (render signature, diagnostic line), switching to Classic re-draws the loop, the tap readout is the real gate in
 *  both, a failing smooth draw falls back to Classic for the session without losing a frame, and the preference default. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class V050AndroidTest {
    private fun idleUntil(timeoutMs: Long, done: () -> Boolean): Boolean =
        TestIdle.until(timeoutMs, tick = { shadowOf(Looper.getMainLooper()).idle() }, done = done)
    private fun replayVm(): RadarVm {
        val dir = File(Fix.L2, "v037/tgftp"); Fix.require("TOKC tgftp Nov 3 2026 (v037)", dir.isDirectory)
        val files = dir.listFiles()!!.filter { it.name.endsWith(".bz2") }.sortedBy { it.name }
        val bytes = files.associate { it.name to it.readBytes() }
        val now = V0362Replay.ms(files.last().name.removePrefix("TOKC_").removeSuffix(".bz2")) + 8 * 60_000L
        return RadarVm().also { vm -> vm.liveFactory = { icao, tilt, log ->
            L2Live(icao, tilt, { throw HttpError(404) }, { _ -> bytes.entries.joinToString("\n") { "${it.value.size} ${it.key}" } },
                { u, a, b -> val f = bytes[u.substringAfterLast('/')] ?: throw HttpError(404)
                    if (a >= f.size) ByteArray(0) to a else f.copyOfRange(a.toInt(), minOf(f.size.toLong(), b + 1).toInt()) to f.size.toLong() },
                clock = { now }, log = log) } }
    }
    private val N = 4
    private fun configure(vm: RadarVm, prod: Int, smooth: Boolean) =
        vm.configureL2(true, "TOKC", 35.276, -97.510, prod, 0.5f, N, true, null, Logic.Loop.STEP_MS, Logic.TDWR_SCANS_LONG, spikeFilter = true, smooth = smooth)
    private fun published(vm: RadarVm, smooth: Boolean) = idleUntil(120_000) {
        vm.l2Frames.size >= N && vm.l2Loading == null && vm.l2Frames.all { it.smooth == smooth } }
    private fun stop(vm: RadarVm) { vm.configureL2(false, "TOKC", 35.276, -97.510, L2.REF, 0.5f, N, true, null); shadowOf(Looper.getMainLooper()).idle() }

    @Test fun smoothLoopThenClassicSameReadout() {
        val vm = replayVm()
        try {
            configure(vm, L2.REF, smooth = true)
            assertTrue("smooth loop published (${vm.l2Frames.size}, '${vm.l2Status}')", published(vm, true))
            assertTrue(vm.smoothActive); assertNull(vm.smoothFallback)
            assertTrue(vm.l2Frames.all { it.sig.endsWith("/s=true") })
            assertTrue(vm.diagLines()[2], vm.diagLines()[2].endsWith("(Smooth)"))
            val f = vm.l2Frame!!
            val pts = listOf(0.3 to 0.0, -0.2 to 0.25, 0.5 to -0.4, 0.05 to 0.05)
            val smoothRead = pts.map { (dy, dx) -> vm.l2Sample(f.lat + dy, f.lon + dx, f) }
            assertTrue(smoothRead.all { it != null && it.contains("from TOKC") })
            // the readout is the real gate: exactly what L2.sampleGate gives for that pixel's gate
            for ((i, p) in pts.withIndex()) { val g = L2.sampleGate(f.cut, L2.REF, f.lat, f.lon, f.lat + p.first, f.lon + p.second, f.ai, f.filter)!!
                assertEquals(RadarVm.readoutText(L2.REF, g, Logic.distKm(f.lat, f.lon, f.lat + p.first, f.lon + p.second), f.icao, f.scan), smoothRead[i]) }
            val smoothKeys = vm.l2Frames.map { it.key }; val scans = vm.l2Frames.map { it.scan }
            configure(vm, L2.REF, smooth = false)
            assertTrue("classic loop published", published(vm, false))
            assertTrue("every frame drawn again", vm.l2Frames.none { it.key in smoothKeys })
            assertEquals(scans, vm.l2Frames.map { it.scan })
            assertTrue(vm.l2Frames.all { it.sig.endsWith("/s=false") })
            val g = vm.l2Frame!!
            assertEquals("same readout text in Classic", smoothRead, pts.map { (dy, dx) -> vm.l2Sample(g.lat + dy, g.lon + dx, g) })
            assertTrue(vm.diagLines()[2], vm.diagLines()[2].endsWith("(CPU)"))
        } finally { stop(vm) }
    }

    @Test fun failingSmoothDrawFallsBackToClassicForTheSession() {
        val vm = replayVm()
        var calls = 0
        // r2: every Classic draw is recorded, so a frame drawn in Classic twice (the 0.5.0 re-pass) would show up
        val classic = ArrayList<String>()
        vm.renderer = object : RadarRenderer {
            override val name = "CPU"; override val ownsTextures = false
            override suspend fun draw(tiles: List<L2.Tile>, c: Cut, m: Int, lat: Double, lon: Double, lut: IntArray, ai: IntArray, filter: Boolean) {
                synchronized(classic) { classic += "${c.elNum}/${c.t1}/${c.radials.size}/${tiles[4].w}" }; CpuRenderer.draw(tiles, c, m, lat, lon, lut, ai, filter) }
        }
        vm.smoothRenderer = object : RadarRenderer {
            override val name = "Smooth"; override val ownsTextures = false
            override suspend fun draw(tiles: List<L2.Tile>, c: Cut, m: Int, lat: Double, lon: Double, lut: IntArray, ai: IntArray, filter: Boolean) { calls++; throw IllegalStateException("GPU said no") }
        }
        try {
            configure(vm, L2.VEL, smooth = true)
            assertTrue("classic loop published after the fallback", published(vm, false))
            assertEquals("tried once, then Classic for the session", 1, calls)
            assertEquals("smooth drawing failed: IllegalStateException", vm.smoothFallback)
            assertEquals(vm.smoothFallback, vm.smoothFallbackUi)
            assertFalse(vm.smoothActive)
            assertTrue("the loop was drawn again in Classic", vm.l2Frames.all { it.sig.endsWith("/s=false") })
            assertTrue(vm.log.last(20).any { it.contains("smooth off: smooth drawing failed") })
            assertFalse(RenderMode.decide(true, vm.smoothFallbackUi).smooth)
            assertTrue(classic.size >= N)
            assertEquals("no frame drawn in Classic twice (r2: Classic frames of the stopped pass are reused)",
                emptyMap<String, Int>(), classic.groupingBy { it }.eachCount().filterValues { it > 1 })
        } finally { stop(vm) }
    }

    /** r2 (Claude MF-1): the slow-draw guard counts the DRAW only. A dealias / SRV step slower than the limit leaves
     *  Smooth on; a draw slower than the limit still switches it off. Guard at the real 2.5 s, one strike. */
    @Test fun slowDealiasOrSrvDoesNotTripTheGuard() {
        for (prod in listOf(L2.VEL, L2.P_SRV)) {
            val vm = replayVm(); var slowSteps = 0
            vm.slowGuard = RenderMode.SlowGuard(strikes = 1)
            vm.deriveVel = { c, d, mot, f -> slowSteps++; Thread.sleep(RenderMode.SLOW_MS + 500); L2.deriveVel(c, d, mot, filter = f) }
            try {
                if (prod == L2.P_SRV) vm.configureL2(true, "TOKC", 35.276, -97.510, prod, 0.5f, N, true, L2.Motion.fromDirSpeed(240.0, 35.0), Logic.Loop.STEP_MS, Logic.TDWR_SCANS_LONG, spikeFilter = true, smooth = true)
                else configure(vm, prod, smooth = true)
                assertTrue("${L2.TABLES[prod].name}: smooth loop published", idleUntil(180_000) { vm.l2Frames.size >= N && vm.l2Loading == null && vm.l2Frames.all { it.smooth } })
                assertTrue("the slow step really ran ($slowSteps)", slowSteps >= N)
                assertNull("${L2.TABLES[prod].name}: a slow dealias/SRV step is not a slow draw", vm.smoothFallback)
                assertTrue(vm.smoothActive)
            } finally { stop(vm) }
        }
    }
    /** r3: the state behind a "not published" failure: frame count, each frame's sig suffix, loading, fallback, status, the last 10 log lines. */
    private fun diag(vm: RadarVm) = "classic loop after the slow draw: l2Frames.size=${vm.l2Frames.size}, sig suffixes=" +
        vm.l2Frames.map { it.sig.substringAfterLast('/') } + ", l2Loading=${vm.l2Loading}, smoothFallback=${vm.smoothFallback}, " +
        "l2Status='${vm.l2Status}', log.last(10)=" + vm.log.last(10).joinToString(" | ")
    @Test fun slowDrawStillTripsTheGuard() {
        val vm = replayVm()
        vm.slowGuard = RenderMode.SlowGuard(strikes = 1)
        vm.smoothRenderer = object : RadarRenderer {
            override val name = "Smooth"; override val ownsTextures = false
            override suspend fun draw(tiles: List<L2.Tile>, c: Cut, m: Int, lat: Double, lon: Double, lut: IntArray, ai: IntArray, filter: Boolean) {
                Thread.sleep(RenderMode.SLOW_MS + 500); SmoothRenderer.draw(tiles, c, m, lat, lon, lut, ai, filter) }
        }
        try {
            configure(vm, L2.REF, smooth = true)
            // r3 (Claude r2 / Gemini r2 #7): the VM state goes in the message so a recurrence can be diagnosed; the 120 s wait is unchanged
            val classic = published(vm, false)
            assertTrue(diag(vm), classic)
            assertTrue(vm.smoothFallback, vm.smoothFallback!!.startsWith("drawing took over 2.5 s"))
            assertFalse(vm.smoothActive)
        } finally { stop(vm) }
    }

    @Test fun smoothIsTheDefaultLook() {
        val p = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>().getSharedPreferences("v050", 0)
        assertTrue(Prefs.smoothRadar(p))
        assertFalse("r2: the GPU check stays opt-in (Smooth no longer runs it)", Prefs.gpuCheck(p))
        p.edit().putBoolean("smoothRadar", false).commit(); assertFalse(Prefs.smoothRadar(p))
    }
}
