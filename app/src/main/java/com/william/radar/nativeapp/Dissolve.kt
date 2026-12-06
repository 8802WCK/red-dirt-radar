package com.william.radar.nativeapp

import org.json.JSONArray
import org.json.JSONObject
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.Geometry
import org.locationtech.jts.geom.GeometryFactory
import org.locationtech.jts.geom.LinearRing
import org.locationtech.jts.geom.Polygon
import org.locationtech.jts.operation.union.UnaryUnionOp
import org.locationtech.jts.simplify.TopologyPreservingSimplifier

/** v0.3.6 (William's 3:59 PM CT screenshot): a zone-based alert (Tornado Watch: 47 Oklahoma counties) was drawn as one
 *  outline per county, a grid of yellow lines over half the map. The county zones are dissolved into the alert's outer
 *  boundary. NWS county shapes are simplified one by one, so neighbours do not share exact edges: a small close
 *  (grow by EPS, union, shrink by EPS) removes the slivers that would otherwise leave interior lines. */
object Dissolve {
    /** ≈ 150 m in latitude: bigger than the gaps between neighbouring NWS county shapes, far smaller than a county. */
    const val EPS = 0.0015
    /** Holes smaller than this (deg², ≈ 3 km²) are slivers, not excluded counties. */
    const val MIN_HOLE = 0.0003
    private val gf = GeometryFactory()

    private fun ring(a: JSONArray): LinearRing? {
        val c = (0 until a.length()).map { val p = a.getJSONArray(it); Coordinate(p.getDouble(0), p.getDouble(1)) }.toMutableList()
        if (c.size < 3) return null
        if (c.first() != c.last()) c += Coordinate(c.first())
        return if (c.size < 4) null else gf.createLinearRing(c.toTypedArray())
    }
    private fun poly(rings: JSONArray): Polygon? {
        val shell = ring(rings.getJSONArray(0)) ?: return null
        val holes = (1 until rings.length()).mapNotNull { ring(rings.getJSONArray(it)) }
        return gf.createPolygon(shell, holes.toTypedArray())
    }
    fun toJts(g: JSONObject): Geometry? = runCatching {
        when (g.optString("type")) {
            "Polygon" -> poly(g.getJSONArray("coordinates"))
            "MultiPolygon" -> g.getJSONArray("coordinates").let { a -> gf.createMultiPolygon((0 until a.length()).mapNotNull { poly(a.getJSONArray(it)) }.toTypedArray()) }
            else -> null } }.getOrNull()?.takeIf { !it.isEmpty }?.let { if (it.isValid) it else it.buffer(0.0) }

    private fun coords(r: org.locationtech.jts.geom.LineString) = JSONArray().also { a -> r.coordinates.forEach { a.put(JSONArray().put(round(it.x)).put(round(it.y))) } }
    private fun round(v: Double) = Math.round(v * 1e5) / 1e5
    private fun polyJson(p: Polygon): JSONArray = JSONArray().also { a -> a.put(coords(p.exteriorRing))
        for (i in 0 until p.numInteriorRing) { val h = p.getInteriorRingN(i); if (gf.createPolygon(h.coordinates).area >= MIN_HOLE) a.put(coords(h)) } }
    fun toJson(g: Geometry): JSONObject? {
        val ps = (0 until g.numGeometries).map { g.getGeometryN(it) }.filterIsInstance<Polygon>().filter { !it.isEmpty }
        return when (ps.size) { 0 -> null
            1 -> JSONObject().put("type", "Polygon").put("coordinates", polyJson(ps[0]))
            else -> JSONObject().put("type", "MultiPolygon").put("coordinates", JSONArray().also { a -> ps.forEach { a.put(polyJson(it)) } }) }
    }
    /** Union of the zone shapes as one GeoJSON geometry; null when nothing usable (the caller keeps the zones). */
    fun union(zones: List<JSONObject>): JSONObject? = runCatching {
        val gs = zones.mapNotNull { toJts(it) }; if (gs.isEmpty()) return null
        val closed = UnaryUnionOp.union(gs.map { it.buffer(EPS, 2) }).buffer(-EPS, 2)
        toJson(TopologyPreservingSimplifier.simplify(closed, EPS / 3))
    }.getOrNull()
    /** Number of outlines (polygons) and holes, for tests/diagnostics. */
    fun parts(g: JSONObject): Pair<Int, Int> = toJts(g)?.let { u -> val ps = (0 until u.numGeometries).map { u.getGeometryN(it) as Polygon }
        ps.size to ps.sumOf { it.numInteriorRing } } ?: (0 to 0)
}
