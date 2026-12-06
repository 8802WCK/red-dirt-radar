package com.william.radar.nativeapp

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.*
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.*

/** v0.3.6: before / after render of the watch styling William asked for at 4:00 PM CT (screenshot 3:59 PM CT): the
 *  47-zone Tornado Watch was 47 yellow zone outlines at 1.5 dp + 6 % fill over the radar; now it is one dissolved
 *  outline, 1 dp, 55 % opacity, no fill, drawn under warnings. Base: public KTLX Level II 0.5° REF 3:56 PM CT, NWS alerts
 *  and zone shapes from api.weather.gov at 4:00 PM CT (fixtures l2/v036, l3/v036). Writes to /workspace/radar/l2-verify/v036
 *  (or build/renders/v036 when that folder does not exist). */
class V036RenderTest {
    private val out = (if (File("/workspace/radar/l2-verify").isDirectory) File("/workspace/radar/l2-verify/v036") else File("build/renders/v036")).apply { mkdirs() }
    private class View(val lat: Double, val lon: Double, val zoom: Double, val wDp: Int, val hDp: Int, val dp: Float) {
        val w = (wDp * dp).roundToInt(); val h = (hDp * dp).roundToInt(); val world = 512.0 * 2.0.pow(zoom) * dp
        fun mx(lo: Double) = (lo + 180) / 360 * world; fun my(la: Double) = (1 - ln(tan(PI / 4 + Math.toRadians(la) / 2)) / PI) / 2 * world
        val cx = mx(lon); val cy = my(lat)
        fun x(lo: Double) = (mx(lo) - cx + w / 2).toFloat(); fun y(la: Double) = (my(la) - cy + h / 2).toFloat()
        fun lonAt(px: Double) = (px - w / 2 + cx) / world * 360 - 180
        fun latAt(py: Double) = Math.toDegrees(atan(sinh(PI * (1 - 2 * (py - h / 2 + cy) / world))))
    }
    private fun color(hex: String, a: Float) = Color(hex.removePrefix("#").toInt(16) or 0).let { Color(it.red, it.green, it.blue, (a * 255).roundToInt()) }
    /** Polygon / MultiPolygon → one even-odd path (holes stay holes). */
    private fun path(vw: View, geo: JSONObject): Path2D.Float { val p = Path2D.Float(Path2D.WIND_EVEN_ODD)
        val polys = if (geo.getString("type") == "Polygon") listOf(geo.getJSONArray("coordinates")) else (0 until geo.getJSONArray("coordinates").length()).map { geo.getJSONArray("coordinates").getJSONArray(it) }
        for (poly in polys) for (r in 0 until poly.length()) { val ring = poly.getJSONArray(r)
            for (i in 0 until ring.length()) { val c = ring.getJSONArray(i); val x = vw.x(c.getDouble(0)); val y = vw.y(c.getDouble(1)); if (i == 0) p.moveTo(x, y) else p.lineTo(x, y) }
            p.closePath() }
        return p }
    private fun Graphics2D.line(wDp: Float, dp: Float) { stroke = BasicStroke(wDp * dp, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND) }

    @Test fun watchBeforeAfter() {
        val vf = File(Fix.L2, "v036/KTLX20261102_215655_V06"); val af = File(Fix.L3, "v036/alerts_ok_1600ct.json"); val zf = File(Fix.L3, "v036/zones_1600ct.json")
        Fix.require("KTLX 3:56 PM CT volume + Nov 2 4:00 PM CT alerts", vf.isFile && af.isFile && zf.isFile)
        val p = L2.Parser(L2Live.keepFor(0.5f)); p.feed(vf.readBytes()); val c = L2.sweepsNear(p.vol, 0.5f, L2.REF).first()
        val zones = JSONObject(zf.readText()); val feats = JSONObject(af.readText()).getJSONArray("features").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        fun zone(u: String) = zones.optJSONObject(u)?.let { g -> g.optJSONObject("geometry") ?: g }
        val vw = View(35.55, -97.75, 6.6, 412, 760, 2.625f)
        fun base(): Pair<BufferedImage, Graphics2D> {
            val t = L2.Tile(vw.latAt(0.0), vw.latAt(vw.h.toDouble()), vw.lonAt(0.0), vw.lonAt(vw.w.toDouble()), vw.w, vw.h)
            val mo = c.radials.first { it.moms[L2.REF] != null }.moms[L2.REF]!!
            L2.render(t, c, L2.REF, p.vol.lat, p.vol.lon, L2.lut(L2.REF, mo), L2.azIndex(c))
            val img = BufferedImage(vw.w, vw.h, BufferedImage.TYPE_INT_RGB); val g = img.createGraphics()
            g.color = Color(0x12, 0x15, 0x1b); g.fillRect(0, 0, vw.w, vw.h)
            val ri = BufferedImage(vw.w, vw.h, BufferedImage.TYPE_INT_ARGB); ri.setRGB(0, 0, vw.w, vw.h, t.px, 0, vw.w); g.drawImage(ri, 0, 0, null)
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON); g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            g.color = Color(0x2f, 0x80, 0xff); val r = 6 * vw.dp; g.fill(java.awt.geom.Ellipse2D.Float(vw.x(-97.762) - r, vw.y(35.506) - r, 2 * r, 2 * r))   // Yukon
            return img to g }
        fun caption(g: Graphics2D, top: String, lines: List<String>) { val dp = vw.dp
            g.color = Color(0, 0, 0, 185); g.fillRect(0, 0, vw.w, (34 * dp).roundToInt()); val bh = ((10 + 15 * lines.size) * dp).roundToInt(); g.fillRect(0, vw.h - bh, vw.w, bh)
            g.color = Color(0xff, 0xd8, 0x4a); g.font = Font(Font.SANS_SERIF, Font.BOLD, (15 * dp).roundToInt()); g.drawString(top, 8 * dp, 23 * dp)
            g.color = Color(0xd0, 0xd8, 0xe8); g.font = Font(Font.SANS_SERIF, Font.PLAIN, (11 * dp).roundToInt())
            lines.forEachIndexed { i, l -> g.drawString(l, 8 * dp, vw.h - bh + (15 * i + 17) * dp) } }
        val src = listOf("public NWS: KTLX Level II REF 0.5° ${Logic.ct(c.t1)} · alerts + zones api.weather.gov 4:00 PM CT", "Yukon = blue dot")

        // BEFORE (0.3.5): every alert from its zones, one shape per zone; non-warnings 1.5 dp, full opacity, 6 % fill
        val (bi, bg) = base(); var zoneShapes = 0
        for (f in feats.sortedBy { Logic.alertZ(it.getJSONObject("properties").getString("event")) }) {
            val ev = f.getJSONObject("properties").getString("event"); val col = Logic.alertColor(ev); val warn = ev.endsWith("Warning")
            val geos = f.optJSONObject("geometry")?.let { listOf(it) } ?: f.getJSONObject("properties").optJSONArray("affectedZones")?.let { a -> (0 until a.length()).mapNotNull { zone(a.getString(it)) } } ?: emptyList()
            for (geo in geos) { val sh = path(vw, geo); if (ev == "Tornado Watch") zoneShapes++
                if (!warn) { bg.color = color(col, 0.06f); bg.fill(sh) }
                bg.color = color(col, 1f); bg.line(if (warn) 3f else 1.5f, vw.dp); bg.draw(sh) } }
        caption(bg, "BEFORE v0.3.5 · watches", src + "Tornado Watch: $zoneShapes zone outlines, 1.5 dp, 100 %, 6 % fill")
        bg.dispose(); ImageIO.write(bi, "png", File(out, "watch_before_v035.png"))

        // AFTER (0.3.6): the app's GeoJSON (zones dissolved) and MapStyle classes, layer pairs bottom → top
        val fc = JSONObject(Alerts.collection(feats) { zone(it) }).getJSONArray("features").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        val (ai, ag) = base()
        for ((_, _, whichs) in MapStyle.ALERT_PAIRS) for (f in fc) {
            val ev = f.getJSONObject("properties").getString("event"); val st = MapStyle.alertFor(ev); if (st.which !in whichs) continue
            val sh = path(vw, f.getJSONObject("geometry")); val col = f.getJSONObject("properties").optString("color", Logic.alertColor(ev))
            if (st.fillOpacity > 0f) { ag.color = color(col, st.fillOpacity); ag.fill(sh) }
            ag.color = color(col, st.lineOpacity); ag.line(st.lineWidth, vw.dp); ag.draw(sh) }
        val w = MapStyle.style(MapStyle.Which.WATCH)
        caption(ag, "AFTER v0.3.6 · watches", src + "Tornado Watch: 1 dissolved outline, ${w.lineWidth} dp, ${(w.lineOpacity * 100).roundToInt()} %, no fill, under warnings")
        ag.dispose(); ImageIO.write(ai, "png", File(out, "watch_after_v036.png"))
        val a = ImageIO.read(File(out, "watch_before_v035.png")); val b = ImageIO.read(File(out, "watch_after_v036.png"))
        val sb = BufferedImage(a.width + b.width + 12, a.height, BufferedImage.TYPE_INT_RGB); sb.createGraphics().apply { color = Color.BLACK; fillRect(0, 0, sb.width, sb.height); drawImage(a, 0, 0, null); drawImage(b, a.width + 12, 0, null); dispose() }
        ImageIO.write(sb, "png", File(out, "watch_compare.png"))
        println("watch render: ${out}/watch_compare.png, Tornado Watch zones $zoneShapes → 1, REF ${Logic.ct(c.t1)}")
        assertTrue(zoneShapes > 1); assertTrue(fc.count { it.getJSONObject("properties").getString("event") == "Tornado Watch" } == 1)
    }
}
