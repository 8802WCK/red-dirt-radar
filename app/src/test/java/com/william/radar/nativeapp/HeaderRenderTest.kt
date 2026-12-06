package com.william.radar.nativeapp

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.abs

/** v0.3.1: renders the real StatusHeader composable at Pixel 11 XL Pro size (448x997 dp, xxhdpi = 1344x2991 px) over a
 *  MapLibre render of the same scene, collapsed and expanded. Header data comes from archived/recorded public NOAA files;
 *  only "now" is simulated (2-3 min after the newest scan) so ages read like a live session. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w448dp-h997dp-xxhdpi")
class HeaderRenderTest {
    @get:Rule val rule = createComposeRule()
    private val out = File("/workspace/radar/l2-verify/v031")

    @Composable private fun Screen(backdrop: String, s: HeaderState, expanded: Boolean) {
        val bmp = BitmapFactory.decodeFile(backdrop).asImageBitmap()
        Box(Modifier.fillMaxSize()) {
            Image(bmp, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            // 36 dp = Pixel status bar (Robolectric reports no system-bar insets); 8/4 dp = MainActivity overlay padding
            StatusHeader(s, expanded, false, {}, {}, Modifier.padding(top = 36.dp).padding(horizontal = 8.dp, vertical = 4.dp))
        }
    }
    private val shot = mutableStateOf<Triple<String, HeaderState, Boolean>?>(null)
    private var started = false
    private fun shoot(backdrop: String, s: HeaderState, expanded: Boolean, name: String) {
        shot.value = Triple(backdrop, s, expanded)
        if (!started) { started = true; rule.setContent { shot.value?.let { (b, st, e) -> key(b, st, e) { Screen(b, st, e) } } } }
        rule.waitForIdle()
        val b = rule.onRoot().captureToImage().asAndroidBitmap()
        File(out, name).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("HeaderRender $name ${b.width}x${b.height}")
        assertTrue(b.width == 1344)
    }

    /** Norman case (KTLX 9:55 PM CT, 26 Feb 2023) over the map_new.png render of the same scan: meso pill from the real NMD. */
    private fun normanState(): HeaderState? {
        val f = File("${Fix.L2}/l3cases/KTLX20230227_035534_V06"); val l3 = "${Fix.L3}/norman/TLX_%s_2023_02_27_03_55_34"
        if (!f.exists() || !File(l3.format("NST")).exists()) return null
        val v = L2.Parser(L2Live.keepFor(0.5f)).also { it.feed(f.readBytes()) }.vol
        val c = v.cuts.values.filter { abs(it.el - 0.5f) < 0.3f && it.radials.any { r -> r.moms[L2.REF] != null } }.minBy { it.elNum }
        val sti = L3.decode(File(l3.format("NST")).readBytes()); val md = L3.decode(File(l3.format("NMD")).readBytes())
        val meso = md.features.count { it.kind == "MDA" || it.kind == "MDA elev" }
        val now = c.t1 + 2 * 60_000L + 10_000L
        val chips = listOf(Logic.Feed("L2 REF %.1f°".format(c.el), c.t1, 10, radar = true) to true,
            Logic.Feed("Tracks ${sti.tracks.size}", sti.volTimeMs, 12) to true)
        val notes = listOf("NWS KTLX storm tracks · volume ${Logic.ct(sti.volTimeMs)} · ${sti.tracks.size} cells · TVS/ETVS n/a · mesocyclones $meso" to 0xFFB8C2D6)
        return HeaderState("KTLX", "Oklahoma City, OK", "REF %.1f°".format(c.el), c.t1, c.t1, 0, 1,
            Logic.health(chips.map { it.first }, now), emptyList(), 0, meso, chips, notes, now)
    }

    /** TOKC loop recorded tonight from NWS tgftp (10 files 11:45 PM-12:39 AM CT): frame 7 of the loop on screen. */
    private fun tokcState(): HeaderState? {
        val dir = File("${Fix.L2}/tokc/series"); if (!dir.isDirectory) return null
        val files = dir.listFiles { x -> x.name.endsWith(".bz2") }!!.sortedBy { it.name }
        val all = files.flatMap { fl -> L2.sweepsNear(L2.Parser().also { it.feed(fl.readBytes()) }.vol, 0.5f, L2.REF) }.sortedBy { it.t1 }.distinctBy { it.t1 / 30_000 }
        val newest = all.last().t1
        val loop = all.filter { newest - it.t1 <= L2Live.LOOP_MAX_SPAN_MS }
        val times = loop.map { it.t1 }; val idx = loop.size - 3; val shown = loop[idx]
        val now = newest + 2 * 60_000L + 30_000L
        val chips = listOf(Logic.Feed("TOKC REF %.1f°".format(shown.el), newest, Logic.radarOkMin(times), radar = true) to true)
        val notes = listOfNotNull(Logic.loopNote(times, "TOKC", 0.5f, true)?.let { it to 0xFF9AD0FF },
            Logic.tdwrNote("TOKC", newest, null) to 0xFF9AD0FF)
        return HeaderState("TOKC", "Oklahoma City TDWR, OK", "REF %.1f°".format(shown.el), shown.t1, newest, idx, loop.size,
            Logic.health(chips.map { it.first }, now), emptyList(), 0, 0, chips, notes, now)
    }

    @Test fun renderHeaders() {
        val norman = normanState(); val tokc = tokcState()
        assumeTrue("header screenshot backdrops not on this machine (box-only render)", norman != null && tokc != null && File(out, "map_new.png").exists() && File(out, "web/backdrop_yukon_dark.png").exists())
        shoot(File(out, "web/backdrop_yukon_dark.png").path, tokc!!, false, "header_collapsed.png")
        shoot(File(out, "web/backdrop_yukon_dark.png").path, tokc, true, "header_expanded.png")
        shoot(File(out, "map_new.png").path, norman!!, false, "header_norman_meso_collapsed.png")
        shoot(File(out, "map_new.png").path, norman, true, "header_norman_meso_expanded.png")
    }
}
