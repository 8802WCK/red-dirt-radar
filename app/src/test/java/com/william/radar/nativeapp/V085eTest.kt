package com.william.radar.nativeapp

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 0.8.5 (item 10): William's 0.8.4 never rang for the 4:56 PM Tornado Warning (Canadian / Oklahoma, OK) at Yukon while
 *  Severe Thunderstorm Warnings at 4:37 and 5:01 did. The real polygon and point, with an earlier SVR already seen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class V085eTest {
    private val torId = "urn:oid:2.49.0.1.840.0.e0e2a731ad70e25530fc72be82b7311d7ec24983.001.1"
    private val svrId = "urn:oid:2.49.0.1.840.0.5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a5a.001.1"
    private val home = AlertWatch.Point("home", "Home (Yukon)", 35.5067, -97.7625)
    private val poly = "[[[-97.76,35.39],[-97.8,35.49],[-97.58,35.62],[-97.44,35.51],[-97.57,35.43],[-97.76,35.39]]]"
    private fun feat(id: String, event: String, vtec: String, sent: String, exp: String, geo: String = poly, extra: String = "") = JSONObject("""
        {"id":"$id","type":"Feature","geometry":{"type":"Polygon","coordinates":$geo},
         "properties":{"id":"$id","event":"$event","messageType":"Alert","sent":"$sent","effective":"$sent","expires":"$exp",
           "headline":"$event issued","parameters":{"VTEC":["$vtec"]$extra}}}""")
    private val tor = feat(torId, "Tornado Warning", "/O.NEW.KOUN.TO.W.0098.261205T2256Z-261205T2330Z/", "2026-12-05T16:56:00-06:00", "2026-12-05T17:30:00-06:00",
        extra = ""","tornadoDetection":["RADAR INDICATED"]""")
    private val svr = feat(svrId, "Severe Thunderstorm Warning", "/O.NEW.KOUN.SV.W.0310.261205T2237Z-261205T2315Z/", "2026-12-05T16:37:00-06:00", "2026-12-05T17:15:00-06:00",
        extra = ""","thunderstormDamageThreat":["CONSIDERABLE"]""")
    private val t0 = Logic.isoMs("2026-12-05T17:01:30-06:00")!!
    private val events = AlertWatch.notifyEvents(true)
    private fun poll(features: List<JSONObject>, prev: AlertWatch.Seen, now: Long = t0) =
        AlertWatch.decide(AlertWatch.mergeScans(listOf(AlertWatch.scanPoint(features, home, now, events))), prev, now, 0L)

    @Test fun theYukonPointIsInsideTheRealPolygon() {
        assertTrue(Logic.geomContains(tor.getJSONObject("geometry"), 35.5067, -97.7625))
    }
    @Test fun aTornadoWarningRingsLoudAfterAnEarlierSvrWasAnnounced() {
        // an SVR rings and is remembered; the TOR is issued (16:56) and first seen one minute later: no cooldown, same poll
        val first = poll(listOf(svr), AlertWatch.Seen(), Logic.isoMs("2026-12-05T16:55:30-06:00")!!)
        assertEquals(listOf(svrId), first.ring.map { it.alertId })
        // later polls: the SVR is still active and the new TOR appears
        val v = poll(listOf(svr, tor), first.seen, Logic.isoMs("2026-12-05T16:56:30-06:00")!!)
        val torHit = v.ring.firstOrNull { it.alertId == torId }
        assertNotNull("the Tornado Warning rings (ring=${v.ring.map { it.event }}, silent refresh=${v.refresh.map { it.event }})", torHit)
        assertTrue("loud (the tornado channel)", torHit!!.loud)
        assertTrue("never a silent refresh", v.refresh.none { it.alertId == torId })
        assertEquals("tornado first", torId, v.ring.first().alertId)
    }
    @Test fun aBlockedTornadoChannelFallsBackToTheWarningsChannel() {
        assertEquals(AlertBg.CH_WARN, AlertBg.channelFor(loud = true, torChannelUsable = false))
        assertEquals(AlertBg.CH_TOR, AlertBg.channelFor(loud = true, torChannelUsable = true))
        assertEquals(AlertBg.CH_WARN, AlertBg.channelFor(loud = false, torChannelUsable = true))
    }
}

/** 0.8.5 (item 10, latency): the notification poll follows every in-app alert refresh at once. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class V085eLatencyTest {
    @Test fun everyInAppAlertRefreshIsFollowedByTheNotificationPoll() = kotlinx.coroutines.runBlocking {
        val vm = RadarVm(); var polls = 0
        vm.notifyPoll = { polls++ }
        vm.alertsTick { "{}" to 0 }; vm.alertsTick { "{}" to 0 }
        assertEquals("one notification poll per in-app refresh", 2, polls)
        // a failed in-app refresh still lets the notification poll run, and a failing poll never breaks the refresh
        vm.alertsTick { throw java.io.IOException("offline") }
        assertEquals(3, polls)
        vm.notifyPoll = { throw IllegalStateException("poll failed") }
        vm.alertsTick { "{}" to 1 }
        Unit
    }
}
