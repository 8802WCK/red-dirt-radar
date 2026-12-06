package com.william.radar.nativeapp

import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

/* NEXRAD Level II (Archive II, Message 31) decoder + polar→Mercator rasterizer.
   Pure Kotlin/JVM (no Android APIs) so it is unit-tested on the box against real volumes. */

/** One moment on one radial. Raw codes: 0 = below threshold, 1 = range folded, >=2 → (raw-offset)/scale. */
class Moment(val ng: Int, val first: Int, val gs: Int, val scale: Float, val offset: Float, private val d8: ByteArray?, private val d16: ShortArray?) {
    val wide get() = d16 != null
    fun raw(g: Int): Int = if (d8 != null) d8[g].toInt() and 0xFF else d16!![g].toInt() and 0xFFFF
    fun value(raw: Int): Float = (raw - offset) / scale
    val maxRange get() = first + ng * gs
    // v0.4.4: no blank(): the interference filter is a mask (L2.spikeMask); raw moment data is never changed.
    fun filled(g: Int) = g in 0 until ng && raw(g) >= 2
}

class Radial(val az: Float, val azRes: Int, val time: Long, val status: Int, val nyq: Float, val moms: Array<Moment?>)

class Cut(val elNum: Int) {
    val radials = ArrayList<Radial>(720)
    private var elSum = 0.0; private var elN = 0
    var complete = false
    var kept = true                         // false → metadata only (moment data dropped to save memory)
    internal var decided = false            // v0.3.6: kept is final (after KEEP_DECIDE radials or at the cut's end)
    /** v0.4.4: memoized interference masks per moment (L2.spikeMask), each valid for the radial count it was built
     *  from; guarded by synchronized(this). Never changes the raw moment data. */
    internal val spikeMasks = arrayOfNulls<SpikeMask>(5)
    internal val nonWeatherMasks = arrayOfNulls<SpikeMask>(2)
    internal val mergedMasks = arrayOfNulls<SpikeMask>(8)
    val momentNames = HashSet<String>()
    var maxGates = IntArray(L2.MOMENTS.size)
    val el: Float get() = if (elN == 0) 0f else (elSum / elN).toFloat()
    var count = 0
    var t0 = 0L
    var t1 = 0L
    internal fun addEl(e: Float) { elSum += e; elN++ }
    /** v0.3.6.1: keep/drop was set from the VCP (Message 5) commanded angle at the first radial. */
    internal var byVcp = false
    /** v0.3.6.1: the VCP said drop but the measured elevations said keep: the first radials have no moments, so the cut
     *  is never shown (never marked complete). Only happens if Message 5 does not match the radials (not seen in data). */
    internal var damaged = false
    internal fun copyEl(o: Cut) { elSum = o.elSum; elN = o.elN }
    internal fun setEl(e: Float) { elSum = e.toDouble(); elN = 1 }
    fun has(m: Int) = L2.MOMENTS[m] in momentNames
    /** v0.7.4 (long loops, Stubs.cut): ≥ 0 on a metadata-only copy of a drawn archive sweep: its radial count, and
     *  whether it was a full sweep. Its [radials] list is empty. */
    var stubRadials = -1
    var stubFull = false
    val isStub: Boolean get() = stubRadials >= 0
    /** Radials of the sweep (a stub's recorded count). */
    val nRadials: Int get() = if (stubRadials >= 0) stubRadials else radials.size
}

class Volume {
    var icao = ""; var lat = Double.NaN; var lon = Double.NaN; var heightM = 0; var vcp = 0
    /** v0.3.6.1 (Q5/Q7): commanded elevation angle of each cut from Message 5 (VCP) in the metadata record, index
     *  elNum − 1 (SAILS/MRLE repeats included; checked on KTLX VCP 212 with and without SAILS and TOKC VCP 80); null when
     *  the volume has no Message 5 (legacy files, chunks without the S chunk). */
    var vcpEl: FloatArray? = null
    fun vcpAngle(elNum: Int): Float? = vcpEl?.getOrNull(elNum - 1)
    /** true when the Nyquist velocity was estimated (TDWR: from the unambiguous range), not read from the file. */
    var nyqEst = false
    val cuts = java.util.TreeMap<Int, Cut>()
    var complete = false
    val tilts: List<Float> get() {                // distinct elevation angles (0.1° groups), ascending
        val out = ArrayList<Float>()
        for (c in cuts.values.sortedBy { it.el }) if (out.none { abs(it - c.el) < 0.25f }) out += (c.el * 10).roundToInt() / 10f
        return out
    }
}

/** v0.4.4 (BLK-2): non-destructive interference mask for one moment of one cut. Gate g of radial ri (index into
 *  Cut.radials) is hidden when masked(ri, g); the raw data stays intact for the tap readout and later tools. */
class SpikeMask(internal val rows: Array<java.util.BitSet?>, val stats: L2.SpikeStats, internal val nRadials: Int) {
    fun masked(ri: Int, g: Int): Boolean { val b = rows.getOrNull(ri) ?: return false; return g >= 0 && b.get(g) }
    val isEmpty: Boolean get() = stats.gates == 0
    /** Number of masked gates on one radial (tests / diagnostics). */
    fun count(ri: Int): Int = rows.getOrNull(ri)?.cardinality() ?: 0
    companion object { val NONE = SpikeMask(emptyArray(), L2.SpikeStats(), -1) }
}

object L2 {
    val MOMENTS = arrayOf("REF", "VEL", "SW", "ZDR", "RHO")
    /** r1 (second 0.7.4 review, opt 16): the data block names msg31 acts on, matched on raw bytes. */
    private val BLOCK_TAGS = arrayOf("VOL", "RAD") + MOMENTS
    /** The 3-byte data block name at [p] as one of [BLOCK_TAGS] (a shorter name is padded with a space or NUL, as the
     *  0.7.4 String(…).trim() accepted), or null for any other block (ELV, PHI, CFP …). */
    fun blockTag(bb: java.nio.ByteBuffer, p: Int): String? {
        val a = bb.get(p).toInt() and 0xFF; val b = bb.get(p + 1).toInt() and 0xFF; val c = bb.get(p + 2).toInt() and 0xFF
        for (t in BLOCK_TAGS) if (t[0].code == a && t[1].code == b && (if (t.length == 3) t[2].code == c else c <= 0x20)) return t
        return null
    }
    const val REF = 0; const val VEL = 1; const val SW = 2; const val ZDR = 3; const val RHO = 4
    const val KT = 1.943844f
    /** Products shown to the user (index into TABLES). SRV is derived from the VEL moment. */
    const val P_SRV = 5
    fun momentOf(p: Int) = if (p == P_SRV) VEL else p

    /** Incremental parser. Feed it a whole Archive II file, Range pieces of one, or the S/I/E chunks
     *  of the real-time bucket in order; it decodes every complete bzip2 LDM record as it arrives.
     *  `keepEl` decides which elevation cuts keep moment data (others keep metadata only). */
    class Parser(val keepEl: (Float) -> Boolean = { true }, val keepMom: (Int) -> Boolean = { true }) {
        val vol = Volume()
        private var buf = ByteArray(0); private var len = 0; private var off = 0
        private var headerChecked = false
        var bytesIn = 0L; private set
        var records = 0; private set

        /** Corrupt-data handling (v0.3.0): a record whose bzip2 stream fails to decode is skipped; a record header that
         *  is not "length + BZh?1AY&SY" or carries an implausible length makes the parser resynchronise on the next
         *  bzip2 stream marker instead of silently dropping the rest of the volume. Every skip is counted here. */
        var warnings = 0; private set
        var lastWarning = ""; private set
        var skippedBytes = 0L; private set
        private var scanFrom = -1          // resume point for the "does a new record start inside this one?" scan
        private fun warn(msg: String) { warnings++; lastWarning = msg }

        /** offset k ≥ from where a bzip2 stream starts ("BZh" level '1'..'9' then the 0x314159265359 block magic), or -1. */
        private fun findMarker(from: Int, to: Int): Int {
            var k = max(from, 0); val end = min(to, len) - 10
            while (k <= end) {
                if (buf[k] == 0x42.toByte() && buf[k + 1] == 0x5A.toByte() && buf[k + 2] == 0x68.toByte() && buf[k + 3] in 0x31..0x39 &&
                    buf[k + 4] == 0x31.toByte() && buf[k + 5] == 0x41.toByte() && buf[k + 6] == 0x59.toByte() && buf[k + 7] == 0x26.toByte() &&
                    buf[k + 8] == 0x53.toByte() && buf[k + 9] == 0x59.toByte()) return k
                k++ }
            return -1
        }
        private fun streamStart(at: Int) = len - at >= 10 && findMarker(at, at + 10) == at

        /** r3 (Gemini): called after each whole record is decoded with the bytes consumed so far (fed − still buffered). */
        var onRecord: ((Long) -> Unit)? = null
        fun feed(b: ByteArray, n: Int = b.size) {
            bytesIn += n
            if (len + n > buf.size) buf = buf.copyOf(max(len + n, buf.size * 2))
            System.arraycopy(b, 0, buf, len, n); len += n
            while (true) {
                if (len - off >= 24 && buf[off] == 'A'.code.toByte() && buf[off + 1] == 'R'.code.toByte() && buf[off + 2] == '2'.code.toByte()) {
                    off += 24; headerChecked = true; scanFrom = -1; continue }          // volume header (file start or S chunk)
                if (len - off < 4) break
                val sz = abs(ByteBuffer.wrap(buf, off, 4).int)
                if (len - off < 14) break
                if (sz == 0 && records == 0 && headerChecked && !streamStart(off + 4)) {   // legacy uncompressed Archive II (e.g. 2013 files): raw message stream
                    messages(buf.copyOfRange(off, len)); off = len; break }
                if (!streamStart(off + 4)) {
                    // not a record header: resynchronise on the next bzip2 stream
                    val m = findMarker(off + 5, len)
                    if (m < 0) { val keep = max(off, len - 13); if (keep > off) { skippedBytes += keep - off; off = keep }; break }
                    warn("corrupt Level II record header; skipped ${m - 4 - off} bytes"); skippedBytes += m - 4 - off; off = m - 4; scanFrom = -1; continue }
                // A bogus length word either overruns the next record (records lost) or makes us wait forever for bytes
                // that never come. If another bzip2 stream starts inside the claimed extent the length is wrong:
                // decode up to that stream instead. (Each byte is scanned once; scanFrom resumes across feeds.)
                val badLen = sz < 14 || sz > MAX_RECORD
                val extEnd = if (badLen) len else min(len, off + 4 + sz)
                val m = findMarker(max(off + 14, scanFrom), extEnd)
                if (m >= 0) {
                    warn(if (badLen) "implausible Level II record length $sz; recovered at the next record" else "Level II record length $sz overruns the next record; trimmed")
                    decodeRecord(off + 4, m - 4 - (off + 4)); off = m - 4; scanFrom = -1; continue }
                if (badLen || len - off - 4 < sz) { scanFrom = max(off + 14, extEnd - 10); break }
                if (!decodeRecord(off + 4, sz)) {
                    // too-short length: the stream was truncated → retry up to the next stream marker if one is buffered
                    val m2 = findMarker(off + 4 + sz, len)
                    if (m2 >= 0 && decodeRecord(off + 4, m2 - 4 - (off + 4), quiet = true)) { warn("Level II record length $sz too short; recovered"); off = m2 - 4; scanFrom = -1; continue }
                    warn("damaged Level II record skipped"); skippedBytes += sz }
                off += 4 + sz; scanFrom = -1
                onRecord?.invoke(bytesIn - (len - off))
            }
            if (off == len) { off = 0; len = 0; scanFrom = -1; if (buf.size > 4_000_000) buf = ByteArray(0) }  // keep memory flat
            else if (off > 1_000_000) { System.arraycopy(buf, off, buf, 0, len - off); len -= off; if (scanFrom >= 0) scanFrom = max(0, scanFrom - off); off = 0 }
        }

        /** v0.7.4 (decoder buffer pooling): false → the 0.3.0–0.7.3 path (a new output stream and a copy per record);
         *  tests decode every real volume both ways and compare them gate by gate. */
        var pooled = true
        /** v0.7.4: records decoded into the reused buffer. */
        var pooledRecords = 0; private set
        private fun decodeRecord(at: Int, n: Int, quiet: Boolean = false): Boolean {
            if (n <= 0) return false
            if (!pooled) {
                val rec = try { bunzip(buf, at, n) } catch (e: Exception) { return false }
                records++
                try { messages(rec) } catch (e: Exception) { warn("bad message in Level II record (${e.javaClass.simpleName})") }
                return true
            }
            // v0.7.4: the record decodes straight into a pooled buffer (DecodePool) and its messages are parsed from it;
            // msg31 copies every moment out (copyOfRange / ShortArray), so nothing keeps a reference into it. 0.3.0–0.7.3
            // made a ByteArrayOutputStream of 6× the record, grew it, then copied it out (toByteArray) for every record.
            var out = DecodePool.take(max(1 shl 20, n * 6)); var k = 0
            try {
                try {
                    BZip2CompressorInputStream(ByteArrayInputStream(buf, at, n)).use { z ->
                        while (true) { if (k == out.size) out = out.copyOf(out.size * 2)
                            val r = z.read(out, k, out.size - k); if (r < 0) break; k += r } }
                } catch (e: Exception) { return false }
                records++; pooledRecords++
                try { messages(out, k) } catch (e: Exception) { warn("bad message in Level II record (${e.javaClass.simpleName})") }
                return true
            } finally { DecodePool.give(out) }
        }

        private fun messages(rec: ByteArray, size: Int = rec.size) {
            val bb = ByteBuffer.wrap(rec, 0, size).order(ByteOrder.BIG_ENDIAN)
            var p = 0
            while (p + 28 <= size) {
                val h = p + 12
                val size = (bb.getShort(h).toInt() and 0xFFFF) * 2
                val type = rec[h + 3].toInt() and 0xFF
                if (type == 31) { if (size < 16 || h + size > bb.limit()) break
                    try { msg31(bb, h + 16) } catch (e: IndexOutOfBoundsException) { warn("truncated radial skipped") }
                    p = h + size }
                else { if (type == 5 && vol.vcpEl == null) try { msg5(bb, h + 16, bb.limit()) } catch (e: IndexOutOfBoundsException) { }
                    p += 2432 }
            }
        }

        /** v0.3.6.1: Message 5 (VCP): halfword 4 = number of elevation cuts, cut records of 23 halfwords from byte 22,
         *  first halfword = elevation angle as a 16-bit binary angle (× 180/32768°). Implausible content is ignored. */
        private fun msg5(bb: ByteBuffer, o: Int, end: Int) {
            val n = bb.getShort(o + 6).toInt() and 0xFFFF
            if (n !in 1..32 || o + 22 + 46 * n > end) return
            val a = FloatArray(n) { (bb.getShort(o + 22 + 46 * it).toInt() and 0xFFFF) * 180f / 32768f }
            if (a.all { it in -1f..60f }) vol.vcpEl = a
        }

        private fun msg31(bb: ByteBuffer, o: Int) {
            val ms = bb.getInt(o + 4).toLong() and 0xFFFFFFFFL
            val jd = bb.getShort(o + 8).toInt() and 0xFFFF
            val az = bb.getFloat(o + 12)
            val azRes = bb.get(o + 20).toInt() and 0xFF
            val status = bb.get(o + 21).toInt() and 0xFF
            val elNum = bb.get(o + 22).toInt() and 0xFF
            val el = bb.getFloat(o + 24)
            val nb = bb.getShort(o + 30).toInt() and 0xFFFF
            val t = (jd - 1) * 86_400_000L + ms
            // v0.3.6 (found by the F2 test): the first radial's elevation is unreliable while the antenna moves to the
            // next tilt (KTLX VCP 35: the 0.9° cut starts at 0.7°), and 0.3.5 decided keep/drop on it alone, so a whole
            // 0.9° sweep was held in memory for a 0.5° loop.
            // v0.3.6.1 (Q7): when the volume's Message 5 gives this cut's commanded angle, keep/drop is set from it at the
            // first radial. At radial KEEP_DECIDE it is checked against that radial's measured elevation; only a gross
            // disagreement (> VCP_TRUST°, i.e. Message 5 misread) lets the measurement win. Without Message 5 the elevation
            // of radial KEEP_DECIDE decides, as in 0.3.6. A median of the first 30 radials was tried and rejected: on
            // KTLX 11:13 UTC Nov 2 the 0.9° cut's first 30 radials have a median of 0.77° (antenna still climbing), which
            // the 0.5° keep window (±0.3°) would keep; radial 30 reads 0.84°.
            val cut = vol.cuts.getOrPut(elNum) { Cut(elNum).also { c -> c.kept = true; c.t0 = t
                vol.vcpAngle(elNum)?.let { va -> c.byVcp = true; c.kept = keepEl(va) } } }
            cut.addEl(el); cut.count++; cut.t1 = t
            if ((status == 2 || status == 4) && !cut.damaged) cut.complete = true
            if (status == 4) vol.complete = true
            if (vol.icao.isEmpty()) vol.icao = String(CharArray(4) { (bb.get(o + it).toInt() and 0xFF).toChar() })
            var nyq = 0f
            val moms = arrayOfNulls<Moment>(MOMENTS.size)
            for (i in 0 until min(nb, 10)) {
                val bp = o + bb.getInt(o + 32 + i * 4)
                if (bp <= o || bp + 28 > bb.limit()) continue
                // r1 (second 0.7.4 review, opt 16): matched on the raw bytes (no String per data block)
                val nm = blockTag(bb, bp + 1)
                when (nm) {
                    "VOL" -> if (vol.lat.isNaN()) { vol.lat = bb.getFloat(bp + 8).toDouble(); vol.lon = bb.getFloat(bp + 12).toDouble()
                        vol.heightM = bb.getShort(bp + 16).toInt(); vol.vcp = bb.getShort(bp + 40).toInt() and 0xFFFF }
                    "RAD" -> { nyq = bb.getShort(bp + 16) / 100f
                        // TDWR Level II leaves the Nyquist field 0. Estimate it from the unambiguous range of the same
                        // radial: PRF = c / (2·Ru), Vn = λ·PRF / 4 with the TDWR C-band wavelength (5.60–5.65 GHz → 5.31–5.35 cm).
                        val ru = bb.getShort(bp + 6) * 100f
                        if (nyq <= 0f && ru > 0f && isTdwr(vol.icao)) { nyq = TDWR_LAMBDA * 299_792_458f / (8f * ru); vol.nyqEst = true } }
                    else -> {
                        val mi = if (nm == null) -1 else MOMENTS.indexOf(nm); if (mi < 0 || nm == null) continue
                        cut.momentNames += nm
                        val ng = bb.getShort(bp + 8).toInt() and 0xFFFF
                        if (ng > cut.maxGates[mi]) cut.maxGates[mi] = ng
                        if (!cut.kept || !keepMom(mi)) continue
                        val first = bb.getShort(bp + 10).toInt() and 0xFFFF; val gs = bb.getShort(bp + 12).toInt() and 0xFFFF
                        val ws = bb.get(bp + 19).toInt() and 0xFF
                        val sc = bb.getFloat(bp + 20); val of = bb.getFloat(bp + 24)
                        val d0 = bp + 28
                        if (d0 + ng * (ws / 8) > bb.limit() || sc == 0f) continue
                        moms[mi] = if (ws == 16) Moment(ng, first, gs, sc, of, null, ShortArray(ng) { bb.getShort(d0 + it * 2) })
                                   else Moment(ng, first, gs, sc, of, bb.array().copyOfRange(d0, d0 + ng), null)
                    }
                }
            }
            cut.radials += Radial(az, azRes, t, status, nyq, if (cut.kept) moms else arrayOfNulls(0))
            if (!cut.decided && (cut.count >= KEEP_DECIDE || cut.complete || status == 2 || status == 4)) { cut.decided = true
                val va = if (cut.byVcp) vol.vcpAngle(cut.elNum) else null
                val keep = if (va != null && abs(el - va) <= VCP_TRUST) cut.kept else {
                    if (va != null) { warn("cut ${cut.elNum}: VCP angle ${"%.2f".format(java.util.Locale.US, va)}° but radial $KEEP_DECIDE at ${"%.2f".format(java.util.Locale.US, el)}°; using measured")
                        if (keepEl(el) && !cut.kept) { cut.kept = true; cut.damaged = true; cut.complete = false } }
                    keepEl(el) }
                if (!keep && cut.kept) { cut.kept = false
                    for (i in cut.radials.indices) cut.radials[i].let { r -> cut.radials[i] = Radial(r.az, r.azRes, r.time, r.status, r.nyq, arrayOfNulls(0)) } } }
        }
    }

    /** Largest plausible compressed LDM record (real ones are ≲ 1 MB). */
    const val MAX_RECORD = 8_000_000
    /** v0.7.4: a pooled decode buffer larger than this is not kept (DecodePool). */
    const val OUT_KEEP = 8_000_000
    fun bunzip(b: ByteArray, off: Int, n: Int): ByteArray {
        val out = ByteArrayOutputStream(n * 6)
        BZip2CompressorInputStream(ByteArrayInputStream(b, off, n)).use { it.copyTo(out, 65536) }
        return out.toByteArray()
    }

    /** Best cut for (angle, moment): complete cuts near the angle that carry the moment, preferring the
     *  newest (SAILS re-scans) among those with near-max range (surveillance cut for REF). */
    fun pickCut(v: Volume, angle: Float, m: Int, allowPartial: Boolean = false): Cut? {
        val cs = v.cuts.values.filter { abs(it.el - angle) < 0.25f && it.kept && it.has(m) && (fullSweep(it) || allowPartial && it.radials.size > 100) }
        if (cs.isEmpty()) return null
        val mg = cs.maxOf { it.maxGates[m] }
        return cs.filter { it.maxGates[m] >= mg * 0.9 }.maxByOrNull { it.elNum }
    }

    /** Every distinct complete sweep at a tilt (v0.3.1 loop): repeats of the low tilt inside one volume (TDWR hazardous
     *  mode ~1 min, NEXRAD SAILS) become separate frames; cuts ending < 50 s apart with different moment sets (split cuts:
     *  surveillance + Doppler at the same angle) are one scan, resolved by the same rule as pickCut. Oldest → newest by scan end. */
    /** v0.3.6.2: "complete" (end-of-elevation radial seen) is not enough to draw a sweep: it must also cover the
     *  circle, at least MIN_AZ_COVER distinct 1° azimuth bins. A cut that ends early or lost records in the middle is
     *  treated as a hole (not drawn) until a complete copy arrives. Every TOKC/KTLX cut seen so far covers 360 bins. */
    const val MIN_AZ_COVER = 340
    fun azCover(c: Cut): Int { val b = BooleanArray(360); var n = 0
        for (r in c.radials) { val i = (((r.az % 360f) + 360f) % 360f).toInt().coerceIn(0, 359); if (!b[i]) { b[i] = true; n++ } }
        return n }
    fun fullSweep(c: Cut): Boolean = if (c.isStub) c.stubFull else c.complete && c.radials.size >= MIN_AZ_COVER && azCover(c) >= MIN_AZ_COVER
    fun sweepsNear(v: Volume, angle: Float, m: Int): List<Cut> {
        val cs = v.cuts.values.filter { abs(it.el - angle) < 0.25f && it.kept && it.has(m) && fullSweep(it) }.sortedBy { it.t1 }
        val groups = ArrayList<ArrayList<Cut>>()
        // same scan = close in time (< 50 s after the previous cut) AND not a repeat of a cut type already in the group
        for (c in cs) { val g = groups.lastOrNull()
            if (g != null && c.t1 - g.last().t1 < 50_000 && g.none { it.momentNames == c.momentNames }) g += c else groups += arrayListOf(c) }
        return groups.map { g -> val mg = g.maxOf { it.maxGates[m] }; g.filter { it.maxGates[m] >= mg * 0.9 }.maxBy { it.elNum } }
    }

    /** Azimuth lookup: AZ_BINS bins of 0.1°; each bin maps to the radial whose centre azimuth is nearest the bin centre
     *  (v0.3.0, review finding: the old "paint ±half-width, later radial overwrites" rule never drew 162/720 radials and
     *  rotated the image by −0.24° REF / −0.45° VEL). A bin farther than one radial spacing from any radial stays empty. */
    /** Radials seen before a cut's keep/drop is final. v0.3.6 used the elevation of this one radial (its comment said
     *  "averaged", which was wrong); v0.3.6.1 uses the commanded VCP angle from Message 5, checked against this radial's
     *  elevation, and this radial's elevation alone when there is no Message 5. */
    const val KEEP_DECIDE = 30
    /** v0.3.6.1: largest |measured − Message 5 angle| at radial KEEP_DECIDE before Message 5 is distrusted for a cut. */
    const val VCP_TRUST = 0.5f
    const val AZ_BINS = 3600
    const val AZ_PER_DEG = 10.0
    fun azIndex(c: Cut): IntArray {
        val a = IntArray(AZ_BINS) { -1 }; val n = c.radials.size; if (n == 0) return a
        val ord = c.radials.indices.sortedBy { c.radials[it].az }
        val az = DoubleArray(n) { (c.radials[ord[it]].az.toDouble() % 360.0 + 360.0) % 360.0 }
        for (b in 0 until AZ_BINS) { val x = (b + 0.5) / AZ_PER_DEG
            var k = java.util.Arrays.binarySearch(az, x); if (k < 0) k = -k - 1
            var best = -1; var bd = 999.0
            for (j in intArrayOf(k - 1, k)) { val jj = ((j % n) + n) % n; var d = abs(az[jj] - x); if (d > 180) d = 360 - d; if (d < bd) { bd = d; best = ord[jj] } }
            if (best >= 0 && bd <= (if (c.radials[best].azRes == 1) 0.5 else 1.0)) a[b] = best }
        return a
    }
    fun azBin(azDeg: Double): Int { var b = (azDeg * AZ_PER_DEG).toInt() % AZ_BINS; if (b < 0) b += AZ_BINS; return b }

    /** Radar geometry on the WGS-84 ellipsoid (the datum of the radar site coordinates and of the map), with the
     *  standard 4/3-earth refraction model for the beam (v0.3.0, review finding 2: the old flat equirectangular
     *  azimuth drew a beam at 90.25° 0.55 km off at 100 km, 2.9 km at 230 km, 8.9 km at 400 km).
     *  Pixel → (ground range, azimuth) uses the exact ECEF chord to the point expressed in the radar's local ENU frame
     *  (azimuth of the normal section; differs from the geodesic azimuth by < 0.001° inside 500 km) and converts chord
     *  to arc with the normal-section radius of curvature at the radar (Euler). Vincenty is used for the forward problem
     *  and as the reference in tests. */
    object Geo {
        const val A = 6_378_137.0
        const val F = 1 / 298.257223563
        const val B = A * (1 - F)
        const val E2 = F * (2 - F)
        const val R = 6_371_000.0
        const val AE = R * 4.0 / 3.0

        /** Radar-centred frame; inverse() is cheap enough per pixel. */
        class Frame(val lat0: Double, val lon0: Double) {
            private val sp0 = sin(Math.toRadians(lat0)); private val cp0 = cos(Math.toRadians(lat0))
            private val sl0 = sin(Math.toRadians(lon0)); private val cl0 = cos(Math.toRadians(lon0))
            private val w0 = 1 - E2 * sp0 * sp0
            private val n0 = A / sqrt(w0); private val m0 = A * (1 - E2) / (w0 * sqrt(w0))
            private val x0 = n0 * cp0 * cl0; private val y0 = n0 * cp0 * sl0; private val z0 = n0 * (1 - E2) * sp0
            // ENU basis
            private val ex = -sl0; private val ey = cl0
            private val nx = -sp0 * cl0; private val ny = -sp0 * sl0; private val nz = cp0
            private val ux = cp0 * cl0; private val uy = cp0 * sl0; private val uz = sp0
            /** per-row terms for latitude φ: (N cosφ, N(1−e²) sinφ) */
            fun rowTerms(lat: Double): DoubleArray { val sp = sin(Math.toRadians(lat)); val cp = cos(Math.toRadians(lat)); val n = A / sqrt(1 - E2 * sp * sp)
                return doubleArrayOf(n * cp, n * (1 - E2) * sp) }
            /** ground distance (m) and azimuth (deg) to a point given row terms and the point's cos/sin longitude; out[0]=s, out[1]=az */
            /** out[0] = ground distance (m), out[1] = east, out[2] = north component of the chord (azimuth = atan2(e, n)). */
            fun inv(ncp: Double, nz1: Double, cl: Double, sl: Double, out: DoubleArray) {
                val dx = ncp * cl - x0; val dy = ncp * sl - y0; val dz = nz1 - z0
                val e = ex * dx + ey * dy; val n = nx * dx + ny * dy + nz * dz; val u = ux * dx + uy * dy + uz * dz
                val h2 = e * e + n * n; val c2 = h2 + u * u; val c = sqrt(c2)
                val ra2 = if (h2 > 0) (m0 * n0 / (n0 * (n * n / h2) + m0 * (e * e / h2))).let { it * it } else m0 * m0
                // arc = 2R·asin(c/2R) = c + c³/(24R²) + 3c⁵/(640R⁴) + …  (third term < 0.1 m inside 460 km)
                out[0] = c * (1 + c2 / (24 * ra2) + 3 * c2 * c2 / (640 * ra2 * ra2)); out[1] = e; out[2] = n
            }
            fun az(out: DoubleArray): Double { var az = Math.toDegrees(atan2(out[1], out[2])); if (az < 0) az += 360.0; return az }
            fun inverse(lat: Double, lon: Double): DoubleArray { val r = rowTerms(lat); val o = DoubleArray(3)
                inv(r[0], r[1], cos(Math.toRadians(lon)), sin(Math.toRadians(lon)), o); return doubleArrayOf(o[0], az(o)) }
        }
        /** ground distance (m) and azimuth (deg) from (lat0, lon0) to (lat, lon). */
        fun inverse(lat0: Double, lon0: Double, lat: Double, lon: Double): DoubleArray = Frame(lat0, lon0).inverse(lat, lon)

        /** Vincenty inverse on WGS-84: (s m, initial azimuth deg). Reference implementation. */
        fun vincentyInverse(lat1: Double, lon1: Double, lat2: Double, lon2: Double): DoubleArray {
            val L = Math.toRadians(lon2 - lon1); val u1 = atan((1 - F) * tan(Math.toRadians(lat1))); val u2 = atan((1 - F) * tan(Math.toRadians(lat2)))
            val su1 = sin(u1); val cu1 = cos(u1); val su2 = sin(u2); val cu2 = cos(u2)
            var lam = L; var it = 0
            var sinS: Double; var cosS: Double; var sig: Double; var cos2a: Double; var c2sm: Double; var sinA: Double
            while (true) {
                val sl = sin(lam); val cl = cos(lam)
                sinS = sqrt((cu2 * sl).pow(2) + (cu1 * su2 - su1 * cu2 * cl).pow(2)); if (sinS == 0.0) return doubleArrayOf(0.0, 0.0)
                cosS = su1 * su2 + cu1 * cu2 * cl; sig = atan2(sinS, cosS)
                sinA = cu1 * cu2 * sl / sinS; cos2a = 1 - sinA * sinA
                c2sm = if (cos2a != 0.0) cosS - 2 * su1 * su2 / cos2a else 0.0
                val C = F / 16 * cos2a * (4 + F * (4 - 3 * cos2a))
                val lp = lam; lam = L + (1 - C) * F * sinA * (sig + C * sinS * (c2sm + C * cosS * (-1 + 2 * c2sm * c2sm)))
                if (abs(lam - lp) < 1e-13 || ++it > 200) break
            }
            val u2s = cos2a * (A * A - B * B) / (B * B)
            val bigA = 1 + u2s / 16384 * (4096 + u2s * (-768 + u2s * (320 - 175 * u2s))); val bigB = u2s / 1024 * (256 + u2s * (-128 + u2s * (74 - 47 * u2s)))
            val ds = bigB * sinS * (c2sm + bigB / 4 * (cosS * (-1 + 2 * c2sm * c2sm) - bigB / 6 * c2sm * (-3 + 4 * sinS * sinS) * (-3 + 4 * c2sm * c2sm)))
            val s = B * bigA * (sig - ds)
            var az = Math.toDegrees(atan2(cu2 * sin(lam), cu1 * su2 - su1 * cu2 * cos(lam))); if (az < 0) az += 360.0
            return doubleArrayOf(s, az)
        }
        /** Vincenty direct on WGS-84: point at ground distance s (m) from (lat0, lon0) leaving at azimuth az (deg). */
        fun forward(lat0: Double, lon0: Double, azDeg: Double, s: Double): Pair<Double, Double> {
            val a1 = Math.toRadians(azDeg); val sa1 = sin(a1); val ca1 = cos(a1)
            val tu1 = (1 - F) * tan(Math.toRadians(lat0)); val cu1 = 1 / sqrt(1 + tu1 * tu1); val su1 = tu1 * cu1
            val s1 = atan2(tu1, ca1); val sinA = cu1 * sa1; val cos2a = 1 - sinA * sinA
            val u2s = cos2a * (A * A - B * B) / (B * B)
            val bigA = 1 + u2s / 16384 * (4096 + u2s * (-768 + u2s * (320 - 175 * u2s))); val bigB = u2s / 1024 * (256 + u2s * (-128 + u2s * (74 - 47 * u2s)))
            var sig = s / (B * bigA); var c2sm: Double; var sinS: Double; var cosS: Double; var it = 0
            while (true) {
                c2sm = cos(2 * s1 + sig); sinS = sin(sig); cosS = cos(sig)
                val ds = bigB * sinS * (c2sm + bigB / 4 * (cosS * (-1 + 2 * c2sm * c2sm) - bigB / 6 * c2sm * (-3 + 4 * sinS * sinS) * (-3 + 4 * c2sm * c2sm)))
                val sp = sig; sig = s / (B * bigA) + ds
                if (abs(sig - sp) < 1e-13 || ++it > 200) break
            }
            sinS = sin(sig); cosS = cos(sig); c2sm = cos(2 * s1 + sig)
            val tmp = su1 * sinS - cu1 * cosS * ca1
            val lat = atan2(su1 * cosS + cu1 * sinS * ca1, (1 - F) * sqrt(sinA * sinA + tmp * tmp))
            val lam = atan2(sinS * sa1, cu1 * cosS - su1 * sinS * ca1)
            val C = F / 16 * cos2a * (4 + F * (4 - 3 * cos2a))
            val L = lam - (1 - C) * F * sinA * (sig + C * sinS * (c2sm + C * cosS * (-1 + 2 * c2sm * c2sm)))
            return Math.toDegrees(lat) to lon0 + Math.toDegrees(L)
        }
        /** slant range (m) of the beam at elevation el (deg) above ground distance s (m), 4/3-earth model. */
        fun slant(s: Double, elDeg: Double): Double { val g = s / AE; return AE * sin(g) / cos(Math.toRadians(elDeg) + g) }
        /** ground distance (m) under slant range r (m) at elevation el (deg), 4/3-earth model. */
        fun ground(r: Double, elDeg: Double): Double { val e = Math.toRadians(elDeg)
            val h = sqrt(r * r + AE * AE + 2 * r * AE * sin(e)) - AE; return AE * asin(r * cos(e) / (AE + h)) }
        /** beam-centre height above the radar (m). */
        fun height(r: Double, elDeg: Double): Double { val e = Math.toRadians(elDeg); return sqrt(r * r + AE * AE + 2 * r * AE * sin(e)) - AE }
        /** lat/lon of a gate centre: azimuth (deg), slant range (m), elevation (deg). */
        fun gate(lat0: Double, lon0: Double, azDeg: Double, slantM: Double, elDeg: Double) = forward(lat0, lon0, azDeg, ground(slantM, elDeg))
    }

    /** TDWR sites (T + 3 letters); TJUA is the Puerto Rico WSR-88D. */
    fun isTdwr(icao: String) = icao.length == 4 && icao[0] == 'T' && icao != "TJUA"
    const val TDWR_LAMBDA = 0.0533f

    // ---------- color tables ----------
    class Table(val name: String, val unit: String, val min: Float, val max: Float, val stops: List<Pair<Float, Int>>, val toDisplay: (Float) -> Float = { it }, val hideBelowMin: Boolean = false)
    private fun c(h: String) = (0xFF shl 24) or h.removePrefix("#").toInt(16)
    /** Velocity / SRV (kt). The ±70 kt core is unchanged from v0.2.x; v0.3.0 extends it to ±140 kt so dealiased
     *  tornadic cores (El Reno 2013: −121 kt inbound at KTLX 0.5°) are not clipped to the end colour. */
    private val VSTOPS = listOf(-140f to c("#ffffff"), -120f to c("#c0c0ff"), -100f to c("#8040ff"), -85f to c("#c000ff"),
        -70f to c("#ff00ff"), -64f to c("#00ffff"), -50f to c("#00ff00"), -30f to c("#00b400"), -10f to c("#005a00"), -1f to c("#2a3a2a"),
        0f to c("#3c3c3c"), 1f to c("#3a2a2a"), 10f to c("#640000"), 30f to c("#be0000"), 50f to c("#ff0000"), 64f to c("#ffb400"), 70f to c("#ffff80"),
        85f to c("#ffe0c0"), 100f to c("#c08060"), 120f to c("#804020"), 140f to c("#401000"))
    val TABLES = arrayOf(
        Table("REF", "dBZ", 5f, 75f, listOf(5f to c("#04e9e7"), 10f to c("#019ff4"), 15f to c("#0300f4"), 20f to c("#02fd02"), 25f to c("#01c501"), 30f to c("#008e00"),
            35f to c("#fdf802"), 40f to c("#e5bc00"), 45f to c("#fd9500"), 50f to c("#fd0000"), 55f to c("#d40000"), 60f to c("#bc0000"), 65f to c("#f800fd"), 70f to c("#9854c6"), 75f to c("#fdfdfd")), hideBelowMin = true),
        Table("VEL", "kt", -140f, 140f, VSTOPS, toDisplay = { it * KT }),
        Table("SW", "kt", 0f, 30f, listOf(0f to c("#202020"), 4f to c("#606060"), 8f to c("#00a000"), 12f to c("#f0e000"), 18f to c("#ff8000"), 24f to c("#ff0000"), 30f to c("#ff60ff")), toDisplay = { it * KT }),
        Table("ZDR", "dB", -2f, 6f, listOf(-2f to c("#404040"), 0f to c("#a0a0a0"), 0.5f to c("#3060c0"), 1f to c("#30a0e0"), 2f to c("#30c040"), 3f to c("#f0e000"), 4f to c("#ff8000"), 5f to c("#d00000"), 6f to c("#ff60ff"))),
        Table("CC", "", 0.2f, 1.05f, listOf(0.2f to c("#140a3a"), 0.45f to c("#3c2ca0"), 0.65f to c("#2a7fd0"), 0.8f to c("#2ab070"), 0.9f to c("#9ad02a"), 0.95f to c("#f0e000"), 0.98f to c("#ff8000"), 1f to c("#c00000"), 1.05f to c("#ffb0d0"))),
        Table("SRV", "kt", -140f, 140f, VSTOPS, toDisplay = { it * KT }))
    const val FOLDED = (0xFF shl 24) or 0xA0007F

    /** 0.7.5 (William): default Level II REF floor hides clear-air / biological returns ("snow").
     *  Layers "Show clear-air returns" restores the table's 5 dBZ floor. */
    const val REF_FLOOR = 15f
    const val REF_FLOOR_CLEAR_AIR = 5f
    fun refFloor(showClearAir: Boolean): Float = if (showClearAir) REF_FLOOR_CLEAR_AIR else REF_FLOOR
    /** 0.7.5-r2: the dBZ floor applied for [prod]. Null = no extra floor (VEL/SRV/SW/ZDR/RHO). */
    fun floorFor(prod: Int, showClearAir: Boolean): Float? = if (prod == REF) refFloor(showClearAir) else null
    fun colorOf(t: Table, v: Float, hideBelow: Float? = null): Int {
        val min = hideBelow ?: if (t.hideBelowMin) t.min else null
        if (min != null && v < min) return 0
        val s = t.stops; if (v <= s[0].first) return s[0].second; if (v >= s.last().first) return s.last().second
        for (j in 1 until s.size) if (v <= s[j].first) { val (v0, c0) = s[j - 1]; val (v1, c1) = s[j]; val f = (v - v0) / (v1 - v0)
            fun ch(sh: Int) = (((c0 shr sh) and 255) + (((c1 shr sh) and 255) - ((c0 shr sh) and 255)) * f).roundToInt()
            return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0) }
        return s.last().second
    }
    /** raw code → ARGB for a moment's scale/offset (codes 0/1 handled). [hideBelow] is the 0.7.5 REF floor when set. */
    fun lut(p: Int, mo: Moment, hideBelow: Float? = null): IntArray {
        val t = TABLES[p]; val n = if (mo.wide) 65536 else 256; val vel = momentOf(p) == VEL
        return IntArray(n) { r -> when { r == 0 -> 0; r == 1 -> if (vel) FOLDED else 0; else -> colorOf(t, t.toDisplay(mo.value(r)), hideBelow) } }
    }

    // ---------- velocity processing ----------
    /** Storm motion as a vector the storm moves TOWARD (m/s, u east, v north). */
    data class Motion(val u: Double, val v: Double) {
        val dirFrom get() = (Math.toDegrees(atan2(-u, -v)) + 360) % 360     // meteorological "from" direction
        val speedKt get() = hypot(u, v) * KT
        companion object { fun fromDirSpeed(dirFromDeg: Double, kt: Double): Motion { val s = kt / KT; val a = Math.toRadians(dirFromDeg); return Motion(-s * sin(a), -s * cos(a)) } }
    }

    /** Simple, robust velocity dealiasing (radial + azimuthal continuity, then a neighbourhood consistency pass).
     *  Returns per-radial unfolded velocities (m/s; NaN = no data), indexed like c.radials. */
    fun dealias(c: Cut, mask: SpikeMask? = null): Array<FloatArray> {
        val n = c.radials.size
        val cutNyq = c.radials.firstOrNull { it.nyq > 0 }?.nyq ?: 0f
        // v0.4.4 (BLK-2): masked interference gates are left out of the unfold (NaN) so a spoke cannot steer it
        val raw = Array(n) { i -> val mo = c.radials[i].moms.getOrNull(VEL); if (mo == null) FloatArray(0) else FloatArray(mo.ng) { g -> val r = mo.raw(g); if (r < 2 || mask?.masked(i, g) == true) Float.NaN else mo.value(r) } }
        if (cutNyq <= 0f || n < 3) return raw
        val ny = FloatArray(n) { c.radials[it].nyq.takeIf { v -> v > 0 } ?: cutNyq }
        if (preDealiased(raw, ny)) return raw
        val ord = (0 until n).sortedBy { c.radials[it].az }
        // Coherence mask: aliasing preserves the phase φ = π·v/Vn, noise does not. Gates whose 3×5 neighbourhood has
        // mean resultant length < 0.6 (or < 6 neighbours) are treated as noise: they are not unfolded and never used as references.
        val pos = IntArray(n).also { p -> ord.forEachIndexed { k, i -> p[i] = k } }
        val cs = Array(n) { i -> FloatArray(raw[i].size) { g -> val v = raw[i][g]; if (v.isNaN()) Float.NaN else cos(PI * v / ny[i]).toFloat() } }
        val sn = Array(n) { i -> FloatArray(raw[i].size) { g -> val v = raw[i][g]; if (v.isNaN()) Float.NaN else sin(PI * v / ny[i]).toFloat() } }
        val noisy = Array(n) { i -> BooleanArray(raw[i].size) }
        for (i in 0 until n) { val nb = intArrayOf(ord[(pos[i] - 1 + n) % n], i, ord[(pos[i] + 1) % n])
            for (g in raw[i].indices) { if (raw[i][g].isNaN()) continue
                var sc = 0f; var ss = 0f; var k = 0
                for (j in nb) for (d in -2..2) { val q = cs[j].getOrNull(g + d) ?: continue; if (!q.isNaN()) { sc += q; ss += sn[j][g + d]; k++ } }
                noisy[i][g] = k < 6 || hypot(sc, ss) / k < 0.6f } }
        fun unfold(v: Float, ref: Float, vn: Float): Float = v + 2 * vn * ((ref - v) / (2 * vn)).roundToInt()
        val out = Array(n) { FloatArray(raw[it].size) { Float.NaN } }
        // start radial: lowest gate-to-gate wrapped shear with plenty of data
        var start = ord[0]; var best = Double.MAX_VALUE
        for (i in ord) { val a = raw[i]; var s = 0.0; var k = 0; var last = Float.NaN
            for (v in a) if (!v.isNaN()) { if (!last.isNaN()) { var d = v - last; val w = 2 * ny[i]; d -= w * (d / w).roundToInt(); s += abs(d); k++ }; last = v }
            // prefer smooth radials with small |v| (near-perpendicular to the flow → least likely to be aliased)
            if (k > 50) { var av = 0.0; for (v in a) if (!v.isNaN()) av += abs(v); val m = s / k + 0.15 * av / k; if (m < best) { best = m; start = i } } }
        val startPos = ord.indexOf(start)
        for (step in 0 until n) {
            val i = ord[(startPos + step) % n]; val a = raw[i]; val o = out[i]; val vn = ny[i]
            val p = if (step == 0) null else out[ord[(startPos + step - 1) % n]]
            val win = FloatArray(5); var wn = 0; var wk = 0; var lastG = -100
            for (g in a.indices) { val v = a[g]; if (v.isNaN()) continue
                if (noisy[i][g]) { o[g] = v; continue }
                if (g - lastG > 12) { wn = 0; wk = 0 }
                var az = Float.NaN
                if (p != null) { val pn = noisy[ord[(startPos + step - 1) % n]]; var s = 0f; var k = 0; for (d in -2..2) { val q = p.getOrNull(g + d) ?: continue; if (!q.isNaN() && !pn[g + d]) { s += q; k++ } }; if (k > 0) az = s / k }
                var rad = Float.NaN; if (wn > 0) { var sm = 0f; for (q in 0 until wn) sm += win[q]; rad = sm / wn }
                val ref = when { !az.isNaN() && !rad.isNaN() -> 0.5f * (az + rad); !az.isNaN() -> az; !rad.isNaN() -> rad; else -> v }
                val u = unfold(v, ref, vn); o[g] = u
                win[wk] = u; wk = (wk + 1) % 5; if (wn < 5) wn++; lastG = g }
        }
        // consistency passes: pull gates that disagree with their 3x5 neighbourhood mean by > Nyquist
        repeat(2) {
            for (ps in 0 until n) { val i = ord[ps]; val o = out[i]; val vn = ny[i]
                val ji = intArrayOf(ord[(ps - 1 + n) % n], i, ord[(ps + 1) % n])
                for (g in o.indices) { val v = o[g]; if (v.isNaN() || noisy[i][g]) continue
                    var s = 0f; var k = 0
                    for (j in ji) for (d in -2..2) { if (j == i && d == 0) continue; val q = out[j].getOrNull(g + d) ?: continue; if (!q.isNaN() && !noisy[j][g + d]) { s += q; k++ } }
                    if (k >= 4) { val m = s / k; if (abs(v - m) > vn) o[g] = unfold(v, m, vn) } } }
        }
        // region pass: label connected regions of equal fold count; a region whose boundary disagrees with its
        // neighbours by more than Vn on average is shifted by 2Vn (smallest regions first; the largest region is the anchor).
        repeat(2) { regionFix(out, raw, noisy, ord, ny) }
        // extreme-value check (v0.3.0): no bogus double-shifts at extreme velocity
        extremeFix(out, noisy, ord, ny)
        // global sanity: over a full sweep the azimuthal mean of a mostly-uniform wind is ~0 (VAD), so a
        // whole-field offset of k·2Vn means the start radial was aliased → remove it.
        // Only trusted with near-full azimuthal coverage (mean of 10° sector means, ≥32 of 36 sectors with data).
        val ss = DoubleArray(36); val sc = IntArray(36)
        for (i in 0 until n) { val sec = ((c.radials[i].az / 10).toInt()).coerceIn(0, 35); out[i].forEachIndexed { g, v -> if (!v.isNaN() && !noisy[i][g]) { ss[sec] += v; sc[sec]++ } } }
        val have = (0 until 36).filter { sc[it] >= 50 }
        if (have.size >= 32) { val mean = have.sumOf { ss[it] / sc[it] } / have.size; val k = (mean / (2 * cutNyq)).roundToInt()
            if (k != 0) for (i in 0 until n) { val o = out[i]; val w = 2 * ny[i] * k; for (g in o.indices) if (!o[g].isNaN() && !noisy[i][g]) o[g] -= w } }
        return out
    }

    private fun regionFix(out: Array<FloatArray>, raw: Array<FloatArray>, noisy: Array<BooleanArray>, ord: List<Int>, ny: FloatArray) {
        val n = ord.size; val off = IntArray(n + 1); for (p in 0 until n) off[p + 1] = off[p] + out[ord[p]].size
        val lab = IntArray(off[n]) { -1 }
        fun ok(p: Int, g: Int): Boolean { val i = ord[p]; return g >= 0 && g < out[i].size && !out[i][g].isNaN() && !noisy[i][g] }
        fun fold(p: Int, g: Int): Int { val i = ord[p]; return ((out[i][g] - raw[i][g]) / (2 * ny[i])).roundToInt() }
        val members = ArrayList<IntArray>()   // packed (p, g) lists
        val stack = IntArray(off[n]); val buf = ArrayList<Int>()
        for (p0 in 0 until n) for (g0 in out[ord[p0]].indices) { if (!ok(p0, g0) || lab[off[p0] + g0] >= 0) continue
            val id = members.size; val k = fold(p0, g0); var sp = 0; buf.clear()
            lab[off[p0] + g0] = id; stack[sp++] = off[p0] + g0
            while (sp > 0) { val x = stack[--sp]; buf += x
                var p = java.util.Arrays.binarySearch(off, x).let { if (it >= 0) it else -it - 2 }; while (off[p + 1] == off[p]) p++
                val g = x - off[p]
                for ((pp, gg) in arrayOf((p - 1 + n) % n to g, (p + 1) % n to g, p to g - 1, p to g + 1))
                    if (ok(pp, gg) && lab[off[pp] + gg] < 0 && fold(pp, gg) == k) { lab[off[pp] + gg] = id; stack[sp++] = off[pp] + gg } }
            members += buf.toIntArray() }
        if (members.size < 2) return
        val big = members.indices.maxBy { members[it].size }
        fun pg(x: Int): Pair<Int, Int> { var p = java.util.Arrays.binarySearch(off, x).let { if (it >= 0) it else -it - 2 }; while (off[p + 1] == off[p]) p++; return p to x - off[p] }
        for (id in members.indices.sortedBy { members[it].size }) { if (id == big) continue
            var cnt = 0; val diffs = ArrayList<Float>()
            for (x in members[id]) { val (p, g) = pg(x); val v = out[ord[p]][g]
                for ((pp, gg) in arrayOf((p - 1 + n) % n to g, (p + 1) % n to g, p to g - 1, p to g + 1))
                    if (ok(pp, gg) && lab[off[pp] + gg] != id) { diffs += out[ord[pp]][gg] - v; cnt++ } }
            if (cnt < 3) continue
            val (p0, _) = pg(members[id][0]); val w = 2 * ny[ord[p0]]
            // L1 boundary cost (v0.3.0): a couplet boundary (inbound one side, outbound the other) has a large mean jump
            // that no shift removes, so the old "round(mean jump / 2Vn)" rule could shift half a couplet by 2Vn
            // (El Reno 23:05 UTC: −48 kt → +62 → +154 kt). Only shift when it clearly reduces the total |jump| across
            // the boundary, with a small penalty on the region's resulting mean |v|.
            var sa = 0.0; for (x in members[id]) { val (p, g) = pg(x); sa += out[ord[p]][g] }; val mean = sa / members[id].size
            fun score(k: Int) = diffs.sumOf { abs(it - k * w).toDouble() } / cnt + 0.5 * abs(mean + k * w)
            val kb = (-2..2).minBy { score(it) }; val k = if (kb != 0 && score(kb) < score(0) - 0.25 * w) kb else 0
            if (k != 0) for (x in members[id]) { val (p, g) = pg(x); out[ord[p]][g] += k * w }
        }
    }

    /** true when this cut's VEL was already unfolded by the radar (see preDealiased). */
    fun radarUnfolded(c: Cut): Boolean {
        val cutNyq = c.radials.firstOrNull { it.nyq > 0 }?.nyq ?: return false
        val raw = Array(c.radials.size) { i -> val mo = c.radials[i].moms.getOrNull(VEL); if (mo == null) FloatArray(0) else FloatArray(mo.ng) { g -> val r = mo.raw(g); if (r < 2) Float.NaN else mo.value(r) } }
        return preDealiased(raw, FloatArray(c.radials.size) { c.radials[it].nyq.takeIf { v -> v > 0 } ?: cutNyq })
    }
    /** Velocities that already exceed the per-radial Nyquist were unfolded by the radar itself (TDWR's
     *  multi-PRF processing): running our unfolder on them would only add errors. WSR-88D raw values are
     *  always within ±Vn, so this never triggers there. */
    fun preDealiased(raw: Array<FloatArray>, ny: FloatArray): Boolean {
        var tot = 0; var over = 0
        for (i in raw.indices) for (v in raw[i]) if (!v.isNaN()) { tot++; if (abs(v) > 1.1f * ny[i]) over++ }
        return tot > 0 && over > 0.005 * tot
    }

    /** Extreme-value check: a raw velocity is always within ±Vn, so |v| > 2Vn needs a fold "outward". Each 4-connected
     *  group seeded by |v| > 2Vn (grown through same-sign |v| > 1.5Vn) is pulled one fold toward zero unless its
     *  boundary clearly supports the extreme value (a real tornado core is surrounded by strong same-sign flow). */
    private fun extremeFix(out: Array<FloatArray>, noisy: Array<BooleanArray>, ord: List<Int>, ny: FloatArray) {
        val n = ord.size
        repeat(3) {
            val seen = Array(n) { BooleanArray(out[ord[it]].size) }
            fun ext(p: Int, g: Int, t: Float): Boolean { val i = ord[p]; return g >= 0 && g < out[i].size && !out[i][g].isNaN() && !noisy[i][g] && abs(out[i][g]) > t * ny[i] }
            var changed = 0
            for (p0 in 0 until n) for (g0 in out[ord[p0]].indices) { if (seen[p0][g0] || !ext(p0, g0, 2f)) continue
                val comp = ArrayList<Long>(); val st = ArrayDeque<Long>(); st.add((p0.toLong() shl 32) or g0.toLong()); seen[p0][g0] = true
                val sgn = sign(out[ord[p0]][g0])
                while (st.isNotEmpty()) { val x = st.removeLast(); comp += x; val p = (x shr 32).toInt(); val g = x.toInt()
                    for ((pp, gg) in arrayOf((p - 1 + n) % n to g, (p + 1) % n to g, p to g - 1, p to g + 1))
                        if (ext(pp, gg, 1.5f) && !seen[pp][gg] && sign(out[ord[pp]][gg]) == sgn) { seen[pp][gg] = true; st.add((pp.toLong() shl 32) or gg.toLong()) } }
                val diffs = ArrayList<Float>()
                for (x in comp) { val p = (x shr 32).toInt(); val g = x.toInt(); val v = out[ord[p]][g]
                    for ((pp, gg) in arrayOf((p - 1 + n) % n to g, (p + 1) % n to g, p to g - 1, p to g + 1)) { val i = ord[pp]
                        if (gg < 0 || gg >= out[i].size || out[i][gg].isNaN() || noisy[i][gg]) continue
                        if (abs(out[i][gg]) > 1.5f * ny[i] && sign(out[i][gg]) == sgn) continue
                        diffs += out[i][gg] - v } }
                val w = 2 * ny[ord[(comp[0] shr 32).toInt()]]; val k = -sgn.toInt()
                val keep = diffs.sumOf { abs(it).toDouble() } / max(1, diffs.size); val shift = diffs.sumOf { abs(it - k * w).toDouble() } / max(1, diffs.size)
                if (diffs.size < 3 || keep >= shift - 0.25 * w) { for (x in comp) out[ord[(x shr 32).toInt()]][x.toInt()] += k * w; changed++ } }
            if (changed == 0) return
        }
    }

    /** Copy of a cut whose VEL moment is replaced by processed velocity (dealiased and/or storm-relative),
     *  re-encoded as 16-bit (0.5 m/s steps) so the normal LUT renderer draws it. Codes 0/1 are preserved. */
    fun deriveVel(c: Cut, dealias: Boolean, motion: Motion?, override: Array<FloatArray>? = null, filter: Boolean = false): Cut {
        // v0.4.4 (BLK-2): with filter on, the VEL mask is built from the raw cut BEFORE dealiasing, the unfold skips masked
        // gates (they keep their raw value, minus storm motion), and the copy shares the mask so render hides them.
        val vm = if (filter) spikeMask(c, VEL) else null
        val vals = override ?: if (dealias) dealias(c, vm) else null
        val out = Cut(c.elNum).also { it.complete = c.complete; it.kept = true; it.decided = true; it.momentNames += c.momentNames; it.maxGates = c.maxGates.copyOf()
            it.count = c.count; it.t0 = c.t0; it.t1 = c.t1; it.copyEl(c) }
        c.radials.forEachIndexed { i, r ->
            val mo = r.moms.getOrNull(VEL)
            val moms = arrayOfNulls<Moment>(MOMENTS.size)
            if (mo != null) {
                val sub = if (motion != null) { val a = Math.toRadians(r.az.toDouble()); (motion.u * sin(a) + motion.v * cos(a)).toFloat() } else 0f
                val d = ShortArray(mo.ng) { g -> val raw = mo.raw(g)
                    if (raw < 2) raw.toShort() else { val v = (vals?.get(i)?.getOrNull(g)?.takeIf { !it.isNaN() } ?: mo.value(raw)) - sub
                        (v * 2 + 1000).roundToInt().coerceIn(2, 65535).toShort() } }
                moms[VEL] = Moment(mo.ng, mo.first, mo.gs, 2f, 1000f, null, d)
            }
            out.radials += Radial(r.az, r.azRes, r.time, r.status, r.nyq, moms)
        }
        if (vm != null) synchronized(out) { out.spikeMasks[VEL] = vm }
        return out
    }

    // ---------- georeferenced raster ----------
    /** A georeferenced image tile: rows linear in Web-Mercator y between north..south, columns linear in lon. */
    class Tile(val north: Double, val south: Double, val west: Double, val east: Double, val w: Int, val h: Int) { var px = IntArray(0) }

    const val KM_LAT = 111.195
    /** Tile layout around the radar: a 250 m/px core (±256 km) ringed by 8 coarser tiles out to ±460 km.
     *  Neighbouring tiles share exact edges, so there are no seams or overlaps. */
    fun layout(lat0: Double, lon0: Double, coreKm: Double = 256.0, outerKm: Double = 460.0, coreM: Double = 250.0, outerM: Double = 800.0): List<Tile> {
        val e = doubleArrayOf(-outerKm, -coreKm, coreKm, outerKm)
        val kmLon = KM_LAT * cos(Math.toRadians(lat0))
        val out = ArrayList<Tile>()
        for (j in 0..2) for (i in 0..2) {
            val core = i == 1 && j == 1; val res = if (core) coreM else outerM
            val wKm = e[i + 1] - e[i]; val hKm = e[j + 1] - e[j]
            out += Tile(lat0 + e[3 - j] / KM_LAT, lat0 + e[2 - j] / KM_LAT, lon0 + e[i] / kmLon, lon0 + e[i + 1] / kmLon,
                (wKm * 1000 / res).roundToInt(), (hKm * 1000 / res).roundToInt())
        }
        return out
    }

    internal fun mercY(lat: Double) = ln(tan(PI / 4 + Math.toRadians(lat) / 2))
    internal fun invMercY(y: Double) = Math.toDegrees(2 * atan(exp(y)) - PI / 2)

    /** v0.3.2 (review finding 5): per-pixel geometry cache. For one radar site and one tile grid, the pixel → (ground
     *  range, azimuth bin) mapping never changes between scans, tilts or products, so it is computed once (row by row, in
     *  the same parallel render tasks) and reused: the per-pixel ECEF/ENU maths and atan2 drop out of every later frame.
     *  Range is stored as Float (≤ 0.04 m rounding at 650 km); pixels within 0.002 gate of a gate edge (or near max range) are
     *  recomputed exactly, so output is bit-identical to renderDirect. The azimuth bin is the same integer as the
     *  direct path. ~6 bytes/pixel; the LRU keeps the full- and half-resolution layouts of the current site (18 tiles). */
    class GeoLut(val w: Int, val h: Int) {
        val s = FloatArray(w * h); val az = CharArray(w * h)
        val done = BooleanArray(h)
        /** v0.5.0 (Smooth): position inside the 0.1° azimuth bin, 1/256 bin steps (0.0004°). Allocated only when the
         *  smooth renderer runs (1 byte/pixel); filled row by row like [s]/[az]. */
        val sub: ByteArray by lazy { ByteArray(w * h) }
        val subDone: BooleanArray by lazy { BooleanArray(h) }
    }
    private val geoLuts = object : LinkedHashMap<String, GeoLut>(32, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, GeoLut>) = size > 20 }   // v0.7.4: + the archive tile (was 18)
    fun geoLut(t: Tile, lat0: Double, lon0: Double): GeoLut = synchronized(geoLuts) {
        geoLuts.getOrPut("$lat0,$lon0,${t.north},${t.south},${t.west},${t.east},${t.w},${t.h}") { GeoLut(t.w, t.h) } }
    fun clearGeoLuts() = synchronized(geoLuts) { geoLuts.clear() }

    /** v0.4.3 interference (RFI) filter; v0.4.4 (BLK-2) a non-destructive MASK. Finds isolated interference spokes: a
     *  long, densely filled run (≥ [SPIKE_MIN_RUN_M] at ≥ [SPIKE_FILL], judged beyond [SPIKE_MIN_START_M]) on a cluster of
     *  adjacent radials up to [SPIKE_MAX_CLUSTER_DEG] wide (v0.4.5; was 3 radials) whose azimuthal neighbors are mostly empty (≤ [SPIKE_NEIGHBOR] filled), or —
     *  new in 0.4.4, REF only — whose neighbors hold only weaker echo: the run stands ≥ [SPIKE_EXCESS_DB] above BOTH sides
     *  (median over each ~8 km chunk). The second rule removes the stub of the TOKC 9:11 PM CT Nov 11 spoke that crosses the
     *  low-dBZ clear-air/noise field out to ~100 km, where the neighbors are 86–99 % filled (0.4.3 kept it). Real echo is
     *  continuous across 1°, so a storm next to or under the spoke is never ≥ 3 dB below it along a 40 km stretch, and a
     *  spoke crossing a storm adds little power: those stretches are kept. Spoke stretches shorter than 40 km are kept.
     *  Applies to every Level II site and moment. Returns a memoized [SpikeMask]; the raw data is never changed. Whether
     *  the mask is USED is the caller's choice (render/deriveVel/sampleGate `filter`), so there is no global switch. */
    data class SpikeStats(val radials: Int = 0, val gates: Int = 0, val ms: Double = 0.0)
    const val SPIKE_MIN_RUN_M = 40_000
    const val SPIKE_MIN_START_M = 30_000   // ignore near-radar clutter when judging a spoke
    const val SPIKE_FILL = 0.65
    const val SPIKE_NEIGHBOR = 0.20
    /** v0.4.5 (Claude's parked item): the widest spoke cluster is set in DEGREES, not radials. 0.4.4 allowed 3 radials,
     *  i.e. 3° on 1° TDWR radials but only 1.5° on 0.5° super-res WSR-88D radials, so a 2°-wide spoke on KTLX was never a
     *  candidate. 3° keeps TDWR exactly as before (3 radials) and allows 6 super-res radials. */
    const val SPIKE_MAX_CLUSTER_DEG = 3.0f
    /** Radials allowed in one spoke cluster for a sweep whose typical radial spacing is [spacingDeg] (≥ 1). */
    fun spikeMaxCluster(spacingDeg: Float): Int = maxOf(1, (SPIKE_MAX_CLUSTER_DEG / spacingDeg + 1e-3f).toInt())
    /** v0.4.4: REF only. A chunk is spoke-dominated when its median excess over the stronger side neighbor is ≥ this. */
    const val SPIKE_EXCESS_DB = 3.0f

    /** The interference mask of moment [m] in cut [c] (memoized per radial count; thread-safe). Never mutates [c]. */
    fun spikeMask(c: Cut, m: Int): SpikeMask {
        if (m !in 0..4) return SpikeMask.NONE
        synchronized(c) {
            c.spikeMasks[m]?.let { if (it.nRadials == c.radials.size) return it }
            val t0 = System.nanoTime()
            val (rows, st) = buildSpikeMask(c, m)
            val out = SpikeMask(rows, st.copy(ms = (System.nanoTime() - t0) / 1e6), c.radials.size)
            c.spikeMasks[m] = out
            return out
        }
    }

    private fun azDelta(a: Float, b: Float): Float {
        var d = (a - b) % 360f; if (d < 0) d += 360f; return if (d > 180f) 360f - d else d
    }

    private fun buildSpikeMask(c: Cut, m: Int): Pair<Array<java.util.BitSet?>, SpikeStats> {
        val bits = arrayOfNulls<java.util.BitSet>(c.radials.size)
        data class Row(val i: Int, val az: Float, val mo: Moment)
        val rows = ArrayList<Row>()
        for (i in c.radials.indices) {
            val mo = c.radials[i].moms.getOrNull(m) ?: continue
            if (mo.ng >= 8 && mo.gs > 0) rows += Row(i, c.radials[i].az, mo)
        }
        if (rows.size < 5) return bits to SpikeStats()
        val ord = rows.sortedBy { ((it.az % 360f) + 360f) % 360f }
        val n = ord.size
        // typical spacing, so 0.5° super-res and 1° TDWR both cluster correctly
        val gaps = FloatArray(n) { i -> azDelta(ord[i].az, ord[(i + 1) % n].az) }.sorted()
        val typ = gaps[n / 2].coerceIn(0.4f, 2.0f)
        val join = typ * 1.6f

        // "shown" = filled and not already masked (an earlier cluster's mask counts, as the 0.4.3 in-place blanking did)
        fun shown(r: Row, g: Int): Boolean = r.mo.filled(g) && bits[r.i]?.get(g) != true
        fun mask(r: Row, g: Int) { (bits[r.i] ?: java.util.BitSet(r.mo.ng).also { bits[r.i] = it }).set(g) }
        fun gateAt(r: Row, rangeM: Int): Int = (rangeM - r.mo.first) / r.mo.gs
        fun fillAt(r: Row, rangeM: Int): Boolean { val g = gateAt(r, rangeM); return g in 0 until r.mo.ng && shown(r, g) }
        fun valueAt(r: Row, rangeM: Int): Float { val g = gateAt(r, rangeM)
            return if (g in 0 until r.mo.ng && shown(r, g)) r.mo.value(r.mo.raw(g)) else Float.NEGATIVE_INFINITY }
        // Long high-fill runs on one radial, in meters [start, end).
        fun runs(r: Row): List<IntArray> {
            val mo = r.mo
            val out = ArrayList<IntArray>()
            val gapMax = maxOf(mo.gs * 3, 4_000)          // allow small holes in an RFI spoke
            var i = 0
            while (i < mo.ng && mo.first + i * mo.gs < SPIKE_MIN_START_M) i++
            while (i < mo.ng) {
                if (!shown(r, i)) { i++; continue }
                var j = i; var filled = 0; var last = i
                while (j < mo.ng) {
                    val rr = mo.first + j * mo.gs
                    val prevR = mo.first + last * mo.gs
                    if (shown(r, j)) { filled++; last = j; j++; continue }
                    if (rr - prevR <= gapMax) { j++; continue }
                    break
                }
                val r0 = mo.first + i * mo.gs
                val r1 = mo.first + (last + 1) * mo.gs
                val tot = ((r1 - r0) / mo.gs).coerceAtLeast(1)
                if (r1 - r0 >= SPIKE_MIN_RUN_M && filled.toDouble() / tot >= SPIKE_FILL) out += intArrayOf(r0, r1, i, last)
                i = last + 1
            }
            return out
        }
        // A spoke candidate is filled for most of the radial *beyond near range*.
        fun farFill(mo: Moment): Double {
            var nG = 0; var f = 0; var g = 0
            while (g < mo.ng) {
                val rr = mo.first + g * mo.gs
                if (rr >= SPIKE_MIN_START_M) { nG++; if (mo.filled(g)) f++ }
                g++
            }
            return if (nG == 0) 0.0 else f.toDouble() / nG
        }
        val dense = BooleanArray(n) { farFill(ord[it].mo) >= SPIKE_FILL }
        val visited = BooleanArray(n)
        var radialsCleared = 0
        var gatesCleared = 0
        fun neighborIdx(k: Int, dir: Int): List<Int> {
            val out = ArrayList<Int>()
            var step = 1
            while (out.size < 2 && step <= 4) {
                val j = (k + dir * step + n * 4) % n
                val ad = azDelta(ord[k].az, ord[j].az)
                if (ad > typ * 4.5f && ad > 3.5f) break
                out += j
                step++
            }
            return out
        }
        for (s in 0 until n) {
            if (visited[s] || !dense[s]) continue
            // grow cluster forward and back (wrap around 0/360)
            var a = s; var b = s
            while (true) {
                val nxt = (b + 1) % n
                if (visited[nxt] || !dense[nxt]) break
                if (azDelta(ord[b].az, ord[nxt].az) > join) break
                if (nxt == a) break
                b = nxt
                if (b == s) break
            }
            while (true) {
                val prv = (a - 1 + n) % n
                if (visited[prv] || !dense[prv]) break
                if (azDelta(ord[a].az, ord[prv].az) > join) break
                if (prv == b) break
                a = prv
                if (a == s) break
            }
            val cluster = ArrayList<Int>()
            var k = a
            while (true) {
                cluster += k; visited[k] = true
                if (k == b) break
                k = (k + 1) % n
                if (cluster.size > n) break
            }
            if (cluster.size !in 1..spikeMaxCluster(typ)) continue
            if (cluster.size >= n - 2) continue          // almost the whole sweep
            val outside = (neighborIdx(a, -1) + neighborIdx(b, +1)).distinct().map { ord[it] }
            if (outside.isEmpty()) continue
            fun neighborFill(r0: Int, r1: Int, step: Int): Double {
                var nf = 0; var nt = 0
                var r = r0
                while (r < r1) {
                    for (o in outside) { nt++; if (fillAt(o, r)) nf++ }
                    r += step
                }
                return if (nt == 0) 1.0 else nf.toDouble() / nt
            }
            fun maxChunkFill(r0: Int, r1: Int, step: Int, chunk: Int): Double {
                var mx = 0.0; var r = r0
                while (r < r1) { mx = maxOf(mx, neighborFill(r, minOf(r + chunk, r1), step)); r += chunk }
                return mx
            }
            for (ci in cluster) {
                val row = ord[ci]; val mo = row.mo
                val step = maxOf(mo.gs, 250)
                /** v0.4.4: median of (own value − the stronger outside neighbor) over this chunk's filled gates. */
                fun excessMedian(r0: Int, r1: Int): Float {
                    val e = FloatArray(((r1 - r0) / step) + 1); var k2 = 0; var r = r0
                    while (r < r1) {
                        if (fillAt(row, r)) { var nb = Float.NEGATIVE_INFINITY; for (o in outside) nb = maxOf(nb, valueAt(o, r))
                            e[k2++] = if (nb == Float.NEGATIVE_INFINITY) Float.POSITIVE_INFINITY else valueAt(row, r) - nb }
                        r += step
                    }
                    if (k2 == 0) return Float.NEGATIVE_INFINITY
                    java.util.Arrays.sort(e, 0, k2); return e[k2 / 2]
                }
                fun spiky(r0: Int, r1: Int): Boolean =
                    neighborFill(r0, r1, step) <= SPIKE_NEIGHBOR || (m == REF && excessMedian(r0, r1) >= SPIKE_EXCESS_DB)
                var radialHit = false
                for (run in runs(row)) {
                    val r0 = run[0]; val r1 = run[1]
                    val chunk = maxOf(8_000, mo.gs * 16)
                    // Fast path only when every chunk is empty next door — a short storm beside a long spoke must not be
                    // averaged away.
                    if (maxChunkFill(r0, r1, step, chunk) <= SPIKE_NEIGHBOR) {
                        var masked = 0
                        for (x in run[2]..run[3]) if (shown(row, x)) { mask(row, x); masked++ }
                        if (masked > 0) { gatesCleared += masked; radialHit = true }
                        continue
                    }
                    // Neighbors are filled on part of the run: mask only the spoke-dominated stretches ≥ 40 km, in ~8 km
                    // chunks so a storm beside or under the spoke is not eaten.
                    var r = r0
                    while (r < r1) {
                        val rN = minOf(r + chunk, r1)
                        if (spiky(r, rN)) {
                            var rE = rN
                            while (rE < r1 && spiky(rE, minOf(rE + chunk, r1))) rE = minOf(rE + chunk, r1)
                            if (rE - r >= SPIKE_MIN_RUN_M) {
                                val g0 = ((r - mo.first) / mo.gs).coerceIn(0, mo.ng - 1)
                                val g1 = ((rE - mo.first) / mo.gs).coerceIn(0, mo.ng)
                                var masked = 0
                                for (x in g0 until g1) if (shown(row, x)) { mask(row, x); masked++ }
                                if (masked > 0) { gatesCleared += masked; radialHit = true }
                            }
                            r = rE
                        } else r += chunk
                    }
                }
                if (radialHit) radialsCleared++
            }
        }
        return bits to SpikeStats(radialsCleared, gatesCleared)
    }

    /** 0.7.6-r2: dual-pol non-weather mask (3x5 smoothed tiered CC, dilated >=40 dBZ strong-echo shield, 30 dBZ cap,
     *  and floor-aware 1-gate despeckle). Pure Kotlin/JVM; never mutates raw moment data; missing RHO falls back unfiltered.
     *  - Strong-echo shield: any gate >=40 dBZ dilates +-3.0 km in range and range-aware +-atan(3km/r) (2..12 deg) azimuth, exempting peripheral TDS/hook/hail echo.
     *  - Tiered 3x5 smoothed CC: <20 dBZ masked below 0.88; 20..30 dBZ masked below 0.80; >=30 dBZ never CC-masked.
     *  - ZDR keep deferred: biological targets span -1..+6 dB and melting snow +1..+3 dB, adding ~0.9 MB/vol without clean separation. */
    const val CC_SHIELD_DBZ = 40.0f
    const val CC_SHIELD_KM = 3.0f
    const val CC_MAX_DBZ = 30.0f
    const val CC_TIER_DBZ = 20.0f
    const val CC_MIN_LOW_DBZ = 0.88f
    const val CC_MIN_MID_DBZ = 0.80f
    const val DESPECKLE_MAX_DBZ = 30.0f

    fun nonWeatherMask(c: Cut, m: Int, clearAir: Boolean = false): SpikeMask {
        if (m != REF) return SpikeMask.NONE
        val slot = if (clearAir) 1 else 0
        synchronized(c) {
            c.nonWeatherMasks[slot]?.let { if (it.nRadials == c.radials.size) return it }
            val t0 = System.nanoTime()
            val (rows, st) = buildNonWeatherMask(c, clearAir)
            val out = SpikeMask(rows, st.copy(ms = (System.nanoTime() - t0) / 1e6), c.radials.size)
            c.nonWeatherMasks[slot] = out
            return out
        }
    }

    internal fun effectiveMask(c: Cut, m: Int, filter: Boolean, nonWeather: Boolean, clearAir: Boolean = false): SpikeMask? {
        if (m != REF) return if (filter) spikeMask(c, m).takeIf { !it.isEmpty } else null
        if (!filter && !nonWeather) return null
        val key = (if (filter) 1 else 0) or (if (nonWeather) 2 else 0) or (if (clearAir) 4 else 0)
        synchronized(c) {
            c.mergedMasks[key]?.let { if (it.nRadials == c.radials.size) return it.takeIf { msk -> !msk.isEmpty } }
            val sp = if (filter) spikeMask(c, m).takeIf { !it.isEmpty } else null
            val nw = if (nonWeather) nonWeatherMask(c, m, clearAir).takeIf { !it.isEmpty } else null
            val mergedMask = when {
                sp == null && nw == null -> SpikeMask(emptyArray(), SpikeStats(), c.radials.size)
                sp == null -> nw!!
                nw == null -> sp
                else -> {
                    val n = maxOf(sp.rows.size, nw.rows.size)
                    val merged = arrayOfNulls<java.util.BitSet>(n)
                    var gates = 0; var rads = 0
                    for (i in 0 until n) {
                        val a = sp.rows.getOrNull(i); val b = nw.rows.getOrNull(i)
                        if (a == null && b == null) continue
                        val u = java.util.BitSet()
                        if (a != null) u.or(a)
                        if (b != null) u.or(b)
                        if (!u.isEmpty) { merged[i] = u; rads++; gates += u.cardinality() }
                    }
                    SpikeMask(merged, SpikeStats(rads, gates, sp.stats.ms + nw.stats.ms), maxOf(sp.nRadials, nw.nRadials))
                }
            }
            c.mergedMasks[key] = mergedMask
            return mergedMask.takeIf { !it.isEmpty }
        }
    }

    private fun buildNonWeatherMask(c: Cut, clearAir: Boolean): Pair<Array<java.util.BitSet?>, SpikeStats> {
        val bits = arrayOfNulls<java.util.BitSet>(c.radials.size)
        if (c.radials.none { it.moms.getOrNull(RHO) != null }) return bits to SpikeStats()
        fun mask(rowIdx: Int, g: Int, target: Array<java.util.BitSet?>, ng: Int) {
            (target[rowIdx] ?: java.util.BitSet(ng).also { target[rowIdx] = it }).set(g)
        }
        data class Row(val i: Int, val az: Float, val mo: Moment, val rho: Moment?)
        val ord = c.radials.indices.mapNotNull { i ->
            c.radials[i].moms.getOrNull(REF)?.takeIf { it.gs > 0 }?.let { Row(i, c.radials[i].az, it, c.radials[i].moms.getOrNull(RHO)?.takeIf { r -> r.gs > 0 }) }
        }.sortedBy { ((it.az % 360f) + 360f) % 360f }
        val n = ord.size
        if (n == 0) return bits to SpikeStats()

        // 1. Build isotropic ~3 km strong-echo shield around >=40 dBZ cores (range + range-aware cross-range azimuth).
        val shield = arrayOfNulls<java.util.BitSet>(c.radials.size)
        for (k in 0 until n) {
            val cur = ord[k]; val ref = cur.mo
            val dilateG = maxOf(1, (CC_SHIELD_KM * 1000f / ref.gs).roundToInt())
            var gi = 0
            while (gi < ref.ng) {
                val raw = ref.raw(gi)
                if (raw >= 2 && ref.value(raw) >= CC_SHIELD_DBZ) {
                    val runStart = gi
                    while (gi + 1 < ref.ng) {
                        val nr = ref.raw(gi + 1)
                        if (nr >= 2 && ref.value(nr) >= CC_SHIELD_DBZ) gi++ else break
                    }
                    val lo = maxOf(0, runStart - dilateG)
                    val hi = minOf(ref.ng - 1, gi + dilateG)
                    val rMidM = maxOf(CC_SHIELD_KM * 1000.0, ref.first + ((runStart + gi) * 0.5) * ref.gs)
                    val azHalf = Math.toDegrees(kotlin.math.atan((CC_SHIELD_KM * 1000.0) / rMidM)).toFloat().coerceIn(2.0f, 12.0f)
                    fun markNeighbor(nb: Row) {
                        val nbRef = nb.mo
                        val dst = shield[nb.i] ?: java.util.BitSet(nbRef.ng).also { shield[nb.i] = it }
                        if (nbRef.first == ref.first && nbRef.gs == ref.gs) {
                            dst.set(lo, minOf(nbRef.ng, hi + 1))
                        } else {
                            val rLo = ref.first + lo.toLong() * ref.gs
                            val rHi = ref.first + hi.toLong() * ref.gs
                            val nLo = ((rLo - nbRef.first).toFloat() / nbRef.gs).roundToInt().coerceIn(0, nbRef.ng - 1)
                            val nHi = ((rHi - nbRef.first).toFloat() / nbRef.gs).roundToInt().coerceIn(0, nbRef.ng - 1)
                            if (nLo <= nHi) dst.set(nLo, nHi + 1)
                        }
                    }
                    markNeighbor(cur)
                    if (n > 1) {
                        var dk = 1
                        while (dk < n / 2) {
                            val nb = ord[(k + dk) % n]
                            if (azDelta(cur.az, nb.az) > azHalf) break
                            markNeighbor(nb); dk++
                        }
                        dk = 1
                        while (dk < n / 2) {
                            val nb = ord[(k - dk + n) % n]
                            if (azDelta(cur.az, nb.az) > azHalf) break
                            markNeighbor(nb); dk++
                        }
                    }
                }
                gi++
            }
        }

        // 2. 3x5 smoothed CC + tiered dBZ mask (<20 dBZ: <0.88, 20..30 dBZ: <0.80, >=30 dBZ or shielded: kept).
        for (k in 0 until n) {
            val cur = ord[k]; val ri = cur.i; val ref = cur.mo
            val rho = cur.rho ?: continue
            val prev = if (n > 1) ord[(k - 1 + n) % n].takeIf { azDelta(cur.az, it.az) <= 2.5f } else null
            val next = if (n > 1) ord[(k + 1) % n].takeIf { azDelta(cur.az, it.az) <= 2.5f } else null
            val prevRho = prev?.rho; val nextRho = next?.rho
            val sh = shield[ri]
            val sameGrid = ref.first == rho.first && ref.gs == rho.gs
            val samePrev = prevRho != null && prevRho.first == rho.first && prevRho.gs == rho.gs
            val sameNext = nextRho != null && nextRho.first == rho.first && nextRho.gs == rho.gs
            for (gi in 0 until ref.ng) {
                if (sh != null && sh.get(gi)) continue
                val raw = ref.raw(gi); if (raw < 2) continue
                val dbz = ref.value(raw)
                if (dbz >= CC_MAX_DBZ) continue
                val rg = if (sameGrid) gi else ((ref.first + gi.toLong() * ref.gs - rho.first).toFloat() / rho.gs).roundToInt()
                if (rg !in 0 until rho.ng) continue
                val rhoRaw = rho.raw(rg); if (rhoRaw < 2) continue
                var ccSum = 0f; var ccN = 0
                for (dg in -2..2) {
                    val g0 = rg + dg
                    if (g0 in 0 until rho.ng) {
                        val r0 = rho.raw(g0); if (r0 >= 2) { ccSum += rho.value(r0); ccN++ }
                    }
                }
                if (prevRho != null) {
                    val base = if (samePrev) rg else ((ref.first + gi.toLong() * ref.gs - prevRho.first).toFloat() / prevRho.gs).roundToInt()
                    for (dg in -2..2) {
                        val g0 = base + dg
                        if (g0 in 0 until prevRho.ng) {
                            val r0 = prevRho.raw(g0); if (r0 >= 2) { ccSum += prevRho.value(r0); ccN++ }
                        }
                    }
                }
                if (nextRho != null) {
                    val base = if (sameNext) rg else ((ref.first + gi.toLong() * ref.gs - nextRho.first).toFloat() / nextRho.gs).roundToInt()
                    for (dg in -2..2) {
                        val g0 = base + dg
                        if (g0 in 0 until nextRho.ng) {
                            val r0 = nextRho.raw(g0); if (r0 >= 2) { ccSum += nextRho.value(r0); ccN++ }
                        }
                    }
                }
                val ccSmooth = if (ccN > 0) ccSum / ccN else rho.value(rhoRaw)
                val thr = if (dbz < CC_TIER_DBZ) CC_MIN_LOW_DBZ else CC_MIN_MID_DBZ
                if (ccSmooth < thr) mask(ri, gi, bits, ref.ng)
            }
        }

        // 3. Despeckle isolated 1-gate speckles (< 30 dBZ) using active display floor (15 dBZ when clearAir=false, 5 dBZ when true).
        val despeckle = arrayOfNulls<java.util.BitSet>(c.radials.size)
        val minVis = floorFor(REF, clearAir) ?: TABLES[REF].min
        fun vis(rowIdx: Int, mo: Moment, g: Int): Boolean {
            if (g !in 0 until mo.ng) return false
            val r = mo.raw(g); if (r < 2) return false
            return mo.value(r) >= minVis && bits[rowIdx]?.get(g) != true
        }
        fun visAdj(row: Row?, rangeM: Int): Boolean {
            if (row == null) return false
            val g0 = ((rangeM - row.mo.first).toFloat() / row.mo.gs).roundToInt()
            return vis(row.i, row.mo, g0 - 1) || vis(row.i, row.mo, g0) || vis(row.i, row.mo, g0 + 1)
        }
        for (k in 0 until n) {
            val cur = ord[k]; val ri = cur.i; val ref = cur.mo
            val prev = if (n > 1) ord[(k - 1 + n) % n].takeIf { azDelta(cur.az, it.az) <= 2.5f } else null
            val next = if (n > 1) ord[(k + 1) % n].takeIf { azDelta(cur.az, it.az) <= 2.5f } else null
            for (gi in 0 until ref.ng) {
                val raw = ref.raw(gi); if (raw < 2) continue
                if (bits[ri]?.get(gi) == true) continue
                val dbz = ref.value(raw)
                if (dbz < minVis || dbz >= DESPECKLE_MAX_DBZ) continue
                val rangeM = ref.first + gi * ref.gs
                val hasNbr = vis(ri, ref, gi - 1) || vis(ri, ref, gi + 1) || visAdj(prev, rangeM) || visAdj(next, rangeM)
                if (!hasNbr) mask(ri, gi, despeckle, ref.ng)
            }
        }
        var radialsCleared = 0; var gatesCleared = 0
        for (i in bits.indices) {
            val d = despeckle[i]
            if (d != null) { (bits[i] ?: java.util.BitSet(d.size()).also { bits[i] = it }).or(d) }
            val b = bits[i]; if (b != null && !b.isEmpty) { radialsCleared++; gatesCleared += b.cardinality() }
        }
        return bits to SpikeStats(radialsCleared, gatesCleared)
    }

    /** v0.4.4 / 0.7.6-r2: what the tap readout needs for one gate: the raw code, its display value, whether any
     *  filter hides it, and [maskKind] (0 = none, 1 = interference, 2 = non-weather). */
    data class GateSample(val raw: Int, val value: Float?, val masked: Boolean, val maskKind: Int = 0)

        /** Rasterize rows [y0,y1) of a tile from a cut. Nearest-gate sampling. Each pixel's ground range and azimuth come
     *  from Geo.Frame (WGS-84) via the cached GeoLut, slant range from the 4/3-earth beam model.
     *  v0.4.4: [filter] = hide gates in the interference mask (L2.spikeMask); the cut itself is never changed. */
    fun render(t: Tile, c: Cut, m: Int, lat0: Double, lon0: Double, lut: IntArray, ai: IntArray, y0: Int = 0, y1: Int = t.h, filter: Boolean = true, nonWeather: Boolean = false, clearAir: Boolean = false) {
        val mk = effectiveMask(c, m, filter, nonWeather, clearAir)
        if (t.px.size != t.w * t.h) t.px = IntArray(t.w * t.h)
        val px = t.px; val g = geoLut(t, lat0, lon0)
        val el = c.el.toDouble()
        var maxR = 0.0; for (r in c.radials) r.moms.getOrNull(m)?.let { if (it.maxRange > maxR) maxR = it.maxRange.toDouble() }
        val maxS = Geo.ground(maxR, el)
        val step = 10.0; val nT = (maxS / step).toInt() + 3; val sl = DoubleArray(nT) { Geo.slant(it * step, el) }
        var fr: Geo.Frame? = null; var lon: DoubleArray? = null; var cl: DoubleArray? = null; var sn: DoubleArray? = null
        val yn = mercY(t.north); val ys = mercY(t.south)
        val rads = c.radials; val o = DoubleArray(3); val gs = g.s; val ga = g.az
        for (y in y0 until y1) {
            val row = y * t.w
            if (!g.done[y]) {
                if (fr == null) { fr = Geo.Frame(lat0, lon0); lon = DoubleArray(t.w) { x -> Math.toRadians(t.west + (t.east - t.west) * (x + 0.5) / t.w) }
                    cl = DoubleArray(t.w) { cos(lon!![it]) }; sn = DoubleArray(t.w) { sin(lon!![it]) } }
                val lat = invMercY(yn + (ys - yn) * (y + 0.5) / t.h)
                val rt = fr.rowTerms(lat); val ncp = rt[0]; val nz1 = rt[1]
                for (x in 0 until t.w) { fr.inv(ncp, nz1, cl!![x], sn!![x], o); gs[row + x] = o[0].toFloat(); ga[row + x] = azBin(fr.az(o)).toChar() }
                g.done[y] = true
            }
            var exactLat = Double.NaN
            for (x in 0 until t.w) {
                var s = gs[row + x].toDouble()
                if (abs(s - maxS) < 0.5) { if (exactLat.isNaN()) exactLat = invMercY(yn + (ys - yn) * (y + 0.5) / t.h); s = exactS(t, lat0, lon0, exactLat, x) }
                var col = 0
                if (s <= maxS) {
                    val ri = ai[ga[row + x].code]
                    if (ri >= 0) { val mo = rads[ri].moms.getOrNull(m)
                        if (mo != null) {
                            var f = s / step; var i0 = f.toInt(); var rr = sl[i0] + (sl[i0 + 1] - sl[i0]) * (f - i0)
                            var q = (rr - mo.first) / mo.gs + 0.5
                            // Float range is within ~0.05 m of exact; within 0.002 gate of a gate edge, redo this pixel exactly
                            // so the output is bit-identical to the direct path
                            if (abs(q - Math.round(q)) < 0.002) {
                                if (exactLat.isNaN()) exactLat = invMercY(yn + (ys - yn) * (y + 0.5) / t.h)
                                s = exactS(t, lat0, lon0, exactLat, x); f = s / step; i0 = f.toInt(); rr = sl[i0] + (sl[i0 + 1] - sl[i0]) * (f - i0)
                                q = (rr - mo.first) / mo.gs + 0.5 }
                            val gi = q.toInt(); if (gi in 0 until mo.ng && (mk == null || !mk.masked(ri, gi))) col = lut[mo.raw(gi)] } }
                }
                px[row + x] = col
            }
        }
    }

    /** Exact ground range for one pixel, computed exactly as renderDirect does. */
    internal fun exactS(t: Tile, lat0: Double, lon0: Double, lat: Double, x: Int): Double {
        val fr = Geo.Frame(lat0, lon0); val lon = Math.toRadians(t.west + (t.east - t.west) * (x + 0.5) / t.w)
        val rt = fr.rowTerms(lat); val o = DoubleArray(3); fr.inv(rt[0], rt[1], cos(lon), sin(lon), o); return o[0]
    }

    /** v0.3.1 direct path (no geometry cache), kept as the reference for tests. Rasterize rows [y0,y1). Nearest-gate sampling. Each pixel's ground range and azimuth come
     *  from Geo.Frame (WGS-84), slant range from the 4/3-earth beam model. */
    fun renderDirect(t: Tile, c: Cut, m: Int, lat0: Double, lon0: Double, lut: IntArray, ai: IntArray, y0: Int = 0, y1: Int = t.h, filter: Boolean = true, nonWeather: Boolean = false, clearAir: Boolean = false) {
        val mk = effectiveMask(c, m, filter, nonWeather, clearAir)
        if (t.px.size != t.w * t.h) t.px = IntArray(t.w * t.h)
        val px = t.px; val fr = Geo.Frame(lat0, lon0)
        val el = c.el.toDouble()
        var maxR = 0.0; for (r in c.radials) r.moms.getOrNull(m)?.let { if (it.maxRange > maxR) maxR = it.maxRange.toDouble() }
        val maxS = Geo.ground(maxR, el)
        // slant(ground) table, 10 m steps, linear interpolation (error < 1 m)
        val step = 10.0; val nT = (maxS / step).toInt() + 3; val sl = DoubleArray(nT) { Geo.slant(it * step, el) }
        val yn = mercY(t.north); val ys = mercY(t.south)
        val lon = DoubleArray(t.w) { x -> Math.toRadians(t.west + (t.east - t.west) * (x + 0.5) / t.w) }
        val cl = DoubleArray(t.w) { cos(lon[it]) }; val sn = DoubleArray(t.w) { sin(lon[it]) }
        val rads = c.radials; val o = DoubleArray(3)
        for (y in y0 until y1) {
            val row = y * t.w
            val lat = invMercY(yn + (ys - yn) * (y + 0.5) / t.h)
            if (abs(lat - lat0) * 110_000.0 > maxS) { java.util.Arrays.fill(px, row, row + t.w, 0); continue }
            val rt = fr.rowTerms(lat); val ncp = rt[0]; val nz1 = rt[1]
            for (x in 0 until t.w) {
                fr.inv(ncp, nz1, cl[x], sn[x], o); val s = o[0]
                var col = 0
                if (s <= maxS) {
                    val f = s / step; val i0 = f.toInt(); val rr = sl[i0] + (sl[i0 + 1] - sl[i0]) * (f - i0)
                    val ri = ai[azBin(fr.az(o))]
                    if (ri >= 0) { val mo = rads[ri].moms.getOrNull(m)
                        if (mo != null) { val g = ((rr - mo.first) / mo.gs + 0.5).toInt(); if (g in 0 until mo.ng && (mk == null || !mk.masked(ri, g))) col = lut[mo.raw(g)] } }
                }
                px[row + x] = col
            }
        }
    }

    /** Value under a lat/lon (for the tap readout). Returns null outside coverage. Same geometry as render(). */
    fun sample(c: Cut, m: Int, lat0: Double, lon0: Double, lat: Double, lon: Double, ai: IntArray = azIndex(c)): Pair<Int, Float?>? {
        val sa = Geo.inverse(lat0, lon0, lat, lon)
        val rr = Geo.slant(sa[0], c.el.toDouble())
        val ri = ai[azBin(sa[1])]; if (ri < 0) return null
        val mo = c.radials[ri].moms.getOrNull(m) ?: return null
        val g = ((rr - mo.first) / mo.gs + 0.5).toInt(); if (g !in 0 until mo.ng) return null
        val raw = mo.raw(g); return raw to (if (raw < 2) null else TABLES[m].toDisplay(mo.value(raw)))
    }
    /** v0.4.4 (P0-4): like [sample] (raw code and RAW display value), plus whether the interference mask hides this gate. */
    fun sampleGate(c: Cut, m: Int, lat0: Double, lon0: Double, lat: Double, lon: Double, ai: IntArray = azIndex(c), filter: Boolean = true, nonWeather: Boolean = false, clearAir: Boolean = false): GateSample? {
        val sa = Geo.inverse(lat0, lon0, lat, lon)
        val rr = Geo.slant(sa[0], c.el.toDouble())
        val ri = ai[azBin(sa[1])]; if (ri < 0) return null
        val mo = c.radials[ri].moms.getOrNull(m) ?: return null
        val g = ((rr - mo.first) / mo.gs + 0.5).toInt(); if (g !in 0 until mo.ng) return null
        val raw = mo.raw(g)
        val maskKind = if (raw < 2) 0 else when {
            filter && spikeMask(c, m).masked(ri, g) -> 1
            nonWeather && m == REF && nonWeatherMask(c, m, clearAir).masked(ri, g) -> 2
            else -> 0
        }
        return GateSample(raw, if (raw < 2) null else TABLES[m].toDisplay(mo.value(raw)), maskKind != 0, maskKind)
    }

    /** Order real-time volume directories oldest→newest (numbers wrap 999→1): newest is just before the largest circular gap. */
    fun orderVolumes(nums: Collection<Int>): List<Int> {
        val n = nums.distinct().sorted(); if (n.size < 2) return n
        var best = -1; var gap = -1
        for (i in n.indices) { val g = if (i == n.size - 1) n[0] + 999 - n[i] else n[i + 1] - n[i]; if (g > gap) { gap = g; best = i } }
        return n.subList(best + 1, n.size) + n.subList(0, best + 1)
    }
}

/** v0.7.4 (decoder buffer pooling): bzip2 output buffers shared by every parser. At most [MAX] buffers of at most
 *  [L2.OUT_KEEP] bytes are kept (typically 1–2 MB each), so a 200-volume history holds none: a parser holds a buffer
 *  only while it decodes one record. */
object DecodePool {
    const val MAX = 4
    private val free = ArrayDeque<ByteArray>()
    @Volatile var allocated = 0; private set
    /** r1 (second 0.7.4 review, opt 16): best fit, the smallest free buffer that is large enough. */
    fun take(min: Int): ByteArray = synchronized(free) {
        var i = -1; for (k in free.indices) if (free[k].size >= min && (i < 0 || free[k].size < free[i].size)) i = k
        if (i >= 0) free.removeAt(i) else null } ?: ByteArray(min).also { allocated++ }
    /** r1: a full pool replaces its smallest buffer (if smaller than [b]). */
    fun give(b: ByteArray) { if (b.size > L2.OUT_KEEP) return
        synchronized(free) { if (free.size < MAX) free.addLast(b) else {
            var s = -1; for (k in free.indices) if (free[k].size < b.size && (s < 0 || free[k].size < free[s].size)) s = k
            if (s >= 0) free[s] = b } } }
    /** Bytes held by the pool (tests / report). */
    val heldBytes: Long get() = synchronized(free) { free.sumOf { it.size.toLong() } }
}
