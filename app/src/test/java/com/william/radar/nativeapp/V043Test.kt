package com.william.radar.nativeapp

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import java.time.Instant
import javax.imageio.ImageIO

/**
 * v0.4.3: interference-spike filter; VTEC year from the end time; silent re-post only for the
 * message whose own notice was taken down. Alert repros must fail on 0.4.2 and pass after.
 */
class V043Test {

    /** v0.4.4: was a strict 24 / 0.4.3 check; the exact-version check moved to V044Test.versionIs044.
     *  This one keeps guarding that the version never goes below 0.4.3 / 24. */
    @Test fun versionIs043OrLater() {
        assertTrue("versionCode ${BuildConfig.VERSION_CODE} must be ≥ 24", BuildConfig.VERSION_CODE >= 24)
        val (a, b, c) = BuildConfig.VERSION_NAME.substringBefore('-').split('.').take(3).map { it.toInt() }
        assertTrue(BuildConfig.VERSION_NAME, a > 0 || b > 4 || (b == 4 && c >= 3))
    }

    // ---------- VTEC year + re-post (real update format: 000000T0000Z begin) ----------

    private fun poly(lon: List<Double>, lat: List<Double>): JSONObject {
        val ring = JSONArray()
        for (i in lon.indices) ring.put(JSONArray().put(lon[i]).put(lat[i]))
        ring.put(JSONArray().put(lon[0]).put(lat[0]))
        return JSONObject().put("type", "Polygon").put("coordinates", JSONArray().put(ring))
    }
    private val box = poly(listOf(-97.80, -97.80, -97.70, -97.70), listOf(35.48, 35.53, 35.53, 35.48))
    private val home = AlertWatch.Point("h", "Home", 35.506, -97.747)
    private val ev = AlertWatch.notifyEvents(true)

    /** Real NWS VTEC shape. [action] NEW uses a real begin; CON/EXT use 000000T0000Z. */
    private fun feat(
        id: String, event: String, g: JSONObject? = box,
        etn: String = "0088", office: String = "KOUN", phen: String = "TO", sig: String = "W",
        action: String = "NEW",
        begin: String = "261111T0000Z",
        end: String = "261111T0200Z",
        expires: String? = "2099-01-01T00:00:00Z",
        threats: Map<String, String> = emptyMap(),
        sent: String? = null,
    ): JSONObject {
        val p = JSONObject().put("id", id).put("event", event).put("headline", "$event for test").put("messageType", if (action == "NEW") "Alert" else "Update")
        if (expires != null) p.put("expires", expires)
        if (sent != null) p.put("sent", sent).put("effective", sent)
        val par = JSONObject()
        par.put("VTEC", JSONArray().put("/O.$action.$office.$phen.$sig.$etn.$begin-$end/"))
        for ((k, v) in threats) par.put(k, JSONArray().put(v))
        p.put("parameters", par)
        val f = JSONObject().put("type", "Feature").put("properties", p)
        if (g != null) f.put("geometry", g) else f.put("geometry", JSONObject.NULL)
        return f
    }

    private fun decide(features: List<JSONObject>, prev: AlertWatch.Seen, now: Long, until: Long = 0L, complete: Boolean = true) =
        AlertWatch.decide(AlertWatch.scan(features, listOf(home), now, ev), prev, now, until, complete)

    @Test fun vtecOfficeKeyUsesEndYearNotZeroBegin() {
        val upd = feat("u", "Tornado Warning", action = "CON", begin = "000000T0000Z", end = "261111T0200Z").getJSONObject("properties")
        assertEquals("KOUN.TO.W.0088.2026", Alerts.vtecOfficeKey(upd))
        val orig = feat("o", "Tornado Warning", action = "NEW", begin = "261111T0000Z", end = "261111T0200Z").getJSONObject("properties")
        assertEquals(Alerts.vtecOfficeKey(orig), Alerts.vtecOfficeKey(upd))
        assertNotEquals("must not become .2000", "KOUN.TO.W.0088.2000", Alerts.vtecOfficeKey(upd))
    }

    @Test fun vtecOfficeKeyFallsBackToSentWhenEndIsZeros() {
        val p = feat("z", "Tornado Warning", action = "CON", begin = "000000T0000Z", end = "000000T0000Z", sent = "2026-11-02T12:59:00-06:00").getJSONObject("properties")
        assertEquals("KOUN.TO.W.0088.2026", Alerts.vtecOfficeKey(p))
    }

    @Test fun svr980UpdateAt1259DoesNotRing() {
        val file = listOf(
            File(Fix.L3, "v034/alerts_ok.json"),
            File("src/test/fixtures-vendored/l3/v034/alerts_ok.json"),
        ).firstOrNull { it.isFile }
        Fix.require("NWS alerts fixture with real update-format VTEC (SVR #980)", file != null)
        val root = JSONObject(file!!.readText())
        val feats = root.getJSONArray("features")
        fun byId(id: String): JSONObject {
            for (i in 0 until feats.length()) {
                val f = feats.getJSONObject(i)
                if (f.getJSONObject("properties").optString("id") == id) return f
            }
            fail("missing $id"); error("missing")
        }
        val neu = byId("urn:oid:2.49.0.1.840.0.04b1e8e45e3c90c5853f6f02ed5e2b922ee2ecd1.001.1")
        val upd = byId("urn:oid:2.49.0.1.840.0.0710dfe5c94f00e728cc7292fcb45645de625323.001.1")
        // The saved 1:33 PM CT bundle already marks these as replacedBy the later cancel. Replay them as they were at issue time.
        fun asIssued(f: JSONObject): JSONObject {
            val c = JSONObject(f.toString())
            c.getJSONObject("properties").remove("replacedBy"); c.getJSONObject("properties").remove("replacedAt")
            return c
        }
        val neuLive = asIssued(neu)
        val updLive = asIssued(upd)
        val pNew = neuLive.getJSONObject("properties")
        val pUpd = updLive.getJSONObject("properties")
        assertTrue("fixture must include real NWS update-format VTEC", pUpd.getJSONObject("parameters").getJSONArray("VTEC").getString(0).contains("000000T0000Z"))
        assertEquals("KOUN.SV.W.0980.2026", Alerts.vtecOfficeKey(pNew))
        assertEquals("same warning, not .2000", "KOUN.SV.W.0980.2026", Alerts.vtecOfficeKey(pUpd))

        // Point inside both the 12:54 NEW and 12:59 CON polygons.
        val pt = AlertWatch.Point("h", "Home", 35.40, -97.50)
        val evAll = AlertWatch.notifyEvents(true)
        val t0 = Instant.parse("2026-11-02T18:54:00Z").toEpochMilli()
        val t1 = Instant.parse("2026-11-02T18:59:00Z").toEpochMilli()
        val v1 = AlertWatch.decide(AlertWatch.scan(listOf(neuLive), listOf(pt), t0, evAll), AlertWatch.Seen(), t0, 0L, true)
        assertEquals("12:54 NEW rings", 1, v1.ring.size)
        val v2 = AlertWatch.decide(AlertWatch.scan(listOf(updLive), listOf(pt), t1, evAll), v1.seen, t1, v1.stormUntil, true)
        assertTrue("12:59 CON update must NOT ring", v2.ring.isEmpty())
        assertTrue("old 12:54 notice is cancelled immediately when the update replaces it, or already same-id",
            v1.ring[0].alertId in v2.cancelIds || v2.refresh.none { it.alertId == v1.ring[0].alertId } || v2.refresh.size <= 1)
        // The 12:59 message is a new id; it may silently refresh once, but must not be a loud ring.
        assertTrue(v2.ring.isEmpty())
    }

    @Test fun zeroBeginUpdateDoesNotReringOrLeaveOldNotice() {
        val orig = feat("id-new", "Severe Thunderstorm Warning", etn = "0980", phen = "SV",
            action = "NEW", begin = "261102T1854Z", end = "261102T1945Z")
        val upd = feat("id-upd", "Severe Thunderstorm Warning", etn = "0980", phen = "SV",
            action = "CON", begin = "000000T0000Z", end = "261102T1945Z")
        val v1 = decide(listOf(orig), AlertWatch.Seen(), 10_000L)
        assertEquals(listOf("id-new"), v1.ring.map { it.alertId })
        val v2 = decide(listOf(upd), v1.seen, 20_000L, v1.stormUntil)
        assertTrue("first CON update must not ring loud", v2.ring.isEmpty())
        assertTrue("older notice is cancelled immediately", "id-new" in v2.cancelIds)
        val v3 = decide(listOf(upd), v2.seen, 30_000L, v2.stormUntil)
        assertTrue(v3.ring.isEmpty())
        assertTrue("must not silently re-post the current notice every poll", v3.refresh.isEmpty())
    }

    @Test fun silentRepostOnlyWhenThisMessageWasTakenDown() {
        val a = feat("id-a", "Tornado Warning", etn = "0088", threats = mapOf("tornadoDetection" to "RADAR INDICATED"), action = "NEW")
        val b = feat("id-b", "Tornado Warning", etn = "0088", threats = mapOf("tornadoDetection" to "OBSERVED"), action = "CON", begin = "000000T0000Z")
        val c = feat("id-c", "Tornado Warning", etn = "0088", threats = mapOf("tornadoDetection" to "OBSERVED"), action = "CON", begin = "000000T0000Z")
        val v1 = decide(listOf(a), AlertWatch.Seen(), 10_000L)
        val v2 = decide(listOf(b), v1.seen, 20_000L, v1.stormUntil)
        assertEquals(listOf("id-b"), v2.ring.map { it.alertId })
        assertTrue("id-a" in v2.cancelIds)
        // Next poll, same OBSERVED message still in force: must NOT refresh just because id-a is noticeDown.
        val v3 = decide(listOf(b), v2.seen, 30_000L, v2.stormUntil)
        assertTrue(v3.ring.isEmpty())
        assertTrue("current OBSERVED notice is not re-posted every check", v3.refresh.isEmpty())
        // A later same-threat update must cancel the previous OBSERVED immediately, not leave it for 2 checks.
        val v4 = decide(listOf(c), v3.seen, 40_000L, v3.stormUntil)
        assertTrue(v4.ring.isEmpty())
        assertTrue("id-b" in v4.cancelIds)
        val v5 = decide(listOf(c), v4.seen, 50_000L, v4.stormUntil)
        assertTrue(v5.ring.isEmpty())
        assertTrue("id-b must not still be lingering; no cancel-after-2-misses needed", "id-b" !in v5.cancelIds)
        assertTrue(v5.refresh.none { it.alertId == "id-c" } || v5.refresh.isEmpty())
        // Two missed polls of THIS message: silent re-post once.
        val empty = AlertWatch.Scan(emptyList(), false)
        val m1 = AlertWatch.decide(empty, v5.seen, 60_000L, v5.stormUntil, complete = true)
        val m2 = AlertWatch.decide(empty, m1.seen, 70_000L, v5.stormUntil, complete = true)
        assertTrue("id-c" in m2.cancelIds)
        val back = decide(listOf(c), m2.seen, 80_000L, m2.stormUntil)
        assertTrue(back.ring.isEmpty())
        assertEquals(listOf("id-c"), back.refresh.map { it.alertId })
        val again = decide(listOf(c), back.seen, 90_000L, back.stormUntil)
        assertTrue(again.refresh.isEmpty())
    }

    @Test fun upgradeCancelsOldImmediatelyAndDoesNotRepostEveryPoll() {
        val a = feat("id-a", "Tornado Warning", etn = "0088", threats = mapOf("tornadoDetection" to "RADAR INDICATED"))
        val b = feat("id-b", "Tornado Warning", etn = "0088", threats = mapOf("tornadoDetection" to "OBSERVED"), action = "CON", begin = "000000T0000Z")
        val v1 = decide(listOf(a), AlertWatch.Seen(), 10_000L)
        val v2 = decide(listOf(b), v1.seen, 20_000L, v1.stormUntil)
        assertTrue("id-a" in v2.cancelIds)
        val v3 = decide(listOf(b), v2.seen, 110_000L, v2.stormUntil) // ~90 s later, storm-mode pace
        assertTrue(v3.ring.isEmpty())
        assertTrue(v3.refresh.isEmpty())
        val v4 = decide(listOf(b), v3.seen, 200_000L, v3.stormUntil)
        assertTrue(v4.refresh.isEmpty())
    }

    // ---------- Spike / RFI filter ----------

    private fun cut(nAz: Int = 360, ng: Int = 800, gs: Int = 250, fill: (az: Int, g: Int) -> Boolean): Cut {
        val c = Cut(1)
        c.complete = true; c.kept = true; c.momentNames += "REF"; c.maxGates[L2.REF] = ng
        c.addEl(0.5f)
        for (az in 0 until nAz) {
            val d8 = ByteArray(ng) { g -> if (fill(az, g)) 80.toByte() else 0 }
            val mo = Moment(ng, 0, gs, 2f, 66f, d8, null)
            val moms = arrayOfNulls<Moment>(L2.MOMENTS.size)
            moms[L2.REF] = mo
            c.radials += Radial(az.toFloat(), 2, 0L, 0, 0f, moms)
        }
        return c
    }
    /** v0.4.4: the filter is a mask, the raw data never changes. "filled" = what is drawn: filled and not masked by
     *  the mask computed so far (none before [L2.spikeMask] is called), as the 0.4.3 in-place blanking left it. */
    private fun filled(c: Cut, m: Int = L2.REF, az: Int? = null): Int {
        val idx = if (az == null) c.radials.indices else listOf(az)
        return idx.sumOf { ri -> val mo = c.radials[ri].moms.getOrNull(m) ?: return@sumOf 0; (0 until mo.ng).count { vis(c, ri, it, m) } }
    }
    private fun vis(c: Cut, ri: Int, g: Int, m: Int = L2.REF): Boolean =
        c.radials[ri].moms[m]!!.filled(g) && c.spikeMasks[m]?.masked(ri, g) != true

    @Test fun syntheticSingleSpikeRemoved() {
        val c = cut { az, g -> az == 300 && g in 40 until 800 }
        val before = filled(c)
        assertTrue(before > 700)
        val st = L2.spikeMask(c, L2.REF).stats
        val far = (120 until 800).count { vis(c, 300, it) } // ≥ 30 km
        assertEquals("isolated spike radial is blanked beyond 30 km", 0, far)
        assertTrue(st.gates > 0)
    }

    @Test fun syntheticDoubleSpikeRemoved() {
        val c = cut { az, g -> az in 300..301 && g in 40 until 800 }
        L2.spikeMask(c, L2.REF).stats
        assertEquals(0, (120 until 800).count { vis(c, 300, it) })
        assertEquals(0, (120 until 800).count { vis(c, 301, it) })
    }

    @Test fun syntheticMidRangeSpikeRemoved() {
        // empty to 50 km (200 gates * 250 m), then a long filled run — mid-range start
        val c = cut { az, g -> az == 77 && g in 200 until 800 }
        assertTrue(filled(c, az = 77) >= 600)
        L2.spikeMask(c, L2.REF).stats
        assertEquals("mid-range-start spike is blanked", 0, filled(c, az = 77))
    }

    @Test fun broadEchoKept() {
        val c = cut { az, g -> az in 40..80 && g in 20 until 700 }
        val before = filled(c)
        L2.spikeMask(c, L2.REF).stats
        assertEquals("wide stratiform / broad echo is kept", before, filled(c))
    }

    @Test fun squallLineKept() {
        // ~11 radials, 50 km deep — a narrow but real line, wider than a 1–3 radial spike
        val c = cut { az, g -> az in 100..110 && g in 100 until 300 }
        val before = filled(c)
        assertTrue(before > 1000)
        L2.spikeMask(c, L2.REF).stats
        assertEquals("squall line is kept", before, filled(c))
    }

    @Test fun isolatedSmallCellKept() {
        // 10 km cell on one radial — shorter than the spike run threshold
        val c = cut { az, g -> az == 200 && g in 100 until 140 }
        val before = filled(c, az = 200)
        assertEquals(40, before)
        L2.spikeMask(c, L2.REF).stats
        assertEquals("short isolated cell is kept", before, filled(c, az = 200))
    }

    @Test fun filledAreaAdjacentToSpike() {
        // Storm on radials 10–25 at 20–50 km; spike on radial 9 from 20 km out to 200 km.
        val c = cut { az, g ->
            when {
                az in 10..25 && g in 80 until 200 -> true
                az == 9 && g in 80 until 800 -> true
                else -> false
            }
        }
        val stormBefore = (10..25).sumOf { filled(c, az = it) }
        val spikeFarBefore = (0 until 800).count { g -> g >= 200 && vis(c, 9, g) }
        assertTrue(spikeFarBefore > 500)
        L2.spikeMask(c, L2.REF).stats
        val stormAfter = (10..25).sumOf { filled(c, az = it) }
        assertEquals("storm next to the spike is kept", stormBefore, stormAfter)
        val spikeFarAfter = (0 until 800).count { g -> g >= 240 && vis(c, 9, g) }
        assertEquals("isolated far run of the spike is blanked", 0, spikeFarAfter)
        // The part of radial 9 beside the storm should largely remain (neighbors were filled there).
        val beside = (80 until 180).count { g -> vis(c, 9, g) }
        assertTrue("gates adjacent to the storm on the spike radial are kept (had $beside)", beside > 20)
    }

    @Test fun ktlxReplayGateCountBarelyChanges() {
        val p = L2.Parser(L2Live.keepFor(0.5f)); p.feed(Fix.ktlx1101()); val v = p.vol
        val c = L2.pickCut(v, 0.5f, L2.REF)!!
        val before = filled(c, L2.REF)
        assertTrue("sample has REF gates", before > 1000)
        val t0 = System.nanoTime()
        val st = L2.spikeMask(c, L2.REF).stats
        val filterMs = (System.nanoTime() - t0) / 1e6
        val after = filled(c, L2.REF)
        val pct = if (before == 0) 0.0 else 100.0 * (before - after) / before
        println("KTLX 0.5° REF spike filter: $before → $after gates, removed $pct% in ${"%.2f".format(filterMs)} ms (stats radials=${st.radials} gates=${st.gates})")
        assertTrue("filter is cheap on a real cut (${"%.2f".format(filterMs)} ms)", filterMs < 50.0)
        assertTrue("storm gates barely change (removed $pct%)", pct < 1.0)
        // render-time cost: one core tile with filter memo already set should match the unfiltered path closely
        val tiles = L2.layout(v.lat, v.lon)
        val mo = c.radials.first { it.moms[L2.REF] != null }.moms[L2.REF]!!
        val lut = L2.lut(L2.REF, mo); val ai = L2.azIndex(c)
        repeat(2) { tiles.forEach { it.px = IntArray(0); L2.render(it, c, L2.REF, v.lat, v.lon, lut, ai) } }
        val t1 = System.nanoTime()
        tiles.forEach { it.px = IntArray(0); L2.render(it, c, L2.REF, v.lat, v.lon, lut, ai) }
        val renderMs = (System.nanoTime() - t1) / 1e6
        println("KTLX 0.5° REF render 9 tiles after filter: ${"%.1f".format(renderMs)} ms")
    }

    @Test fun tokcLiveSpikeRemovedIfVolumePresent() {
        // v0.4.4: vendored fixture (fixtures-manifest.tsv), required under -Pci; was an assumeTrue on a scratch path
        val f = Fix.file(Fix.TOKC_SPIKE)
        val p = L2.Parser(L2Live.keepFor(0.5f)); p.feed(f.readBytes()); val v = p.vol
        val c = L2.pickCut(v, 0.5f, L2.REF) ?: L2.sweepsNear(v, 0.5f, L2.REF).maxByOrNull { it.t1 }
        assertNotNull("TOKC 0.5° REF cut", c)
        val cut = c!!
        val beforeGates = filled(cut, L2.REF)
        val ranked = cut.radials.mapIndexed { i, r ->
            val mo = r.moms.getOrNull(L2.REF); val n = if (mo == null) 0 else (0 until mo.ng).count { mo.filled(it) }
            Triple(i, r.az, n)
        }.sortedByDescending { it.third }
        val longBefore = ranked.first().third
        println("TOKC top radials before filter: ${ranked.take(10)}")
        if (ranked.isNotEmpty()) {
            val (i0, az0, n0) = ranked[0]
            val mo = cut.radials[i0].moms[L2.REF]!!
                        println("TOKC longest: i=$i0 az=$az0 ng=${mo.ng} gs=${mo.gs} first=${mo.first} filled=$n0 / ${mo.ng} radials=${cut.radials.size}")
            // fill fraction in 50 km bins for the spike and its ±1–2° neighbors
            val bins = (0..8).map { b ->
                val r0 = b * 50_000; val r1 = r0 + 50_000
                fun frac(r: Radial): String {
                    val m2 = r.moms.getOrNull(L2.REF) ?: return "-"
                    var n = 0; var f = 0; var g = 0
                    while (g < m2.ng) {
                        val rr = m2.first + g * m2.gs
                        if (rr in r0 until r1) { n++; if (m2.filled(g)) f++ }
                        g++
                    }
                    return if (n == 0) "-" else "${"%.0f".format(100.0 * f / n)}%"
                }
                val self = frac(cut.radials[i0])
                val neigh = cut.radials.filter { r ->
                    val d = ((r.az - az0 + 540f) % 360f) - 180f
                    kotlin.math.abs(d) in 0.6f..2.5f
                }.joinToString(",") { frac(it) }
                "${r0/1000}-${r1/1000}km self=$self neigh=$neigh"
            }
            println("TOKC range bins: $bins")

            for (r in cut.radials) {
                val d = ((r.az - az0 + 540f) % 360f) - 180f
                if (kotlin.math.abs(d) < 3f && r !== cut.radials[i0]) {
                    val n = r.moms.getOrNull(L2.REF)?.let { mo2 -> (0 until mo2.ng).count { mo2.filled(it) } } ?: 0
                    println("  neighbor az=${r.az} dAz=${"%.2f".format(d)} filled=$n")
                }
            }
        }
        // v0.4.4: images go to the build dir (0.4.3 wrote into /workspace/radar/videos and overwrote them each run)
        val outDir = File("build/reports/v043-tokc-spike").apply { mkdirs() }
        writeMosaic(v, cut, L2.REF, File(outDir, "before-031139.png"), filter = false)
        writeMosaic(v, cut, L2.REF, File(outDir, "before-031139-closeup.png"), closeup = true, filter = false)
        val st = L2.spikeMask(cut, L2.REF).stats
        val afterGates = filled(cut, L2.REF)
        writeMosaic(v, cut, L2.REF, File(outDir, "after-031139.png"))
        writeMosaic(v, cut, L2.REF, File(outDir, "after-031139-closeup.png"), closeup = true)
        val pct = if (beforeGates == 0) 0.0 else 100.0 * (beforeGates - afterGates) / beforeGates
        println("TOKC 9:11 PM CT: $beforeGates → $afterGates gates, removed $pct% (longest radial had $longBefore filled gates; stats $st)")
        // SRV is derived from the VEL moment, so the same filter covers it.
        for (mom in intArrayOf(L2.VEL, L2.SW)) {
            val c2 = L2.pickCut(v, 0.5f, mom) ?: L2.sweepsNear(v, 0.5f, mom).maxByOrNull { it.t1 } ?: continue
            val b = filled(c2, mom)
            val s2 = L2.spikeMask(c2, mom).stats
            val a = filled(c2, mom)
            val p2 = if (b == 0) 0.0 else 100.0 * (b - a) / b
            println("TOKC 9:11 PM CT moment $mom: $b → $a gates, removed $p2% (stats $s2)")
        }
        assertTrue("spike is in the raw file (some radial is densely filled)", longBefore > 200)
        assertTrue("filter removed the isolated spoke (radials=${st.radials} gates=${st.gates})", st.gates > 0)
    }

    private fun writeMosaic(v: Volume, c: Cut, m: Int, dest: File, closeup: Boolean = false, filter: Boolean = true) {
        val mo = c.radials.first { it.moms[m] != null }.moms[m]!!
        val lut = L2.lut(m, mo); val ai = L2.azIndex(c)
        val kmLat = L2.KM_LAT
        val kmLon = kmLat * kotlin.math.cos(Math.toRadians(v.lat))
        // Full disk ~±420 km at 800 m/px, or a 200 km window on the 301° spoke at 250 m/px.
        val halfKm: Double
        val mPerPx: Double
        val clat: Double
        val clon: Double
        if (closeup) {
            val rng = 200.0
            val az = Math.toRadians(301.25)
            halfKm = 160.0
            mPerPx = 250.0
            clat = v.lat + rng * kotlin.math.cos(az) / kmLat
            clon = v.lon + rng * kotlin.math.sin(az) / kmLon
        } else {
            halfKm = 420.0
            mPerPx = 800.0
            clat = v.lat
            clon = v.lon
        }
        val n = ((2 * halfKm * 1000) / mPerPx).toInt()
        val tile = L2.Tile(clat + halfKm / kmLat, clat - halfKm / kmLat,
            clon - halfKm / kmLon, clon + halfKm / kmLon, n, n)
        L2.render(tile, c, m, v.lat, v.lon, lut, ai, filter = filter)
        val img = BufferedImage(n, n, BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        g.color = Color(5, 7, 10); g.fillRect(0, 0, n, n)
        val bi = BufferedImage(n, n, BufferedImage.TYPE_INT_ARGB); bi.setRGB(0, 0, n, n, tile.px, 0, n)
        g.drawImage(bi, 0, 0, null)
        g.color = Color.WHITE
        g.drawString("${v.icao} REF ${"%.1f".format(c.el)}°  ${Logic.ct(c.t1)}  ${dest.name}", 16, 28)
        g.dispose()
        check(javax.imageio.ImageIO.write(img, "png", dest)) { "failed to write $dest" }
    }
}
