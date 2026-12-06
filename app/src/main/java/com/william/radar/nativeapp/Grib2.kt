package com.william.radar.nativeapp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** v0.4.5 (0.6 groundwork, P0-8): a small GRIB2 reader for the NOAA model fields the forecast layers will use (HRRR on
 *  its Lambert grid, GFS on its 0.25° lat/lon grid). Pure Kotlin, no UI, no network. Supported:
 *  - grid templates 3.0 (regular lat/lon) and 3.30 (Lambert conformal, spherical earth);
 *  - data templates 5.0 (simple packing), 5.2 (complex packing) and 5.3 (complex packing + spatial differencing, order
 *    1 or 2), with an optional bitmap (section 6) and missing-value management 0/1/2;
 *  - product templates 4.0–4.15 for the parameter, level and forecast time (octets shared by those templates).
 *  Anything else (JPEG2000 5.40, PNG 5.41, other grids) throws [Unsupported], so a later model change fails loudly
 *  instead of drawing garbage. Values match ecCodes on 3 HRRR and 2 GFS fields (V045GribTest, reference made with
 *  tools/grib/make_reference.py). */
object Grib2 {
    class Unsupported(msg: String) : RuntimeException(msg)
    class Malformed(msg: String) : RuntimeException(msg)

    /** One decoded message. [values] are in file scan order (index k = j * ni + i of the grid as stored); NaN = no value
     *  (bitmap off or a missing-value code). [gridRelativeWind] = u/v are along the grid's x/y axes (HRRR), not east/north. */
    class Field(
        val discipline: Int, val category: Int, val number: Int,
        val refTimeMs: Long, val forecastHours: Int,
        val level1Type: Int, val level1: Double,
        val grid: Grid, val gridRelativeWind: Boolean,
        val values: FloatArray,
    ) {
        fun at(i: Int, j: Int): Float = values[j * grid.ni + i]
    }

    /** Grid geometry. (i, j) is the stored order; [latLon] gives the point's latitude and longitude (lon in −180..180). */
    sealed class Grid(val ni: Int, val nj: Int, val scanMode: Int) {
        abstract fun latLon(i: Int, j: Int): DoubleArray
        /** Nearest grid point to (lat, lon), or null if outside the grid. */
        abstract fun nearest(lat: Double, lon: Double): IntArray?
        fun latLonOf(k: Int): DoubleArray = latLon(k % ni, k / ni)
    }

    /** Template 3.0: regular lat/lon. Angles in degrees; [di]/[dj] positive, direction from the scanning mode. */
    class LatLon(ni: Int, nj: Int, scanMode: Int, val la1: Double, val lo1: Double, val di: Double, val dj: Double) : Grid(ni, nj, scanMode) {
        private val iSign = if (scanMode and 0x80 != 0) -1 else 1
        private val jSign = if (scanMode and 0x40 != 0) 1 else -1
        override fun latLon(i: Int, j: Int) = doubleArrayOf(la1 + jSign * j * dj, wrap(lo1 + iSign * i * di))
        override fun nearest(lat: Double, lon: Double): IntArray? {
            val j = Math.round((lat - la1) / (jSign * dj)).toInt()
            var di0 = (lon - lo1) * iSign; di0 = ((di0 % 360.0) + 360.0) % 360.0
            var i = Math.round(di0 / di).toInt(); if (i * di >= 360.0 - 1e-9) i = 0
            return if (i in 0 until ni && j in 0 until nj) intArrayOf(i, j) else null
        }
    }

    /** Template 3.30: Lambert conformal on a sphere of radius [radius] m. [dx]/[dy] in m. */
    class Lambert(ni: Int, nj: Int, scanMode: Int, val la1: Double, val lo1: Double, val lov: Double, val latin1: Double, val latin2: Double,
                  val dx: Double, val dy: Double, val radius: Double) : Grid(ni, nj, scanMode) {
        private val n: Double; private val f: Double; private val x0: Double; private val y0: Double
        /** v0.6.0: cone constant (grid-relative → earth-relative wind rotation, Windy.earthWind). */
        val cone: Double get() = n
        private val iSign = if (scanMode and 0x80 != 0) -1 else 1
        private val jSign = if (scanMode and 0x40 != 0) 1 else -1
        init {
            val p1 = Math.toRadians(latin1); val p2 = Math.toRadians(latin2)
            n = if (abs(latin1 - latin2) < 1e-9) sin(p1) else ln(cos(p1) / cos(p2)) / ln(tan(PI / 4 + p2 / 2) / tan(PI / 4 + p1 / 2))
            f = cos(p1) * tan(PI / 4 + p1 / 2).pow(n) / n
            val xy = project(la1, lo1); x0 = xy[0]; y0 = xy[1]
        }
        /** (lat, lon) → projected (x, y) in m. */
        fun project(lat: Double, lon: Double): DoubleArray {
            val rho = radius * f / tan(PI / 4 + Math.toRadians(lat) / 2).pow(n)
            var dl = lon - lov; dl = ((dl + 540.0) % 360.0) - 180.0
            val th = n * Math.toRadians(dl)
            return doubleArrayOf(rho * sin(th), -rho * cos(th))
        }
        override fun latLon(i: Int, j: Int): DoubleArray {
            val x = x0 + iSign * i * dx; val y = y0 + jSign * j * dy
            val s = if (n < 0) -1.0 else 1.0
            val rho = s * sqrt(x * x + y * y)
            val th = atan2(s * x, -s * y)
            val lat = Math.toDegrees(2 * atan((radius * f / rho).pow(1 / n)) - PI / 2)
            return doubleArrayOf(lat, wrap(lov + Math.toDegrees(th / n)))
        }
        override fun nearest(lat: Double, lon: Double): IntArray? {
            val xy = project(lat, lon)
            val i = Math.round((xy[0] - x0) / (iSign * dx)).toInt(); val j = Math.round((xy[1] - y0) / (jSign * dy)).toInt()
            return if (i in 0 until ni && j in 0 until nj) intArrayOf(i, j) else null
        }
    }

    private fun wrap(lon: Double): Double { var l = ((lon + 180.0) % 360.0 + 360.0) % 360.0 - 180.0; if (l == -180.0) l = 180.0; return l }

    /** Every message in [b] (one .idx byte range may hold several). */
    fun decodeAll(b: ByteArray): List<Field> {
        val out = ArrayList<Field>(); var p = 0
        while (p + 16 <= b.size) {
            if (!(b[p] == 'G'.code.toByte() && b[p + 1] == 'R'.code.toByte() && b[p + 2] == 'I'.code.toByte() && b[p + 3] == 'B'.code.toByte())) { p++; continue }
            val len = u(b, p + 8, 8)
            if (len < 16 || p + len > b.size) throw Malformed("message at $p claims $len bytes, ${b.size - p} present")
            out += decode(b, p); p += len.toInt()
        }
        return out
    }

    /** Decode the message starting at [off]. */
    fun decode(b: ByteArray, off: Int = 0): Field {
        if (b.size - off < 16 || String(b, off, 4, Charsets.US_ASCII) != "GRIB") throw Malformed("no GRIB header at $off")
        val edition = b[off + 7].toInt() and 0xFF
        if (edition != 2) throw Unsupported("GRIB edition $edition")
        val discipline = b[off + 6].toInt() and 0xFF
        val total = u(b, off + 8, 8)
        if (off + total > b.size) throw Malformed("truncated message: ${b.size - off} of $total bytes")
        val end = (off + total).toInt()
        if (String(b, end - 4, 4, Charsets.US_ASCII) != "7777") throw Malformed("no 7777 end marker")
        var p = off + 16
        var refTime = 0L; var grid: Grid? = null; var gridRel = false; var npts = 0
        var cat = -1; var num = -1; var fh = 0; var l1t = 255; var l1 = Double.NaN
        var drs: Drs? = null; var bitmap: ByteArray? = null; var bitmapOff = 0; var hasBitmap = false
        var values: FloatArray? = null
        while (p < end - 4) {
            val len = u(b, p, 4).toInt(); val sec = b[p + 4].toInt() and 0xFF
            if (len < 5 || p + len > end) throw Malformed("bad section $sec length $len at $p")
            when (sec) {
                1 -> refTime = java.util.GregorianCalendar(java.util.TimeZone.getTimeZone("UTC")).apply {
                        clear(); set(u(b, p + 12, 2).toInt(), (b[p + 14].toInt() and 0xFF) - 1, b[p + 15].toInt() and 0xFF,
                            b[p + 16].toInt() and 0xFF, b[p + 17].toInt() and 0xFF, b[p + 18].toInt() and 0xFF) }.timeInMillis
                3 -> { val g = grid(b, p); grid = g.first; gridRel = g.second; npts = u(b, p + 6, 4).toInt() }
                4 -> { val t = u(b, p + 7, 2).toInt()
                    if (t > 15) throw Unsupported("product template 4.$t")
                    cat = b[p + 9].toInt() and 0xFF; num = b[p + 10].toInt() and 0xFF
                    fh = toHours(b[p + 17].toInt() and 0xFF, s(b, p + 18, 4))
                    l1t = b[p + 22].toInt() and 0xFF
                    val sc = s(b, p + 23, 1).toInt(); val sv = s(b, p + 24, 4)
                    l1 = if (l1t == 255) Double.NaN else sv / 10.0.pow(sc) }
                5 -> drs = drs(b, p, len)
                6 -> { val ind = b[p + 5].toInt() and 0xFF
                    when (ind) { 0 -> { hasBitmap = true; bitmap = b; bitmapOff = p + 6 }
                        255 -> hasBitmap = false
                        else -> throw Unsupported("bitmap indicator $ind") } }
                7 -> { val d = drs ?: throw Malformed("section 7 before section 5"); val g = grid ?: throw Malformed("no grid")
                    if (npts != g.ni * g.nj) throw Unsupported("grid with ${g.ni}×${g.nj} but $npts points (thinned grids)")
                    values = unpack(b, p + 5, p + len, d, npts, if (hasBitmap) bitmap else null, bitmapOff) }
            }
            p += len
        }
        val g = grid ?: throw Malformed("no section 3")
        return Field(discipline, cat, num, refTime, fh, l1t, l1, g, gridRel, values ?: throw Malformed("no section 7"))
    }

    // ---------- sections ----------
    private fun grid(b: ByteArray, p: Int): Pair<Grid, Boolean> {
        val t = u(b, p + 12, 2).toInt()
        val shape = b[p + 14].toInt() and 0xFF
        val radius = when (shape) {
            0 -> 6_367_470.0
            6 -> 6_371_229.0
            1 -> { val sc = b[p + 15].toInt() and 0xFF; u(b, p + 16, 4) / 10.0.pow(sc) }
            else -> if (t == 0) 6_371_229.0 else throw Unsupported("earth shape $shape on a projected grid")
        }
        val ni = u(b, p + 30, 4).toInt(); val nj = u(b, p + 34, 4).toInt()
        return when (t) {
            0 -> {
                val basic = u(b, p + 38, 4); val sub = u(b, p + 42, 4)
                val unit = if (basic == 0L || basic == 0xFFFFFFFFL || sub == 0xFFFFFFFFL) 1e-6 else basic.toDouble() / sub
                val la1 = s(b, p + 46, 4) * unit; val lo1 = s(b, p + 50, 4) * unit
                val flags = b[p + 54].toInt() and 0xFF
                val di = u(b, p + 63, 4) * unit; val dj = u(b, p + 67, 4) * unit
                val scan = b[p + 71].toInt() and 0xFF
                if (scan and 0x20 != 0) throw Unsupported("column-major scanning")
                LatLon(ni, nj, scan, la1, lo1, di, dj) to (flags and 0x08 != 0)
            }
            30 -> {
                val la1 = s(b, p + 38, 4) * 1e-6; val lo1 = s(b, p + 42, 4) * 1e-6
                val flags = b[p + 46].toInt() and 0xFF
                val lov = s(b, p + 51, 4) * 1e-6
                val dx = u(b, p + 55, 4) / 1000.0; val dy = u(b, p + 59, 4) / 1000.0
                val scan = b[p + 64].toInt() and 0xFF
                if (scan and 0x20 != 0) throw Unsupported("column-major scanning")
                val latin1 = s(b, p + 65, 4) * 1e-6; val latin2 = s(b, p + 69, 4) * 1e-6
                Lambert(ni, nj, scan, la1, lo1, lov, latin1, latin2, dx, dy, radius) to (flags and 0x08 != 0)
            }
            else -> throw Unsupported("grid template 3.$t")
        }
    }

    /** Section 5 (data representation). */
    class Drs(val template: Int, val nValues: Int, val r: Float, val e: Int, val d: Int, val nbits: Int,
              val missMgmt: Int = 0, val missPrimary: Float = Float.NaN, val missSecondary: Float = Float.NaN,
              val ng: Int = 0, val refWidth: Int = 0, val bitsWidth: Int = 0, val refLen: Long = 0, val lenInc: Int = 0,
              val lastLen: Long = 0, val bitsLen: Int = 0, val sdOrder: Int = 0, val sdBytes: Int = 0)

    private fun drs(b: ByteArray, p: Int, len: Int): Drs {
        val nv = u(b, p + 5, 4).toInt(); val t = u(b, p + 9, 2).toInt()
        val r = java.lang.Float.intBitsToFloat(u(b, p + 11, 4).toInt())
        val e = s(b, p + 15, 2).toInt(); val d = s(b, p + 17, 2).toInt(); val nb = b[p + 19].toInt() and 0xFF
        return when (t) {
            0 -> Drs(0, nv, r, e, d, nb)
            2, 3 -> {
                if (len < (if (t == 3) 49 else 47)) throw Malformed("short section 5")
                val mm = b[p + 22].toInt() and 0xFF
                Drs(t, nv, r, e, d, nb, mm, java.lang.Float.intBitsToFloat(u(b, p + 23, 4).toInt()), java.lang.Float.intBitsToFloat(u(b, p + 27, 4).toInt()),
                    u(b, p + 31, 4).toInt(), b[p + 35].toInt() and 0xFF, b[p + 36].toInt() and 0xFF, u(b, p + 37, 4), b[p + 41].toInt() and 0xFF,
                    u(b, p + 42, 4), b[p + 46].toInt() and 0xFF,
                    if (t == 3) b[p + 47].toInt() and 0xFF else 0, if (t == 3) b[p + 48].toInt() and 0xFF else 0)
            }
            else -> throw Unsupported("data template 5.$t")
        }
    }

    // ---------- unpacking ----------
    private class Bits(val b: ByteArray, var pos: Long, val limit: Long) {
        fun read(n: Int): Long {
            if (n == 0) return 0
            if (pos + n > limit) throw Malformed("bit read past the section end")
            var v = 0L; var left = n
            while (left > 0) {
                val byte = b[(pos ushr 3).toInt()].toInt() and 0xFF
                val bitInByte = (pos and 7).toInt(); val take = minOf(left, 8 - bitInByte)
                val chunk = (byte ushr (8 - bitInByte - take)) and ((1 shl take) - 1)
                v = (v shl take) or chunk.toLong(); left -= take; pos += take
            }
            return v
        }
        fun align() { pos = (pos + 7) and 7L.inv() }
    }

    private fun unpack(b: ByteArray, start: Int, end: Int, d: Drs, npts: Int, bitmap: ByteArray?, bmOff: Int): FloatArray {
        val bin = 2.0.pow(d.e); val dec = 10.0.pow(-d.d); val r = d.r.toDouble()
        val packed: FloatArray = when (d.template) {
            0 -> { val bits = Bits(b, start * 8L, end * 8L)
                FloatArray(d.nValues) { (if (d.nbits == 0) r * dec else (r + bits.read(d.nbits) * bin) * dec).toFloat() } }
            else -> complex(b, start, end, d, r, bin, dec)
        }
        if (bitmap == null) {
            if (packed.size != npts) throw Malformed("${packed.size} values for $npts points")
            return packed
        }
        val out = FloatArray(npts); var k = 0
        for (i in 0 until npts) {
            val on = (bitmap[bmOff + (i ushr 3)].toInt() ushr (7 - (i and 7))) and 1 == 1
            out[i] = if (on) { if (k >= packed.size) throw Malformed("bitmap has more points than values"); packed[k++] } else Float.NaN
        }
        if (k != packed.size) throw Malformed("bitmap has $k points for ${packed.size} values")
        return out
    }

    /** Templates 5.2 / 5.3 (WMO GRIB2 complex packing; same algorithm as NCEP g2clib comunpack). */
    private fun complex(b: ByteArray, start: Int, end: Int, d: Drs, r: Double, bin: Double, dec: Double): FloatArray {
        val n = d.nValues; val ng = d.ng
        val bits = Bits(b, start * 8L, end * 8L)
        var ival1 = 0L; var ival2 = 0L; var minsd = 0L
        if (d.template == 3 && d.sdOrder > 0) {
            if (d.sdOrder > 2) throw Unsupported("spatial differencing order ${d.sdOrder}")
            val nb = d.sdBytes * 8
            fun signed(): Long { val v = bits.read(nb); val sign = 1L shl (nb - 1); return if (v and sign != 0L) -(v and (sign - 1)) else v }
            ival1 = signed(); if (d.sdOrder == 2) ival2 = signed(); minsd = signed()
        }
        val refs = LongArray(ng) { bits.read(d.nbits) }; bits.align()
        val widths = IntArray(ng) { (bits.read(d.bitsWidth) + d.refWidth).toInt() }; bits.align()
        val lens = LongArray(ng) { d.refLen + bits.read(d.bitsLen) * d.lenInc }; bits.align()
        if (ng > 0) lens[ng - 1] = d.lastLen
        if (lens.sum() != n.toLong()) throw Malformed("group lengths sum to ${lens.sum()}, expected $n")
        val raw = LongArray(n); val miss = ByteArray(n)   // 0 = value, 1 = primary missing, 2 = secondary missing
        var k = 0
        for (g in 0 until ng) {
            val w = widths[g]; val ln = lens[g].toInt(); val ref = refs[g]
            if (w == 0) {
                val m = when { d.missMgmt >= 1 && d.nbits > 0 && ref == (1L shl d.nbits) - 1 -> 1
                    d.missMgmt == 2 && d.nbits > 0 && ref == (1L shl d.nbits) - 2 -> 2; else -> 0 }
                for (x in 0 until ln) { raw[k] = ref; miss[k] = m.toByte(); k++ }
            } else {
                val all1 = (1L shl w) - 1
                for (x in 0 until ln) { val v = bits.read(w)
                    when { d.missMgmt >= 1 && v == all1 -> miss[k] = 1
                        d.missMgmt == 2 && v == all1 - 1 -> miss[k] = 2
                        else -> raw[k] = v + ref }
                    k++ }
            }
        }
        if (d.template == 3 && d.sdOrder > 0) {
            // undo spatial differencing over the non-missing values only (g2clib)
            var seen = 0; var p1 = 0L; var p2 = 0L
            for (i in 0 until n) {
                if (miss[i] != 0.toByte()) continue
                val v = when {
                    seen == 0 -> ival1
                    seen == 1 && d.sdOrder == 2 -> ival2
                    d.sdOrder == 1 -> raw[i] + minsd + p1
                    else -> raw[i] + minsd + 2 * p1 - p2
                }
                raw[i] = v; p2 = p1; p1 = v; seen++
            }
        }
        return FloatArray(n) { i -> if (miss[i].toInt() == 0) ((r + raw[i] * bin) * dec).toFloat() else Float.NaN }
    }

    // ---------- helpers ----------
    /** Unsigned big-endian integer of [n] bytes. */
    fun u(b: ByteArray, p: Int, n: Int): Long { var v = 0L; for (i in 0 until n) v = (v shl 8) or (b[p + i].toLong() and 0xFF); return v }
    /** GRIB2 signed integer: sign-and-magnitude (top bit = sign), not two's complement. */
    fun s(b: ByteArray, p: Int, n: Int): Long { val v = u(b, p, n); val sign = 1L shl (8 * n - 1); return if (v and sign != 0L) -(v and (sign - 1)) else v }
    /** Forecast time in hours from the code-table-4.4 unit. */
    private fun toHours(unit: Int, v: Long): Int = when (unit) {
        0 -> (v / 60).toInt(); 1 -> v.toInt(); 2 -> (v * 24).toInt(); 10 -> (v * 3).toInt(); 11 -> (v * 6).toInt(); 12 -> (v * 12).toInt(); 13 -> (v / 3600).toInt()
        else -> throw Unsupported("time unit $unit") }
}
