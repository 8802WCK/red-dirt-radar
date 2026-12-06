package com.william.radar.nativeapp

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** v0.3.6.1: one test (or more) per item of Claude's 0.3.6 review answered in this build (must-fixes 1–5, Q1/Q2/Q4/Q5/Q6/Q7).
 *  Real public NWS/NOAA data: the NWS alerts of Nov 2 2026 1:33 PM CT (3 Severe Thunderstorm Warning cancels), the
 *  KTLX chunks / archive files of Nov 2 2026 and the KTLX SAILS volume of Apr 28 2024; synthetic geometry where a test
 *  needs shapes that do not exist. */
class V0361Test {
    private val v036 = File(Fix.L2, "v036")
    private val FMT = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")
    private fun ms(s: String) = java.time.LocalDateTime.parse(s, FMT).toInstant(java.time.ZoneOffset.UTC).toEpochMilli()
    private fun iso(s: String) = java.time.OffsetDateTime.parse(s).toInstant().toEpochMilli()
    private fun feats(fc: String) = JSONObject(fc).getJSONArray("features").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }

    // ---------------- must-fix 1: cancelled alerts ----------------
    private fun alerts134(): Pair<List<JSONObject>, Long> {
        val f = File(Fix.L3, "v034/alerts_ok.json"); Fix.require("NWS alerts 1:33 PM CT", f.isFile)
        val j = JSONObject(f.readText()); val a = j.getJSONArray("features")
        return (0 until a.length()).map { a.getJSONObject(it) } to iso(j.getString("updated"))
    }
    @Test fun alertsQueryAsksForActualAlertsAndUpdates() {
        val u = Logic.alertsUrl("OK")
        assertTrue(u, u.startsWith("https://api.weather.gov/alerts/active?area=OK"))
        assertTrue(u, u.contains("status=actual")); assertTrue(u, u.contains("message_type=alert,update"))
    }
    @Test fun cancelledWarningsAreNotDrawnOrCounted() {
        val (list, now) = alerts134()
        val cancels = list.filter { it.getJSONObject("properties").optString("messageType") == "Cancel" }
        assertEquals("fixture has 3 SVR cancels", 3, cancels.size)
        val fc = Alerts.collection(list, now) { null }
        val out = feats(fc)
        // 6 statements still in force + Severe Thunderstorm Warning 0981 (the watch has no zone shapes here); the 3 cancels,
        // 4 superseded 0980 messages and the 12:48 statement (expired 1:15 PM CT) are gone
        assertEquals(out.map { it.getJSONObject("properties").optString("event") }.toString(), 7, out.size)
        assertTrue(out.none { it.getJSONObject("properties").optString("msg") == "Cancel" })
        val svr = out.filter { it.getJSONObject("properties").optString("event") == "Severe Thunderstorm Warning" }
        assertEquals(1, svr.size)
        // no polygon, no "in warning" pill, no Smart in-warning score inside a cancelled warning
        val live = svr[0].getJSONObject("geometry")
        var tested = 0
        for (c in cancels) { val ring = c.getJSONObject("geometry").getJSONArray("coordinates").getJSONArray(0)
            val pts = (0 until ring.length() - 1).map { ring.getJSONArray(it).let { p -> p.getDouble(1) to p.getDouble(0) } }
            val lat = pts.map { it.first }.average(); val lon = pts.map { it.second }.average()
            if (Logic.geomContains(live, lat, lon)) continue
            tested++
            assertTrue(Logic.warningsAt(fc, lat, lon, now).isEmpty())
            assertTrue(Logic.Tracks.stormWarnings(fc, now).none { Logic.geomContains(it.second, lat, lon) }) }
        assertTrue("no cancelled polygon tested", tested >= 1)
        assertEquals(1, Logic.Tracks.stormWarnings(fc, now).size)
        // 0.3.6 drew every one of them: 1 + 3 cancels + 4 superseded = 8 SVR features
        assertEquals(8, list.count { it.getJSONObject("properties").optString("event") == "Severe Thunderstorm Warning" })
    }
    @Test fun warningsAtRechecksCancelAndExpiry() {
        val sq = JSONObject("""{"type":"Polygon","coordinates":[[[-98,35],[-97,35],[-97,36],[-98,36],[-98,35]]]}""")
        fun f(msg: String, exp: String) = JSONObject().put("type", "Feature").put("geometry", sq)
            .put("properties", JSONObject().put("event", "Tornado Warning").put("msg", msg).put("expires", exp))
        val fc = JSONObject().put("type", "FeatureCollection").put("features", JSONArray().put(f("Cancel", "2026-11-02T14:00:00-06:00"))).toString()
        val now = iso("2026-11-02T13:30:00-06:00")
        assertTrue(Logic.warningsAt(fc, 35.5, -97.5, now).isEmpty())
        val fc2 = JSONObject().put("type", "FeatureCollection").put("features", JSONArray().put(f("Alert", "2026-11-02T14:00:00-06:00"))).toString()
        assertEquals(listOf("Tornado Warning"), Logic.warningsAt(fc2, 35.5, -97.5, now))
        assertTrue("expired between refreshes", Logic.warningsAt(fc2, 35.5, -97.5, iso("2026-11-02T14:01:00-06:00")).isEmpty())
        assertTrue(Logic.Tracks.stormWarnings(fc2, iso("2026-11-02T14:01:00-06:00")).isEmpty())
        assertTrue(Alerts.live(JSONObject().put("messageType", "Update").put("expires", "2026-11-02T14:00:00-06:00"), now))
        assertFalse(Alerts.live(JSONObject().put("messageType", "Update").put("replacedBy", "https://api.weather.gov/alerts/x"), now))
    }

    // ---------------- must-fix 2: watch outline only from complete zones ----------------
    private fun sq(x: Double, y: Double) = JSONObject("""{"type":"Polygon","coordinates":[[[$x,$y],[${x + 1},$y],[${x + 1},${y + 1}],[$x,${y + 1}],[$x,$y]]]}""")
    private fun watch(office: String, zones: List<String>, etn: String = "0701") = JSONObject().put("type", "Feature").put("geometry", JSONObject.NULL)
        .put("properties", JSONObject().put("id", "w-$office").put("event", "Tornado Watch").put("messageType", "Alert").put("areaDesc", office)
            .put("expires", "2026-11-02T22:00:00-06:00").put("affectedZones", JSONArray(zones))
            .put("parameters", JSONObject().put("VTEC", JSONArray().put("/O.NEW.K$office.TO.A.$etn.261102T1927Z-261103T0400Z/"))))
    @Test fun watchDissolvesOnlyWhenEveryZoneLoaded() {
        val shapes = mapOf("z1" to sq(-99.0, 35.0), "z2" to sq(-98.0, 35.0), "z3" to sq(-97.0, 35.0))
        val w = watch("OUN", listOf("z1", "z2", "z3"))
        val partial = feats(Alerts.collection(listOf(w), loaded = { it != "z3" }) { shapes[it] })
        assertEquals("per zone while loading", 2, partial.size)
        assertTrue(partial.all { it.getJSONObject("properties").optInt("loading") == 1 })
        val all = feats(Alerts.collection(listOf(w)) { shapes[it] })
        assertEquals(1, all.size); assertEquals(0, all[0].getJSONObject("properties").optInt("loading"))
        val g = all[0].getJSONObject("geometry"); assertTrue(Logic.geomContains(g, 35.5, -96.5) && Logic.geomContains(g, 35.5, -98.5))
    }
    @Test fun watchFromTwoOfficesIsOneOutline() {
        val shapes = mapOf("a" to sq(-99.0, 35.0), "b" to sq(-98.0, 35.0), "c" to sq(-97.0, 35.0), "d" to sq(-96.0, 35.0))
        val out = feats(Alerts.collection(listOf(watch("OUN", listOf("a", "b")), watch("TSA", listOf("c", "d")))) { shapes[it] })
        assertEquals("Watch 701 from OUN + TSA: one outline, no seam", 1, out.size)
        assertEquals("OUN; TSA", out[0].getJSONObject("properties").getString("area"))
        val other = feats(Alerts.collection(listOf(watch("OUN", listOf("a", "b")), watch("TSA", listOf("c", "d"), "0702"))) { shapes[it] })
        assertEquals("different watch numbers stay apart", 2, other.size)
        assertEquals("TO.A.0701", Alerts.vtecKey(watch("OUN", listOf("a")).getJSONObject("properties")))
    }
    @Test fun warningAndWatchZonesFetchedFirst() {
        fun adv(i: Int) = JSONObject().put("type", "Feature").put("geometry", JSONObject.NULL).put("properties", JSONObject().put("event", "Wind Advisory")
            .put("messageType", "Alert").put("affectedZones", JSONArray((0 until 50).map { "adv$i-$it" })))
        val list = listOf(adv(1), adv(2), watch("OUN", (0 until 30).map { "w$it" }))
        val need = Alerts.zonesToFetch(list, 0L) { false }
        assertEquals(60, need.size); assertTrue("watch zones first", need.take(30).all { it.startsWith("w") })
        val (fx, now) = alerts134()
        assertTrue(Alerts.zonesToFetch(fx, now) { false }.isNotEmpty())
    }

    // ---------------- must-fix 3: no false gap at the newest end ----------------
    @Test fun newestIntervalUsesTwoSteps() {
        val st = 270_000L
        val t = listOf(0L, 270_000L, 540_000L, 810_000L, 810_000L + 486_000L)          // newest 1.8 steps after the one before
        assertTrue(Logic.Loop.gaps(t, st).isEmpty()); assertTrue(Logic.Loop.gapMarks(t, st).isEmpty())
        val t2 = listOf(0L, 270_000L, 540_000L, 810_000L, 810_000L + 567_000L)         // 2.1 steps: a real gap
        assertEquals(1, Logic.Loop.gaps(t2, st).size)
        val t3 = listOf(0L, 270_000L, 702_000L, 972_000L)                               // interior 1.6 steps: a gap
        assertEquals(listOf(270_000L to 702_000L), Logic.Loop.gaps(t3, st))
        // "(retrying)" only for a hole backfill is retrying; a gap touching the live pair says nothing
        val g = Logic.Loop.gaps(t2, st)[0]
        assertEquals(Logic.Loop.GapState.WAITING, Logic.Loop.gapState(g, Logic.Loop.holes(t2, st, 810_000L), false))
        assertEquals(Logic.Loop.GapState.RETRYING, Logic.Loop.gapState(g, listOf(g), false))
        assertEquals(Logic.Loop.GapState.GAVE_UP, Logic.Loop.gapState(g, listOf(g), true))
        assertEquals("Loop gap 1:51–2:01 PM CT", Logic.Loop.gapNote(ms("20261102_195100"), ms("20261102_200100"), Logic.Loop.GapState.WAITING))
    }

    // ---------------- must-fix 4: composite frames for the whole loop ----------------
    @Test fun compositeCoversTheLoop() {
        assertEquals(listOf(30, 25, 20, 15, 10, 5, 0), Logic.compMinutes(0))
        assertEquals(listOf(30, 25, 20, 15, 10, 5, 0), Logic.compMinutes(20 * 60_000L))
        val m45 = Logic.compMinutes(40 * 60_000L); assertEquals(45, m45.first())                   // 10 × 4.5-min loop
        assertEquals(60, Logic.compMinutes(52 * 60_000L).first())
        assertEquals(90, Logic.compMinutes(200 * 60_000L).first())
        val cv = ms("20261102_235500")
        // a Level II frame 40 min before the composite: 0.3.6 hid the composite (nearest frame 30 min, 10 min away)
        assertNull(Logic.compFrameFor(cv, cv - 40 * 60_000L))
        val i = Logic.compFrameFor(cv, cv - 40 * 60_000L, minutes = m45); assertEquals(40, m45[i!!])
        assertTrue(Logic.compTiles(55, 1L, cv)!!.contains("nexrad-n0q-900913-m55m"))
        assertEquals("${Logic.IEM}/cache/tile.py/1.0.0/ridge::USCOMP-N0Q-202611022255/{z}/{x}/{y}.png", Logic.compTiles(60, 1L, cv))
        assertNull(Logic.compTiles(75, 1L, null))
    }

    // ---------------- must-fix 5: only warnings open the sheet ----------------
    @Test fun onlyWarningsOpenTheSheet() {
        fun a(ev: String) = AlertInfo(ev, ev, "", "", "", "", "", "")
        assertEquals(listOf("Tornado Warning"), Logic.sheetAlerts(listOf(a("Tornado Watch"), a("Tornado Warning"), a("Special Weather Statement"))).map { it.event })
        assertTrue(Logic.sheetAlerts(listOf(a("Tornado Watch"), a("Wind Advisory"), a("Special Weather Statement"))).isEmpty())
    }

    // ---------------- Q5/Q7: Message 5 (VCP) ----------------
    @Test fun vcpFromMessage5MatchesRadials() {
        val f = File(Fix.L2, "l3cases/KTLX20240428_024012_V06"); Fix.require("KTLX SAILS 2024-04-28", f.isFile)
        val p = L2.Parser(keepEl = { kotlin.math.abs(it - 0.5f) < 0.3f }); p.feed(f.readBytes())
        val a = p.vol.vcpEl!!; assertEquals(23, a.size)
        for (c in p.vol.cuts.values) assertEquals("cut ${c.elNum}", a[c.elNum - 1], c.el, 0.1f)
        // the 0.5° cuts (with 2 SAILS repeats, split cuts) are kept, nothing else; no VCP/radial disagreement
        assertEquals(listOf(1, 2, 5, 6, 11, 12, 17, 18), p.vol.cuts.values.filter { it.kept }.map { it.elNum })
        assertEquals(0, p.warnings)
        assertTrue(L2Live.targetDone(p.vol, 0.5f))
    }
    /** Archive II file without its metadata record (no Message 5): header + every other LDM record. */
    private fun withoutMetadata(f: ByteArray): ByteArray { val bb = java.nio.ByteBuffer.wrap(f); val n0 = kotlin.math.abs(bb.getInt(24))
        return f.copyOfRange(0, 24) + f.copyOfRange(24 + 4 + n0, f.size) }
    @Test fun keepDecisionWithAndWithoutVcp() {
        val f = File(v036, "KTLX20261102_111314_V06"); Fix.require("KTLX 11:13 UTC volume", f.isFile)
        val keep = { e: Float -> kotlin.math.abs(e - 0.5f) < 0.3f }
        val withVcp = L2.Parser(keepEl = keep).also { it.feed(f.readBytes()) }.vol
        val a = withVcp.vcpEl!!; val want = a.indices.filter { keep(a[it]) }.map { it + 1 }
        assertEquals(want, withVcp.cuts.values.filter { it.kept }.map { it.elNum })
        // no Message 5: radial 30's elevation decides, same result (the 0.9° cut starts at 0.69° and is still dropped)
        val noVcp = L2.Parser(keepEl = keep).also { it.feed(withoutMetadata(f.readBytes())) }.vol
        assertNull(noVcp.vcpEl); assertFalse(L2Live.targetDone(noVcp, 0.5f))
        assertEquals(want, noVcp.cuts.values.filter { it.kept }.map { it.elNum })
    }
    @Test fun prevPullStopsAfterLastTargetCut() {
        val d = File(v036, "chunks_KTLX_40"); Fix.require("KTLX chunks 40", d.isDirectory)
        val ch = d.listFiles()!!.sortedBy { it.name }.map { it.readBytes() }
        val p = L2.Parser(keepEl = { kotlin.math.abs(it - 0.5f) < 0.3f })
        var n = 0
        for (c in ch) { p.feed(c); n++; if (L2Live.targetDone(p.vol, 0.5f)) break }
        val bytes = ch.take(n).sumOf { it.size }; val all = ch.sumOf { it.size }
        println("Q5: prev stops after $n of ${ch.size} chunks, ${bytes / 1000} of ${all / 1000} kB (${100 * bytes / all} %)")
        assertTrue(n < ch.size); assertTrue("${100 * bytes / all} %", bytes < all / 2)
        val whole = L2.Parser(keepEl = { kotlin.math.abs(it - 0.5f) < 0.3f }).also { q -> ch.forEach { q.feed(it) } }.vol
        assertEquals("every 0.5° sweep is in the prefix", L2.sweepsNear(whole, 0.5f, L2.REF).map { it.t1 }, L2.sweepsNear(p.vol, 0.5f, L2.REF).map { it.t1 })
    }

    // ---------------- Q1 / Q2 / Q4 / Q6 on L2Live ----------------
    private fun chunks(dir: String): Pair<String, List<ByteArray>> { val fs = File(v036, dir).listFiles()!!.sortedBy { it.name }
        return fs[0].name.substring(0, 15).replace('-', '_') to fs.map { it.readBytes() } }
    @Test fun unfinishedNexradRetireIsExtended() = runBlocking {
        Fix.require("KTLX chunks 40–41", File(v036, "chunks_KTLX_40").isDirectory && File(v036, "chunks_KTLX_41").isDirectory)
        val fb = V036Test.FakeBuckets("KTLX"); fb.vols[40] = chunks("chunks_KTLX_40"); fb.vols[41] = chunks("chunks_KTLX_41")
        val full40 = File(v036, "KTLX20261102_111314_V06").readBytes()
        var now = ms("20261102_111400"); val lv = L2Live("KTLX", 0.5f, fb.fetch, fb.text, fb.range, clock = { now })
        // the first 0.5° sweep of volume 40 is in, then the phone sleeps through the rest of the volume
        val p = L2.Parser(keepEl = { kotlin.math.abs(it - 0.5f) < 0.3f }); var k = 0
        for (c in fb.vols.getValue(40).second) { p.feed(c); k++; if (L2.sweepsNear(p.vol, 0.5f, L2.REF).isNotEmpty()) break }
        fb.avail[40] = k; lv.step(); assertEquals(40, lv.cur!!.num)
        now += 20 * 60_000L; fb.avail[40] = fb.vols.getValue(40).second.size; fb.avail[41] = fb.vols.getValue(41).second.size
        lv.step()                                                   // stale → resync to 41; 40 retired unfinished
        val h = lv.hist.values.single(); assertNotNull("unfinished retire keeps its archive URL", h.url); assertNull(h.total)
        assertFalse(h.doneForTarget)
        fb.archive[fb.archiveKey("20261102_111314")] = full40
        lv.backfill(3, spanMs = 3 * 270_000L)
        assertTrue("extended", h.data.size > fb.vols.getValue(40).second.take(k).sumOf { it.size })
        assertTrue(h.doneForTarget); assertEquals(0L, lv.refetched)
        assertTrue("no archive download from byte 0", fb.archiveFetched.isEmpty())
        val full = L2.Parser(keepEl = { kotlin.math.abs(it - 0.5f) < 0.3f }).also { it.feed(full40) }.vol
        assertEquals(L2.sweepsNear(full, 0.5f, L2.REF).size, L2.sweepsNear(h.parser.vol, 0.5f, L2.REF).size)
        assertTrue(lv.log.last(20).any { it.contains("stale") && it.contains("jumped to volume 41") })
    }
    @Test fun volumeBehindPrevComesFromChunks() = runBlocking {
        Fix.require("KTLX chunks 40–42", (40..42).all { File(v036, "chunks_KTLX_$it").isDirectory })
        val fb = V036Test.FakeBuckets("KTLX"); for (v in 40..42) fb.vols[v] = chunks("chunks_KTLX_$v")
        var now = ms("20261102_112400"); val lv = L2Live("KTLX", 0.5f, fb.fetch, fb.text, fb.range, clock = { now })
        for (v in 40..42) fb.avail[v] = fb.vols.getValue(v).second.size
        // r3 (render before prev): the first poll leaves prev for after the first frame; the app then calls pullPrev
        lv.step(); assertEquals(42, lv.cur!!.num); assertTrue(lv.prevPending); assertTrue(lv.pullPrev()); assertEquals(41, lv.prev!!.num)
        assertFalse("prev pulled only through the last 0.5° cut", lv.prev!!.ended)
        lv.backfill(3, spanMs = 3 * 270_000L)                       // archive lists nothing yet
        val h = lv.hist.values.singleOrNull(); assertNotNull("volume 40 from the chunks bucket", h)
        assertTrue(L2.sweepsNear(h!!.parser.vol, 0.5f, L2.REF).isNotEmpty()); assertEquals(0L, lv.archiveBytes)
        // once the archive lists it, nothing is downloaded again
        fb.archive[fb.archiveKey(fb.vols.getValue(40).first)] = File(v036, "KTLX20261102_111314_V06").readBytes()
        lv.backfill(3, spanMs = 3 * 270_000L); assertTrue(fb.archiveFetched.isEmpty()); assertEquals(0L, lv.refetched)
    }
    @Test fun nearIsFifteenSeconds() {
        assertEquals(15_000L, L2Live.NEAR_MS)
    }
    @Test fun versionIs0361() {
        val g = File("build.gradle").readText()
        // v0.3.6.2: the exact version is checked in V0362Test.versionIs0362
        assertTrue(Regex("versionCode (\\d+)").find(g)!!.groupValues[1].toInt() >= 12); assertTrue(Ver.atLeast(BuildConfig.VERSION_NAME, "0.3.6.1"))
        assertTrue(g.contains("applicationId 'com.william.radar.nativeapp'"))
    }
}
