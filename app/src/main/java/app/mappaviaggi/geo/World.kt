package app.mappaviaggi.geo

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.sqrt
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

class Country(
    val a3: String,
    val iso2: String,
    val name: String,
    val rings: List<DoubleArray>, // lon,lat alternati
    val bbox: DoubleArray, // minLon, minLat, maxLon, maxLat
    val area: Double
) {
    fun contains(lat: Double, lon: Double) = pip(rings, bbox, lat, lon)
}

/** Punto dentro un poligono (pari/dispari su tutti gli anelli, così i buchi funzionano). */
fun pip(rings: List<DoubleArray>, bbox: DoubleArray, lat: Double, lon: Double): Boolean {
    if (lat < bbox[1] || lat > bbox[3] || lon < bbox[0] || lon > bbox[2]) return false
    var inside = false
    for (r in rings) {
        var j = r.size - 2
        var i = 0
        while (i < r.size) {
            val xi = r[i]
            val yi = r[i + 1]
            val xj = r[j]
            val yj = r[j + 1]
            if ((yi > lat) != (yj > lat) && lon < (xj - xi) * (lat - yi) / (yj - yi) + xi) inside = !inside
            j = i
            i += 2
        }
    }
    return inside
}

class Region(val key: String, val a3: String, val name: String, val rings: List<DoubleArray>, val bbox: DoubleArray) {
    fun contains(lat: Double, lon: Double) = pip(rings, bbox, lat, lon)
}

/**
 * Anello già pronto per il disegno: longitudine in radianti, seno e coseno della latitudine.
 * cx, cy, cz, rad = cerchio che lo contiene, per saltare quelli fuori vista.
 */
class RenderRing(val key: String, val lon: FloatArray, val sinLat: FloatArray, val cosLat: FloatArray) {
    val cx: Float
    val cy: Float
    val cz: Float
    val rad: Float

    init {
        var sx = 0.0
        var sy = 0.0
        var sz = 0.0
        for (k in lon.indices) {
            sx += cosLat[k] * cos(lon[k].toDouble()); sy += cosLat[k] * sin(lon[k].toDouble()); sz += sinLat[k].toDouble()
        }
        val n = sqrt(sx * sx + sy * sy + sz * sz).coerceAtLeast(1e-9)
        sx /= n; sy /= n; sz /= n
        var maxA = 0.0
        for (k in lon.indices) {
            val d = sx * cosLat[k] * cos(lon[k].toDouble()) + sy * cosLat[k] * sin(lon[k].toDouble()) + sz * sinLat[k]
            maxA = max(maxA, acos(d.coerceIn(-1.0, 1.0)))
        }
        cx = sx.toFloat(); cy = sy.toFloat(); cz = sz.toFloat(); rad = maxA.toFloat()
    }
}

class Regions(val list: List<Region>) {
    private val byA3 = list.groupBy { it.a3 }
    private val renderCache = HashMap<String, List<RenderRing>>()
    private val cache = HashMap<Long, Region?>()

    fun forCountry(a3: String): List<Region> = byA3[a3] ?: emptyList()

    @Synchronized
    fun render(a3: String): List<RenderRing> = renderCache.getOrPut(a3) {
        forCountry(a3).flatMap { r -> r.rings.map { WorldLoader.toRender(r.key, it) } }
    }

    @Synchronized
    fun find(lat: Double, lon: Double, a3: String): Region? {
        val key = Math.round(lat * 20) * 100_000L + Math.round(lon * 20)
        if (cache.containsKey(key)) return cache[key]
        val r = byA3[a3]?.firstOrNull { it.contains(lat, lon) }
        cache[key] = r
        return r
    }
}

class World(val countries: List<Country>, val render: List<RenderRing>, val renderFine: List<RenderRing>, val regions: Regions?) {
    val totalArea = countries.sumOf { it.area }
    val byA3 = countries.associateBy { it.a3 }
    private val cache = HashMap<Long, Country?>()

    /** Paese che contiene il punto (cache su celle di circa 5 km). */
    @Synchronized
    fun find(lat: Double, lon: Double): Country? {
        val key = Math.round(lat * 20) * 100_000L + Math.round(lon * 20)
        if (cache.containsKey(key)) return cache[key]
        val r = countries.firstOrNull { it.contains(lat, lon) }
        cache[key] = r
        return r
    }
}

object WorldLoader {
    fun load(ctx: Context): World? = try {
        val lookup = parse(ctx.assets.open("ne_50m.geojson").bufferedReader().use { it.readText() })
        val drawSrc = parse(ctx.assets.open("ne_110m.geojson").bufferedReader().use { it.readText() })
        val render = drawSrc.flatMap { c -> c.rings.map { r -> toRender(c.a3, r) } }
        val fine = lookup.flatMap { c -> c.rings.map { r -> toRender(c.a3, r) } }
        World(lookup, render, fine, loadRegions(ctx))
    } catch (e: Exception) {
        null
    }

    private fun loadRegions(ctx: Context): Regions? = try {
        val js = JSONObject(ctx.assets.open("regions.json").bufferedReader().use { it.readText() })
        val arr = js.getJSONArray("r")
        val out = ArrayList<Region>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val a3 = o.getString("a")
            val name = o.getString("n")
            val g = o.getJSONArray("g")
            val rings = ArrayList<DoubleArray>()
            val bb = doubleArrayOf(180.0, 90.0, -180.0, -90.0)
            for (k in 0 until g.length()) {
                val ring = g.getJSONArray(k)
                val d = DoubleArray(ring.length())
                for (m in 0 until ring.length()) d[m] = ring.getDouble(m)
                var m = 0
                while (m + 1 < d.size) {
                    bb[0] = min(bb[0], d[m]); bb[2] = max(bb[2], d[m])
                    bb[1] = min(bb[1], d[m + 1]); bb[3] = max(bb[3], d[m + 1])
                    m += 2
                }
                rings.add(d)
            }
            out.add(Region("$a3|$name", a3, name, rings, bb))
        }
        Regions(out)
    } catch (e: Exception) {
        null
    }

    private fun parse(text: String): List<Country> {
        val feats = JSONObject(text).getJSONArray("features")
        val out = ArrayList<Country>()
        for (i in 0 until feats.length()) {
            val f = feats.getJSONObject(i)
            val p = f.optJSONObject("properties") ?: continue
            val g = f.optJSONObject("geometry") ?: continue
            val a3 = p.optString("ADM0_A3").ifBlank { p.optString("ISO_A3") }
            var iso = p.optString("ISO_A2_EH")
            if (iso.length != 2) iso = p.optString("ISO_A2")
            if (iso.length != 2) iso = ""
            val name = p.optString("NAME_IT").ifBlank { p.optString("NAME") }
            val coords = g.optJSONArray("coordinates") ?: continue
            val polys = ArrayList<JSONArray>()
            when (g.optString("type")) {
                "Polygon" -> polys.add(coords)
                "MultiPolygon" -> for (k in 0 until coords.length()) polys.add(coords.getJSONArray(k))
            }
            val rings = ArrayList<DoubleArray>()
            var area = 0.0
            val bb = doubleArrayOf(180.0, 90.0, -180.0, -90.0)
            for (poly in polys) {
                for (ri in 0 until poly.length()) {
                    val ring = poly.getJSONArray(ri)
                    val arr = DoubleArray(ring.length() * 2)
                    for (k in 0 until ring.length()) {
                        val pt = ring.getJSONArray(k)
                        val x = pt.getDouble(0)
                        val y = pt.getDouble(1)
                        arr[2 * k] = x
                        arr[2 * k + 1] = y
                        bb[0] = min(bb[0], x); bb[1] = min(bb[1], y)
                        bb[2] = max(bb[2], x); bb[3] = max(bb[3], y)
                    }
                    rings.add(arr)
                    val a = ringArea(arr)
                    area += if (ri == 0) a else -a
                }
            }
            if (rings.isNotEmpty()) out.add(Country(a3, iso, name, rings, bb, max(area, 0.0)))
        }
        return out
    }

    /** Area sferica approssimata dell'anello, in km². */
    private fun ringArea(r: DoubleArray): Double {
        var s = 0.0
        val n = r.size / 2
        if (n < 3) return 0.0
        for (k in 0 until n) {
            val k2 = (k + 1) % n
            val lo1 = Math.toRadians(r[2 * k]); val la1 = Math.toRadians(r[2 * k + 1])
            val lo2 = Math.toRadians(r[2 * k2]); val la2 = Math.toRadians(r[2 * k2 + 1])
            s += (lo2 - lo1) * (2 + sin(la1) + sin(la2))
        }
        return abs(s * 6371.0 * 6371.0 / 2.0)
    }

    fun toRender(a3: String, r: DoubleArray): RenderRing {
        val n = r.size / 2
        val lo = FloatArray(n)
        val sl = FloatArray(n)
        val cl = FloatArray(n)
        for (k in 0 until n) {
            lo[k] = Math.toRadians(r[2 * k]).toFloat()
            val la = Math.toRadians(r[2 * k + 1])
            sl[k] = sin(la).toFloat()
            cl[k] = cos(la).toFloat()
        }
        return RenderRing(a3, lo, sl, cl)
    }

    fun flag(iso: String): String {
        if (iso.length != 2) return "🌍"
        val u = iso.uppercase()
        if (!u[0].isLetter() || !u[1].isLetter()) return "🌍"
        return String(Character.toChars(0x1F1E6 + (u[0] - 'A'))) + String(Character.toChars(0x1F1E6 + (u[1] - 'A')))
    }
}
