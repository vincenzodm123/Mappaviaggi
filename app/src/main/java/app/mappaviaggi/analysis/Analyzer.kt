package app.mappaviaggi.analysis

import app.mappaviaggi.data.Flight
import app.mappaviaggi.data.Pt
import app.mappaviaggi.data.Src
import app.mappaviaggi.geo.Country
import app.mappaviaggi.geo.World
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

class Trip(
    val start: LocalDate,
    val end: LocalDate,
    val t0: Long,
    val t1: Long,
    val iso2: String,
    var title: String,
    val domestic: Boolean,
    val km: Double,
    val flights: Int,
    val focusLat: Double,
    val focusLon: Double
)

class Leg(val a: Pt, val b: Pt, val km: Double, val flight: Boolean)

/** Linea da disegnare sul globo. h = altezza (solo voli, per l'arco). */
class Line(val lon: FloatArray, val sinLat: FloatArray, val cosLat: FloatArray, val h: FloatArray?, val flight: Boolean)

class Period(
    val year: Int?,
    val countries: Set<String>,
    val trips: List<Trip>,
    val km: Double,
    val flights: Int,
    val worldPct: Double,
    val lines: List<Line>,
    val dots: FloatArray
)

class Analysis(
    val years: List<Int>,
    val all: Period,
    val byYear: Map<Int, Period>,
    val legs: List<Leg>,
    val pts: List<Pt>,
    val homeIso: String,
    val homeName: String
) {
    val trips: List<Trip> get() = all.trips
}

object Analyzer {
    private const val BASE_DAYS = 30 // giorni minimi in un posto per considerarlo "casa"
    private const val BASE_KM = 100.0 // oltre questa distanza da casa sei in viaggio

    fun dist(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double {
        val p1 = Math.toRadians(aLat)
        val p2 = Math.toRadians(bLat)
        val dp = p2 - p1
        val dl = Math.toRadians(bLon - aLon)
        val h = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * 6371.0 * asin(min(1.0, sqrt(h)))
    }

    fun run(pts: List<Pt>, flights: List<Flight>, world: World?): Analysis {
        if (pts.isEmpty()) {
            val empty = Period(null, emptySet(), emptyList(), 0.0, 0, 0.0, emptyList(), FloatArray(0))
            return Analysis(emptyList(), empty, emptyMap(), emptyList(), pts, "", "")
        }
        val zone = ZoneId.systemDefault()
        val n = pts.size
        val day = LongArray(n) { Instant.ofEpochMilli(pts[it].t).atZone(zone).toLocalDate().toEpochDay() }
        val ctry = Array<Country?>(n) { world?.find(pts[it].lat, pts[it].lon) }

        // Paese di casa = quello con più giorni
        val daysByCountry = HashMap<String, HashSet<Long>>()
        for (i in 0 until n) {
            val c = ctry[i] ?: continue
            daysByCountry.getOrPut(c.a3) { HashSet() }.add(day[i])
        }
        val home = daysByCountry.maxByOrNull { it.value.size }?.key
        val homeC = home?.let { world?.byA3?.get(it) }

        // Basi = posti dove passi tanti giorni (es. casa, lavoro, casa dei genitori)
        class Cell {
            var n = 0
            var sLat = 0.0
            var sLon = 0.0
            val days = HashSet<Long>()
        }
        val cells = HashMap<Long, Cell>()
        for (i in 0 until n) {
            val p = pts[i]
            val k = Math.round(p.lat * 4) * 10_000L + Math.round(p.lon * 4)
            val c = cells.getOrPut(k) { Cell() }
            c.n++; c.sLat += p.lat; c.sLon += p.lon; c.days.add(day[i])
        }
        val bases = cells.values.filter { it.days.size >= BASE_DAYS }.map { doubleArrayOf(it.sLat / it.n, it.sLon / it.n) }
        fun baseDist(lat: Double, lon: Double): Double =
            if (bases.isEmpty()) Double.MAX_VALUE else bases.minOf { dist(lat, lon, it[0], it[1]) }

        // Giorni fuori casa
        val away = java.util.TreeSet<Long>()
        for (i in 0 until n) {
            val c = ctry[i]
            val foreign = c != null && home != null && c.a3 != home
            val far = if (bases.isEmpty()) foreign else baseDist(pts[i].lat, pts[i].lon) > BASE_KM
            if (foreign || far) away.add(day[i])
        }

        // Spostamenti (tratti) e voli
        fun flying(t0: Long, t1: Long) = flights.any { it.t0 < t1 && it.t1 > t0 }
        val legs = ArrayList<Leg>()
        var kept = pts[0]
        var prev = pts[0]
        for (i in 1 until n) {
            val p = pts[i]
            if (dist(kept.lat, kept.lon, p.lat, p.lon) >= 3.0) {
                val dd = dist(prev.lat, prev.lon, p.lat, p.lon)
                val hours = (p.t - prev.t) / 3.6e6
                val speed = if (hours > 0) dd / hours else Double.MAX_VALUE
                if (speed > 1100 && dd > 50) continue // dato sbagliato (salto impossibile)
                val flight = dd >= 100 && (flying(prev.t, p.t) || (dd >= 150 && speed >= 220))
                legs.add(Leg(prev, p, dd, flight))
                kept = p
            }
            prev = p
        }

        // Viaggi = giorni fuori casa consecutivi (buchi fino a 1 giorno)
        val groups = ArrayList<LongArray>()
        var gs = -1L
        var ge = -1L
        for (d in away) {
            if (gs < 0) {
                gs = d; ge = d
            } else if (d - ge <= 2) {
                ge = d
            } else {
                groups.add(longArrayOf(gs, ge)); gs = d; ge = d
            }
        }
        if (gs >= 0) groups.add(longArrayOf(gs, ge))

        val trips = ArrayList<Trip>()
        var idx = 0
        for (g in groups) {
            while (idx < n && day[idx] < g[0]) idx++
            var j = idx
            val counts = HashMap<String, Int>()
            var best = -1.0
            var fLat = pts[idx.coerceAtMost(n - 1)].lat
            var fLon = pts[idx.coerceAtMost(n - 1)].lon
            while (j < n && day[j] <= g[1]) {
                val c = ctry[j]
                if (c != null && c.a3 != home) counts[c.a3] = (counts[c.a3] ?: 0) + 1
                val bd = if (bases.isEmpty()) 0.0 else baseDist(pts[j].lat, pts[j].lon)
                if (bd > best) {
                    best = bd; fLat = pts[j].lat; fLon = pts[j].lon
                }
                j++
            }
            val t0 = LocalDate.ofEpochDay(g[0]).atStartOfDay(zone).toInstant().toEpochMilli()
            val t1 = LocalDate.ofEpochDay(g[1] + 1).atStartOfDay(zone).toInstant().toEpochMilli()
            val tripLegs = legs.filter { it.b.t in t0 until t1 }
            val km = tripLegs.sumOf { it.km }
            val nFlights = tripLegs.count { it.flight }
            val foreign = counts.entries.sortedByDescending { it.value }.mapNotNull { world?.byA3?.get(it.key) }
            val trip = if (foreign.isNotEmpty()) {
                val top = foreign.first()
                // Il punto "focus" va nel paese principale
                Trip(
                    LocalDate.ofEpochDay(g[0]), LocalDate.ofEpochDay(g[1]), t0, t1, top.iso2,
                    foreign.take(3).joinToString(" · ") { it.name }, false, km, nFlights, fLat, fLon
                )
            } else {
                Trip(
                    LocalDate.ofEpochDay(g[0]), LocalDate.ofEpochDay(g[1]), t0, t1, homeC?.iso2 ?: "",
                    homeC?.name ?: "Viaggio", true, km, nFlights, fLat, fLon
                )
            }
            trips.add(trip)
            idx = j
        }
        trips.sortByDescending { it.t0 }

        // Periodi: tutti gli anni + uno per anno
        val yearArr = IntArray(n) { LocalDate.ofEpochDay(day[it]).year }
        val years = yearArr.toSet().sortedDescending()
        fun period(y: Int?): Period {
            val countries = HashSet<String>()
            for (i in 0 until n) if (y == null || yearArr[i] == y) ctry[i]?.let { countries.add(it.a3) }
            val yl = if (y == null) legs else legs.filter { Instant.ofEpochMilli(it.b.t).atZone(zone).year == y }
            val ytrips = if (y == null) trips else trips.filter { it.start.year == y }
            val area = countries.sumOf { world?.byA3?.get(it)?.area ?: 0.0 }
            val pct = if (world != null && world.totalArea > 0) area / world.totalArea * 100 else 0.0
            val dotIdx = (0 until n).filter { (y == null || yearArr[it] == y) && pts[it].src != Src.TIMELINE }
            return Period(
                y, countries, ytrips, yl.sumOf { it.km }, yl.count { it.flight }, pct,
                buildLines(yl), buildDots(dotIdx.map { pts[it] })
            )
        }
        val all = period(null)
        val byYear = years.associateWith { period(it) }
        return Analysis(years, all, byYear, legs, pts, homeC?.iso2 ?: "", homeC?.name ?: "")
    }

    /** Linee e punti di un singolo viaggio. */
    fun detail(a: Analysis, t: Trip): Pair<List<Line>, FloatArray> {
        val pad = 12 * 3_600_000L
        val legs = a.legs.filter { it.b.t >= t.t0 - pad && it.a.t <= t.t1 + pad }
        val pts = a.pts.filter { it.t in t.t0 until t.t1 && it.src != Src.TIMELINE }
        return buildLines(legs) to buildDots(pts)
    }

    private fun buildDots(pts: List<Pt>): FloatArray {
        val seen = HashSet<Long>()
        val out = ArrayList<Float>()
        for (p in pts) {
            val k = Math.round(p.lat * 10) * 100_000L + Math.round(p.lon * 10)
            if (!seen.add(k)) continue
            val la = Math.toRadians(p.lat)
            out.add(Math.toRadians(p.lon).toFloat()); out.add(sin(la).toFloat()); out.add(cos(la).toFloat())
        }
        return out.toFloatArray()
    }

    private fun buildLines(legs: List<Leg>): List<Line> {
        val out = ArrayList<Line>()
        val cur = ArrayList<Pt>()
        fun flush() {
            if (cur.size >= 2) out.add(groundLine(cur))
            cur.clear()
        }
        for (l in legs) {
            if (l.flight) {
                flush()
                out.add(flightLine(l))
                continue
            }
            val last = cur.lastOrNull()
            if (last == null || dist(last.lat, last.lon, l.a.lat, l.a.lon) > 5.0) {
                flush()
                cur.add(l.a)
            }
            cur.add(l.b)
        }
        flush()
        return out
    }

    private fun groundLine(p: List<Pt>): Line {
        val lo = FloatArray(p.size)
        val sl = FloatArray(p.size)
        val cl = FloatArray(p.size)
        for (k in p.indices) {
            val la = Math.toRadians(p[k].lat)
            lo[k] = Math.toRadians(p[k].lon).toFloat(); sl[k] = sin(la).toFloat(); cl[k] = cos(la).toFloat()
        }
        return Line(lo, sl, cl, null, false)
    }

    /** Arco di cerchio massimo, sollevato al centro. */
    private fun flightLine(l: Leg): Line {
        val steps = 48
        val la1 = Math.toRadians(l.a.lat); val lo1 = Math.toRadians(l.a.lon)
        val la2 = Math.toRadians(l.b.lat); val lo2 = Math.toRadians(l.b.lon)
        val x1 = cos(la1) * cos(lo1); val y1 = cos(la1) * sin(lo1); val z1 = sin(la1)
        val x2 = cos(la2) * cos(lo2); val y2 = cos(la2) * sin(lo2); val z2 = sin(la2)
        val dot = (x1 * x2 + y1 * y2 + z1 * z2).coerceIn(-1.0, 1.0)
        val om = Math.acos(dot)
        val peak = (0.02 + l.km / 40000.0).coerceAtMost(0.12).toFloat()
        val lo = FloatArray(steps + 1)
        val sl = FloatArray(steps + 1)
        val cl = FloatArray(steps + 1)
        val h = FloatArray(steps + 1)
        for (k in 0..steps) {
            val f = k.toDouble() / steps
            val (x, y, z) = if (om < 1e-6) Triple(x1, y1, z1) else {
                val a = sin((1 - f) * om) / sin(om)
                val b = sin(f * om) / sin(om)
                Triple(a * x1 + b * x2, a * y1 + b * y2, a * z1 + b * z2)
            }
            val lat = atan2(z, sqrt(x * x + y * y))
            lo[k] = atan2(y, x).toFloat()
            sl[k] = sin(lat).toFloat()
            cl[k] = cos(lat).toFloat()
            h[k] = (peak * sin(PI * f)).toFloat()
        }
        return Line(lo, sl, cl, h, true)
    }
}
