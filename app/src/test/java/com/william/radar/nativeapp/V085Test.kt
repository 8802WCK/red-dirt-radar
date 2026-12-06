package com.william.radar.nativeapp

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** 0.8.5: TDWR (tgftp) backfill reads older files in parallel, newest first, with a time limit; clearer loading labels. */
class V085Test {
    private val t0 = java.time.Instant.parse("2026-12-05T20:00:00Z").toEpochMilli()
    private fun fmt(ms: Long) = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss").withZone(java.time.ZoneOffset.UTC).format(java.time.Instant.ofEpochMilli(ms))
    private class Net(val files: LinkedHashMap<String, ByteArray>, val clock: (() -> Unit)? = null) {
        val inflight = AtomicInteger(); val maxIn = AtomicInteger(); val firstReq = java.util.Collections.synchronizedList(ArrayList<String>())
        val text: suspend (String) -> String = { files.entries.joinToString("\n") { "${it.value.size} ${it.key}" } }
        val range: suspend (String, Long, Long) -> Pair<ByteArray, Long?> = { u, a, b ->
            val n = u.substringAfterLast('/'); val f = files[n] ?: throw HttpError(404)
            if (a == 0L) firstReq += n
            val now = inflight.incrementAndGet(); maxIn.accumulateAndGet(now) { x, y -> maxOf(x, y) }
            try { delay(40); clock?.invoke()
                (if (a >= f.size) ByteArray(0) else f.copyOfRange(a.toInt(), minOf(f.size.toLong(), b + 1).toInt())) to f.size.toLong() }
            finally { inflight.decrementAndGet() } }
    }
    private fun net(n: Int, clock: (() -> Unit)? = null): Net {
        val m = LinkedHashMap<String, ByteArray>()
        for (i in 0 until n) { val st = t0 + i * 360_000L
            val recs = Synth.records("TOKC", Synth.tdwrCuts(st, repeats = 1), perRecord = 120, shape = { 120 to 60 }, raw = { _, _, _ -> 90 })
            m["TOKC_${fmt(st)}.bz2"] = Synth.file("TOKC", st, recs) }
        return Net(m, clock)
    }

    @Test fun olderTdwrFilesAreFetchedInParallelNewestFirstAndAllAdded() = runBlocking {
        val n = net(8); var calls = 0
        val lv = L2Live("TOKC", 0.5f, { throw RuntimeException("no whole-file fetch") }, n.text, n.range)
        lv.backfill(6, spanMs = 6 * 360_000L, onFile = { calls++ })
        assertEquals("up to TGFTP_PAR (3) files in flight, never more", 3, n.maxIn.get())
        val names = n.files.keys.toList()
        assertEquals("newest first", names.takeLast(6).reversed().take(3).toSet(), n.firstReq.take(3).toSet())
        assertEquals("one onFile per file, as each arrives", 6, calls)
        assertEquals("every file is held", 6, lv.hist.values.count { it.data.isNotEmpty() })
    }

    @Test fun aSlowTdwrBackfillStopsStartingFilesAfterTheTimeLimit() = runBlocking {
        var now = t0
        val n = net(12, clock = { now += 40_000L })
        val lv = L2Live("TOKC", 0.5f, { throw RuntimeException("no whole-file fetch") }, n.text, n.range, { now })
        lv.backfill(10, spanMs = 10 * 360_000L)
        assertEquals("first batch only (3 × 40 s > 90 s)", L2Live.TGFTP_PAR, lv.hist.values.count { it.data.isNotEmpty() })
        assertTrue(lv.log.lines().toString(), lv.log.lines().any { it.contains("tgftp backfill stopped after") })
    }

    @Test fun underMemoryPressureTdwrBackfillGoesOneFileAtATimeAndDecodeWidthDrops() = runBlocking {
        assertEquals(1, L2Live.widthFor(2, 240_000_000L, 268_000_000L)); assertEquals(2, L2Live.widthFor(2, 150_000_000L, 268_000_000L))
        assertEquals(1, L2Live.widthFor(2, 188_000_000L, 268_000_000L)); assertEquals(2, L2Live.widthFor(2, 186_000_000L, 268_000_000L))
        val n = net(6)
        val lv = L2Live("TOKC", 0.5f, { throw RuntimeException("no whole-file fetch") }, n.text, n.range)
        lv.heapProbe = { 250_000_000L to 268_000_000L }
        lv.backfill(5, spanMs = 5 * 360_000L)
        assertEquals("one file in flight under pressure", 1, n.maxIn.get())
        assertEquals(5, lv.hist.values.count { it.data.isNotEmpty() })
        assertTrue(lv.log.lines().toString(), lv.log.lines().none { it.contains("backfill decodes one volume") }) // NEXRAD-only line
    }

    @Test fun loadingLabelsShowProgressAndTheButtonJustSaysHowManyFrames() {
        assertEquals("Older frames 9/21", loopFillLabel(9, 21))
        assertEquals("13f ▾", frameCountBarBtn(21, {}, loaded = 13, asked = 21) {}.text)
        assertEquals("light-data cap keeps its form", "6/21f ▾", frameCountBarBtn(6, {}, asked = 21) {}.text)
    }
    @Test fun versionIs085() { assertEquals(51, BuildConfig.VERSION_CODE); assertEquals("0.8.5-beta", BuildConfig.VERSION_NAME) }
}

/** 0.8.5: the heap probe defaults to "no pressure" in JVM tests; the app installs the real one. */
class V085fProbeTest {
    @Test fun probeDefaultsToNoPressureAndWidthDropsOnlyWhenTheProbeSaysSo() {
        val lv = L2Live("KTLX", 0.5f, { ByteArray(0) }, { "" }, { _, _, _ -> ByteArray(0) to null })
        val (u, m) = lv.heapProbe()
        assertEquals("no pressure by default", 2, L2Live.widthFor(2, u, m))
        assertEquals("pressure: one at a time", 1, L2Live.widthFor(2, 250_000_000L, 268_000_000L))
        assertEquals(0L to 0L, lv.heapProbe())
    }
}
