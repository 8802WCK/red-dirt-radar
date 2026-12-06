package com.william.radar.nativeapp

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs

/** v0.3.1: exports the archived Norman case (KTLX 0.5° REF, 26 Feb 2023 9:55 PM CT + NWS STI/MDA) exactly as the app
 *  would hand it to MapLibre (same tile layout, same LUT, same storm GeoJSON) so a MapLibre GL JS page can draw it
 *  with the app's layer styles over the OpenFreeMap dark basemap (render: tools/v031_render). */
class V031ExportTest {
    @Test fun exportNormanCase() {
        val f2 = File("${Fix.L2}/l3cases/KTLX20230227_035534_V06"); Fix.require(f2.exists())
        val out = File("/workspace/radar/l2-verify/v031/web").also { it.mkdirs() }
        val v = L2.Parser(L2Live.keepFor(0.5f)).also { it.feed(f2.readBytes()) }.vol
        val c = v.cuts.values.filter { abs(it.el - 0.5f) < 0.3f && it.radials.any { r -> r.moms[L2.REF] != null } }.minBy { it.elNum }
        val mo = c.radials.first { it.moms[L2.REF] != null }.moms[L2.REF]!!
        val lut = L2.lut(L2.REF, mo); val ai = L2.azIndex(c)
        val tiles = L2.layout(v.lat, v.lon)                       // the full-resolution layout the app uses for the newest frame
        val meta = StringBuilder("[")
        tiles.forEachIndexed { i, t ->
            L2.render(t, c, L2.REF, v.lat, v.lon, lut, ai)
            val img = BufferedImage(t.w, t.h, BufferedImage.TYPE_INT_ARGB); img.setRGB(0, 0, t.w, t.h, t.px, 0, t.w)
            ImageIO.write(img, "png", File(out, "l2_$i.png"))
            if (i > 0) meta.append(","); meta.append("{\"i\":$i,\"n\":${t.north},\"s\":${t.south},\"w\":${t.west},\"e\":${t.east}}")
        }
        meta.append("]")
        val l3 = "${Fix.L3}/norman/TLX_%s_2023_02_27_03_55_34"
        val sti = L3.decode(File(l3.format("NST")).readBytes()); val md = L3.decode(File(l3.format("NMD")).readBytes())
        File(out, "tiles.json").writeText(meta.toString())
        File(out, "storms.json").writeText(L3.geojson(sti, null, md, true))
        File(out, "case.json").writeText("{\"radar\":[${v.lon},${v.lat}],\"scan\":\"${Logic.ct(c.t1)}\",\"el\":${c.el},\"cells\":${sti.tracks.size}," +
            "\"meso\":${md.features.count { it.kind == "MDA" || it.kind == "MDA elev" }}}")
        println("V031 export: ${tiles.size} tiles, scan ${Logic.ct(c.t1)}, ${sti.tracks.size} cells")
    }
}
