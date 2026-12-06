package com.william.radar.nativeapp

import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** 0.7.4 beta: pure-logic and decoder tests (Android-side tests are in V074AndroidTest). */
class V074Test {
    // ---------------------------------------------------------------- decoder buffer pooling
    /** Everything a decoded volume holds, radial by radial and gate by gate (raw codes), as one string hash list. */
    private fun fingerprint(v: Volume): List<String> {
        val out = ArrayList<String>()
        out += "${v.icao}/${v.lat}/${v.lon}/${v.heightM}/${v.vcp}/${v.vcpEl?.toList()}/${v.nyqEst}/${v.complete}"
        for (c in v.cuts.values) {
            out += "cut ${c.elNum} el=${c.el} n=${c.count} t=${c.t0}-${c.t1} complete=${c.complete} kept=${c.kept} m=${c.momentNames.sorted()} g=${c.maxGates.toList()} r=${c.radials.size}"
            var h = 17L
            for (r in c.radials) {
                h = h * 31 + r.az.toBits(); h = h * 31 + r.time; h = h * 31 + r.status; h = h * 31 + r.nyq.toBits(); h = h * 31 + r.azRes
                for (m in r.moms) { if (m == null) { h = h * 31 + 7; continue }
                    h = h * 31 + m.ng; h = h * 31 + m.first; h = h * 31 + m.gs; h = h * 31 + m.scale.toBits(); h = h * 31 + m.offset.toBits()
                    for (g in 0 until m.ng) h = h * 31 + m.raw(g) }
            }
            out += "radials ${c.elNum}: $h"
        }
        return out
    }
    private fun decode(b: ByteArray, pooled: Boolean, piece: Int = 1_500_000, keepEl: (Float) -> Boolean = { true }): L2.Parser {
        val p = L2.Parser(keepEl); p.pooled = pooled
        var i = 0; while (i < b.size) { val n = minOf(piece, b.size - i); p.feed(b.copyOfRange(i, i + n)); i += n }
        return p
    }
    private fun allocated(f: () -> Unit): Long {
        val tb = java.lang.management.ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        val t = Thread.currentThread().id; val a0 = tb.getThreadAllocatedBytes(t); f(); return tb.getThreadAllocatedBytes(t) - a0
    }
    private fun realVolumes(): List<File> {
        val l2 = File(Fix.L2)
        val fs = listOf(File(l2, "kama/KAMA20261122_061745_V06"), File(l2, "kama/KAMA20261122_064435_V06"), File(l2, "v036/KTLX20261102_111314_V06")) +
            ((File(l2, "today").listFiles() ?: emptyArray()).filter { it.name.startsWith("KTLX") && it.name.endsWith("_V06") }.sortedBy { it.name }.take(2))
        Fix.require("KAMA Nov 22 + KTLX Nov 2 volumes", fs.size == 5 && fs.all { it.isFile })
        return fs
    }

    /** The pooled path gives the identical volume (every radial, every gate) on real KAMA (VCP 34) and KTLX files, fed
     *  whole, in the backfill's 1.5 MB Range pieces, and in odd 333 kB pieces, with and without a tilt filter. */
    @Test fun pooledDecoderGivesTheIdenticalVolume() {
        for (f in realVolumes() + Fix.file(Fix.KTLX_1101)) {
            val b = f.readBytes()
            for (piece in listOf(b.size, 1_500_000, 333_333)) for (filter in listOf(false, true)) {
                val k: (Float) -> Boolean = if (filter) L2Live.keepFor(0.5f) else { _ -> true }
                val a = decode(b, false, piece, k); val p = decode(b, true, piece, k)
                assertEquals("${f.name} piece=$piece filter=$filter", fingerprint(a.vol), fingerprint(p.vol))
                assertEquals(a.records, p.records); assertEquals(a.warnings, p.warnings)
                assertEquals("${f.name}: every record through the reused buffer", p.records, p.pooledRecords)
            }
        }
    }
    /** Corrupt data still goes through the 0.3.0 recovery: a damaged record in the middle and a truncated tail. */
    @Test fun pooledDecoderFallsBackOnDamagedRecords() {
        val b = realVolumes().first().readBytes()
        val bad = b.copyOf(); for (i in 600_000 until 600_400) bad[i] = 0x55   // inside a bzip2 stream
        val cut = b.copyOf(b.size - 20_000)
        for (x in listOf(bad, cut)) {
            val a = decode(x, false); val p = decode(x, true)
            assertEquals(fingerprint(a.vol), fingerprint(p.vol)); assertEquals(a.records, p.records); assertEquals(a.warnings, p.warnings)
            assertEquals(a.lastWarning, p.lastWarning)
        }
        assertTrue("the damaged record was reported", decode(bad, true).warnings > 0)
    }
    /** Before/after: bytes allocated and time to decode real volumes in 1.5 MB pieces (backfill), old vs pooled. */
    @Test fun pooledDecoderAllocatesFarLess() {
        val fs = realVolumes(); val bs = fs.map { it.readBytes() }
        repeat(2) { bs.forEach { decode(it, false); decode(it, true) } }   // warm up
        var old = 0L; var new = 0L; var tOld = 0L; var tNew = 0L
        for (b in bs) {
            val t0 = System.nanoTime(); old += allocated { decode(b, false) }; tOld += System.nanoTime() - t0
            val t1 = System.nanoTime(); new += allocated { decode(b, true) }; tNew += System.nanoTime() - t1
        }
        val inMb = bs.sumOf { it.size } / 1e6
        println("V074 decoder pooling, ${bs.size} real volumes (%.1f MB): allocated %.0f MB → %.0f MB; time %d ms → %d ms".format(inMb, old / 1e6, new / 1e6, tOld / 1_000_000, tNew / 1_000_000))
        // measured on the box: 1,593 MB → ~1,2xx MB. Most of what is left is commons-compress's own per-stream tables
        // (~2.3 MB per record, not reusable through its API) and the moment copies the volume keeps
        assertTrue("pooled allocates ≤ 85 % of the old path: ${new / 1_000_000} MB vs ${old / 1_000_000} MB", new <= old * 0.85)
    }

    // ---------------------------------------------------------------- version
    @Test fun versionIs074() { assertTrue("versionCode ${BuildConfig.VERSION_CODE} must be ≥ 34", BuildConfig.VERSION_CODE >= 34); assertTrue(BuildConfig.VERSION_NAME, Ver.atLeast(BuildConfig.VERSION_NAME, "0.7.4")) }

    // ---------------------------------------------------------------- Claude's 0.7.4 fixes
    /** (a) the composite gets one more scan interval on the archive fallback; site tiles keep the plain rule. */
    @Test fun compositeGraceOnArchiveFallbackOnly() {
        val now = 1_763_793_900_000L; val step = 537_000L
        val age = Logic.L2_FRESH_MS + 60_000L   // 16 min: stale by the plain rule
        assertFalse("plain rule: stale", Logic.l2Fresh(true, now - age, now))
        assertFalse("chunks feed: no grace", Logic.compL2Fresh(true, now - age, now, archive = false, gridStepMs = step))
        assertTrue("archive fallback: one grid step of grace", Logic.compL2Fresh(true, now - age, now, archive = true, gridStepMs = step))
        assertTrue("edge inside", Logic.compL2Fresh(true, now - (Logic.L2_FRESH_MS + step - 1), now, true, step))
        assertFalse("edge: exactly fresh + one step is stale", Logic.compL2Fresh(true, now - (Logic.L2_FRESH_MS + step), now, true, step))
        assertFalse("Level II off", Logic.compL2Fresh(false, now, now, true, step)); assertFalse("no scan", Logic.compL2Fresh(true, null, now, true, step))
    }
    /** Claude's suggestion: the composite steps aside only in clear-air VCPs, never under a TDWR. */
    @Test fun compositeHiddenOnlyInClearAirNexrad() {
        for (v in listOf(31, 32, 34, 35)) {
            assertFalse("VCP $v fresh NEXRAD: hidden", Logic.compVisible(true, true, v, tdwr = false))
            assertTrue("VCP $v TDWR: never hidden", Logic.compVisible(true, true, v, tdwr = true))
            assertTrue("VCP $v stale: back", Logic.compVisible(true, false, v, tdwr = false))
        }
        for (v in listOf(12, 35 + 177, 215, 112, 80, 90)) assertTrue("precip VCP $v: shown", Logic.compVisible(true, true, v, tdwr = false))
        assertTrue("TOKC (TDWR VCP 80/90): shown", Logic.compVisible(true, true, 80, tdwr = true))
        assertTrue("unknown VCP: shown", Logic.compVisible(true, true, null, tdwr = false))
        assertFalse("user toggle off wins", Logic.compVisible(false, false, 12, tdwr = false))
    }
    /** (b) elLabel's tolerance is 0.25° (0.7.3: L2.VCP_TRUST = 0.5°). */
    @Test fun elLabelToleranceIsQuarterDegree() {
        assertEquals(0.25f, Logic.EL_LABEL_TOL, 0f)
        assertEquals("0.5°", Logic.elLabel(0.48f, 0.440f)); assertEquals("0.9°", Logic.elLabel(0.88f, 0.835f))
        assertEquals("0.3° apart: measured", "0.8°", Logic.elLabel(1.1f, 0.8f))
        assertEquals("0.26° apart: measured", "0.5°", Logic.elLabel(0.76f, 0.5f))
    }
    /** Claude's suggestion: the tilt chips name the commanded angles. KAMA's 0.48° cut measured 0.44° / 0.48° on the two
     *  Nov 22 volumes, so 0.7.3's chips read 0.4° on one volume and 0.5° on the next. */
    @Test fun tiltChipsUseCommandedAnglesOnKama() {
        val l2 = File(Fix.L2, "kama"); val fs = listOf(File(l2, "KAMA20261122_061745_V06"), File(l2, "KAMA20261122_064435_V06"))
        Fix.require("KAMA Nov 22 volumes", fs.all { it.isFile })
        val chips = fs.map { f -> val v = decode(f.readBytes(), true).vol
            println("V074 tilts ${f.name}: measured ${v.tilts} → chips ${L2Live.commandedTilts(v.tilts, v.vcpEl)} (VCP ${v.vcp}: ${v.vcpEl?.toList()})")
            L2Live.commandedTilts(v.tilts, v.vcpEl) }
        assertEquals("same chips on both volumes", chips[0], chips[1])
        assertEquals("lowest chip is the commanded 0.5°", 0.5f, chips[0].first(), 0f)
        assertEquals("chips distinct and ascending", chips[0].sorted().distinct(), chips[0])
        assertEquals("no Message 5: measured kept", listOf(0.4f, 0.9f), L2Live.commandedTilts(listOf(0.4f, 0.9f), null))
        assertEquals("far from every VCP angle: measured kept", listOf(0.5f, 3.0f), L2Live.commandedTilts(listOf(0.5f, 3.0f), floatArrayOf(0.48f, 2.4f, 3.4f)))
    }
    @Test fun tiltChipSelection() {
        assertEquals(0.5f, Logic.selectedTilt(0.4f, listOf(0.5f, 0.9f, 1.3f))!!, 0f)   // a 0.7.3 "0.4°" setting selects 0.5°
        assertEquals(0.9f, Logic.selectedTilt(0.9f, listOf(0.5f, 0.9f, 1.3f))!!, 0f)
        assertNull("nothing close", Logic.selectedTilt(3.0f, listOf(0.5f, 0.9f, 1.3f)))
        assertNull(Logic.selectedTilt(0.5f, emptyList()))
    }
    /** Claude's deferred item: a fix rougher than 25 km is not "your approximate location"; a stored fix that rough is
     *  not reused either; unknown accuracy (0.7.3 prefs) still counts as before. */
    @Test fun approxLocationCappedAt25Km() {
        val ktlx = Site("TLX", "OK", 35.333, -97.278, "Oklahoma City")
        assertEquals(25_000f, SunMoon.APPROX_MAX_ACC_M, 0f)
        val ok = Logic.SiteFix(35.5, -97.7, 20_000f, 1_000); val rough = Logic.SiteFix(35.5, -97.7, 40_000f, 1_000)
        assertEquals("your approximate location", SunMoon.place(ok, null, ktlx).label)
        assertEquals("edge 25 km", "your approximate location", SunMoon.place(Logic.SiteFix(35.5, -97.7, 25_000f, 1_000), null, ktlx).label)
        SunMoon.place(rough, 36.0 to -98.0, ktlx, 900f).let { assertEquals("rough fix → stored good fix", "last known location", it.label); assertEquals(36.0, it.lat, 0.0) }
        SunMoon.place(rough, 36.0 to -98.0, ktlx, 40_000f).let { assertEquals("rough fix, rough stored fix → site", "KTLX radar site", it.label) }
        SunMoon.place(rough, null, ktlx).let { assertEquals("rough, nothing stored → site", "KTLX radar site", it.label) }
        SunMoon.place(null, 36.0 to -98.0, ktlx, null).let { assertEquals("0.7.3 stored fix (no accuracy) still used", "last known location", it.label) }
        SunMoon.place(Logic.SiteFix(35.5, -97.7, 40_000f, 40 * 60_000L), null, ktlx).let { assertEquals("stale and very rough → site", "KTLX radar site", it.label) }
    }

    // ---------------------------------------------------------------- field bugs (William's 0.7.3 video, KAMA Nov 23)
    /** Field bug 2: the header always states the age of the frame on screen; on an older frame the newest scan follows. */
    @Test fun headerAgeLineBothStates() {
        val newest = java.time.ZonedDateTime.of(2026, 11, 23, 21, 12, 0, 0, java.time.ZoneId.of("America/Chicago")).toInstant().toEpochMilli()
        val now = newest + 5 * 60_000L
        assertEquals("5 min old" to null, Logic.frameAgeLine(newest, null, now))
        assertEquals("32 min old" to "· newest 9:12 PM (5 min old)", Logic.frameAgeLine(newest - 27 * 60_000L, newest, now))
        assertEquals("1 h 12 min old" to "· newest 9:12 PM (5 min old)", Logic.frameAgeLine(newest - 67 * 60_000L, newest, now))
        assertEquals("long loop frame", "15 h 5 min old", Logic.frameAgeLine(now - (15 * 60 + 5) * 60_000L, newest, now).first)
    }
    @Test fun scrubberBackLabel() {
        assertEquals("newest", Logic.Loop.backLabel(0)); assertEquals("−27 min", Logic.Loop.backLabel(27 * 60_000L))
        assertEquals("−59 min", Logic.Loop.backLabel(59 * 60_000L)); assertEquals("−1 h 0 min", Logic.Loop.backLabel(60 * 60_000L))
        assertEquals("−14 h 55 min", Logic.Loop.backLabel((14 * 60 + 55) * 60_000L))
    }
    /** Field bug 1: the wind card's reserved lines come from the worst-case line, never from the text on screen. */
    @Test fun windyLinesFromWorstCaseOnly() {
        // r1: windyLines now takes the wrapped line count measured at the width (Claude nit); the 0.7.4 cases with a
        // character-count wrap (ceil(width / px)), so the expectations are unchanged
        val m: (String) -> Int = { it.length * 10 }   // 10 px per character
        fun w(px: Int): (String) -> Int = { t -> (m(t) + px - 1) / px }
        val worst = Windy.WORST_LINES.maxOf { it.length } * 10; val note = (" · " + SunMoon.OUTSIDE_SHOOTING).length * 10
        for (px in listOf(worst + note, worst + note - 1, worst, worst - 1)) println("px $px → ${windyLines(m, w(px), px)}")
        assertEquals(1, windyLines(m, w(worst + note), worst + note)); assertEquals(2, windyLines(m, w(worst + note - 1), worst + note - 1))
        assertEquals(2, windyLines(m, w(worst), worst)); assertEquals(3, windyLines(m, w(worst - 1), worst - 1))
        assertTrue("worst lines cover the field-test line", Windy.WORST_LINES.all { it.length >= "+1 h Mon 9 PM · SSE 10 G18 kt".length })
        assertTrue(Windy.WORST_LINES.any { it.contains("showing") })
    }

    // ---------------------------------------------------------------- long loops: lengths, budget, images, stubs
    /** 0.7.5: chips and normalize changed (disclose), not loosened. 100/200 dropped; default 14; saved 10 → 14. */
    @Test fun loopLengthChoicesAndUpgrade() {
        assertEquals(listOf(1, 7, 14, 21, 30, 50, 75), LoopLen.CHOICES)
        assertEquals(14, LoopLen.DEFAULT)
        assertEquals(7, LoopLen.normalize(6)); assertEquals(7, LoopLen.normalize(8)); assertEquals("old default 10 → 14", 14, LoopLen.normalize(10))
        assertEquals(1, LoopLen.normalize(1)); assertEquals(1, LoopLen.normalize(0)); assertEquals("500 → 75", 75, LoopLen.normalize(500))
        assertEquals(21, LoopLen.normalize(25)); assertEquals(75, LoopLen.normalize(100)); assertEquals(75, LoopLen.normalize(200))
        assertEquals("tie goes to the shorter loop", 30, LoopLen.normalize(40))
        val off = LightData.OFF; val metered = LightData.decide(LightData.Mode.AUTO, LightData.Net(true, false, null))
        val saver = LightData.decide(LightData.Mode.AUTO, LightData.Net(true, true, null))
        assertEquals(200, LoopLen.forData(200, off)); assertTrue(metered.active); assertFalse(metered.capLoop)
        assertEquals("metered: long loops capped at 50", 50, LoopLen.forData(200, metered)); assertEquals(25, LoopLen.forData(25, metered))
        assertEquals("Data Saver: the 0.7.0 cap", LightData.LOOP_CAP, LoopLen.forData(200, saver))
        assertEquals("newest scan only", LoopLen.estimate(1, Logic.Loop.STEP_MS))
        println("V074 estimates: " + LoopLen.CHOICES.drop(1).joinToString { "$it → ${LoopLen.estimate(it, Logic.Loop.STEP_MS)}" } + " | clear-air 200 → ${LoopLen.estimate(200, 537_000L)}")
        assertTrue(LoopLen.estimate(200, Logic.Loop.STEP_MS).startsWith("~15 h"))
    }
    /** Long loops step faster (one pass ≈ a 25-frame pass); ≤ 25 frames unchanged.
     *  r3 (Claude r2 M1): pinned with SPEEDS (r2 still pinned the 0.7.4 speeds 1000 / 1500 / 600 as literals); the floor
     *  scales with the speed, so Slow > Normal > Fast at every length, Normal is 100 ms at 200 frames, Fast never < 80 ms. */
    @Test fun longLoopsPlayFaster() {
        val (slow, normal, fast) = Logic.Loop.SPEEDS.map { it.second }
        assertEquals(listOf(600L, 300L, 180L), listOf(slow, normal, fast))
        for (sp in Logic.Loop.SPEEDS.map { it.second }) for (n in listOf(2, 7, 10, 25)) assertEquals(sp, Logic.Loop.frameMsFor(n, sp))
        val rows = listOf(10, 25, 50, 100, 200).map { n -> n to Logic.Loop.SPEEDS.map { Logic.Loop.frameMsFor(n, it.second) } }
        println("V074 frameMsFor (Slow / Normal / Fast): " + rows.joinToString { (n, r) -> "$n → ${r.joinToString(" / ")}" })
        for ((n, r) in rows) {
            assertTrue("$n frames: Slow > Normal > Fast: $r", r[0] > r[1] && r[1] > r[2])
            assertTrue("$n frames: Fast never under ${Logic.Loop.FAST_FLOOR_MS} ms: $r", r[2] >= Logic.Loop.FAST_FLOOR_MS)
        }
        assertEquals("Normal at 200 frames", 100L, Logic.Loop.frameMsFor(200, normal))
        assertEquals(listOf(200L, 100L, 80L), Logic.Loop.SPEEDS.map { Logic.Loop.frameMsFor(200, it.second) })
        assertEquals(listOf(200L, 100L, 80L), Logic.Loop.SPEEDS.map { Logic.Loop.frameMsFor(100, it.second) })
        assertEquals(listOf(300L, 150L, 90L), Logic.Loop.SPEEDS.map { Logic.Loop.frameMsFor(50, it.second) })
        val pass = Logic.Loop.schedule((0 until 200).map { it * Logic.Loop.STEP_MS }, Logic.Loop.frameMsFor(200, normal), Logic.Loop.STEP_MS).sum()
        println("V074 200-frame pass at Normal: ${pass / 1000.0} s (0.7.3 speed would be ${(199 * 1000 + 3000) / 1000.0} s)")
        assertTrue(pass < 30_000L)
    }
    @Test fun loopBudgetCapsLongLoops() {
        val phone = 268L * 1_000_000
        assertEquals(phone / 8, LoopTiers.liteBudget(phone)); assertEquals(16_000_000L, LoopTiers.liteBudget(64_000_000L)); assertEquals(64_000_000L, LoopTiers.liteBudget(2_000_000_000L))
        assertEquals("phone, planning estimate: 200 fits", 200, LoopTiers.cap(200, phone, LoopTiers.LITE_EST_BYTES))
        assertEquals("phone, 400 kB images: shortened", LoopTiers.DETAIL + (phone / 8 / 400_000).toInt(), LoopTiers.cap(200, phone, 400_000))
        assertEquals("≤ DETAIL never shortened", LoopTiers.DETAIL, LoopTiers.cap(LoopTiers.DETAIL, 1L, 1_000_000_000L))
        val t = LoopTiers.liteTile(35.333, -97.278)
        assertEquals(LoopTiers.LITE_PX, t.w); assertEquals(LoopTiers.LITE_PX, t.h)
        val kmLon = L2.KM_LAT * Math.cos(Math.toRadians(35.333))
        assertEquals("0.8.5: centred on the radar, ±LITE_KM", 35.333 + LoopTiers.LITE_KM / L2.KM_LAT, t.north, 1e-9); assertEquals(35.333 - LoopTiers.LITE_KM / L2.KM_LAT, t.south, 1e-9)
        assertEquals(-97.278 - LoopTiers.LITE_KM / kmLon, t.west, 1e-9); assertEquals(-97.278 + LoopTiers.LITE_KM / kmLon, t.east, 1e-9)
    }
    @Test fun liteImageRoundTripsExactly() {
        val rnd = java.util.Random(7)
        val pal = IntArray(40) { if (it == 0) 0 else (0xFF shl 24) or rnd.nextInt(0xFFFFFF) }
        val px = IntArray(640 * 640) { i -> if ((i / 640 - 320) * (i / 640 - 320) + (i % 640 - 320) * (i % 640 - 320) < 200 * 200) pal[(i / 7) % 40] else 0 }
        val img = LiteImage.encode(px, 640, 640)
        assertArrayEquals(px, img.decodeInto(IntArray(640 * 640)))
        assertArrayEquals("reused buffers", px, img.decodeInto(IntArray(640 * 640) { -1 }, ByteArray(640 * 640)))
        assertTrue("palette image is small: ${img.bytes}", img.bytes < px.size)
        val many = IntArray(100 * 100) { (0xFF shl 24) or it * 37 }   // 10 000 colours: raw ARGB fallback
        assertArrayEquals(many, LiteImage.encode(many, 100, 100).decodeInto(IntArray(100 * 100)))
    }
    /** Real KTLX / KAMA sweeps drawn as archive frames: image size (the budget's planning number) and that a stub keeps
     *  what the loop needs (same sweep ids, full-sweep flag, radial count) with no radials. */
    @Test fun archiveFramesOfRealVolumes() {
        val sizes = ArrayList<Int>()
        for (f in realVolumes() + Fix.file(Fix.KTLX_1101)) {
            val v = decode(f.readBytes(), true, keepEl = L2Live.keepFor(0.5f)).vol
            val sw = L2.sweepsNear(v, 0.5f, L2.REF); assertTrue(f.name, sw.isNotEmpty())
            val c = sw.first(); val t = LoopTiers.liteTile(v.lat, v.lon)
            val mo = c.radials.firstNotNullOf { it.moms.getOrNull(L2.REF) }
            kotlinx.coroutines.runBlocking { CpuRenderer.draw(listOf(t), c, L2.REF, v.lat, v.lon, L2.lut(L2.REF, mo), L2.azIndex(c), true) }
            val img = LiteImage.encode(t.px, t.w, t.h); sizes += img.bytes
            assertArrayEquals(t.px, img.decodeInto(IntArray(t.px.size)))
            val stub = Stubs.volume(v, sw)
            assertEquals(sw.map { "${it.t1}@${it.elNum}" }, L2.sweepsNear(stub, 0.5f, L2.REF).map { "${it.t1}@${it.elNum}" })
            stub.cuts.values.forEach { sc -> assertTrue(sc.isStub); assertTrue(sc.radials.isEmpty()); assertEquals(v.cuts.getValue(sc.elNum).radials.size, sc.nRadials) }
        }
        println("V074 archive images (640², real REF 0.5°): ${sizes.joinToString { "${it / 1000} kB" }}; max ${sizes.max() / 1000} kB vs planning ${LoopTiers.LITE_EST_BYTES / 1000} kB")
        assertTrue("planning estimate covers real images: ${sizes.max()}", sizes.max() <= LoopTiers.LITE_EST_BYTES)
    }

    // ---------------------------------------------------------------- long loops: L2Live tiers on real archive files
    private fun ktlxArchive(): Pair<V036Test.FakeBuckets, Long> {
        val fs = (File(Fix.L2, "today").listFiles() ?: emptyArray()).filter { it.name.startsWith("KTLX") && it.name.endsWith("_V06") }.sortedBy { it.name }
        Fix.require("KTLX Nov 2 2026 volumes (today)", fs.size >= 12)
        val fb = V036Test.FakeBuckets("KTLX")
        for (f in fs) fb.archive[fb.archiveKey(f.name.removePrefix("KTLX").removeSuffix("_V06"))] = f.readBytes()
        val last = L2Live.startMs(fs.last().name)!!
        return fb to last + 10 * 60_000L
    }
    /** Data: archive-tier volumes are read only through their first complete sweep of the tilt and moment. Measured on
     *  the real KTLX Nov 2 archive files (the numbers behind LoopLen.DETAIL_MB / ARCHIVE_MB). */
    @Test fun archiveVolumesReadOnlyTheirFirstSweep() = kotlinx.coroutines.runBlocking {
        val (fb, now) = ktlxArchive()
        // 0.7.15 (F): the planning numbers are what a volume costs before anything is learned (learnPieces = false; was the
        // default reader). The learned first piece is checked below to read no more and give the same frames.
        val full = L2Live("KTLX", 0.5f, fb.fetch, fb.text, fb.range, clock = { now }).also { it.learnPieces = false }
        full.backfill(30, spanMs = 0L); val nFull = full.hist.size
        val learned = L2Live("KTLX", 0.5f, fb.fetch, fb.text, fb.range, clock = { now })
        learned.backfill(30, spanMs = 0L)
        assertEquals("learned: same frames", full.frames(L2.REF).map { it.first }, learned.frames(L2.REF).map { it.first })
        assertTrue("learned first piece reads no more: ${learned.downloaded} vs ${full.downloaded}", learned.downloaded <= full.downloaded)
        println("V074 0.7.15 learned first piece: ${"%.2f".format(learned.downloaded / 1e6 / learned.hist.size)} MB per normal volume vs ${"%.2f".format(full.downloaded / 1e6 / nFull)} MB unlearned")
        val lite = L2Live("KTLX", 0.5f, fb.fetch, fb.text, fb.range, clock = { now })
        lite.backfill(30, spanMs = 0L, detailVols = 0); val nLite = lite.hist.size
        assertEquals(nFull, nLite); assertTrue(nFull >= 10)
        assertEquals("same frames", full.frames(L2.REF).map { it.first }, lite.frames(L2.REF).map { it.first })
        val fMb = full.downloaded / 1e6 / nFull; val lMb = lite.downloaded / 1e6 / nLite
        println("V074 data per loop volume (KTLX Nov 2, $nFull volumes, REF 0.5°): normal %.2f MB, archive tier %.2f MB (−%.0f %%)".format(fMb, lMb, 100 * (1 - lMb / fMb)))
        assertTrue("archive tier reads less: $lMb vs $fMb", lMb < fMb)
        // the planning numbers the chip help line uses are within 30 % of the measurement
        assertEquals(fMb, LoopLen.DETAIL_MB, fMb * 0.3); assertEquals(lMb, LoopLen.ARCHIVE_MB, lMb * 0.3)
    }
    /** Memory: drawn archive volumes are compacted to stubs (bytes and sweeps dropped, frame ids kept); a moment change
     *  restores them and the next backfill reads them again. */
    @Test fun compactAndRestoreArchiveVolumes() = kotlinx.coroutines.runBlocking {
        val (fb, now) = ktlxArchive()
        val lv = L2Live("KTLX", 0.5f, fb.fetch, fb.text, fb.range, clock = { now })
        lv.backfill(30, spanMs = 0L, detailVols = 0)
        val ids = lv.frames(L2.REF).map { it.first }; val bytes = lv.histBytes
        assertTrue(lv.decodedHist >= 10)
        val n = lv.compact(Long.MAX_VALUE, ids.toSet())
        assertEquals(lv.hist.size, n); assertEquals(0, lv.decodedHist); assertEquals(0L, lv.histBytes)
        assertEquals("frame ids kept by the stubs", ids, lv.frames(L2.REF).map { it.first })
        assertTrue(lv.frames(L2.REF).all { it.third.isStub })
        val fetched = fb.archiveFetched.size
        lv.backfill(30, spanMs = 0L, detailVols = 0)
        assertEquals("compacted volumes are not read again", fetched, fb.archiveFetched.size)
        println("V074 compaction: ${lv.hist.size} volumes, ${bytes / 1_000_000} MB of bytes dropped")
        // a dropped frame needed again (restore by id), then a moment change restores everything
        assertEquals(1, lv.restore(listOf(ids.first()))); assertTrue(lv.restoreWanted)
        lv.setHistMoment(L2.VEL)
        assertTrue("every stub restored", lv.hist.values.all { it.compact == null })
        lv.backfill(30, spanMs = 0L, detailVols = 0)
        assertTrue("read again", fb.archiveFetched.size > fetched)
        assertTrue("VEL frames after the restore", lv.frames(L2.VEL).isNotEmpty())
    }

    // ---------------------------------------------------------------- moon tab
    /** The moon tab's next full / new moon against USNO's closestphase on every reference day (same Schlyter maths as
     *  moonrise / moonset), and illumination against USNO's fracillum. */
    @Test fun moonPhasesMatchUsno() {
        val dir = File("src/test/resources/usno"); val files = dir.listFiles { f -> f.name.endsWith(".json") }!!.sortedBy { it.name }
        assertTrue(files.size >= 60)
        var checked = 0; var worst = 0L; var illumWorst = 0.0
        val seen = HashSet<String>()
        for (f in files) {
            val t = f.readText()   // plain JUnit: org.json is the android.jar stub here, so the fields are read as in V072Test
            val cps = Regex("\"closestphase\":\\s*\\{(.*?)}", RegexOption.DOT_MATCHES_ALL).find(t)!!.groupValues[1]
            fun num(k: String) = Regex("\"$k\":\\s*(\\d+)").find(cps)!!.groupValues[1].toInt()
            val phase = Regex("\"phase\":\\s*\"([^\"]+)\"").find(cps)!!.groupValues[1]
            val tm = Regex("\"time\":\\s*\"(\\d\\d:\\d\\d)\\s*(DT|ST)?\"").find(cps)!!
            val time = tm.groupValues[1]
            // the "-dst" files say tz -6 and mark times " DT" (daylight, UTC−5) or " ST" (standard)
            val tz = Regex("\"tz\":\\s*(-?[\\d.]+)").find(t)!!.groupValues[1].toDouble() + (if (tm.groupValues[2] == "DT") 1 else 0)
            val (hh, mm) = time.split(":").map { it.toInt() }
            val ref = java.time.LocalDateTime.of(num("year"), num("month"), num("day"), hh, mm)
                .toInstant(java.time.ZoneOffset.ofTotalSeconds((tz * 3600).toInt())).toEpochMilli()
            val deg = when (phase) { "New Moon" -> 0.0; "First Quarter" -> 90.0; "Full Moon" -> 180.0; "Last Quarter" -> 270.0; else -> error(cps) }
            if (seen.add("$deg@$ref")) {
                val got = SunMoon.nextPhase(ref - 3 * 86_400_000L, deg); val off = kotlin.math.abs(got - ref)
                worst = maxOf(worst, off); checked++
                assertTrue("${f.name} $phase: ours ${java.time.Instant.ofEpochMilli(got)} vs USNO ${java.time.Instant.ofEpochMilli(ref)}", off <= 15 * 60_000L)
            }
            // USNO's one-day "fracillum" is compared with ours at local noon of the date (the card's phase name uses noon too)
            val d = java.time.LocalDate.parse(f.name.take(10))
            val noon = d.atTime(12, 0).toInstant(java.time.ZoneOffset.ofTotalSeconds((tz * 3600).toInt())).toEpochMilli()
            val il = SunMoon.illumination(noon).first * 100; val ui = Regex("\"fracillum\":\\s*\"(\\d+)%").find(t)!!.groupValues[1].toDouble()
            illumWorst = maxOf(illumWorst, kotlin.math.abs(il - ui))
        }
        println("V074 moon phases: $checked USNO phase times, worst ${worst / 60_000.0} min; illumination at local noon vs USNO fracillum worst %.1f points".format(illumWorst))
        assertTrue(checked >= 4)
        assertTrue("illumination within 5 points: $illumWorst", illumWorst <= 5.0)
    }
    @Test fun nextPhaseIsAfterTheStartAndWithinAMonth() {
        val t0 = java.time.Instant.parse("2026-11-23T03:00:00Z").toEpochMilli()
        for (deg in listOf(0.0, 90.0, 180.0, 270.0)) { val t = SunMoon.nextPhase(t0, deg)
            assertTrue(t > t0); assertTrue(t - t0 < 30L * 86_400_000L) }
        val full = SunMoon.nextPhase(t0, 180.0)
        assertTrue("full moon is ~100 % lit", SunMoon.illumination(full).first > 0.99)
        assertTrue("new moon is ~0 % lit", SunMoon.illumination(SunMoon.nextPhase(t0, 0.0)).first < 0.01)
        val txt = SunMoon.dayHm(full, java.time.ZoneId.of("America/Chicago"))
        assertTrue(txt, txt.matches(Regex("[A-Z][a-z]{2} \\d{1,2}, \\d{1,2}:\\d{2} [AP]M")))
    }
}
