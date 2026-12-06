package com.william.radar.nativeapp
import kotlin.math.*
// Harder synthetic: noisy/missing gates in the vortex core (debris, low SNR), RFD surge, Vn 27.8 m/s.
fun reviewHardMain() {
    val vn = 27.8f; val az0 = 270.0; val r0 = 45.0
    var worstApp = 0; var worstL1 = 0
    for (seed in 1..8) for ((vt, holeKm) in listOf(45.0 to 1.5, 60.0 to 2.0, 70.0 to 2.5)) {
        val rnd = java.util.Random(seed.toLong())
        val cx = r0 * sin(Math.toRadians(az0)); val cy = r0 * cos(Math.toRadians(az0))
        fun truth(az: Double, km: Double): Double { val a = Math.toRadians(az); val x = km * sin(a); val y = km * cos(a); val dx = x - cx; val dy = y - cy; val d = hypot(dx, dy)
            val rc = 0.7; val sp = if (d < 1e-6) 0.0 else if (d <= rc) vt * d / rc else vt * rc / d
            // env 20 m/s from 210 + RFD: extra 25 m/s outbound-ish jet SW of vortex
            var u = -20 * sin(Math.toRadians(210.0)) + sp * (-dy / max(d, 1e-6)); var v = -20 * cos(Math.toRadians(210.0)) + sp * (dx / max(d, 1e-6))
            if (dx > -6 && dx < 0 && dy > -6 && dy < 1) { u += 25.0; v -= 5.0 }
            return u * sin(a) + v * cos(a) }
        val c = Cut(1); c.complete = true; c.momentNames += "VEL"; c.maxGates[L2.VEL] = 920; val tr = Array(720) { FloatArray(920) }
        for (i in 0 until 720) { val az = i * 0.5 + 0.25
            val d = ShortArray(920) { g -> val km = 2.0 + g * 0.25; val t = truth(az, km).toFloat(); tr[i][g] = t
                val a = Math.toRadians(az); val dd = hypot(km * sin(a) - cx, km * cos(a) - cy)
                val pNoise = if (dd < holeKm) 0.45 else if (dd < holeKm * 2) 0.15 else 0.02
                if (g < 8) 0 else if (dd < holeKm && rnd.nextDouble() < 0.25) { tr[i][g] = Float.NaN; 0 }
                else if (rnd.nextDouble() < pNoise) { tr[i][g] = Float.NaN; (((rnd.nextDouble() * 2 - 1) * vn) * 2 + 1000).roundToInt().toShort() }
                else { val w = 2 * vn; val al = t - w * ((t / w).roundToInt()); (al * 2 + 1000).roundToInt().toShort() } }
            val moms = arrayOfNulls<Moment>(L2.MOMENTS.size); moms[L2.VEL] = Moment(920, 2000, 250, 2f, 1000f, null, d)
            c.radials += Radial(az.toFloat(), 1, 0L, 1, vn, moms) }
        fun ev(out: Array<FloatArray>): Pair<Int, Int> { var bad = 0; var infl = 0
            for (i in out.indices) for (g in out[i].indices) { val v = out[i][g]; val t = tr[i][g]; if (v.isNaN() || t.isNaN()) continue
                if (abs(v - t) > 0.6) bad++; if (abs(v) > abs(t) + vn) infl++ }; return bad to infl }
        val app = ev(L2.dealias(c)); DA.L1 = true; val l1 = ev(DA.dealias(c) { _, _ -> })
        worstApp = max(worstApp, app.second); worstL1 = max(worstL1, l1.second)
        println("seed $seed vt %2.0f hole %.1f km: APP wrong %5d inflated %5d | L1 wrong %5d inflated %5d".format(vt, holeKm, app.first, app.second, l1.first, l1.second))
    }
    println("worst inflated-gate count: APP $worstApp, L1 $worstL1")
}
