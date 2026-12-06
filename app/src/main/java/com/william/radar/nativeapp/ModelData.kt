package com.william.radar.nativeapp

import kotlinx.coroutines.CancellationException
import okhttp3.Request
import java.util.Calendar
import java.util.TimeZone

/** v0.4.5 (0.6 groundwork): NOAA model inventories (.idx) and byte-range downloads of single GRIB2 fields from the
 *  public NOAA Open Data buckets on AWS (HRRR, GFS). No UI yet; everything goes through a [NetBudget]. */
object GribIdx {
    /** One .idx line: "n:offset:d=YYYYMMDDHH:VAR:LEVEL:FORECAST:". [end] is exclusive (the next message's offset), null
     *  for the last message in the file (read to the end). Sub-messages ("3.1", "3.2") share their parent's range. */
    data class Entry(val msg: String, val offset: Long, val end: Long?, val run: String, val variable: String, val level: String, val forecast: String)
    data class Want(val variable: String, val level: String)
    /** A contiguous byte range [from, to] (to inclusive, null = to the end) covering one or more entries. */
    data class Span(val from: Long, val to: Long?, val entries: List<Entry>)

    /** Parse an inventory. Lines that do not parse are skipped (counted in [skipped] of the result's caller if needed). */
    fun parse(text: String): List<Entry> {
        data class Raw(val msg: String, val off: Long, val p: List<String>)
        val raws = text.lineSequence().mapNotNull { line ->
            val p = line.trim().split(':')
            if (p.size < 6) return@mapNotNull null
            val off = p[1].toLongOrNull() ?: return@mapNotNull null
            if (off < 0 || !p[2].startsWith("d=")) return@mapNotNull null
            Raw(p[0], off, p)
        }.toList()
        val offsets = raws.map { it.off }.distinct().sorted()
        return raws.map { r ->
            val nextIdx = offsets.binarySearch(r.off) + 1
            Entry(r.msg, r.off, offsets.getOrNull(nextIdx), r.p[2].removePrefix("d="), r.p[3], r.p[4], r.p[5])
        }
    }
    /** The entry for each wanted (variable, level), exact match, first occurrence. Missing wants are absent. */
    fun select(entries: List<Entry>, wants: List<Want>): Map<Want, Entry> =
        wants.distinct().mapNotNull { w -> entries.firstOrNull { it.variable == w.variable && it.level == w.level }?.let { w to it } }.toMap()
    /** Merge entries into as few ranges as possible: neighbours whose gap is ≤ [maxGap] bytes share one request (0 = only
     *  directly adjacent messages). */
    fun spans(selected: Collection<Entry>, maxGap: Long = 0): List<Span> {
        val sorted = selected.distinctBy { it.offset }.sortedBy { it.offset }
        val out = ArrayList<Span>()
        for (e in sorted) {
            val last = out.lastOrNull()
            if (last != null && last.to != null && e.offset - (last.to + 1) <= maxGap) out[out.size - 1] = Span(last.from, e.end?.minus(1), last.entries + e)
            else out += Span(e.offset, e.end?.minus(1), listOf(e))
        }
        return out
    }
}

/** Where GRIB bytes come from (the real one is [NoaaHttp]; tests use a counting fake). */
interface RangeSource {
    suspend fun text(url: String): String
    /** Bytes [from, to] of [url]; [to] null = to the end of the object. */
    suspend fun range(url: String, from: Long, to: Long?): ByteArray
}

/** OkHttp through [Net.call] (cancellable, counted in Net.rxBytes like all app downloads). */
object NoaaHttp : RangeSource {
    override suspend fun text(url: String): String = Net.get(url, "text/plain")
    override suspend fun range(url: String, from: Long, to: Long?): ByteArray =
        Net.call(Request.Builder().url(url).header("User-Agent", Net.UA).header("Range", "bytes=$from-${to ?: ""}").build()) { r ->
            if (r.code != 206) throw HttpError(if (r.isSuccessful) 0 else r.code)   // a 200 would be the whole 100+ MB file
            val cr = r.header("Content-Range") ?: throw HttpError(0)
            if (!cr.startsWith("bytes $from-")) throw HttpError(0)
            r.body.bytes().also { Net.rxBytes.addAndGet(it.size.toLong()) }
        }
}

/** v0.4.5: fetch single GRIB2 messages by name through the .idx inventory, inside a [NetBudget]. */
class IdxFetcher(private val src: RangeSource, private val budget: NetBudget, private val maxGap: Long = 0) {
    /** [refused] (r1): optional wants the budget refused this time (not "absent from the inventory"). */
    class Result(val run: String, val fields: Map<GribIdx.Want, ByteArray>, val missing: List<GribIdx.Want>, val refused: List<GribIdx.Want> = emptyList())

    /** r1 (Claude #2): [onMessage] gets each message as soon as its range is in (so a caller can store it before a later
     *  range is refused); ranges that hold only [optional] wants go LAST, and a budget refusal on one of those is not an
     *  error: the want is reported in [Result.refused] and the rest is returned. */
    suspend fun fetch(gribUrl: String, wants: List<GribIdx.Want>, optional: Set<GribIdx.Want> = emptySet(),
                      onMessage: (suspend (GribIdx.Want, ByteArray) -> Unit)? = null): Result {
        val idx = budget.run(IDX_EST, { it.length.toLong() }) { src.text("$gribUrl.idx") }
        val entries = GribIdx.parse(idx)
        if (entries.isEmpty()) throw Grib2.Malformed("empty or unreadable inventory $gribUrl.idx")
        val sel = GribIdx.select(entries, wants)
        val out = LinkedHashMap<GribIdx.Want, ByteArray>(); val refused = ArrayList<GribIdx.Want>()
        fun optOnly(span: GribIdx.Span) = sel.none { (w, e) -> e in span.entries && w !in optional }
        for (span in GribIdx.spans(sel.values, maxGap).sortedBy { if (optOnly(it)) 1 else 0 }) {   // stable: file order kept within each group
            val est = span.to?.let { it - span.from + 1 } ?: FIELD_EST
            val bytes = try { budget.run(est, { it.size.toLong() }) { src.range(gribUrl, span.from, span.to) } }
                catch (e: NetBudget.Denied) { if (!optOnly(span)) throw e; sel.forEach { (w, en) -> if (en in span.entries) refused += w }; continue }
            if (span.to != null && bytes.size.toLong() != span.to - span.from + 1) throw Grib2.Malformed("range ${span.from}-${span.to}: got ${bytes.size} bytes")
            for ((w, e) in sel) if (e in span.entries) { val m = slice(bytes, span.from, e); out[w] = m; onMessage?.invoke(w, m) }
        }
        return Result(entries.first().run, out, wants.distinct().filter { it !in out }, refused)
    }

    /** One message out of a span, checked to start with "GRIB" and (when its end is known) finish with "7777". */
    private fun slice(b: ByteArray, from: Long, e: GribIdx.Entry): ByteArray {
        val s = (e.offset - from).toInt(); val t = e.end?.let { (it - from).toInt() } ?: b.size
        if (s < 0 || t > b.size || t - s < 16) throw Grib2.Malformed("message ${e.msg} outside the downloaded range")
        val m = b.copyOfRange(s, t)
        if (String(m, 0, 4, Charsets.US_ASCII) != "GRIB") throw Grib2.Malformed("message ${e.msg} does not start with GRIB")
        if (e.end != null && String(m, m.size - 4, 4, Charsets.US_ASCII) != "7777") throw Grib2.Malformed("message ${e.msg} does not end with 7777")
        return m
    }

    /** Newest available run first; a run whose .idx is not published yet (404) falls back to the previous run (W-4).
     *  Returns the run time used and whether it was a fallback. */
    suspend fun fetchLatest(model: NoaaModels.Model, fh: Int, wants: List<GribIdx.Want>, now: Long = System.currentTimeMillis()): Triple<Long, Boolean, Result> {
        val runs = NoaaModels.runsToTry(model, now)
        var last: Exception? = null
        for ((i, run) in runs.withIndex()) {
            try { return Triple(run, i > 0, fetch(NoaaModels.url(model, run, fh), wants)) }
            catch (e: CancellationException) { throw e }
            catch (e: HttpError) { if (e.code != 404) throw e; last = e }
        }
        throw last ?: HttpError(404)
    }

    companion object { const val IDX_EST = 64_000L; const val FIELD_EST = 3_000_000L }
}

/** v0.4.5: NOAA Open Data (AWS) file names for HRRR (CONUS surface, hourly runs) and GFS (0.25°, 6-hourly runs). */
object NoaaModels {
    /** [lagMin] = typical delay from run time until forecast hour files appear (both buckets; checked Nov 13 2026). */
    enum class Model(val cycleHours: Int, val lagMin: Int, val maxFh: Int) { HRRR(1, 55, 18), GFS(6, 210, 384) }

    fun url(m: Model, runMs: Long, fh: Int): String {
        require(fh in 0..m.maxFh) { "forecast hour $fh outside 0..${m.maxFh} for $m" }
        val c = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = runMs }
        val ymd = "%04d%02d%02d".format(c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH))
        val hh = "%02d".format(c.get(Calendar.HOUR_OF_DAY))
        return when (m) {
            Model.HRRR -> "https://noaa-hrrr-bdp-pds.s3.amazonaws.com/hrrr.$ymd/conus/hrrr.t${hh}z.wrfsfcf${"%02d".format(fh)}.grib2"
            Model.GFS -> "https://noaa-gfs-bdp-pds.s3.amazonaws.com/gfs.$ymd/$hh/atmos/gfs.t${hh}z.pgrb2.0p25.f${"%03d".format(fh)}"
        }
    }
    /** The newest run expected to be out at [now] (run time + lag ≤ now), then the [n] − 1 runs before it. */
    fun runsToTry(m: Model, now: Long, n: Int = 2): List<Long> {
        val cyc = m.cycleHours * 3_600_000L
        val newest = Math.floorDiv(now - m.lagMin * 60_000L, cyc) * cyc
        return (0 until n).map { newest - it * cyc }
    }
}
