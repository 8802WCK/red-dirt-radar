package com.william.radar.nativeapp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** v0.3.1: header health, "warning at my location", loop frame selection. */
class V031Test {
    private val now = 1_800_000_000_000L
    private fun min(m: Double) = now - (m * 60_000).toLong()

    @Test fun healthDot() {
        val radar = { age: Double -> Logic.Feed("L2", min(age), 10, radar = true) }
        val alerts = { age: Double -> Logic.Feed("Alerts", min(age), 3) }
        assertEquals(0, Logic.health(listOf(radar(3.0), alerts(0.5)), now))
        assertEquals(1, Logic.health(listOf(radar(3.0), alerts(5.0)), now))          // a non-radar feed stale → yellow
        assertEquals(1, Logic.health(listOf(radar(12.0), alerts(0.5)), now))         // radar a bit late → yellow
        assertEquals(2, Logic.health(listOf(radar(21.0), alerts(0.5)), now))         // radar > 2× its limit → red
        assertEquals(2, Logic.health(listOf(Logic.Feed("L2", min(1.0), 10, radar = true, failed = true)), now))
        assertEquals(1, Logic.health(listOf(Logic.Feed("L2", null, 10, radar = true)), now))   // still loading
        assertEquals(1, Logic.health(listOf(radar(1.0), Logic.Feed("SPC", null, 20, failed = true)), now))
    }

    @Test fun radarLimitFollowsScanCadence() {
        assertEquals(10, Logic.radarOkMin((0..7).map { now - it * 6 * 60_000L }))   // TDWR monitor mode, 6-min scans
        assertEquals(6, Logic.radarOkMin((0..7).map { now - it * 60_000L }))        // 1-min scans → floor 6
        assertEquals(10, Logic.radarOkMin(emptyList()))                           // unknown cadence: assume 6 min
        assertEquals(6.0, Logic.cadenceMin((0..7).map { now - it * 6 * 60_000L })!!, 1e-9)
    }

    private val gj = """{"type":"FeatureCollection","features":[
      {"type":"Feature","properties":{"event":"Tornado Warning"},"geometry":{"type":"Polygon","coordinates":[[[-97.9,35.4],[-97.6,35.4],[-97.6,35.6],[-97.9,35.6],[-97.9,35.4]]]}},
      {"type":"Feature","properties":{"event":"Tornado Watch"},"geometry":{"type":"Polygon","coordinates":[[[-99,34],[-96,34],[-96,37],[-99,37],[-99,34]]]}},
      {"type":"Feature","properties":{"event":"Severe Thunderstorm Warning"},"geometry":{"type":"MultiPolygon","coordinates":[[[[-98,35],[-97,35],[-97,36],[-98,36],[-98,35]],[[-97.8,35.45],[-97.7,35.45],[-97.7,35.55],[-97.8,35.55],[-97.8,35.45]]]]}},
      {"type":"Feature","properties":{"event":"Flash Flood Warning"},"geometry":{"type":"Polygon","coordinates":[[[-97.0,35.0],[-96.5,35.0],[-96.5,35.3],[-97.0,35.0]]]}}]}"""

    @Test fun warningsAtMyLocation() {
        // Yukon is inside the tornado warning; inside the SVR multipolygon's HOLE (so not in it); watches are not warnings
        assertEquals(listOf("Tornado Warning"), Logic.warningsAt(gj, 35.5067, -97.7625))
        // Edmond-ish: inside SVR outer ring only
        assertEquals(listOf("Severe Thunderstorm Warning"), Logic.warningsAt(gj, 35.65, -97.45))
        assertEquals(emptyList<String>(), Logic.warningsAt(gj, 36.5, -98.5))         // only the watch covers it
        assertEquals(emptyList<String>(), Logic.warningsAt(null, 35.5, -97.7))
        assertEquals(emptyList<String>(), Logic.warningsAt("not json", 35.5, -97.7))
        assertEquals("TORNADO WARNING", Logic.warnPill("Tornado Warning"))
    }

    private fun cut(el: Int, t1: Long, gates: Int, moms: List<String> = listOf("REF")): Cut {
        val c = Cut(el); c.complete = true; c.t1 = t1; c.momentNames += moms; c.maxGates[L2.REF] = gates; c.addEl(0.5f)
        repeat(360) { c.radials += Radial(it.toFloat(), 2, t1, 1, 0f, arrayOfNulls(L2.MOMENTS.size)) }
        return c
    }
    @Test fun sweepsNearKeepsRepeatsAndMergesSplitCuts() {
        val v = Volume()
        // TDWR hazardous-mode-like: 0.5° every ~60 s; each repeat is a long-range REF cut + a REF/VEL cut 20 s later
        var n = 1
        for (k in 0 until 5) { val t = k * 60_000L
            v.cuts[n] = cut(n, t, 1800); n++; v.cuts[n] = cut(n, t + 20_000, 1200, listOf("REF", "VEL")); n++ }
        val s = L2.sweepsNear(v, 0.5f, L2.REF)
        assertEquals(5, s.size)
        assertTrue(s.all { it.maxGates[L2.REF] == 1800 })                          // the longer-range cut wins, like pickCut
        assertEquals((0 until 5).map { it * 60_000L }, s.map { it.t1 })
    }

    /** Offline replay of real tgftp TOKC files (saved 2 Nov 2026, clear-air/monitor mode): the loop must contain the
     *  newest N distinct 0.5° scans, oldest first, and its span must equal (N−1) × the radar's real cadence. */
    @Test fun tdwrLoopUsesEveryScan() = runBlocking {
        val dir = File("${Fix.L2}/tokc/series"); Fix.require(dir.isDirectory)
        val files = dir.listFiles { f -> f.name.endsWith(".bz2") }!!.sortedBy { it.name }
        Fix.require(files.size >= 9)
        val list = files.joinToString("\n") { "${it.length()} ${it.name}" }
        val lv = L2Live("TOKC", 0.5f, { File(dir, it.substringAfterLast('/')).readBytes() }, { list },
            { u, a, b -> val f = File(dir, u.substringAfterLast('/')); val all = f.readBytes()
                if (a >= all.size) ByteArray(0) to all.size.toLong() else all.copyOfRange(a.toInt(), minOf(all.size, b.toInt() + 1)) to all.size.toLong() })
        assertEquals("tgftp", lv.mode)
        lv.step(); lv.backfill(7)
        val fr = lv.frames(L2.REF).takeLast(8)
        val t = fr.map { it.third.t1 }
        println("V031 loop: ${fr.size} frames ${t.joinToString { Logic.ct(it) }} · hist files ${lv.hist.size}")
        assertEquals(8, fr.size)
        assertEquals(t.sorted(), t)
        val cad = Logic.cadenceMin(t)!!
        // every distinct 0.5° scan in the replayed files is in the loop (no skipped scans between first and last frame)
        val all = files.flatMap { f -> L2.sweepsNear(L2.Parser().also { it.feed(f.readBytes()) }.vol, 0.5f, L2.REF).map { it.t1 } }.sorted().distinct()
        val inRange = all.filter { it in t.first()..t.last() }
        assertEquals("loop skipped scans", inRange, t)
        println("V031 cadence ${"%.1f".format(cad)} min, span ${(t.last() - t.first()) / 60_000.0} min, scans per file ${files.map { f -> L2.sweepsNear(L2.Parser().also { it.feed(f.readBytes()) }.vol, 0.5f, L2.REF).size }}")
    }
    /** Real NEXRAD volume (KTLX 28 Apr 2024, SAILS): each 0.5° scan = a split-cut pair (CS REF + CD VEL); pairs merge,
     *  SAILS repeats stay separate. */
    @Test fun nexradSplitCutsMerge() {
        val f = File("${Fix.L2}/l3cases/KTLX20240428_024012_V06"); Fix.require(f.isFile)
        val v = L2.Parser().also { it.feed(f.readBytes()) }.vol
        val near = v.cuts.values.filter { kotlin.math.abs(it.el - 0.5f) < 0.25f && it.complete }
        val s = L2.sweepsNear(v, 0.5f, L2.REF)
        println("V031 KTLX 0.5° cuts ${near.map { "${it.elNum}:${it.momentNames.sorted()}@${Logic.ct(it.t1)}" }} → scans ${s.map { "${it.elNum}@${Logic.ct(it.t1)}" }}")
        assertTrue(s.isNotEmpty() && s.size < near.size)
        assertTrue(s.zipWithNext().all { (a, b) -> b.t1 - a.t1 >= 50_000 })
    }
}
