package com.william.radar.nativeapp

import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

/** v0.3.2: one test (or more) per review finding, each with the v0.3.1 behaviour reproduced first. */
class V032Test {
    // ---------------- Finding 1: alert z-order ----------------
    private fun alert(ev: String, ring: Double) = JSONObject().put("type", "Feature")
        .put("geometry", JSONObject().put("type", "Polygon").put("coordinates", JSONArray().put(JSONArray()
            .put(JSONArray().put(-97.8 - ring).put(35.4 - ring)).put(JSONArray().put(-97.6 + ring).put(35.4 - ring))
            .put(JSONArray().put(-97.6 + ring).put(35.6 + ring)).put(JSONArray().put(-97.8 - ring).put(35.4 - ring)))))
        .put("properties", JSONObject().put("event", ev).put("areaDesc", "Canadian"))

    @Test fun alertsDrawWarningsOnTop() {
        // NWS returns alerts in arbitrary order; overlapping set over Yukon
        val evs = listOf("Tornado Watch", "Special Weather Statement", "Tornado Warning", "Flood Advisory", "Severe Thunderstorm Warning",
            "Wind Advisory", "Flash Flood Warning", "Severe Thunderstorm Watch", "Flash Flood Watch", "Extreme Wind Warning", "Tornado Warning")
        val list = evs.mapIndexed { i, e -> alert(e, i * 0.01) }
        // v0.3.1 repro: features were written most-severe-first (alertRank ascending) and drawn in that order, so the
        // Tornado Warning was painted FIRST and every watch/advisory after it covered it.
        val v031 = list.sortedBy { Logic.alertRank(it.getJSONObject("properties").getString("event")) }.map { it.getJSONObject("properties").getString("event") }
        assertEquals("Tornado Warning", v031.first()); assertTrue(v031.indexOf("Tornado Watch") > v031.lastIndexOf("Tornado Warning"))
        // v0.3.2
        val fc = JSONObject(Alerts.collection(list) { null }).getJSONArray("features")
        val drawn = (0 until fc.length()).map { fc.getJSONObject(it).getJSONObject("properties") }
        val order = drawn.map { it.getString("event") }
        val zs = drawn.map { it.getInt("z") }; assertEquals(zs.sorted(), zs)         // file order agrees with the sort key
        println("v0.3.1 paint order (first = bottom): $v031"); println("v0.3.2 paint order (first = bottom): $order")
        val last = { e: String -> order.lastIndexOf(e) }
        val first = { e: String -> order.indexOf(e) }
        assertEquals(listOf("Tornado Warning", "Tornado Warning"), order.takeLast(2))
        assertTrue(first("Tornado Warning") > last("Severe Thunderstorm Warning"))
        assertTrue(first("Severe Thunderstorm Warning") > last("Flash Flood Warning"))
        assertTrue(first("Flash Flood Warning") > last("Extreme Wind Warning"))        // other warnings
        assertTrue(first("Extreme Wind Warning") > maxOf(last("Tornado Watch"), last("Severe Thunderstorm Watch"), last("Flash Flood Watch")))
        assertTrue(minOf(first("Tornado Watch"), first("Severe Thunderstorm Watch"), first("Flash Flood Watch")) > maxOf(last("Wind Advisory"), last("Flood Advisory")))
        assertTrue(minOf(first("Wind Advisory"), first("Flood Advisory")) > last("Special Weather Statement"))
        assertTrue(Logic.alertZ("Tornado Warning") > Logic.alertZ("Severe Thunderstorm Warning"))
        assertTrue(Logic.alertZ("Severe Thunderstorm Warning") > Logic.alertZ("Flash Flood Warning"))
        assertTrue(Logic.alertZ("Flash Flood Warning") > Logic.alertZ("Blizzard Warning"))
        assertTrue(Logic.alertZ("Blizzard Warning") > Logic.alertZ("Tornado Watch"))
        assertTrue(Logic.alertZ("Tornado Watch") > Logic.alertZ("Wind Advisory"))
        // the header pill keeps its most-severe-first ranking
        assertTrue(Logic.alertRank("Tornado Warning") < Logic.alertRank("Tornado Watch"))
    }

    @Test fun alertLayersSortByZ() {
        // v0.3.6: style data (MapStyle) instead of a regex over RadarMap.kt. Every alert layer sorts by "z"; warnings on top.
        assertEquals("z", MapStyle.SORT_KEY)
        assertEquals(listOf(MapStyle.STMT_FILL, MapStyle.STMT_LINE, MapStyle.WATCH_FILL, MapStyle.WATCH_LINE, MapStyle.ALERT_FILL, MapStyle.ALERT_LINE), MapStyle.ALERT_LAYERS)
        assertTrue(Logic.alertZ("Tornado Warning") > Logic.alertZ("Tornado Watch"))
    }

    // ---------------- Finding 2: loop frames uploaded once ----------------
    @Test fun loopStepsUploadNothing() {
        // 8-frame loop arrives: 8 uploads, one slot each
        val f = (1..8).map { "f$it" }
        val p1 = Logic.L2Slots.plan(emptyList(), f)
        assertEquals(8, p1.upload.size); assertEquals(f, p1.slots); assertTrue(p1.free.isEmpty())
        // stepping the loop 100 times = same frame list re-applied (v0.3.1: 9 setImage calls per step = 900 tile uploads)
        var slots = p1.slots; var uploads = 0
        repeat(100) { val p = Logic.L2Slots.plan(slots, f); uploads += p.upload.size; assertTrue(p.free.isEmpty()); slots = p.slots }
        assertEquals(0, uploads)
        // a new volume arrives: oldest frame drops off, newest appended → exactly 1 upload, into the freed slot, nothing removed
        val f2 = f.drop(1) + "f9"
        val p2 = Logic.L2Slots.plan(slots, f2)
        assertEquals(listOf(0 to 7), p2.upload); assertTrue(p2.free.isEmpty()); assertEquals("f9", p2.slots[0])
        f2.drop(0).forEach { k -> assertTrue(k in p2.slots) }
        // loop shortened 8 → 6: no uploads, 2 slots removed
        val p3 = Logic.L2Slots.plan(p2.slots, f2.takeLast(6))
        assertTrue(p3.upload.isEmpty()); assertEquals(2, p3.free.size); assertEquals(6, p3.slots.count { it != null })
        // newest partial sweep re-rendered (new key): 1 upload, reusing its slot
        val p4 = Logic.L2Slots.plan(p3.slots, f2.takeLast(6).dropLast(1) + "f9b")
        assertEquals(1, p4.upload.size); assertTrue(p4.free.isEmpty())
        // loop off → everything freed
        val p5 = Logic.L2Slots.plan(p4.slots, emptyList()); assertTrue(p5.slots.isEmpty()); assertEquals(p4.slots.count { it != null }, p5.free.size)
    }

    @Test fun mapStepsOnlyTouchOpacity() {
        // v0.3.6: was a regex over MainActivity/RadarMap. Stepping keeps the same frame list → the slot plan uploads nothing
        val keys = listOf("f1", "f2", "f3", "f4")
        val first = Logic.L2Slots.plan(emptyList(), keys); assertEquals(4, first.upload.size)
        val again = Logic.L2Slots.plan(first.slots, keys); assertTrue(again.upload.isEmpty() && again.free.isEmpty())
    }

    // ---------------- Finding 3: Bunkers right mover ----------------
    /** OUN (Norman) 2013-05-31 18Z special sounding (El Reno tornado day), IEM RAOB archive
     *  https://mesonet.agron.iastate.edu/json/raob.py?ts=201305311800&station=OUN — levels with a wind, surface 967 hPa / 362 m,
     *  heights converted to AGL, up to 12 km. */
    private val ounZ = doubleArrayOf(0.0, 247.0, 374.0, 552.0, 857.0, 1108.0, 1466.0, 2076.0, 2381.0, 2766.0, 3295.0, 3905.0, 4514.0, 5429.0, 5468.0, 5734.0, 7158.0, 7258.0, 8782.0, 9198.0, 10428.0, 11868.0)
    private val ounP = doubleArrayOf(967.0, 939.3, 925.0, 906.1, 874.4, 850.0, 814.9, 758.8, 732.2, 700.0, 656.3, 608.9, 563.9, 502.3, 500.0, 482.8, 400.0, 394.6, 318.7, 300.0, 250.0, 200.0)
    private val ounKt = doubleArrayOf(11.0, 20.0, 21.0, 19.0, 25.0, 27.0, 29.0, 29.0, 30.0, 32.0, 31.0, 31.0, 27.0, 49.0, 49.0, 49.0, 51.0, 51.0, 55.0, 54.0, 49.0, 54.0)
    private val ounDir = doubleArrayOf(180.0, 185.0, 185.0, 190.0, 205.0, 215.0, 220.0, 230.0, 245.0, 245.0, 235.0, 225.0, 230.0, 255.0, 255.0, 260.0, 250.0, 255.0, 265.0, 270.0, 250.0, 255.0)
    private val oun get() = StormMotion.Profile.fromDirSpeed(ounZ, ounP, DoubleArray(ounKt.size) { ounKt[it] * 0.514444 }, ounDir)

    /** The v0.3.1 algorithm, verbatim, fed the same sounding interpolated (linear in ln p) to its six pressure levels. */
    private fun v031(): Pair<L2.Motion, L2.Motion> {
        val pr = oun
        fun at(p: Double): Pair<Double, Double> { var i = 0; while (ounP[i + 1] > p) i++
            val f = (ln(p) - ln(ounP[i])) / (ln(ounP[i + 1]) - ln(ounP[i])); return pr.u[i] + f * (pr.u[i + 1] - pr.u[i]) to pr.v[i] + f * (pr.v[i + 1] - pr.v[i]) }
        val all = intArrayOf(925, 850, 700, 600, 500, 400).map { at(it.toDouble()) }
        val mu = all.sumOf { it.first } / all.size; val mv = all.sumOf { it.second } / all.size
        val lo = at(925.0); val hi = at(500.0).let { a -> at(400.0).let { b -> (a.first + b.first) / 2 to (a.second + b.second) / 2 } }
        val su = hi.first - lo.first; val sv = hi.second - lo.second; val sm = hypot(su, sv)
        return L2.Motion(mu + 7.5 * sv / sm, mv - 7.5 * su / sm) to L2.Motion(mu, mv)
    }

    @Test fun bunkersMatchesMetPyOnOun20130531() {
        val (rmPw, lmPw, mwPw) = StormMotion.bunkers(oun, pressureWeighted = true)
        // MetPy 1.7.1 metpy.calc.bunkers_storm_motion(p, u, v, height) on the identical arrays (pressure-weighted):
        //   RM (10.02786325, 1.71961949)  LM (12.58686242, 16.49972515)  mean (11.30736283, 9.10967232) m/s
        assertEquals(10.02786325, rmPw.u, 1e-4); assertEquals(1.71961949, rmPw.v, 1e-4)
        assertEquals(12.58686242, lmPw.u, 1e-4); assertEquals(16.49972515, lmPw.v, 1e-4)
        assertEquals(11.30736283, mwPw.u, 1e-4); assertEquals(9.10967232, mwPw.v, 1e-4)
        // Bunkers et al. (2000) non-pressure-weighted (app default), reference = numpy trapezoid in z on the same arrays:
        //   RM (11.020205760805725, 1.525368434480744)  mean (12.303568752737958, 8.914751320144386)
        val (rm, lm, mw) = StormMotion.bunkers(oun)
        assertEquals(11.020205760805725, rm.u, 1e-6); assertEquals(1.525368434480744, rm.v, 1e-6)
        assertEquals(12.303568752737958, mw.u, 1e-6); assertEquals(8.914751320144386, mw.v, 1e-6)
        assertEquals(7.5, hypot(rm.u - mw.u, rm.v - mw.v), 1e-9); assertEquals(7.5, hypot(lm.u - mw.u, lm.v - mw.v), 1e-9)
        val (oldRm, oldMean) = v031()
        println("OUN 2013-05-31 18Z  Bunkers RM (NPW) from %.0f° at %.1f kt; PW (MetPy) from %.0f° at %.1f kt; v0.3.1 estimate from %.0f° at %.1f kt (mean from %.0f° at %.1f kt)"
            .format(rm.dirFrom, rm.speedKt, rmPw.dirFrom, rmPw.speedKt, oldRm.dirFrom, oldRm.speedKt, oldMean.dirFrom, oldMean.speedKt))
        // v0.3.1 repro: its "right mover" differs from Bunkers by more than 2 m/s on this sounding
        val err = hypot(oldRm.u - rm.u, oldRm.v - rm.v); println("v0.3.1 vs Bunkers RM vector difference %.2f m/s".format(err))
        assertTrue(err > 2.0)
    }

    @Test fun bunkersAnalyticProfile() {
        // u = z/1000 m/s (pure westerly shear), v = 0: 0–6 km mean u = 3; shear = mean(5.5–6) − mean(0–0.5) = 5.75−0.25 = 5.5 → +x
        val z = doubleArrayOf(0.0, 1000.0, 2000.0, 3000.0, 6000.0, 9000.0)
        val pr = StormMotion.Profile(z, null, DoubleArray(z.size) { z[it] / 1000 }, DoubleArray(z.size))
        val (rm, lm, mw) = StormMotion.bunkers(pr)
        assertEquals(3.0, mw.u, 1e-12); assertEquals(0.0, mw.v, 1e-12)
        assertEquals(3.0, rm.u, 1e-12); assertEquals(-7.5, rm.v, 1e-12)      // right of an eastward shear vector = south
        assertEquals(7.5, lm.v, 1e-12)
    }

    @Test fun openMeteoProfileParse() {
        // Open-Meteo GFS (gfs_seamless) response saved 2026-11-02 for 35.33,-97.28 (elevation 353 m)
        val js = javaClass.getResourceAsStream("/openmeteo_gfs_35.33_-97.28_20261102.json")!!.readBytes().decodeToString()
        val now = java.time.Instant.parse("2026-11-02T07:00:00Z").toEpochMilli()
        val pr = StormMotion.parse(js, now)
        val h = JSONObject(js).getJSONObject("hourly"); val idx = (0 until h.getJSONArray("time").length()).first { h.getJSONArray("time").getString(it) == "2026-11-02T07:00" }
        assertEquals(10.0, pr.z[0], 0.0)                                                 // 10 m wind is the first level
        for (i in 1 until pr.z.size) assertTrue(pr.z[i] > pr.z[i - 1])
        assertTrue(pr.z.last() >= 6000.0)
        // a level's AGL height = geopotential height − model elevation
        val gz850 = h.getJSONArray("geopotential_height_850hPa").getDouble(idx); val k = pr.p!!.indexOfFirst { it == 850.0 }
        assertEquals(gz850 - 353.0, pr.z[k], 1e-9)
        val ps = h.getJSONArray("surface_pressure").getDouble(idx); assertTrue(pr.p.drop(1).all { it < ps })
        val (rm, _, mw) = StormMotion.bunkers(pr)
        assertEquals(7.5, hypot(rm.u - mw.u, rm.v - mw.v), 1e-9)
        println("Open-Meteo GFS 07Z (1 AM CST) Yukon-area profile: ${pr.z.size} levels to ${pr.z.last().roundToInt()} m AGL; Bunkers RM from ${rm.dirFrom.roundToInt()}° at ${rm.speedKt.roundToInt()} kt")
    }

    // ---------------- Finding 4: cancellable network + foreground visibility ----------------
    @Test fun cancelAbortsHangingRequest() = runBlocking {
        val server = java.net.ServerSocket(0); val held = ArrayList<java.net.Socket>()
        val acceptor = Thread { try { while (true) held += server.accept() } catch (_: Exception) { } }.apply { isDaemon = true; start() }
        try {
            val url = "http://127.0.0.1:${server.localPort}/never"
            // v0.3.1 repro: Call.execute() ignores coroutine cancellation — the IO thread stays blocked after cancel
            val t0 = System.nanoTime(); val blocked = java.util.concurrent.CountDownLatch(1)
            val old = launch(Dispatchers.IO) { val c = Net.http.newBuilder().readTimeout(4, java.util.concurrent.TimeUnit.SECONDS).build()
                    .newCall(okhttp3.Request.Builder().url(url).build()); runCatching { c.execute() }; blocked.countDown() }
            delay(200); old.cancel()
            assertFalse("v0.3.1-style call returned right after cancel", blocked.await(1500, java.util.concurrent.TimeUnit.MILLISECONDS))
            blocked.await(); val oldMs = (System.nanoTime() - t0) / 1e6
            // v0.3.2: cancelling the coroutine cancels the OkHttp call
            val t1 = System.nanoTime(); var thrown: Throwable? = null
            val j = launch { try { Net.get(url) } catch (e: Throwable) { thrown = e } }
            delay(200); j.cancel(); j.join(); val ms = (System.nanoTime() - t1) / 1e6
            println("hung request: v0.3.1 blocked ${oldMs.roundToInt()} ms (until its read timeout); v0.3.2 cancelled in ${ms.roundToInt()} ms")
            assertTrue("cancel took $ms ms", ms < 1500); assertTrue(thrown is CancellationException)
        } finally { server.close(); held.forEach { runCatching { it.close() } } }
    }

    @Test fun cancelledParentCancelsRequest() = runBlocking {
        val server = java.net.ServerSocket(0); val held = ArrayList<java.net.Socket>()
        Thread { try { while (true) held += server.accept() } catch (_: Exception) { } }.apply { isDaemon = true; start() }
        try {
            val t0 = System.nanoTime()
            val r = withTimeoutOrNull(300) { Net.bytes("http://127.0.0.1:${server.localPort}/x") }
            assertNull(r); assertTrue((System.nanoTime() - t0) / 1e6 < 1500)
        } finally { server.close(); held.forEach { runCatching { it.close() } } }
    }

    @Test fun foregroundIsVolatile() {
        val f = RadarVm::class.java.getDeclaredField("foreground")
        assertTrue("RadarVm.foreground must be @Volatile", java.lang.reflect.Modifier.isVolatile(f.modifiers))
    }

    // ---------------- Finding 5: geometry LUT, exact output ----------------
    @Test fun lutRenderIdenticalAndFaster() {
        val sample = Fix.ktlx1101()   // v0.4.4: manifest fixture (was a classpath resource)
        val p = L2.Parser(L2Live.keepFor(0.5f)); p.feed(sample); val v = p.vol
        var total = 0L; var diff = 0L
        val res = ArrayList<String>()
        for (m in listOf(L2.REF, L2.VEL)) for (full in listOf(true, false)) {
            val c = L2.pickCut(v, 0.5f, m)!!; val mo = c.radials.first { it.moms[m] != null }.moms[m]!!
            val lut = L2.lut(m, mo); val ai = L2.azIndex(c)
            val a = if (full) L2.layout(v.lat, v.lon) else L2.layout(v.lat, v.lon, coreM = 500.0, outerM = 1000.0)
            val b = if (full) L2.layout(v.lat, v.lon) else L2.layout(v.lat, v.lon, coreM = 500.0, outerM = 1000.0)
            fun time(f: () -> Unit): Double { val t = System.nanoTime(); f(); return (System.nanoTime() - t) / 1e6 }
            repeat(2) { a.forEach { L2.renderDirect(it, c, m, v.lat, v.lon, lut, ai) } }        // JIT warm-up
            val direct = (0 until 3).minOf { time { a.forEach { L2.renderDirect(it, c, m, v.lat, v.lon, lut, ai) } } }
            L2.clearGeoLuts()
            val cold = time { b.forEach { L2.render(it, c, m, v.lat, v.lon, lut, ai) } }
            val warm = (0 until 3).minOf { time { b.forEach { L2.render(it, c, m, v.lat, v.lon, lut, ai) } } }
            var px = 0L; var d = 0L
            for (k in a.indices) { val x = a[k].px; val y = b[k].px; px += x.size; for (i in x.indices) if (x[i] != y[i]) d++ }
            total += px; diff += d
            res += "%s %s: direct %.0f ms, LUT cold %.0f ms, LUT warm %.0f ms, %d/%d px differ".format(L2.MOMENTS[m], if (full) "full" else "half", direct, cold, warm, d, px)
            if (m == L2.REF) assertTrue("warm LUT render not faster: $warm vs $direct", warm < direct)
        }
        res.forEach { println("render benchmark (JVM, 9 tiles) $it") }
        val lutBytes = L2.layout(v.lat, v.lon).sumOf { it.w.toLong() * it.h * 6 } + L2.layout(v.lat, v.lon, coreM = 500.0, outerM = 1000.0).sumOf { it.w.toLong() * it.h * 6 }
        println("geometry LUT memory for both layouts: ${lutBytes / 1_000_000} MB; differing pixels $diff of $total")
        assertEquals("LUT changed $diff of $total pixels", 0L, diff)                // bit-identical to the v0.3.1 path
    }
}
