package com.william.radar.nativeapp

import android.os.Looper
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.GZIPInputStream
import kotlin.math.cos
import kotlin.math.roundToInt

/** 0.7.6 / 0.7.6-r2: version 37 / 0.7.7 (0.7.6-r2), dual-pol 3x5 smoothed tiered CC non-weather filter + isotropic 3.0 km >=40 dBZ
 *  strong-echo dilation + floor-aware despeckle + per-Cut merged mask cache, REAL-DATA Moore 2013 & El Reno 2013 &
 *  KTLX 2026-11-01 verification, detail+archive pixel checks on toggle, softOn & folded dealias color-hash snapshots,
 *  readout filter reason + Locale.US, and compact header time formatting. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class V076Test {
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private val now = java.time.Instant.parse("2026-11-23T14:00:00Z").toEpochMilli()

    @Test fun versionIs076r2() {
        assertTrue("versionCode ${BuildConfig.VERSION_CODE} >= 37", BuildConfig.VERSION_CODE >= 37)
        assertTrue(BuildConfig.VERSION_NAME, Ver.atLeast(BuildConfig.VERSION_NAME, "0.7.7"))
    }

    private fun refRaw(dbz: Float): Int = (66f + 2f * dbz).roundToInt().coerceIn(2, 255)
    private fun rhoRaw(cc: Float): Int = (cc * 300f - 60f).roundToInt().coerceIn(2, 255)
    private fun velRaw(ms: Float): Int = (129f + 2f * ms).roundToInt().coerceIn(2, 255)

    private fun synthCutWithCc(includeRho: Boolean = true, partialRho: Boolean = false): Cut {
        val c = Cut(1)
        c.addEl(0.5f)
        val radials = 360
        val gates = 120
        for (r in 0 until radials) {
            val refBytes = ByteArray(gates)
            val rhoBytes = if (includeRho && (!partialRho || r % 2 == 0)) ByteArray(gates) else null
            for (g in 0 until gates) {
                when {
                    // Gates 15..29: 20 dBZ biological clutter (CC = 0.72) -> MUST be masked when nonWeather=true
                    g in 15 until 30 && r in 20..50 -> {
                        refBytes[g] = refRaw(20f).toByte()
                        rhoBytes?.set(g, rhoRaw(0.72f).toByte())
                    }
                    // Gates 35..49: 18 dBZ light real precipitation (CC = 0.96) -> MUST be kept
                    g in 35 until 50 && r in 100..130 -> {
                        refBytes[g] = refRaw(18f).toByte()
                        rhoBytes?.set(g, rhoRaw(0.96f).toByte())
                    }
                    // Gates 55..69: 46 dBZ heavy hail / tornadic debris (CC = 0.72) -> MUST be kept (>= 40 dBZ shield)
                    g in 55 until 70 && r in 200..220 -> {
                        refBytes[g] = refRaw(46f).toByte()
                        rhoBytes?.set(g, rhoRaw(0.72f).toByte())
                    }
                    // Isolated 1-gate speckle at r=300, g=80 (18 dBZ, CC=0.95) -> MUST be despeckled
                    r == 300 && g == 80 -> {
                        refBytes[g] = refRaw(18f).toByte()
                        rhoBytes?.set(g, rhoRaw(0.95f).toByte())
                    }
                }
            }
            val refMo = Moment(gates, 2125, 250, 2f, 66f, refBytes, null)
            val rhoMo = rhoBytes?.let { Moment(gates, 2125, 250, 300f, -60f, it, null) }
            val moms = arrayOfNulls<Moment>(5)
            moms[L2.REF] = refMo
            moms[L2.RHO] = rhoMo
            c.radials += Radial(r.toFloat(), 1, now, 1, 25f, moms)
        }
        c.momentNames += "REF"
        if (includeRho) c.momentNames += "RHO"
        c.complete = true
        return c
    }

    @Test fun nonWeatherMaskHidesLowCcKeepsPrecipAndHighZAndDespeckles() {
        val c = synthCutWithCc(includeRho = true)
        val mk = L2.nonWeatherMask(c, L2.REF)
        assertFalse("mask is non-empty", mk.isEmpty)
        assertEquals("non-REF moments never masked", SpikeMask.NONE, L2.nonWeatherMask(c, L2.VEL))

        // Low-CC clutter (20 dBZ, CC 0.72) masked
        for (r in 20..50) for (g in 15 until 30) assertTrue("clutter r=$r g=$g masked", mk.masked(r, g))
        // Light real rain (18 dBZ, CC 0.96) kept
        for (r in 100..130) for (g in 35 until 50) assertFalse("precip r=$r g=$g kept", mk.masked(r, g))
        // High-dBZ hail/TDS (46 dBZ, CC 0.72) kept
        for (r in 200..220) for (g in 55 until 70) assertFalse("high-Z r=$r g=$g kept", mk.masked(r, g))
        // Isolated 1-gate speckle (18 dBZ, CC 0.95, 0 neighbors) despeckled
        assertTrue("isolated 1-gate speckle despeckled", mk.masked(300, 80))

        // Render via Classic, Smooth, Soft: nonWeather=true paints strictly fewer pixels than nonWeather=false
        val lat0 = 35.333; val lon0 = -97.278
        val km = 30.0; val kmLon = L2.KM_LAT * cos(Math.toRadians(lat0))
        val tile = L2.Tile(lat0 + km / L2.KM_LAT, lat0 - km / L2.KM_LAT, lon0 - km / kmLon, lon0 + km / kmLon, 256, 256)
        val refMo = c.radials[0].moms[L2.REF]!!
        val lut = L2.lut(L2.REF, refMo, L2.floorFor(L2.REF, false))
        val ai = L2.azIndex(c)

        L2.render(tile, c, L2.REF, lat0, lon0, lut, ai, filter = false, nonWeather = false)
        val pxOff = tile.px.count { (it ushr 24) != 0 }
        L2.render(tile, c, L2.REF, lat0, lon0, lut, ai, filter = false, nonWeather = true)
        val pxOn = tile.px.count { (it ushr 24) != 0 }
        assertTrue("Classic: nonWeather=true ($pxOn) hides clutter compared to false ($pxOff)", pxOn in 1 until pxOff)

        val ring = Smooth.Ring(c)
        Smooth.render(tile, c, L2.REF, lat0, lon0, lut, ai, filter = false, ring = ring, soft = false, nonWeather = false)
        val smOff = tile.px.count { (it ushr 24) != 0 }
        Smooth.render(tile, c, L2.REF, lat0, lon0, lut, ai, filter = false, ring = ring, soft = false, nonWeather = true)
        val smOn = tile.px.count { (it ushr 24) != 0 }
        assertTrue("Smooth: nonWeather=true ($smOn) hides clutter compared to false ($smOff)", smOn in 1 until smOff)

        Smooth.render(tile, c, L2.REF, lat0, lon0, lut, ai, filter = false, ring = ring, soft = true, nonWeather = false)
        val sfOff = tile.px.count { (it ushr 24) != 0 }
        Smooth.render(tile, c, L2.REF, lat0, lon0, lut, ai, filter = false, ring = ring, soft = true, nonWeather = true)
        val sfOn = tile.px.count { (it ushr 24) != 0 }
        assertTrue("Soft: nonWeather=true ($sfOn) hides clutter compared to false ($sfOff)", sfOn in 1 until sfOff)

        // Tap readout (sampleGate) flags masked clutter gate as maskKind=2 (non-weather) while keeping raw dBZ
        val rClutter = (2125 + 22 * 250) / 1000.0
        val azClutter = 35.0
        val pClutter = run {
            val dLat = (rClutter / L2.KM_LAT) * cos(Math.toRadians(azClutter))
            val dLon = (rClutter / kmLon) * kotlin.math.sin(Math.toRadians(azClutter))
            (lat0 + dLat) to (lon0 + dLon)
        }
        val sClutter = L2.sampleGate(c, L2.REF, lat0, lon0, pClutter.first, pClutter.second, ai, filter = false, nonWeather = true)!!
        assertTrue("tapped clutter gate reports masked=true", sClutter.masked)
        assertEquals("tapped clutter gate identifies non-weather filter", 2, sClutter.maskKind)
        assertEquals(20f, sClutter.value!!, 0.5f)
        val roTxt = RadarVm.readoutText(L2.REF, sClutter, rClutter, "KTLX", now)
        assertTrue("readout names non-weather filter ($roTxt)", roTxt.contains("(filtered: non-weather)"))
    }

    @Test fun ccFilterEdgesStrongEchoDilationFloorDespeckleAndMaskCaching() {
        val c = Cut(1); c.addEl(0.5f)
        val radials = 360; val gates = 160
        for (r in 0 until radials) {
            val refB = ByteArray(gates)
            val rhoB = ByteArray(gates)
            fun setPatch(gRange: IntRange, rRange: IntRange, dbz: Float, cc: Float) {
                if (r in rRange) for (g in gRange) { refB[g] = refRaw(dbz).toByte(); rhoB[g] = rhoRaw(cc).toByte() }
            }
            // 1. Tiered CC edge <20 dBZ (threshold 0.88): 18 dBZ at 0.87 masked vs 0.89 kept
            setPatch(10..18, 10..16, 18f, 0.87f)
            setPatch(10..18, 25..31, 18f, 0.89f)
            // 2. Tiered CC edge 20..30 dBZ (threshold 0.80): 25 dBZ at 0.79 masked vs 0.81 kept
            setPatch(10..18, 40..46, 25f, 0.79f)
            setPatch(10..18, 55..61, 25f, 0.81f)
            // 3. Upper dBZ cap (30 dBZ): 29.5 dBZ at 0.72 masked vs 30.5 dBZ at 0.72 kept
            setPatch(10..18, 70..76, 29.5f, 0.72f)
            setPatch(10..18, 85..91, 30.5f, 0.72f)
            // 4. Strong-echo dilation: 45 dBZ core at r=110, g=50..54 shields 22 dBZ CC=0.72 gate 6 gates (1.5 km) & 2 radials away
            setPatch(50..54, 108..112, 45f, 0.95f)
            setPatch(58..62, 109..111, 22f, 0.72f)
            //    while 22 dBZ CC=0.72 gate far away (r=140, g=58..62) is NOT shielded -> masked
            setPatch(58..62, 138..142, 22f, 0.72f)
            // 5. 3x5 CC smoothing preserves a single noisy CC=0.70 gate inside 0.96 weather patch
            setPatch(30..38, 160..166, 22f, 0.96f)
            if (r == 163) rhoB[34] = rhoRaw(0.70f).toByte()
            // 6. Despeckle dBZ ceiling edge: lone 29.5 dBZ gate despeckled, lone 30.5 dBZ gate kept
            if (r == 200) { refB[90] = refRaw(29.5f).toByte(); rhoB[90] = rhoRaw(0.95f).toByte() }
            if (r == 210) { refB[90] = refRaw(30.5f).toByte(); rhoB[90] = rhoRaw(0.95f).toByte() }
            // 7. Floor-aware despeckle: 16 dBZ gate at r=250,g=100 next to 8 dBZ gate at g=101
            if (r == 250) {
                refB[100] = refRaw(16f).toByte(); rhoB[100] = rhoRaw(0.95f).toByte()
                refB[101] = refRaw(8f).toByte(); rhoB[101] = rhoRaw(0.95f).toByte()
            }
            // 8. Interference spike on r=300 (long thin spoke >= 30 dBZ so spikeMask catches it)
            if (r == 300) for (g in 20 until 140) { refB[g] = refRaw(35f).toByte(); rhoB[g] = rhoRaw(0.95f).toByte() }

            val moms = arrayOfNulls<Moment>(5)
            moms[L2.REF] = Moment(gates, 2125, 250, 2f, 66f, refB, null)
            moms[L2.RHO] = Moment(gates, 2125, 250, 300f, -60f, rhoB, null)
            c.radials += Radial(r.toFloat(), 1, now, 1, 25f, moms)
        }
        c.momentNames += listOf("REF", "RHO"); c.complete = true

        val mkDef = L2.nonWeatherMask(c, L2.REF, clearAir = false)
        val mkCa = L2.nonWeatherMask(c, L2.REF, clearAir = true)

        assertTrue("18 dBZ @ 0.87 masked", mkDef.masked(13, 14))
        assertFalse("18 dBZ @ 0.89 kept", mkDef.masked(28, 14))
        assertTrue("25 dBZ @ 0.79 masked", mkDef.masked(43, 14))
        assertFalse("25 dBZ @ 0.81 kept", mkDef.masked(58, 14))
        assertTrue("29.5 dBZ @ 0.72 masked", mkDef.masked(73, 14))
        assertFalse("30.5 dBZ @ 0.72 kept", mkDef.masked(88, 14))
        assertFalse("22 dBZ CC=0.72 within 3.0 km of >=40 dBZ core shielded", mkDef.masked(110, 60))
        assertTrue("22 dBZ CC=0.72 far from >=40 dBZ core masked", mkDef.masked(140, 60))
        assertFalse("single noisy CC=0.70 gate smoothed by 3x5 weather patch", mkDef.masked(163, 34))
        assertTrue("isolated 29.5 dBZ gate despeckled", mkDef.masked(200, 90))
        assertFalse("isolated 30.5 dBZ gate kept", mkDef.masked(210, 90))

        // Floor-aware despeckle
        assertTrue("16 dBZ next to hidden 8 dBZ despeckled when clearAir=false (15 dBZ floor)", mkDef.masked(250, 100))
        assertFalse("16 dBZ next to visible 8 dBZ kept when clearAir=true (5 dBZ floor)", mkCa.masked(250, 100))

        // Per-Cut merged mask cached across repeated calls (Claude #14 / Gemini)
        val eff1 = L2.effectiveMask(c, L2.REF, filter = true, nonWeather = true, clearAir = false)!!
        val eff2 = L2.effectiveMask(c, L2.REF, filter = true, nonWeather = true, clearAir = false)!!
        assertSame("effectiveMask memoized per Cut", eff1, eff2)

        // Readout names interference vs non-weather filter and respects Locale.US
        val prevLoc = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.FRANCE)
            val txtSp = RadarVm.readoutText(L2.REF, L2.GateSample(refRaw(35f), 35f, true, 1), 10.0, "KTLX", now)
            val txtNw = RadarVm.readoutText(L2.REF, L2.GateSample(refRaw(20f), 20f, true, 2), 10.0, "KTLX", now)
            assertTrue(txtSp, txtSp.contains("35.0 dBZ (filtered: interference)"))
            assertTrue(txtNw, txtNw.contains("20.0 dBZ (filtered: non-weather)"))
        } finally { java.util.Locale.setDefault(prevLoc) }
    }

    private fun parseRealGz(f: File): Volume {
        val p = L2.Parser(L2Live.keepFor(0.5f))
        p.feed(GZIPInputStream(f.inputStream()).readBytes())
        return p.vol
    }

    private data class NearStats(val total: Int, val masked: Int, val strong: Int, val rhoPresent: Boolean)

    private fun checkNearPoint(v: Volume, c: Cut, ptLat: Double, ptLon: Double, radiusKm: Double): NearStats {
        val mk = L2.nonWeatherMask(c, L2.REF, clearAir = false)
        var total = 0; var masked = 0; var strong = 0; var rhoSeen = false
        for (ri in c.radials.indices) {
            val r = c.radials[ri]
            if (r.moms[L2.RHO] != null) rhoSeen = true
            val ref = r.moms[L2.REF] ?: continue
            for (gi in 0 until ref.ng) {
                val raw = ref.raw(gi); if (raw < 2) continue
                val dbz = ref.value(raw); if (dbz < 15f) continue
                val groundKm = L2.Geo.ground(ref.first + gi * ref.gs.toDouble(), c.el.toDouble()) / 1000.0
                val (gLat, gLon) = L2.Geo.forward(v.lat, v.lon, r.az.toDouble(), groundKm * 1000.0)
                val d = Logic.distKm(ptLat, ptLon, gLat, gLon)
                if (d <= radiusKm) {
                    total++
                    if (dbz >= 40f) strong++
                    if (mk.masked(ri, gi)) masked++
                }
            }
        }
        return NearStats(total, masked, strong, rhoSeen)
    }

    @Test fun moore2013TornadoDebrisPreservedByNonWeatherFilter() {
        val f = File("${Fix.L2}/moore/KTLX20130520_201643_V06.gz")
        Fix.require("Moore 2013-05-20 20:16 volume missing", f.exists())
        val v = parseRealGz(f)
        val c = L2.pickCut(v, 0.5f, L2.REF)!!
        // Moore EF5 hook / TDS center at 20:16 UTC (Plaza Towers / Moore, OK: 35.335, -97.485)
        val st = checkNearPoint(v, c, 35.335, -97.485, 3.0)
        println("REAL-DATA Moore 2013-05-20 20:16 UTC (within 3 km of 35.335,-97.485): total=${st.total}, strong>=40=${st.strong}, masked=${st.masked}, rho=${st.rhoPresent}")
        assertTrue("Moore volume carries RHO", st.rhoPresent)
        assertTrue("Moore TDS core has visible gates (${st.total})", st.total >= 50)
        assertTrue("near-zero masked gates within 3 km of Moore debris point (${st.masked} / ${st.total})", st.masked <= 5)
    }

    @Test fun elReno2013TornadoDebrisPreservedByNonWeatherFilter() {
        val f = File("${Fix.L2}/elreno/KTLX20130531_231911_V06.gz")
        val ov = File("${Fix.L2}/elreno/overlay.txt")
        Fix.require("El Reno 2013-05-31 23:19 volume or overlay missing", f.exists() && ov.exists())
        val tLine = ov.readLines().first { it.startsWith("T\t6:19\t") }
        val (ptLat, ptLon) = tLine.split('\t')[2].split(',').map { it.trim().toDouble() }
        val v = parseRealGz(f)
        val c = L2.pickCut(v, 0.5f, L2.REF)!!
        val st = checkNearPoint(v, c, ptLat, ptLon, 3.0)
        println("REAL-DATA El Reno 2013-05-31 23:19 UTC (within 3 km of $ptLat,$ptLon): total=${st.total}, strong>=40=${st.strong}, masked=${st.masked}, rho=${st.rhoPresent}")
        assertTrue("El Reno volume carries RHO", st.rhoPresent)
        assertTrue("El Reno TDS core has visible gates (${st.total})", st.total >= 50)
        assertEquals("0 masked gates within 3 km of El Reno debris point", 0, st.masked)
    }

    @Test fun vendoredKtlx1101AndCoolSeason2023Preserved() {
        // 1. Vendored KTLX20261101_193422 (clear-air volume: keeps >=30 dBZ untouched while clearing low-CC birds/clutter)
        val f = Fix.file(Fix.KTLX_1101)
        val p = L2.Parser(L2Live.keepFor(0.5f)); p.feed(f.readBytes())
        val v = p.vol; val c = L2.pickCut(v, 0.5f, L2.REF)!!
        val mk = L2.nonWeatherMask(c, L2.REF, clearAir = false)
        var highZMasked = 0; var clutterTotal = 0; var clutterMasked = 0
        for (ri in c.radials.indices) {
            val ref = c.radials[ri].moms[L2.REF] ?: continue
            val rho = c.radials[ri].moms[L2.RHO] ?: continue
            val same = ref.first == rho.first && ref.gs == rho.gs
            for (gi in 0 until ref.ng) {
                val raw = ref.raw(gi); if (raw < 2) continue
                val dbz = ref.value(raw); if (dbz < 15f) continue
                if (dbz >= 30f && mk.masked(ri, gi)) highZMasked++
                val rg = if (same) gi else ((ref.first + gi.toLong() * ref.gs - rho.first).toFloat() / rho.gs).roundToInt()
                if (rg !in 0 until rho.ng) continue
                val rr = rho.raw(rg); if (rr < 2) continue
                val cc = rho.value(rr)
                if (dbz < 25f && cc < 0.75f) { clutterTotal++; if (mk.masked(ri, gi)) clutterMasked++ }
            }
        }
        println("REAL-DATA KTLX20261101_193422 (clear-air): <25 dBZ CC<0.75 total=$clutterTotal masked=$clutterMasked, >=30 dBZ masked=$highZMasked")
        assertEquals(">=30 dBZ gates never CC-masked", 0, highZMasked)
        assertTrue("clear-air clutter suppressed ($clutterMasked / $clutterTotal)", clutterTotal > 100 && clutterMasked > clutterTotal * 8 / 10)

        // 2. Cool-season Feb 2023 storm (KTLX20230227_035534_V06): stratiform/bright-band precip (20-35 dBZ, CC>=0.85) preserved
        val l3c = File("${Fix.L2}/l3cases/KTLX20230227_035534_V06")
        if (l3c.exists()) {
            val p2 = L2.Parser(L2Live.keepFor(0.5f)); p2.feed(l3c.readBytes())
            val v2 = p2.vol; val c2 = L2.pickCut(v2, 0.5f, L2.REF)!!
            val mk2 = L2.nonWeatherMask(c2, L2.REF, clearAir = false)
            var pt = 0; var pm = 0; var hm = 0
            for (ri in c2.radials.indices) {
                val ref = c2.radials[ri].moms[L2.REF] ?: continue
                val rho = c2.radials[ri].moms[L2.RHO] ?: continue
                val same = ref.first == rho.first && ref.gs == rho.gs
                for (gi in 0 until ref.ng) {
                    val raw = ref.raw(gi); if (raw < 2) continue
                    val dbz = ref.value(raw); if (dbz < 15f) continue
                    val rg = if (same) gi else ((ref.first + gi.toLong() * ref.gs - rho.first).toFloat() / rho.gs).roundToInt()
                    if (rg !in 0 until rho.ng) continue
                    val rr = rho.raw(rg); if (rr < 2) continue
                    val cc = rho.value(rr)
                    if (dbz >= 30f && mk2.masked(ri, gi)) hm++
                    if (dbz in 20f..35f && cc >= 0.85f) { pt++; if (mk2.masked(ri, gi)) pm++ }
                }
            }
            println("REAL-DATA KTLX20230227_035534 (cool-season): 20-35 dBZ CC>=0.85 total=$pt masked=$pm, >=30 dBZ masked=$hm")
            assertEquals("cool-season >=30 dBZ never masked", 0, hm)
            assertTrue("cool-season 20-35 dBZ CC>=0.85 >=99% kept ($pm / $pt masked)", pt > 10_000 && pm * 100 <= pt)
        }
    }

    @Test fun missingCcFallsBackUnfilteredNoCrash() {
        val noRho = synthCutWithCc(includeRho = false)
        assertTrue("missing RHO gives empty mask", L2.nonWeatherMask(noRho, L2.REF).isEmpty)
        val partial = synthCutWithCc(includeRho = true, partialRho = true)
        val mk = L2.nonWeatherMask(partial, L2.REF)
        assertTrue("radial 20 (has RHO) masked", mk.masked(20, 20))
        assertFalse("radial 21 (missing RHO) kept unfiltered", mk.masked(21, 20))
    }

    private fun ccFeed(count: Int): V036Test.FakeBuckets {
        val icao = "KTLX"; val step = 270_000L
        val fb = V036Test.FakeBuckets(icao)
        val fmt = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss").withZone(java.time.ZoneOffset.UTC)
        val newestStart = now - 6 * 60_000L
        for (i in 0 until count) {
            val st = newestStart - i * step
            val recs = Synth.records(icao, Synth.nexradCuts(st), radials = 360, gates = 120,
                raw = { _, _, g -> if (g in 20 until 50) refRaw(22f) else if (g in 60 until 90) refRaw(24f) else 0 },
                vel = { c -> if (c.elNum == 1) { r: Int, g: Int -> (129 + (r % 90) - 45 + g % 5).coerceIn(2, 255) } else null },
                rho = { c -> if (c.elNum == 1) { _: Int, g: Int -> if (g in 20 until 50) rhoRaw(0.70f) else rhoRaw(0.97f) } else null })
            if (i == 0) { val ch = Synth.chunks(icao, st, recs); fb.vols[500] = fmt.format(java.time.Instant.ofEpochMilli(st)) to ch; fb.avail[500] = ch.size }
            else fb.archive[fb.archiveKey(fmt.format(java.time.Instant.ofEpochMilli(st)))] = Synth.file(icao, st, recs)
        }
        return fb
    }

    private fun opaque(f: RadarVm.L2Frame): Int { val l = f.lite!!; return l.decodeInto(IntArray(l.w * l.h)).count { (it ushr 24) != 0 } }
    private fun idleUntil(timeoutMs: Long, done: () -> Boolean): Boolean = TestIdle.until(timeoutMs, sleepMs = 20, tick = { idle() }, done = done)

    @Test fun togglingHideNonWeatherRerendersDetailAndArchiveFramesAndPixels() {
        val fb = ccFeed(16)
        val vm = RadarVm().also { it.heapMax = 268_000_000L
            it.liveFactory = { ic, tilt, log -> L2Live(ic, tilt, fb.fetch, fb.text, fb.range, clock = { now }, log = log) } }
        val detPxOn = ArrayList<Int>(); val detPxOff = ArrayList<Int>()
        var phase = 0
        vm.drawnHook = { _, kind, px ->
            if (kind == "half" || kind == "full") { if (phase == 0) detPxOn += px else detPxOff += px }
        }
        try {
            // Default ON -> /nw=1
            vm.configureL2(true, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 14, true, null, hideNonWeather = true)
            assertTrue("14-frame loop loaded", idleUntil(120_000) { vm.l2Frames.size >= 14 && vm.l2Loading == null })
            val liteOn = vm.l2Frames.filter { it.isLite }
            val detOn = vm.l2Frames.filter { !it.isLite }
            assertTrue(liteOn.isNotEmpty() && detOn.isNotEmpty() && detPxOn.isNotEmpty())
            val pxOn = liteOn.associate { it.scan to opaque(it) }

            // Toggle OFF -> redraws detail AND archive frames with MORE pixels (checked BEFORE sig so R11 catches stale pixels!)
            phase = 1
            vm.configureL2(true, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 14, true, null, hideNonWeather = false)
            assertTrue("toggled off settled", idleUntil(120_000) {
                vm.l2Loading == null && vm.l2Frames.size >= 14 && vm.l2Frames.all { !it.nonWeather }
            })
            assertTrue("detail frames redrawn on toggle (${detPxOff.size})", detPxOff.isNotEmpty())
            assertTrue("detail pixels increased on nw=false (${detPxOff.max()} > ${detPxOn.max()})", detPxOff.max() > detPxOn.max())
            val liteOff = vm.l2Frames.filter { it.isLite }
            val pxOff = liteOff.associate { it.scan to opaque(it) }
            val common = pxOn.keys.intersect(pxOff.keys)
            assertTrue(common.isNotEmpty())
            for (s in common) assertTrue("archive $s: nw=0 paints clutter (${pxOff[s]}) hidden by nw=1 (${pxOn[s]})", pxOff[s]!! > pxOn[s]!!)
            assertTrue("archive at /nw=0", liteOff.all { it.sig.contains("/nw=0") })
            assertTrue("detail at /nw=0", vm.l2Frames.filter { !it.isLite }.all { it.sig.contains("/nw=0") })

            // VEL ignores hideNonWeather (no /nw= in sig, no restarts)
            vm.configureL2(true, "KTLX", 35.333, -97.278, L2.VEL, 0.5f, 7, true, null, hideNonWeather = false)
            assertTrue(idleUntil(120_000) { vm.l2Loading == null && vm.l2Frames.size >= 2 && vm.l2Frames.all { it.prod == L2.VEL } })
            assertTrue(vm.l2Frames.none { it.sig.contains("/nw=") })
            val restarts = vm.restarts
            vm.configureL2(true, "KTLX", 35.333, -97.278, L2.VEL, 0.5f, 7, true, null, hideNonWeather = true)
            assertEquals("VEL toggle causes zero restarts", restarts, vm.restarts)
        } finally {
            vm.drawnHook = null
            vm.configureL2(false, "KTLX", 35.333, -97.278, L2.VEL, 0.5f, 7, true, null); idle()
        }
    }

    @Test fun midPassNonWeatherSnapshotAlwaysMatchesLabelAndPixels() {
        val fb = ccFeed(16)
        val vm = RadarVm().also { it.heapMax = 268_000_000L
            it.liveFactory = { ic, tilt, log -> L2Live(ic, tilt, fb.fetch, fb.text, fb.range, clock = { now }, log = log) } }
        val draws = java.util.Collections.synchronizedList(ArrayList<Triple<String, String, Int>>())
        val seen = java.util.concurrent.atomic.AtomicInteger()
        vm.drawnHook = { sig, kind, opaque -> draws += Triple(sig, kind, opaque) }
        vm.beforeDraw = { kind -> if (kind == "lite" && seen.incrementAndGet() == 2) vm.nonWeather = false }
        try {
            vm.configureL2(true, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 14, true, null, hideNonWeather = true)
            fun has(kind: String, nw: Int) = synchronized(draws) { draws.any { it.second == kind && it.first.contains("/nw=$nw") } }
            assertTrue("drawn at both /nw=1 and /nw=0", TestIdle.until(240_000, tick = { idle() }) {
                has("lite", 1) && has("lite", 0) && has("half", 0)
            })
            val all = synchronized(draws) { draws.toList() }
            val groups = all.groupBy { it.first + "|" + it.second }
            for ((k, g) in groups) assertEquals("one label, one picture: $k -> ${g.map { it.third }.distinct()}", 1, g.map { it.third }.distinct().size)
            val o1 = all.first { it.second == "lite" && it.first.contains("/nw=1") }.third
            val o0 = all.first { it.second == "lite" && it.first.contains("/nw=0") }.third
            assertTrue("nw=0 paints more pixels ($o0) than nw=1 ($o1)", o0 > o1)
        } finally {
            vm.drawnHook = null; vm.beforeDraw = null
            vm.configureL2(false, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 14, true, null); idle()
        }
    }

    @Test fun midPassSoftOnSnapshotAlwaysMatchesLabelAndColorHash() {
        val fb = ccFeed(16)
        val vm = RadarVm().also { it.heapMax = 268_000_000L
            it.liveFactory = { ic, tilt, log -> L2Live(ic, tilt, fb.fetch, fb.text, fb.range, clock = { now }, log = log) } }
        val draws = java.util.Collections.synchronizedList(ArrayList<Triple<String, String, Int>>())
        val seen = java.util.concurrent.atomic.AtomicInteger()
        vm.drawnHashHook = { sig, kind, _, hash -> if (kind == "half" || kind == "full") draws += Triple(sig, kind, hash) }
        vm.beforeDraw = { kind -> if (kind == "half" && seen.incrementAndGet() == 2) vm.softOn = true }
        try {
            vm.configureL2(true, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 14, true, null, smooth = true, softEdges = false)
            fun has(e: String) = synchronized(draws) { draws.any { it.second == "half" && it.first.contains("/e=$e/") } }
            assertTrue("detail drawn at both /e=sharp/ and /e=soft/", TestIdle.until(240_000, tick = { idle() }) {
                has("sharp") && has("soft")
            })
            val all = synchronized(draws) { draws.toList() }
            for ((k, g) in all.groupBy { it.first + "|" + it.second }) {
                assertEquals("one label, one color-hash (softOn): $k", 1, g.map { it.third }.distinct().size)
            }
            val hSharp = all.first { it.second == "half" && it.first.contains("/e=sharp/") }.third
            val hSoft = all.first { it.second == "half" && it.first.contains("/e=soft/") }.third
            assertNotEquals("soft and sharp produce distinct pixel hashes", hSharp, hSoft)
        } finally {
            vm.drawnHashHook = null; vm.beforeDraw = null
            vm.configureL2(false, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 14, true, null); idle()
        }
    }

    @Test fun headerHealthStaleOver15MinTurnsAmberAndRed() {
        assertEquals(0, Logic.headerHealth(0, now - 14 * 60_000L, now))
        assertEquals(1, Logic.headerHealth(0, now - 16 * 60_000L, now))
        assertEquals(2, Logic.headerHealth(0, now - 31 * 60_000L, now))
    }

    @Test fun sigClearAirAndNonWeatherMatchDisplayedFrame() {
        assertTrue(Logic.sigClearAir("0/0.5/true/0/null/f=true/ca=1/nw=1/e=soft/s=true"))
        assertFalse(Logic.sigClearAir("0/0.5/true/0/null/f=true/ca=0/nw=1/e=soft/s=true"))
        assertTrue(Logic.sigNonWeather("0/0.5/true/0/null/f=true/ca=0/nw=1/e=soft/s=true"))
        assertFalse(Logic.sigNonWeather("0/0.5/true/0/null/f=true/ca=0/nw=0/e=soft/s=true"))
    }

    @Test fun midPassFilterAndFoldedDealiasSnapshotsAlwaysMatchLabel() {
        val icao = "KTLX"; val step = 270_000L
        val fb = V036Test.FakeBuckets(icao)
        val fmt = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss").withZone(java.time.ZoneOffset.UTC)
        val newestStart = now - 6 * 60_000L
        for (i in 0 until 16) {
            val st = newestStart - i * step
            // Real Nyquist = 25 m/s via RAD block; g in 15..39 = +10 m/s, g in 40..150 = true +40 m/s wrapped to -10 m/s
            val recs = Synth.records(icao, Synth.nexradCuts(st), radials = 360, gates = 400,
                raw = { _, r, g -> if (r == 45 && g in 20 until 380) refRaw(35f) else if (r in 180..220 && g in 20 until 120) refRaw(28f) else 0 },
                vel = { c -> if (c.elNum == 1) { _: Int, g: Int ->
                    when {
                        g in 15 until 40 -> velRaw(20f)
                        g in 40 until 150 -> velRaw(-18f)
                        else -> 0
                    }
                } else null },
                nyqMs = 25f)
            if (i == 0) { val ch = Synth.chunks(icao, st, recs); fb.vols[500] = fmt.format(java.time.Instant.ofEpochMilli(st)) to ch; fb.avail[500] = ch.size }
            else fb.archive[fb.archiveKey(fmt.format(java.time.Instant.ofEpochMilli(st)))] = Synth.file(icao, st, recs)
        }
        val vm = RadarVm().also { it.heapMax = 268_000_000L
            it.liveFactory = { ic, tilt, log -> L2Live(ic, tilt, fb.fetch, fb.text, fb.range, clock = { now }, log = log) } }
        val draws = java.util.Collections.synchronizedList(ArrayList<Triple<String, String, Int>>())
        val hashes = java.util.Collections.synchronizedList(ArrayList<Triple<String, String, Int>>())
        val seen = java.util.concurrent.atomic.AtomicInteger()
        vm.drawnHook = { sig, kind, opaque -> draws += Triple(sig, kind, opaque) }
        vm.beforeDraw = { kind -> if (kind == "lite" && seen.incrementAndGet() == 2) vm.filterOn = false }
        try {
            vm.configureL2(true, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 14, true, null, spikeFilter = true, hideNonWeather = false)
            fun has(kind: String, f: Boolean) = synchronized(draws) { draws.any { it.second == kind && it.first.contains("/f=$f") } }
            assertTrue("drawn at both /f=true and /f=false", TestIdle.until(240_000, tick = { idle() }) {
                has("lite", true) && has("lite", false) && has("half", false)
            })
            val all = synchronized(draws) { draws.toList() }
            for ((k, g) in all.groupBy { it.first + "|" + it.second }) {
                assertEquals("one label, one picture: $k", 1, g.map { it.third }.distinct().size)
            }
            val oTrue = all.first { it.second == "lite" && it.first.contains("/f=true") }.third
            val oFalse = all.first { it.second == "lite" && it.first.contains("/f=false") }.third
            assertTrue("f=false keeps interference spike ($oFalse) masked by f=true ($oTrue)", oFalse > oTrue)
        } finally {
            vm.drawnHook = null; vm.beforeDraw = null
            vm.configureL2(false, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 14, true, null); idle()
        }

        // Folded VEL dealias mid-pass flip: compare pixel COLOR HASHES (dealias=true unfolds -10 -> +40 m/s)
        draws.clear(); hashes.clear(); seen.set(0)
        vm.drawnHashHook = { sig, kind, opaque, hash ->
            draws += Triple(sig, kind, opaque)
            hashes += Triple(sig, kind, hash)
        }
        vm.beforeDraw = { kind -> if (kind == "lite" && seen.incrementAndGet() == 2) vm.dealias = false }
        try {
            vm.configureL2(true, "KTLX", 35.333, -97.278, L2.VEL, 0.5f, 14, true, null)
            fun hasDl(dl: Boolean) = synchronized(hashes) { hashes.any { it.second == "lite" && it.first.contains("/$dl/") } }
            assertTrue("VEL drawn at both dealias=true and dealias=false", TestIdle.until(240_000, tick = { idle() }) {
                hasDl(true) && hasDl(false)
            })
            val allH = synchronized(hashes) { hashes.toList() }
            for ((k, g) in allH.groupBy { it.first + "|" + it.second }) {
                assertEquals("one label, one color hash (VEL): $k", 1, g.map { it.third }.distinct().size)
            }
            val hTrue = allH.first { it.second == "lite" && it.first.contains("/true/") }.third
            val hFalse = allH.first { it.second == "lite" && it.first.contains("/false/") }.third
            assertNotEquals("folded VEL dealias=true and dealias=false produce distinct pixel color hashes", hTrue, hFalse)
        } finally {
            vm.drawnHashHook = null; vm.beforeDraw = null
            vm.configureL2(false, "KTLX", 35.333, -97.278, L2.VEL, 0.5f, 14, true, null); idle()
        }
    }

    @Test fun elLabelLocaleSafeAndCompactTime() {
        val prev = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.FRANCE)
            assertEquals("0.5°", Logic.elLabel(0.5f, 0.5f))
            val recent = Logic.ctCompact(now - 60 * 60_000L, now)
            assertFalse("front time omits CT ($recent)", recent.contains("CT"))
            val older = Logic.ctCompact(now - 30 * 3_600_000L, now)
            assertFalse("older front time omits CT ($older)", older.contains("CT"))
            assertTrue("older front time has short day ($older)", older.matches(Regex("[A-Z][a-z]{2} \\d{1,2}:\\d{2}[ap]")))
        } finally {
            java.util.Locale.setDefault(prev)
        }
    }
}
