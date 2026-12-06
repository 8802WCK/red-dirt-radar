package com.william.radar.nativeapp

import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.*
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.*

/** v0.3.6.2: before / after of loop frame 5/9 of William's 6:47 PM CT video (Nov 2 2026): TOKC 0.5° REF 6:31:50 PM CT
 *  (cut 14 of TOKC_20261103_002809, a complete 360-radial TDWR Doppler sweep that reaches 89 km).
 *  BEFORE (0.3.6 / 0.3.6.1, what the video showed): the composite frame under it had not loaded, so only the echoes
 *  within 89 km of the radar are drawn, a W–NW arc next to the radar (the "wedge").
 *  AFTER (0.3.6.2): the same sweep over the IEM composite frame of 6:30 PM CT (ridge::USCOMP-N0Q-202611030030, the
 *  frame compFrameFor picks for 6:31:50), which stays loaded. Both at the app's 75 % layer opacity on its dark map
 *  colour; no basemap or labels. Public data only: NWS tgftp TOKC file, IEM composite tiles (fixtures l2/v0362).
 *  Writes /workspace/radar/l2-verify/v0362 (or build/renders/v0362). */
class V0362RenderTest {
    private val out = (if (File("/workspace/radar/l2-verify").isDirectory) File("/workspace/radar/l2-verify/v0362") else File("build/renders/v0362")).apply { mkdirs() }
    private class View(val lat: Double, val lon: Double, val zoom: Double, val wDp: Int, val hDp: Int, val dp: Float) {
        val w = (wDp * dp).roundToInt(); val h = (hDp * dp).roundToInt(); val world = 512.0 * 2.0.pow(zoom) * dp
        fun mx(lo: Double) = (lo + 180) / 360 * world; fun my(la: Double) = (1 - ln(tan(PI / 4 + Math.toRadians(la) / 2)) / PI) / 2 * world
        val cx = mx(lon); val cy = my(lat)
        fun lonAt(px: Double) = (px - w / 2 + cx) / world * 360 - 180
        fun latAt(py: Double) = Math.toDegrees(atan(sinh(PI * (1 - 2 * (py - h / 2 + cy) / world))))
        fun x(lo: Double) = (mx(lo) - cx + w / 2); fun y(la: Double) = (my(la) - cy + h / 2)
    }

    @Test fun frame5BeforeAfter() {
        val vf = File(Fix.L2, "v0362/tgftp/TOKC_20261103_002809.bz2"); val tiles = File(Fix.L2, "v0362/iem/202611030030/9")
        Fix.require("TOKC 6:28 PM CT tgftp file + IEM composite tiles 6:30 PM CT", vf.isFile && tiles.isDirectory)
        val p = L2.Parser(L2Live.keepFor(0.5f)); p.feed(vf.readBytes())
        val c = L2.sweepsNear(p.vol, 0.5f, L2.REF).first { it.elNum == 14 }
        assertTrue(L2.fullSweep(c)); assertTrue(Logic.ct(c.t1).startsWith("6:31"))
        val vw = View(35.40, -97.62, 6.8, 412, 760, 2.625f)
        val t = L2.Tile(vw.latAt(0.0), vw.latAt(vw.h.toDouble()), vw.lonAt(0.0), vw.lonAt(vw.w.toDouble()), vw.w, vw.h)
        val mo = c.radials.first { it.moms[L2.REF] != null }.moms[L2.REF]!!
        L2.render(t, c, L2.REF, p.vol.lat, p.vol.lon, L2.lut(L2.REF, mo), L2.azIndex(c))
        val l2 = BufferedImage(vw.w, vw.h, BufferedImage.TYPE_INT_ARGB).apply { setRGB(0, 0, vw.w, vw.h, t.px, 0, vw.w) }
        val op = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.75f)
        fun frame(withComp: Boolean, top: String, lines: List<String>): BufferedImage {
            val img = BufferedImage(vw.w, vw.h, BufferedImage.TYPE_INT_RGB); val g = img.createGraphics()
            g.color = Color(0x12, 0x15, 0x1b); g.fillRect(0, 0, vw.w, vw.h)
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            if (withComp) { g.composite = op; val n = 512.0
                for (xd in tiles.listFiles()!!) for (yf in xd.listFiles()!!) { val x = xd.name.toInt(); val y = yf.name.removeSuffix(".png").toInt()
                    val im = ImageIO.read(yf) ?: continue
                    fun lonOf(tx: Double) = tx / n * 360 - 180
                    fun latOf(ty: Double) = Math.toDegrees(atan(sinh(PI * (1 - 2 * ty / n))))
                    val x0 = vw.x(lonOf(x.toDouble())); val x1 = vw.x(lonOf(x + 1.0)); val y0 = vw.y(latOf(y.toDouble())); val y1 = vw.y(latOf(y + 1.0))
                    g.drawImage(im, x0.roundToInt(), y0.roundToInt(), (x1 - x0).roundToInt(), (y1 - y0).roundToInt(), null) } }
            g.composite = op; g.drawImage(l2, 0, 0, null); g.composite = AlphaComposite.SrcOver
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON); g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            val dp = vw.dp
            g.color = Color(0x2f, 0x80, 0xff); val r = 6 * dp; g.fill(java.awt.geom.Ellipse2D.Double(vw.x(-97.762) - r, vw.y(35.506) - r, 2.0 * r, 2.0 * r))   // Yukon
            g.color = Color.WHITE; val q = 4 * dp; g.fill(java.awt.geom.Rectangle2D.Double(vw.x(p.vol.lon) - q, vw.y(p.vol.lat) - q, 2.0 * q, 2.0 * q))      // TOKC
            g.color = Color(0, 0, 0, 185); g.fillRect(0, 0, vw.w, (34 * dp).roundToInt()); val bh = ((10 + 15 * lines.size) * dp).roundToInt(); g.fillRect(0, vw.h - bh, vw.w, bh)
            g.color = Color(0xff, 0xd8, 0x4a); g.font = Font(Font.SANS_SERIF, Font.BOLD, (15 * dp).roundToInt()); g.drawString(top, 8 * dp, 23 * dp)
            g.color = Color(0xd0, 0xd8, 0xe8); g.font = Font(Font.SANS_SERIF, Font.PLAIN, (11 * dp).roundToInt())
            lines.forEachIndexed { i, l -> g.drawString(l, 8 * dp, vw.h - bh + (15 * i + 17) * dp) }
            g.dispose(); return img }
        val src = "TOKC 0.5° REF ${Logic.ct(c.t1)}, cut ${c.elNum}: full sweep, ${c.radials.size} radials, reaches ${"%.0f".format(mo.maxRange / 1000.0)} km"
        val b = frame(false, "BEFORE 0.3.6 / 0.3.6.1 · frame 5/9", listOf(src, "composite frame not loaded yet: only echoes within 89 km", "of the radar show (the \"wedge\" in the 6:47 PM CT video)", "white square = TOKC, blue dot = Yukon"))
        val a = frame(true, "AFTER 0.3.6.2 · frame 5/9", listOf(src, "over IEM composite 6:30 PM CT (kept loaded, not rebuilt)", "public data: NWS tgftp TOKC, IEM n0q composite tiles", "white square = TOKC, blue dot = Yukon"))
        ImageIO.write(b, "png", File(out, "frame5_before.png")); ImageIO.write(a, "png", File(out, "frame5_after.png"))
        val sb = BufferedImage(a.width + b.width + 12, a.height, BufferedImage.TYPE_INT_RGB)
        sb.createGraphics().apply { color = Color.BLACK; fillRect(0, 0, sb.width, sb.height); drawImage(b, 0, 0, null); drawImage(a, b.width + 12, 0, null); dispose() }
        ImageIO.write(sb, "png", File(out, "frame5_compare.png"))
        println("frame 5 render: ${out}/frame5_compare.png")
    }
}
