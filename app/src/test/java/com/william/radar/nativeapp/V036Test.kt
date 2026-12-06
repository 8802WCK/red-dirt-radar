package com.william.radar.nativeapp

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.abs

/** v0.3.6: one test (or more) per fix of Claude's 0.3.6 spec (T4). Real public NOAA data where the spec asks for it
 *  (TOKC tgftp files and KTLX chunks/archive files of Nov 2 2026, the KTLX SAILS volume of Apr 28 2024), synthetic
 *  Archive II volumes (Synth) where the test needs volumes that do not exist (clear-air 10-min volumes, 20 volumes). */
class V036Test {
    private val today = File(Fix.L2, "today"); private val v035 = File(Fix.L2, "v035"); private val v036 = File(Fix.L2, "v036")
    private fun tokc(dir: File) = (dir.listFiles { f -> f.name.startsWith("TOKC_") }?.sortedBy { it.name } ?: emptyList()).also { Fix.require("TOKC files in $dir", it.isNotEmpty()) }
    private val FMT = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")
    private fun ms(s: String) = java.time.LocalDateTime.parse(s, FMT).toInstant(java.time.ZoneOffset.UTC).toEpochMilli()

    // ---------------- fakes ----------------
    /** NWS tgftp: dir.list + Range; files not on the server → HttpError(404). `limit` = bytes published so far. */
    class FakeTgftp(val files: Map<String, ByteArray>) {
        val listed = LinkedHashSet<String>(); val limit = HashMap<String, Int>(); var rangeCalls = 0
        val text: suspend (String) -> String = { u -> require(u.endsWith("dir.list")); listed.sorted().joinToString("\n") { "${files.getValue(it).size} $it" } }
        val fetch: suspend (String) -> ByteArray = { throw HttpError(404) }
        val range: suspend (String, Long, Long) -> Pair<ByteArray, Long?> = { u, a, b -> rangeCalls++
            val n = u.substringAfterLast('/'); if (n !in listed) throw HttpError(404)
            val f = files.getValue(n); val size = limit[n] ?: f.size
            if (a >= size) ByteArray(0) to a else f.copyOfRange(a.toInt(), minOf(size.toLong(), b + 1).toInt()) to size.toLong() }
    }
    /** unidata chunks bucket + archive bucket. vols: number → (start "yyyyMMdd_HHmmss", chunks); avail: chunks published. */
    class FakeBuckets(val icao: String) {
        val vols = LinkedHashMap<Int, Pair<String, List<ByteArray>>>(); val avail = HashMap<Int, Int>()
        val archive = java.util.TreeMap<String, ByteArray>()   // key → bytes (listed)
        var archiveListings = 0; val archiveFetched: MutableList<String> = java.util.Collections.synchronizedList(ArrayList<String>()); val chunkVolsFetched: MutableList<Int> = java.util.Collections.synchronizedList(ArrayList<Int>())
        /** r3: chunk-volume listing URLs asked (start-after checks). */
        val chunkListings = java.util.Collections.synchronizedList(ArrayList<String>())
        var listingFilter: (String, Int) -> Boolean = { _, _ -> true }    // (key, listing #) → listed now?
        fun key(v: Int, k: Int): String { val (st, ch) = vols.getValue(v)
            return "$icao/$v/${st.replace('_', '-')}-%03d-%s".format(k + 1, if (k == 0) "S" else if (k == ch.size - 1) "E" else "I") }
        val text: suspend (String) -> String = { u ->
            when {
                u.startsWith(L2Live.CHUNKS) && u.contains("delimiter") -> avail.filterValues { it > 0 }.keys.joinToString("") { "<Prefix>$icao/$it/</Prefix>" }
                // r3: also answers a listing with start-after (keys after it only), as S3 does
                u.startsWith(L2Live.CHUNKS) -> { chunkListings += u; val v = Regex("$icao/(\\d+)/(&|$)").find(u)!!.groupValues[1].toInt(); val sa = Regex("start-after=([^&]+)").find(u)?.groupValues?.get(1) ?: ""
                    (0 until (avail[v] ?: 0)).map { key(v, it) }.filter { it > sa }.joinToString("") { "<Key>$it</Key>" } }
                else -> { archiveListings++; val n = archiveListings
                    val pre = Regex("prefix=([^&]+)").find(u)!!.groupValues[1]; val after = Regex("start-after=([^&]+)").find(u)?.groupValues?.get(1) ?: ""
                    archive.keys.filter { it.startsWith(pre) && it > after && listingFilter(it, n) }.joinToString("") { "<Key>$it</Key>" } }
            }
        }
        val fetch: suspend (String) -> ByteArray = { u ->
            if (u.startsWith(L2Live.CHUNKS)) { val k = u.removePrefix(L2Live.CHUNKS); val v = k.split('/')[1].toInt(); chunkVolsFetched += v
                vols.getValue(v).second[k.substringAfterLast('/').split('-')[2].toInt() - 1] }
            else { val k = u.removePrefix(L2Live.ARCHIVE); archiveFetched += k; archive[k] ?: throw HttpError(404) } }
        val range: suspend (String, Long, Long) -> Pair<ByteArray, Long?> = { u, a, b ->
            val k = u.removePrefix(L2Live.ARCHIVE); if (a == 0L) archiveFetched += k; val f = archive[k] ?: throw HttpError(404)
            if (a >= f.size) ByteArray(0) to a else f.copyOfRange(a.toInt(), minOf(f.size.toLong(), b + 1).toInt()) to f.size.toLong() }
        fun archiveKey(st: String) = "${st.substring(0, 4)}/${st.substring(4, 6)}/${st.substring(6, 8)}/$icao/$icao${st}_V06"
    }
    companion object {
        /** Archive II file → real-time chunks: chunk 0 = 24-byte header + first record, then one record per chunk
         *  (the layout of the real KTLX chunks; their concatenation is the archive file, checked below). */
        fun split(f: ByteArray): List<ByteArray> {
            val out = ArrayList<ByteArray>(); var o = 24; val bb = ByteBuffer.wrap(f)
            while (o + 4 <= f.size) { val n = abs(bb.getInt(o)); val end = minOf(f.size, o + 4 + n)
                out += if (out.isEmpty()) f.copyOfRange(0, end) else f.copyOfRange(o, end); o = end }
            return out
        }
        /** RadarVm's loop sizing (F4): grid step from the frames, span, loopSpanMs. */
        fun size(lv: L2Live, n: Int, loopStep: Long = Logic.Loop.STEP_MS): Pair<Long, Long> {
            val step = Logic.Loop.stepFor(lv.frames(L2.REF).map { it.third.t1 }, loopStep)
            val span = Logic.Loop.backfillSpan(n, step); lv.loopSpanMs = span + step; return step to span
        }
        fun picked(lv: L2Live, n: Int, loopStep: Long = Logic.Loop.STEP_MS): List<Long> { val t = lv.frames(L2.REF).map { it.third.t1 }
            return Logic.Loop.pickEven(t, n, loopStep).map { t[it] }.sorted() }
    }

    // ---------------- F1 ----------------
    @Test fun longPauseRecovers() = runBlocking {
        val fs = tokc(today); Fix.require("9 TOKC files", fs.size >= 8)
        val tg = FakeTgftp(fs.associate { it.name to it.readBytes() })
        val lv = L2Live("TOKC", 0.5f, tg.fetch, tg.text, tg.range)
        tg.listed += fs[0].name; lv.step(); assertEquals(fs[0].name, lv.cur!!.keys.first())
        // screen off: tgftp rotates A–C out (404 from now on); resume when D..H are listed
        tg.listed.clear(); fs.subList(3, 8).forEach { tg.listed += it.name }
        lv.step()                                                              // 0.3.5: HttpError(404) here, on every poll
        assertEquals(fs[7].name, lv.cur!!.keys.first()); assertEquals(fs[6].name, lv.prev!!.keys.first()); assertEquals(1, lv.resets)
        val (step, span) = size(lv, 10); lv.backfill(9, spanMs = span); size(lv, 10)
        val p = picked(lv, 10)
        val worst = p.zipWithNext { a, b -> b - a }.maxOrNull() ?: 0L
        println("F1 case 1: ${p.size} frames, step ${step / 1000} s, worst gap ${worst / 1000} s; log:\n  " + lv.log.lines().joinToString("\n  "))
        assertTrue("gap ${worst / 1000} s > 1.6 steps", worst <= step * 16 / 10)
        // only 5 files (D–H, ~30 min) are still upstream, so 8 frames at 4 min fill the loop; the gap check above covers holes
        assertTrue("${p.size} frames", p.size >= 8)
    }
    @Test fun longPauseRecoversOldListedFile() = runBlocking {
        val a = tokc(today).first(); val later = tokc(v035)
        val tg = FakeTgftp((listOf(a) + later).associate { it.name to it.readBytes() })
        val lv = L2Live("TOKC", 0.5f, tg.fetch, tg.text, tg.range)
        tg.listed += a.name; lv.step()
        later.forEach { tg.listed += it.name }                                 // A still listed, but 126 min older than the newest
        lv.step()
        assertEquals(later.last().name, lv.cur!!.keys.first()); assertEquals(later[later.size - 2].name, lv.prev!!.keys.first())
        assertEquals(1, lv.resets)
        val (step, span) = size(lv, 10); lv.backfill(9, spanMs = span); size(lv, 10)
        val fr = lv.frames(L2.REF).map { it.third.t1 }; val newest = fr.max()
        assertTrue("frame older than newest − 60 min", fr.all { newest - it <= L2Live.LOOP_MAX_SPAN_MS })
        val p = picked(lv, 10); val worst = p.zipWithNext { x, y -> y - x }.maxOrNull() ?: 0L
        println("F1 case 2: ${p.size} frames, step ${step / 1000} s, worst gap ${worst / 1000} s")
        assertTrue(worst <= step * 16 / 10)
    }

    /** Review "smaller" item: 0.3.5's retire() set total = data.size, so a partial TDWR file counted as complete and was
     *  never extended. A file whose last grow 404'd (still listed, a tgftp race) is retired with total = null; backfill
     *  extends it later (0 bytes re-downloaded), and a backfill 404 marks it complete instead of failing the backfill. */
    @Test fun unfinishedTdwrRetireIsExtended() = runBlocking {
        val fs = tokc(today).take(3); Fix.require("3 TOKC files", fs.size == 3)
        val tg = FakeTgftp(fs.associate { it.name to it.readBytes() }); val full = fs[0].length().toInt()
        var gone = false
        val rg: suspend (String, Long, Long) -> Pair<ByteArray, Long?> = { u, a, b -> if (gone && u.endsWith(fs[0].name)) throw HttpError(404); tg.range(u, a, b) }
        val lv = L2Live("TOKC", 0.5f, tg.fetch, tg.text, rg)
        tg.listed += fs[0].name; tg.limit[fs[0].name] = full * 3 / 4; lv.step()
        gone = true; tg.listed += fs[1].name; tg.listed += fs[2].name; lv.step()       // grow(A) 404s while A is still listed
        val h = lv.hist.values.firstOrNull { it.key == fs[0].name }
        assertNotNull("A retired (it holds a complete 0.5° sweep)\n" + lv.log.lines().joinToString("\n"), h)
        assertNull("partial file must not be marked complete", h!!.total)
        gone = false; tg.limit.remove(fs[0].name)
        lv.backfill(40, spanMs = 3_600_000L)                 // ask for more than the live pair holds, so A is needed
        assertEquals(full, h.data.size); assertEquals(0L, lv.refetched)
        // second case: the file really is gone → backfill marks it complete, no exception
        val tg2 = FakeTgftp(fs.associate { it.name to it.readBytes() }); var gone2 = false
        val rg2: suspend (String, Long, Long) -> Pair<ByteArray, Long?> = { u, a, b -> if (gone2 && u.endsWith(fs[0].name)) throw HttpError(404); tg2.range(u, a, b) }
        val lv2 = L2Live("TOKC", 0.5f, tg2.fetch, tg2.text, rg2)
        tg2.listed += fs[0].name; tg2.limit[fs[0].name] = full * 3 / 4; lv2.step()
        gone2 = true; tg2.listed += fs[1].name; tg2.listed += fs[2].name; lv2.step()
        lv2.backfill(40, spanMs = 3_600_000L)
        val h2 = lv2.hist.values.first { it.key == fs[0].name }
        assertEquals(h2.data.size.toLong(), h2.total); assertTrue(lv2.log.lines().any { "404" in it && "backfill" in it })
    }

    // ---------------- F2 ----------------
    @Test fun nexradRolloverNoRefetch() = runBlocking {
        val dirs = (40..42).map { File(v036, "chunks_KTLX_$it") }; val v43 = File(v036, "KTLX20261102_112347_V06")
        Fix.require("KTLX chunks 40–42 + 11:23:47 volume", dirs.all { it.isDirectory } && v43.isFile)
        val fb = FakeBuckets("KTLX")
        val full = HashMap<Int, Long>()
        dirs.forEachIndexed { i, d -> val fs = d.listFiles()!!.sortedBy { it.name }
            fb.vols[40 + i] = fs[0].name.substring(0, 15).replace('-', '_') to fs.map { it.readBytes() } }
        // the real chunks concatenate to the archive file
        assertArrayEquals(File(v036, "KTLX20261102_111314_V06").readBytes(), fb.vols.getValue(40).second.reduce { x, y -> x + y })
        fb.vols[43] = "20261102_112347" to split(v43.readBytes())
        for ((v, p) in fb.vols) full[v] = p.second.sumOf { it.size.toLong() }
        fb.archive[fb.archiveKey("20261102_111314")] = File(v036, "KTLX20261102_111314_V06").readBytes()   // newest 3: archive lag
        var now = ms("20261102_111700")
        val lv = L2Live("KTLX", 0.5f, fb.fetch, fb.text, fb.range, clock = { now })
        fb.avail[40] = 55; lv.step(); assertEquals(40, lv.cur!!.num); lv.backfill(3, spanMs = 3 * 270_000L)
        for (v in 41..43) {
            now += 210_000; fb.avail[v] = 5; lv.step(); fb.avail[v] = fb.vols.getValue(v).second.size; lv.step()
            assertEquals(v, lv.cur!!.num); assertEquals(v - 1, lv.prev!!.num)
            lv.backfill(3, spanMs = 3 * 270_000L)
        }
        val fr = lv.frames(L2.REF).map { it.third.t1 }
        val starts = fb.vols.values.map { ms(it.first) } + (ms("20261102_112347") + 300_000)
        for (i in 0 until 4) assertTrue("volume ${40 + i} has no frame", fr.any { it >= starts[i] && it < starts[i + 1] })
        assertEquals(0L, lv.archiveBytes); assertEquals(0L, lv.refetched)
        val h = lv.hist.values.filter { it.url == null }; assertEquals(2, h.size)
        for (e in h) { val v = fb.vols.entries.first { abs(ms(it.value.first) - ms(e.start)) < 90_000 }
            val frac = e.data.size.toDouble() / full.getValue(v.key)
            println("F2: history ${e.start}: ${e.data.size / 1000} kB of ${full.getValue(v.key) / 1000} kB (${"%.0f".format(frac * 100)} %)")
            assertTrue("${e.start} keeps ${"%.0f".format(frac * 100)} %", frac < 0.40) }
        // F2.5: a tilt change drops chunk-made history that does not reach the new tilt
        lv.setTarget(3.1f); assertTrue(lv.hist.values.none { it.url == null && L2.sweepsNear(it.parser.vol, 3.1f, L2.REF).isEmpty() })
    }

    // ---------------- F3 ----------------
    @Test fun nexradJumpsAfterPause() = runBlocking {
        val d = File(v036, "chunks_KTLX_40"); Fix.require("KTLX chunks 40", d.isDirectory)
        val ch = d.listFiles()!!.sortedBy { it.name }.map { it.readBytes() }
        val fb = FakeBuckets("KTLX"); for (v in 1..20) fb.vols[v] = "20261102_111314" to ch
        var now = ms("20261102_111700"); val lv = L2Live("KTLX", 0.5f, fb.fetch, fb.text, fb.range, clock = { now })
        for (v in 1..3) fb.avail[v] = ch.size
        // 0.7.15 (C): the first poll stops at the shown tilt; the second (10 s later) pulls the rest (was one lv.step())
        lv.step(); lv.step(); assertEquals(3, lv.cur!!.num); assertTrue(lv.cur!!.ended)
        // 0.8.4: the volumes written during the pause carry later start times (the same start time an hour later is now a stale feed)
        for (v in 4..20) { fb.vols[v] = "20261102_121314" to ch; fb.avail[v] = ch.size }; now += 3_600_000; fb.chunkVolsFetched.clear()
        lv.step()
        assertEquals(20, lv.cur!!.num); assertEquals(1, lv.jumped)
        assertTrue("pulled ${fb.chunkVolsFetched.distinct()}", fb.chunkVolsFetched.distinct().size <= 2)
    }

    // ---------------- F4 ----------------
    @Test fun tdwrTenFramesFromColdStart() = runBlocking {
        val fs = tokc(today); val tg = FakeTgftp(fs.associate { it.name to it.readBytes() }); fs.forEach { tg.listed += it.name }
        val lv = L2Live("TOKC", 0.5f, tg.fetch, tg.text, tg.range)
        lv.step(); var (step, span) = size(lv, 10); lv.backfill(9, spanMs = span)
        size(lv, 10).let { step = it.first; span = it.second }; lv.backfill(9, spanMs = span)    // RadarVm: span changed → backfill again
        val p = picked(lv, 10); val gaps = p.zipWithNext { a, b -> b - a }
        println("F4 TDWR: ${p.size} frames, step ${step / 1000} s, gaps ${gaps.map { it / 1000 }}")
        assertEquals(10, p.size); assertTrue(gaps.all { it <= step * 16 / 10 })
    }
    @Test fun clearAirTenFrames() = runBlocking {
        // 10-min clear-air volumes: 0.3.5's 60-min cap allowed at most 7 frames
        val fb = FakeBuckets("KTLX"); val t0 = ms("20261102_080000")
        for (i in 0 until 14) { val st = t0 + i * 600_000L; val name = FMT.format(java.time.Instant.ofEpochMilli(st).atZone(java.time.ZoneOffset.UTC))
            val recs = Synth.records("KTLX", Synth.nexradCuts(st, 570_000L))
            if (i < 13) fb.archive[fb.archiveKey(name)] = Synth.file("KTLX", st, recs)
            else { fb.vols[100] = name to Synth.chunks("KTLX", st, recs); fb.avail[100] = recs.size } }
        var now = t0 + 14 * 600_000L; val lv = L2Live("KTLX", 0.5f, fb.fetch, fb.text, fb.range, clock = { now })
        lv.step()
        repeat(2) { val (_, span) = size(lv, 10); lv.backfill(9, spanMs = span) }
        val p = picked(lv, 10); println("F4 clear air: ${p.size} frames, gaps ${p.zipWithNext { a, b -> (b - a) / 60_000 }} min")
        assertEquals(10, p.size)
    }

    // ---------------- F5 ----------------
    // v0.3.6.1 claim correction: this measures the L2Live frame-id layer only (ids per scan, slot plan → 1 new id). In the app
    // RadarVm.renderLoop keys frames on (id, full): the demoted newest frame is re-rendered at half resolution with a new
    // L2Frame.key, so the GPU really gets 2 uploads per scan. Fix deferred to O5 / GPU renderer.
    @Test fun scanIdsSurviveTdwrRollover() = runBlocking {
        val fs = tokc(today); val tg = FakeTgftp(fs.associate { it.name to it.readBytes() }); fs.dropLast(1).forEach { tg.listed += it.name }
        val lv = L2Live("TOKC", 0.5f, tg.fetch, tg.text, tg.range)
        lv.step(); repeat(2) { val (_, span) = size(lv, 10); lv.backfill(9, spanMs = span) }
        val before = lv.frames(L2.REF).associate { it.third.t1 to it.first }
        val want1 = picked(lv, 10).map { before.getValue(it) }
        // the newest file appears with only its first low-tilt sweep published
        val last = fs.last(); val recs = split(last.readBytes()); val p = L2.Parser(L2Live.keepFor(0.5f)); var n = 0
        for (r in recs) { p.feed(r); n += r.size; if (L2.sweepsNear(p.vol, 0.5f, L2.REF).isNotEmpty()) break }
        tg.listed += last.name; tg.limit[last.name] = n
        lv.step(); assertEquals(last.name, lv.cur!!.keys.first())
        repeat(2) { val (_, span) = size(lv, 10); lv.backfill(9, spanMs = span) }
        val after = lv.frames(L2.REF).associate { it.third.t1 to it.first }
        for ((t, id) in before) after[t]?.let { assertEquals("scan at $t changed id", id, it) }
        val want2 = picked(lv, 10).map { after.getValue(it) }
        val plan = Logic.L2Slots.plan(want1, want2)
        println("F5 (L2Live ids): new ids ${plan.upload.size} (new ${want2 - want1.toSet()})")
        assertEquals(1, plan.upload.size)
    }

    // ---------------- F6 ----------------
    @Test fun compFrameFor() {
        val cv = ms("20261102_215500")
        assertEquals(6, Logic.compFrameFor(cv, cv))                                           // exact: newest frame
        assertEquals(4, Logic.compFrameFor(cv, cv - 10 * 60_000L))
        assertEquals(5, Logic.compFrameFor(cv, cv - 6 * 60_000L))                             // nearest of two (−5 vs −10)
        assertEquals(4, Logic.compFrameFor(cv, cv - 9 * 60_000L))
        assertNull(Logic.compFrameFor(cv, cv + 6 * 60_000L))                                 // newer than the composite by 6 min (> HOLD)
        assertNull(Logic.compFrameFor(cv, cv - 36 * 60_000L))                                // 6 min before the oldest frame
    }

    // ---------------- F7 ----------------
    @Test fun tracksMigrate() {
        val T = Logic.Tracks
        assertEquals(T.SMART, T.startMode(null, false, null, 0))          // fresh install
        assertEquals(T.SMART, T.startMode(T.ALL, false, null, 0))         // 0.3.4/0.3.5 wrote All on every launch, no flag
        assertEquals(T.ALL, T.startMode(T.ALL, true, null, 0))            // flag set: the user chose All
        assertEquals(T.OFF, T.startMode(null, false, false, 0))           // 0.3.3 "storms off"
        assertEquals(T.ALL, T.startMode(T.ALL, false, null, 36))          // after the migration whatever is saved counts
        assertNull(T.migrate(T.ALL, false, 0)); assertEquals(T.ALL, T.migrate(T.ALL, true, 0))
    }

    // ---------------- F8 ----------------
    private fun holeWorld(listedFrom: Int): Triple<FakeBuckets, L2Live, () -> Unit> {
        val fb = FakeBuckets("KTLX"); val t0 = ms("20261102_200000"); var now = t0 + 12 * 300_000L
        for (i in 0 until 12) { val st = t0 + i * 300_000L; val name = FMT.format(java.time.Instant.ofEpochMilli(st).atZone(java.time.ZoneOffset.UTC))
            val recs = Synth.records("KTLX", Synth.nexradCuts(st, 280_000L))
            if (i < 11) fb.archive[fb.archiveKey(name)] = Synth.file("KTLX", st, recs)
            else { fb.vols[7] = name to Synth.chunks("KTLX", st, recs); fb.avail[7] = recs.size } }
        val hole = fb.archive.keys.toList()[5]
        fb.listingFilter = { k, n -> k != hole || n >= listedFrom }
        val lv = L2Live("KTLX", 0.5f, fb.fetch, fb.text, fb.range, clock = { now })
        return Triple(fb, lv) { now += 60_000 }
    }
    private fun retries(listedFrom: Int, polls: Int): Pair<Int, Boolean> = runBlocking {
        val (_, lv, tick) = holeWorld(listedFrom); val hr = Logic.Loop.HoleRetry(); var now = 0L; var tries = 0
        lv.step(); val (step, span) = size(lv, 10); lv.backfill(9, spanMs = span)
        repeat(polls) { tick(); now += 60_000
            val p = picked(lv, 10); val h = Logic.Loop.holes(p, step, lv.liveOldestMs()!!).firstOrNull()
            if (h != null && hr.shouldTry(h, now)) { tries++; lv.backfill(9, spanMs = span) } }
        tries to Logic.Loop.holes(picked(lv, 10), step, lv.liveOldestMs()!!).isEmpty()
    }
    @Test fun holeRetryFillsLateListing() {
        val (tries, filled) = retries(listedFrom = 3, polls = 10)       // listed only from the 3rd listing on
        println("F8: late listing filled after $tries retries"); assertTrue(filled); assertTrue(tries <= 3)
    }
    @Test fun holeRetryGivesUp() {
        val (tries, filled) = retries(listedFrom = Int.MAX_VALUE, polls = 12)
        assertFalse(filled); assertEquals(5, tries)
        assertEquals("Loop gap 1:51–2:01 PM CT (retrying)", Logic.Loop.gapNote(ms("20261102_195100"), ms("20261102_200100"), false))
        assertEquals("Loop gap 1:51–2:01 PM CT (no data upstream)", Logic.Loop.gapNote(ms("20261102_195100"), ms("20261102_200100"), true))
        assertEquals("Loop gap 11:55 AM–12:05 PM CT (retrying)", Logic.Loop.gapNote(ms("20261102_175500"), ms("20261102_180500"), false))
    }

    // ---------------- F9 ----------------
    @Test fun alertClasses() {
        assertEquals(2, MapStyle.cls("Tornado Warning")); assertEquals(2, MapStyle.cls("Severe Thunderstorm Warning"))
        assertEquals(1, MapStyle.cls("Tornado Watch")); assertEquals(1, MapStyle.cls("Wind Advisory"))
        assertEquals(0, MapStyle.cls("Special Weather Statement")); assertEquals(0, MapStyle.cls("Flood Statement")); assertEquals(0, MapStyle.cls("Red Flag Outlook"))
        fun s(w: MapStyle.Which) = MapStyle.style(w)
        assertEquals(listOf(3f, 1f, 0f), s(MapStyle.Which.WARN).let { listOf(it.lineWidth, it.lineOpacity, it.fillOpacity) })
        assertEquals(listOf(1.5f, 0.9f, 0.06f), s(MapStyle.Which.ADVISORY).let { listOf(it.lineWidth, it.lineOpacity, it.fillOpacity) })
        assertEquals(listOf(1f, 0.5f, 0f), s(MapStyle.Which.STMT).let { listOf(it.lineWidth, it.lineOpacity, it.fillOpacity) })
        assertEquals(listOf(1f, 0.55f, 0f), s(MapStyle.Which.WATCH).let { listOf(it.lineWidth, it.lineOpacity, it.fillOpacity) })   // refinement
        // every class goes to exactly one layer pair; watches under advisories/warnings, class 0 at the bottom
        val pairs = MapStyle.ALERT_PAIRS; assertEquals(MapStyle.Which.values().toSet(), pairs.flatMap { it.third }.toSet())
        assertEquals(listOf(MapStyle.STMT_FILL, MapStyle.WATCH_FILL, MapStyle.ALERT_FILL), pairs.map { it.first })
        // the Nov 2 4:00 PM CT alerts: classes written into the GeoJSON; the 47-zone Tornado Watch is one dissolved outline
        val a = File(Fix.L3, "v036/alerts_ok_1600ct.json"); val z = File(Fix.L3, "v036/zones_1600ct.json"); Fix.require("Nov 2 alerts", a.isFile && z.isFile)
        val zones = JSONObject(z.readText()); val feats = JSONObject(a.readText()).getJSONArray("features")
        val fc = JSONObject(Alerts.collection((0 until feats.length()).map { feats.getJSONObject(it) }) { zones.optJSONObject(it)?.let { g -> g.optJSONObject("geometry") ?: g } }).getJSONArray("features")
        val got = (0 until fc.length()).map { fc.getJSONObject(it).getJSONObject("properties") }.map { it.getString("event") to it.getInt("cls") }
        println("F9: $got")
        assertEquals(1, got.count { it.first == "Tornado Watch" }); assertTrue(got.all { it.second == MapStyle.cls(it.first) })
        assertEquals(setOf(0, 1, 2), got.map { it.second }.toSet())
    }

    // ---------------- F10 ----------------
    @Test fun sailsFramesStableAcrossRetire() = runBlocking {
        val f = File(Fix.L2, "l3cases/KTLX20240428_024012_V06"); Fix.require("KTLX SAILS volume Apr 28 2024", f.isFile)
        val fb = FakeBuckets("KTLX"); fb.vols[1] = "20240428_024012" to split(f.readBytes())
        val st2 = ms("20240428_024512"); val st3 = st2 + 300_000
        fb.vols[2] = "20240428_024512" to Synth.chunks("KTLX", st2, Synth.records("KTLX", Synth.nexradCuts(st2, 280_000)))
        fb.vols[3] = "20240428_025012" to Synth.chunks("KTLX", st3, Synth.records("KTLX", Synth.nexradCuts(st3, 280_000)))
        var now = st2 - 10_000; val lv = L2Live("KTLX", 0.5f, fb.fetch, fb.text, fb.range, clock = { now })
        // 0.7.15 (C): first poll stops at the first 0.5° group; the SAILS repeats come with the second poll (was one lv.step())
        fb.avail[1] = fb.vols.getValue(1).second.size; lv.step(); lv.step()
        fun mine() = lv.frames(L2.REF).map { it.third.t1 }.filter { it < st2 }
        val before = mine(); assertTrue("SAILS volume gives ${before.size} sweeps", before.size >= 2)
        now = st2 + 290_000; fb.avail[2] = fb.vols.getValue(2).second.size; lv.step(); assertEquals(2, lv.cur!!.num)
        now = st3 + 290_000; fb.avail[3] = fb.vols.getValue(3).second.size; lv.step(); assertEquals(3, lv.cur!!.num)
        assertTrue(lv.hist.values.any { it.url == null && it.start == "20240428_024012" })
        println("F10: SAILS sweeps ${before.map { Logic.ct(it) }} before and after retire")
        assertEquals(before, mine())
    }

    // ---------------- S1–S7 ----------------
    @Test fun pausedSliderFollowsScan() {
        val t = listOf(10L, 20L, 30L, 40L); assertEquals(1, Logic.Loop.follow(20L, t))
        assertEquals(0, Logic.Loop.follow(20L, listOf(20L, 30L, 40L, 50L)))                 // list shifted: same scan
        assertEquals(0, Logic.Loop.follow(25L, listOf(20L, 30L, 40L, 50L)))                 // scan gone: newest older one (20)
        assertEquals(2, Logic.Loop.follow(45L, listOf(20L, 30L, 40L, 50L)))
    }
    @Test fun siteByIdFallsBack() {
        val s = listOf(Site("FDR", "OK", 34.36, -98.98, "Frederick"), Site("TLX", "OK", 35.33, -97.28, "Oklahoma City"))
        assertEquals("TLX", Logic.siteById(s, "XXX").id); assertEquals("FDR", Logic.siteById(s, "FDR").id); assertEquals("TLX", Logic.siteById(s, null).id)
    }
    @Test fun userAgentNamesVersionAndContact() {
        assertTrue(Net.UA, Net.UA.startsWith("RedDirtRadar/${BuildConfig.VERSION_NAME} ")); assertTrue(Net.UA.contains("contact:"))
    }
    @Test fun seenIsPruned() = runBlocking {
        val fs = tokc(today); val base = ms("20261102_000000")
        val names = (0 until 300).map { "TOKC_" + FMT.format(java.time.Instant.ofEpochMilli(base + it * 360_000L).atZone(java.time.ZoneOffset.UTC)) + ".bz2" }
        val bytes = fs[0].readBytes(); val tg = FakeTgftp(names.associateWith { bytes })
        val lv = L2Live("TOKC", 0.5f, tg.fetch, tg.text, tg.range)
        for (k in 0 until 300 step 10) { tg.listed.clear(); tg.listed += names[k]; lv.step() }
        assertTrue("seen ${lv.seenSize}", lv.seenSize < 2 * (2 * 3600 / 360 + 16))
    }
    @Test fun versionAndProjectName() {
        val g = File("build.gradle").readText()
        // v0.3.6.1: the version itself is checked in V0361Test.versionIs0361
        assertTrue(Regex("versionCode (\\d+)").find(g)!!.groupValues[1].toInt() >= 11); assertTrue(Ver.atLeast(BuildConfig.VERSION_NAME, "0.3.6"))
        assertTrue(File("../settings.gradle").readText().contains("rootProject.name = \"RedDirtRadar\""))
    }

    // ---------------- U2 / U3 ----------------
    @Test fun smartHysteresis() {
        fun cell(id: String, dbz: Int) = Logic.Tracks.Cell(id, 35.5, -97.7, dbz, 0, 0, null, null)
        val sm = Logic.Tracks.Smart()
        val a = listOf(cell("A", 70), cell("B", 68), cell("C", 66), cell("D", 64), cell("E", 62), cell("F", 61), cell("G", 58))
        assertEquals(listOf("A", "B", "C", "D", "E"), sm.update(a))
        // F edges past E: E (rank 6, still ≥ 50 % of the 5th) keeps its track
        val b = a.map { if (it.id == "F") cell("F", 63) else it }
        assertTrue("E" in sm.update(b))
        // E drops out of the top 7: one miss is tolerated, the second drops it
        val c = b.filter { it.id != "E" } + listOf(cell("H", 63), cell("I", 63), cell("E", 56))
        assertTrue("E" in sm.update(c)); assertFalse("E" in sm.update(c))
    }
    @Test fun autoSiteHysteresis() {
        val tlx = Site("TLX", "OK", 35.333, -97.278, "Oklahoma City"); val vnx = Site("VNX", "OK", 36.741, -98.128, "Vance AFB")
        val s = listOf(tlx, vnx)
        val mid = 36.03 to -97.70                                   // about equally far
        assertEquals("TLX", Logic.autoSite(s, tlx, mid.first, mid.second, 0, 10_000_000).id)
        assertEquals("VNX", Logic.autoSite(s, tlx, 36.6, -98.0, 0, 10_000_000).id)
        assertEquals("TLX", Logic.autoSite(s, tlx, 36.6, -98.0, 9_700_000, 10_000_000).id)   // switched 5 min ago (< 10 min hold)
        assertEquals("TLX", Logic.autoSite(s, null, 35.5, -97.7).id)
    }
    @Test fun gapMarksAndHoles() {
        val st = 270_000L; val t = listOf(0L, 270_000L, 540_000L, 1_200_000L, 1_470_000L)
        assertEquals(listOf(540_000L to 1_200_000L), Logic.Loop.gaps(t, st))
        assertEquals(1, Logic.Loop.gapMarks(t, st).size); assertEquals(0.625f, Logic.Loop.gapMarks(t, st)[0], 1e-4f)
        assertEquals(listOf(540_000L to 1_200_000L), Logic.Loop.holes(t, st, 1_200_000L))
        assertTrue(Logic.Loop.holes(t, st, 1_100_000L).isEmpty())                       // hole reaches into the live pair
        val hr = Logic.Loop.HoleRetry(); val h = 1L to 2L
        assertTrue(hr.shouldTry(h, 0)); assertFalse(hr.shouldTry(h, 30_000)); assertTrue(hr.shouldTry(h, 60_000))
    }
    @Test fun eventLogRing() {
        var now = ms("20261102_215600"); val log = Logic.EventLog(5) { now }
        for (i in 1..8) { log.add("line $i"); now += 1000 }
        assertEquals(5, log.size); assertTrue(log.lines().first().endsWith("line 4")); assertTrue(log.lines().last().startsWith("3:56:07 PM CT"))
        log.add("same"); log.add("same"); assertTrue(log.lines().last().endsWith("same (×2)"))
    }
    @Test fun tapReadout() {
        assertNull(Logic.tapReadout(null, emptyList()))
        assertEquals("42 dBZ\nHere: Tornado Warning · Level II", Logic.tapReadout("42 dBZ", listOf("Tornado Warning", "Level II", "Tornado Warning")))
    }
}
