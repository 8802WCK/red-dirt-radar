package com.william.radar.nativeapp

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.pow

/** v0.4.5 item 3: the GRIB2 reader. Synthetic messages (written by [Enc] below, straight from the WMO template tables)
 *  cover every supported packing path incl. bitmaps and missing values; five real NOAA fields (3 HRRR, 2 GFS) are
 *  checked value-for-value against ecCodes (P0-8; reference made by tools/grib/make_reference.py). */
class V045GribTest {
    // ------------------------------------------------------------------ a tiny GRIB2 writer (test side)
    object Enc {
        class BitW { private val out = ByteArrayOutputStream(); private var cur = 0; private var n = 0
            fun put(v: Long, bits: Int) { for (i in bits - 1 downTo 0) { cur = (cur shl 1) or ((v ushr i) and 1L).toInt(); n++; if (n == 8) { out.write(cur); cur = 0; n = 0 } } }
            fun align() { if (n > 0) { cur = cur shl (8 - n); out.write(cur); cur = 0; n = 0 } }
            fun bytes(): ByteArray { align(); return out.toByteArray() } }
        fun u(v: Long, n: Int) = ByteArray(n) { ((v ushr (8 * (n - 1 - it))) and 0xFF).toByte() }
        fun s(v: Long, n: Int): ByteArray { val m = u(abs(v), n); if (v < 0) m[0] = (m[0].toInt() or 0x80).toByte(); return m }
        fun sec(num: Int, body: ByteArray) = u(5L + body.size, 4) + byteArrayOf(num.toByte()) + body
        fun bitsFor(maxV: Long): Int { var b = 0; while (maxV >= (1L shl b)) b++; return b }

        /** Lat/lon grid ni × nj from (la1, lo1) with steps di/dj (degrees), scan mode [scan]. */
        fun sec3LatLon(ni: Int, nj: Int, la1: Double, lo1: Double, di: Double, dj: Double, scan: Int, flags: Int = 0): ByteArray {
            val t = ByteArrayOutputStream()
            t.write(byteArrayOf(0)); t.write(u(ni.toLong() * nj, 4)); t.write(byteArrayOf(0, 0)); t.write(u(0, 2))   // octets 6-14
            t.write(byteArrayOf(6, 0)); t.write(u(0, 4)); t.write(byteArrayOf(0)); t.write(u(0, 4)); t.write(byteArrayOf(0)); t.write(u(0, 4))  // 15-30
            t.write(u(ni.toLong(), 4)); t.write(u(nj.toLong(), 4)); t.write(u(0, 4)); t.write(u(0, 4))          // 31-46
            t.write(s(Math.round(la1 * 1e6), 4)); t.write(s(Math.round(lo1 * 1e6), 4)); t.write(byteArrayOf(flags.toByte()))
            t.write(s(0, 4)); t.write(s(0, 4)); t.write(u(Math.round(di * 1e6), 4)); t.write(u(Math.round(dj * 1e6), 4)); t.write(byteArrayOf(scan.toByte()))
            return sec(3, t.toByteArray())
        }
        fun sec4(cat: Int, num: Int, fh: Int, unit: Int = 1, surf: Int = 103, scale: Int = 0, value: Long = 10): ByteArray {
            val t = ByteArrayOutputStream()
            t.write(u(0, 2)); t.write(u(0, 2)); t.write(byteArrayOf(cat.toByte(), num.toByte(), 2, 0, 0)); t.write(u(0, 2)); t.write(byteArrayOf(0, unit.toByte()))
            t.write(s(fh.toLong(), 4)); t.write(byteArrayOf(surf.toByte())); t.write(s(scale.toLong(), 1)); t.write(s(value, 4))
            t.write(byteArrayOf(255.toByte(), 0)); t.write(u(0, 4))
            return sec(4, t.toByteArray())
        }
        fun message(discipline: Int, s3: ByteArray, s4: ByteArray, s5: ByteArray, s6: ByteArray, s7: ByteArray, year: Int = 2026): ByteArray {
            val s1 = sec(1, u(7, 2) + u(0, 2) + byteArrayOf(2, 1, 1) + u(year.toLong(), 2) + byteArrayOf(11, 12, 18, 0, 0, 0, 1))
            val body = s1 + s3 + s4 + s5 + s6 + s7 + "7777".toByteArray()
            return "GRIB".toByteArray() + byteArrayOf(0, 0, discipline.toByte(), 2) + u(16L + body.size, 8) + body
        }
        fun noBitmap() = sec(6, byteArrayOf(255.toByte()))
        fun bitmap(on: BooleanArray): ByteArray { val w = BitW(); on.forEach { w.put(if (it) 1 else 0, 1) }; return sec(6, byteArrayOf(0) + w.bytes()) }
        fun drsHead(nv: Int, tmpl: Int, r: Float, e: Int, d: Int, nb: Int) =
            u(nv.toLong(), 4) + u(tmpl.toLong(), 2) + u(java.lang.Float.floatToIntBits(r).toLong() and 0xFFFFFFFFL, 4) + s(e.toLong(), 2) + s(d.toLong(), 2) + byteArrayOf(nb.toByte(), 0)

        /** Simple packing (5.0) of integers [x] (≥ 0). */
        fun simple(x: LongArray, r: Float, e: Int, d: Int): Pair<ByteArray, ByteArray> {
            val nb = bitsFor(x.maxOrNull() ?: 0); val w = BitW(); x.forEach { w.put(it, nb) }
            return sec(5, drsHead(x.size, 0, r, e, d, nb)) to sec(7, w.bytes())
        }
        /** Complex packing (5.2) or with spatial differencing (5.3, order 1 or 2) of integers [x]; null = missing
         *  (primary). [mgmt] 0/1/2, [groupLen] values per group. */
        fun complex(x: Array<Long?>, r: Float, e: Int, d: Int, order: Int, mgmt: Int, groupLen: Int = 5, secondary: Set<Int> = emptySet()): Pair<ByteArray, ByteArray> {
            val n = x.size; val miss = IntArray(n) { i -> when { x[i] == null && i in secondary -> 2; x[i] == null -> 1; else -> 0 } }
            require(mgmt > 0 || miss.all { it == 0 })
            val v = LongArray(n); var ival1 = 0L; var ival2 = 0L; var minsd = 0L
            val idx = (0 until n).filter { miss[it] == 0 }
            if (order == 0) idx.forEach { v[it] = x[it]!! }
            else {
                val vals = idx.map { x[it]!! }
                val dd = vals.indices.map { k -> when { k < order -> 0L; order == 1 -> vals[k] - vals[k - 1]; else -> vals[k] - 2 * vals[k - 1] + vals[k - 2] } }
                ival1 = vals.getOrElse(0) { 0 }; ival2 = vals.getOrElse(1) { 0 }
                minsd = dd.drop(order).minOrNull() ?: 0
                idx.forEachIndexed { k, i -> v[i] = if (k < order) 0 else dd[k] - minsd }
            }
            val groups = (0 until n).chunked(groupLen)
            val extra = mgmt.toLong()
            val refs = LongArray(groups.size); val widths = IntArray(groups.size)
            for ((g, ix) in groups.withIndex()) {
                val vals = ix.filter { miss[it] == 0 }.map { v[it] }
                if (vals.isEmpty()) { refs[g] = -1; widths[g] = 0; continue }
                refs[g] = vals.min(); val span = vals.max() - refs[g]
                widths[g] = if (span == 0L && ix.all { miss[it] == 0 }) 0 else bitsFor(span + extra)
            }
            val maxRef = refs.filter { it >= 0 }.maxOrNull() ?: 0
            val nbRef = bitsFor(maxRef + 2)
            for (g in refs.indices) if (refs[g] < 0) refs[g] = if (groups[g].all { miss[it] == 2 }) (1L shl nbRef) - 2 else (1L shl nbRef) - 1
            val refW = widths.min(); val bW = bitsFor((widths.max() - refW).toLong())
            val w = BitW()
            val sdBytes = 2
            if (order > 0) { fun sm(q: Long) { w.put(if (q < 0) (abs(q) or (1L shl 15)) else q, 16) }; sm(ival1); if (order == 2) sm(ival2); sm(minsd) }
            refs.forEach { w.put(it, nbRef) }; w.align()
            widths.forEach { w.put((it - refW).toLong(), bW) }; w.align()
            groups.forEach { _ -> w.put(0, 0) }; w.align()     // all groups groupLen long (0 bits), last one from the header
            for ((g, ix) in groups.withIndex()) { val wd = widths[g]; if (wd == 0) continue
                val all1 = (1L shl wd) - 1
                for (i in ix) w.put(when (miss[i]) { 0 -> v[i] - refs[g]; 1 -> all1; else -> all1 - 1 }, wd) }
            val tmpl = if (order > 0) 3 else 2
            val h = drsHead(n, tmpl, r, e, d, nbRef) + byteArrayOf(1, mgmt.toByte()) + u(0x7FC00000L, 4) + u(0x7FC00000L, 4) +
                u(groups.size.toLong(), 4) + byteArrayOf(refW.toByte(), bW.toByte()) + u(groupLen.toLong(), 4) + byteArrayOf(1) +
                u(groups.last().size.toLong(), 4) + byteArrayOf(0) + (if (tmpl == 3) byteArrayOf(order.toByte(), sdBytes.toByte()) else ByteArray(0))
            return sec(5, h) to sec(7, w.bytes())
        }
    }

    private fun yOf(x: Long, r: Float, e: Int, d: Int): Float = ((r + x * 2.0.pow(e)) / 10.0.pow(d)).toFloat()
    private fun assertValues(label: String, want: List<Float?>, got: FloatArray) {
        assertEquals("$label: count", want.size, got.size)
        for (i in want.indices) { val w = want[i]
            if (w == null) assertTrue("$label[$i] should be missing, got ${got[i]}", got[i].isNaN())
            else assertEquals("$label[$i]", w, got[i], 1e-5f) }
    }

    @Test fun simplePackingLatLonNorthToSouth() {
        val x = LongArray(12) { (it * 37L) % 23 }
        val (s5, s7) = Enc.simple(x, -50f, 0, 1)
        val msg = Enc.message(0, Enc.sec3LatLon(4, 3, 40.0, 260.0, 0.25, 0.25, 0), Enc.sec4(2, 2, 6), s5, Enc.noBitmap(), s7)
        val f = Grib2.decode(msg)
        assertValues("5.0", x.map { yOf(it, -50f, 0, 1) }, f.values)
        assertEquals(0, f.discipline); assertEquals(2, f.category); assertEquals(2, f.number); assertEquals(6, f.forecastHours)
        assertEquals(103, f.level1Type); assertEquals(10.0, f.level1, 0.0)
        assertEquals(java.time.Instant.parse("2026-11-12T18:00:00Z").toEpochMilli(), f.refTimeMs)
        assertFalse(f.gridRelativeWind)
        val g = f.grid as Grib2.LatLon
        assertArrayEquals(doubleArrayOf(40.0, -100.0), g.latLon(0, 0), 1e-9)
        assertArrayEquals("scan 0: j runs north to south", doubleArrayOf(39.5, -99.25), g.latLon(3, 2), 1e-9)
        assertArrayEquals(intArrayOf(3, 2), g.nearest(39.52, -99.27)); assertNull(g.nearest(41.0, -100.0))
        assertEquals(f.values[2 * 4 + 3], f.at(3, 2))
    }

    @Test fun simplePackingConstantFieldAndSouthToNorthScan() {
        val (s5, s7) = Enc.simple(LongArray(6), 273.15f, 0, 0)
        val f = Grib2.decode(Enc.message(0, Enc.sec3LatLon(3, 2, 30.0, 0.0, 1.0, 1.0, 0x40, flags = 0x08), Enc.sec4(0, 0, 90, unit = 0), s5, Enc.noBitmap(), s7))
        assertEquals("nbits 0 = constant field", 0, s5[19 + 0].toInt() and 0xFF)
        assertTrue(f.values.all { abs(it - 273.15f) < 1e-4 })
        assertEquals("minutes → hours", 1, f.forecastHours); assertTrue("grid-relative u/v flag", f.gridRelativeWind)
        assertArrayEquals("scan 0x40: j runs south to north", doubleArrayOf(31.0, 2.0), f.grid.latLon(2, 1), 1e-9)
    }

    @Test fun bitmapPutsNaNWhereOff() {
        val on = BooleanArray(12) { it % 3 != 1 }
        val x = LongArray(on.count { it }) { it * 5L }
        val (s5, s7) = Enc.simple(x, 0f, -1, 0)
        val f = Grib2.decode(Enc.message(0, Enc.sec3LatLon(4, 3, 0.0, 0.0, 1.0, 1.0, 0), Enc.sec4(0, 0, 0), s5, Enc.bitmap(on), s7))
        var k = 0
        assertValues("bitmap", on.map { if (it) yOf(x[k++], 0f, -1, 0) else null }, f.values)
    }

    @Test fun complexPackingEveryOrderAndMissingMode() {
        val rnd = java.util.Random(45)
        for (order in listOf(0, 1, 2)) for (mgmt in listOf(0, 1, 2)) for (n in listOf(1, 2, 3, 7, 40, 97)) {
            val x = Array<Long?>(n) { 500L + rnd.nextInt(400) - (if (it % 11 == 0) 300 else 0) }
            if (mgmt > 0) { for (i in 0 until n) if (rnd.nextInt(6) == 0) x[i] = null; if (n >= 10) for (i in 5 until 10) x[i] = null }
            val sec2 = if (mgmt == 2) (0 until n).filter { x[it] == null && it % 2 == 0 }.toSet() else emptySet()
            val (s5, s7) = Enc.complex(x, -12.5f, -2, 1, order, mgmt, secondary = sec2)
            val f = Grib2.decode(Enc.message(0, Enc.sec3LatLon(n, 1, 0.0, 0.0, 0.1, 0.1, 0), Enc.sec4(2, 3, 1), s5, Enc.noBitmap(), s7))
            assertValues("5.${if (order > 0) 3 else 2} order $order mgmt $mgmt n $n", x.map { it?.let { v -> yOf(v, -12.5f, -2, 1) } }, f.values)
        }
    }

    @Test fun complexPackingWithBitmapAndNegativeDifferences() {
        val on = BooleanArray(30) { it !in 10..14 }
        val vals = LongArray(25) { 1000L - it * it }   // falling, second differences negative
        val (s5, s7) = Enc.complex(vals.map { it as Long? }.toTypedArray(), 0f, 0, 0, 2, 0, groupLen = 4)
        val f = Grib2.decode(Enc.message(0, Enc.sec3LatLon(30, 1, 0.0, 0.0, 1.0, 1.0, 0), Enc.sec4(0, 0, 0), s5, Enc.bitmap(on), s7))
        var k = 0
        assertValues("5.3 + bitmap", on.map { if (it) vals[k++].toFloat() else null }, f.values)
    }

    @Test fun malformedAndUnsupportedFailLoudly() {
        val (s5, s7) = Enc.simple(LongArray(4) { it.toLong() }, 0f, 0, 0)
        val ok = Enc.message(0, Enc.sec3LatLon(2, 2, 0.0, 0.0, 1.0, 1.0, 0), Enc.sec4(0, 0, 0), s5, Enc.noBitmap(), s7)
        assertThrows(Grib2.Malformed::class.java) { Grib2.decode(ok.copyOf(ok.size - 10)) }
        assertThrows(Grib2.Malformed::class.java) { Grib2.decode("NOPE".toByteArray() + ok) }
        val noEnd = ok.copyOf().also { it[it.size - 1] = '6'.code.toByte() }
        assertThrows(Grib2.Malformed::class.java) { Grib2.decode(noEnd) }
        val ed1 = ok.copyOf().also { it[7] = 1 }
        assertThrows(Grib2.Unsupported::class.java) { Grib2.decode(ed1) }
        // JPEG2000 (5.40) is not supported: template number at section-5 octets 10-11
        val s5j = s5.copyOf().also { it[9] = 0; it[10] = 40 }
        assertThrows(Grib2.Unsupported::class.java) { Grib2.decode(Enc.message(0, Enc.sec3LatLon(2, 2, 0.0, 0.0, 1.0, 1.0, 0), Enc.sec4(0, 0, 0), s5j, Enc.noBitmap(), s7)) }
        // two messages back to back (one .idx span can hold several)
        val two = Grib2.decodeAll(ok + ok); assertEquals(2, two.size)
        assertEquals("GRIB2 signed ints are sign-and-magnitude", -5L, Grib2.s(byteArrayOf(0x80.toByte(), 5), 0, 2))
    }

    // ------------------------------------------------------------------ real NOAA fields vs ecCodes (P0-8)
    private val ref by lazy { JSONObject(javaClass.classLoader!!.getResource("grib2_reference.json")!!.readText()) }

    @Test fun realHrrrAndGfsFieldsMatchEcCodes() {
        val fx = ref.getJSONArray("fixtures")
        assertEquals("3 HRRR + 2 GFS fields", 5, fx.length())
        var checked = 0
        for (k in 0 until fx.length()) {
            val r = fx.getJSONObject(k); val rel = r.getString("file")
            val f = Grib2.decode(Fix.file(rel).readBytes())
            val label = rel.substringAfterLast('/')
            assertEquals("$label discipline", r.getInt("discipline"), f.discipline)
            assertEquals("$label category", r.getInt("category"), f.category); assertEquals("$label number", r.getInt("number"), f.number)
            assertEquals("$label forecast hours", r.getInt("forecastHours"), f.forecastHours)
            assertEquals("$label ni", r.getInt("ni"), f.grid.ni); assertEquals("$label nj", r.getInt("nj"), f.grid.nj)
            assertEquals("$label points", r.getInt("n"), f.values.size)
            assertEquals("$label grid template", r.getInt("gridTemplate"), if (f.grid is Grib2.Lambert) 30 else 0)
            val rt = java.time.LocalDateTime.parse(r.getString("refTime"), java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHHmm")).toInstant(java.time.ZoneOffset.UTC).toEpochMilli()
            assertEquals("$label run time", rt, f.refTimeMs)
            fun tol(v: Double) = 1e-4 + 2e-6 * abs(v)
            assertEquals("$label min", r.getDouble("min"), f.values.min().toDouble(), tol(r.getDouble("min")))
            assertEquals("$label max", r.getDouble("max"), f.values.max().toDouble(), tol(r.getDouble("max")))
            val mean = f.values.sumOf { it.toDouble() } / f.values.size
            assertEquals("$label mean", r.getDouble("mean"), mean, tol(r.getDouble("mean")))
            assertFalse("$label: no NaN (no bitmap in these fields)", f.values.any { it.isNaN() })
            val samples = r.getJSONArray("samples")
            for (s in 0 until samples.length()) { val a = samples.getJSONArray(s); val i = a.getInt(0)
                assertEquals("$label value[$i]", a.getDouble(1), f.values[i].toDouble(), tol(a.getDouble(1)))
                val ll = f.grid.latLonOf(i); val lon = ((a.getDouble(3) + 180) % 360 + 360) % 360 - 180
                assertEquals("$label lat[$i]", a.getDouble(2), ll[0], 1e-4)
                assertEquals("$label lon[$i] (mod 360)", 0.0, ((ll[1] - lon) % 360.0 + 540.0) % 360.0 - 180.0, 1e-4); checked++ }
            // Yukon, OK: nearest grid point found from lat/lon and its value
            val y = r.getJSONArray("yukon")
            val ij = f.grid.nearest(35.5067, -97.7625)!!
            assertEquals("$label Yukon grid point", y.getInt(0), ij[1] * f.grid.ni + ij[0])
            assertEquals("$label Yukon value", y.getDouble(1), f.at(ij[0], ij[1]).toDouble(), tol(y.getDouble(1)))
            if (f.grid is Grib2.Lambert) assertTrue("$label: HRRR winds are grid-relative", f.gridRelativeWind || f.category != 2)
        }
        assertTrue("sampled points checked: $checked", checked >= 5 * 35)
    }
}
