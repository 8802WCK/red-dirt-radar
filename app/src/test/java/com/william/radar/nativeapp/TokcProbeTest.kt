package com.william.radar.nativeapp
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
/** v0.3.0 groundwork: does the Level II decoder read TDWR TOKC files from tgftp (Archive II "AR2V0008", bzip2 LDM records)? */
class TokcProbeTest {
    @Test fun probe() {
        val f = File("${Fix.L2}/tokc").listFiles { x -> x.name.startsWith("TOKC_") }?.maxOrNull(); Fix.require(f != null)
        val p = L2.Parser(); p.feed(f!!.readBytes()); val v = p.vol
        println("TOKC ${f.name}: icao ${v.icao} lat ${v.lat} lon ${v.lon} h ${v.heightM} vcp ${v.vcp} records ${p.records} cuts ${v.cuts.size} complete ${v.complete}")
        for (c in v.cuts.values) { val r = c.radials.firstOrNull(); val m = r?.moms
            println("  cut ${c.elNum} el ${"%.2f".format(c.el)} radials ${c.radials.size} complete ${c.complete} moments ${c.momentNames} nyq ${r?.nyq} azRes ${r?.azRes} " +
                (m?.mapIndexedNotNull { i, mo -> mo?.let { "${L2.MOMENTS[i]}:ng ${it.ng} first ${it.first} gs ${it.gs} max ${it.maxRange / 1000} km" } }?.joinToString(" | ") ?: "")) }
    }
}
