package app.mappaviaggi.analysis

import app.mappaviaggi.data.Flight
import app.mappaviaggi.data.Pt
import app.mappaviaggi.data.Src
import app.mappaviaggi.geo.Country
import app.mappaviaggi.geo.Region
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
    val focusLon: Double,
    val countries: Set<String>
)

class Leg(val a: Pt, val b: Pt, val km: Double, val flight: Boolean)

/** Linea da disegnare sul globo. h = altezza (solo voli, per l'arco). */
class Line(
    val lon: FloatArray,
    val sinLat: FloatArray,
    val cosLat: FloatArray,
    val h: FloatArray?,
    val flight: Boolean,
    val faint: Boolean = false
)

/** Cosa disegnare sul globo: linee, segnaposto dei luoghi e puntini delle foto. */
class Drawing(
    val lines: List<Line>,
    val pins: FloatArray,
    val dots: FloatArray,
    val fine: FloatArray = FloatArray(0), // tutti i punti, per lo zoom sulla città
    val pinLatLon: DoubleArray = DoubleArray(0)
) {
    companion object {
        val EMPTY = Drawing(emptyList(), FloatArray(0), FloatArray(0))
    }
}

/** Un posto dove passi tanti giorni: candidato a residenza/domicilio. */
class Place(val lat: Double, val lon: Double, val days: Int, val country: Country?)

/** Casa scelta dall'utente. type: 0 residenza, 1 domicilio, 2 abituale */
class Home(val lat: Double, val lon: Double, val type: Int, val name: String)

class Period(
    val year: Int?,
    val month: Int?,
    val countries: Set<String>,
    val countryDays: List<Pair<Country, Int>>,
    val regionDays: Map<String, List<Pair<Region, Int>>>,
    val trips: List<Trip>,
    val km: Double,
    val flights: Int,
    val flightKm: Double,
    val worldPct: Double,
    val drawing: Drawing,
    val places: Int
)

class Analysis(
    val years: List<Int>,
    val months: Map<Int, List<Int>>,
    val legs: List<Leg>,
    val pts: List<Pt>,
    val flights: List<Flight>,
    val trips: List<Trip>,
    val candidates: List<Place>,
    val homeA3: String?,
    internal val ym: IntArray,
    internal val day: LongArray,
    internal val ctry: Array<Country?>,
    internal val reg: Array<Region?>,
    internal val world: World?
)

object Analyzer {
    private const val BASE_DAYS = 30 // giorni minimi in un posto per considerarlo "casa" (automatico)
    private const val BASE_KM = 100.0 // oltre questa distanza da casa sei in viaggio

    fun dist(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double {
        val p1 = Math.toRadians(aLat)
        val p2 = Math.toRadians(bLat)
        val dp = p2 - p1
        val dl = Math.toRadians(bLon - aLon)
        val h = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * 6371.0 * asin(min(1.0, sqrt(h)))
    }

    fun run(pts: List<Pt>, flights: List<Flight>, world: World?, homes: List<Home>): Analysis {
        val zone = ZoneId.systemDefault()
        val n = pts.size
        val day = LongArray(n) { Instant.ofEpochMilli(pts[it].t).atZone(zone).toLocalDate().toEpochDay() }
        val ym = IntArray(n) { LocalDate.ofEpochDay(day[it]).let { d -> d.year * 100 + d.monthValue } }
        val ctry = Array<Country?>(n) { world?.find(pts[it].lat, pts[it].lon) }
        val regs = world?.regions
        val reg = Array<Region?>(n) { i -> ctry[i]?.let { c -> regs?.find(pts[i].lat, pts[i].lon, c.a3) } }

        // Posti frequenti (celle di circa 25 km)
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
        val candidates = cells.values.sortedByDescending { it.days.size }.take(12).map {
            val la = it.sLat / it.n
            val lo = it.sLon / it.n
            Place(la, lo, it.days.size, world?.find(la, lo))
        }

        // Case: quelle scelte dall'utente, altrimenti automatiche
        val bases: List<DoubleArray> = if (homes.isNotEmpty()) {
            homes.map { doubleArrayOf(it.lat, it.lon) }
        } else {
            cells.values.filter { it.days.size >= BASE_DAYS }.map { doubleArrayOf(it.sLat / it.n, it.sLon / it.n) }
        }
        fun baseDist(lat: Double, lon: Double): Double =
            if (bases.isEmpty()) Double.MAX_VALUE else bases.minOf { dist(lat, lon, it[0], it[1]) }

        // Paese di casa: quello della residenza, altrimenti quello con più giorni
        val resHome = homes.firstOrNull { it.type == 0 } ?: homes.firstOrNull()
        val home: String? = resHome?.let { world?.find(it.lat, it.lon)?.a3 } ?: kotlin.run {
            val daysByCountry = HashMap<String, HashSet<Long>>()
            for (i in 0 until n) {
                val c = ctry[i] ?: continue
                daysByCountry.getOrPut(c.a3) { HashSet() }.add(day[i])
            }
            daysByCountry.maxByOrNull { it.value.size }?.key
        }
        val homeC = home?.let { world?.byA3?.get(it) }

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
        if (n > 0) {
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
            if (idx >= n) break
            var j = idx
            val counts = HashMap<String, Int>()
            val all = HashSet<String>()
            var best = -1.0
            var fLat = pts[idx].lat
            var fLon = pts[idx].lon
            while (j < n && day[j] <= g[1]) {
                val c = ctry[j]
                if (c != null && c.a3 != home) counts[c.a3] = (counts[c.a3] ?: 0) + 1
                if (c != null) all.add(c.a3)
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
                Trip(
                    LocalDate.ofEpochDay(g[0]), LocalDate.ofEpochDay(g[1]), t0, t1, foreign.first().iso2,
                    foreign.take(3).joinToString(" · ") { it.name }, false, km, nFlights, fLat, fLon, all
                )
            } else {
                Trip(
                    LocalDate.ofEpochDay(g[0]), LocalDate.ofEpochDay(g[1]), t0, t1, homeC?.iso2 ?: "",
                    homeC?.name ?: "Viaggio", true, km, nFlights, fLat, fLon, all
                )
            }
            trips.add(trip)
            idx = j
        }
        trips.sortByDescending { it.t0 }

        val months = HashMap<Int, MutableSet<Int>>()
        for (v in ym.distinct()) months.getOrPut(v / 100) { HashSet() }.add(v % 100)
        val years = months.keys.sortedDescending()
        return Analysis(
            years, months.mapValues { it.value.sorted() }, legs, pts, flights, trips, candidates, home,
            ym, day, ctry, reg, world
        )
    }

    /** Statistiche e disegno per tutto, un anno o un mese. */
    fun period(a: Analysis, year: Int?, month: Int?): Period {
        val zone = ZoneId.systemDefault()
        fun match(v: Int) = (year == null || v / 100 == year) && (month == null || v % 100 == month)
        fun matchDate(d: LocalDate) = match(d.year * 100 + d.monthValue)
        val idx = a.pts.indices.filter { match(a.ym[it]) }
        val sub = idx.map { a.pts[it] }
        val daysBy = HashMap<String, HashSet<Long>>()
        val regDays = HashMap<Region, HashSet<Long>>()
        for (i in idx) {
            val c = a.ctry[i] ?: continue
            daysBy.getOrPut(c.a3) { HashSet() }.add(a.day[i])
            a.reg[i]?.let { r -> regDays.getOrPut(r) { HashSet() }.add(a.day[i]) }
        }
        val regionDays = regDays.entries.groupBy { it.key.a3 }
            .mapValues { (_, l) -> l.map { it.key to it.value.size }.sortedByDescending { it.second } }
        val countryDays = daysBy.entries.mapNotNull { e -> a.world?.byA3?.get(e.key)?.let { it to e.value.size } }
            .sortedByDescending { it.second }
        val countries = daysBy.keys.toSet()
        val legs = if (year == null) a.legs else a.legs.filter { matchDate(Instant.ofEpochMilli(it.b.t).atZone(zone).toLocalDate()) }
        val trips = if (year == null) a.trips else a.trips.filter { matchDate(it.start) || matchDate(it.end) }
        val w = a.world
        val area = countries.sumOf { w?.byA3?.get(it)?.area ?: 0.0 }
        val pct = if (w != null && w.totalArea > 0) area / w.totalArea * 100 else 0.0
        val tr = track(sub, a.flights)
        return Period(
            year, month, countries, countryDays, regionDays, trips, legs.sumOf { it.km }, legs.count { it.flight },
            legs.filter { it.flight }.sumOf { it.km }, pct,
            drawing(tr, sub), tr.second.size / 3
        )
    }

    /** Dove eri in questo giorno negli anni passati: anno -> punto (a metà giornata). */
    fun onThisDay(a: Analysis, today: LocalDate): List<Pair<Int, Pt>> {
        val out = ArrayList<Pair<Int, Pt>>()
        val byYear = HashMap<Int, MutableList<Int>>()
        for (i in a.pts.indices) {
            val d = LocalDate.ofEpochDay(a.day[i])
            if (d.monthValue == today.monthValue && d.dayOfMonth == today.dayOfMonth && d.year < today.year) {
                byYear.getOrPut(d.year) { ArrayList() }.add(i)
            }
        }
        for ((y, l) in byYear) out.add(y to a.pts[l[l.size / 2]])
        return out.sortedByDescending { it.first }
    }

    /** Disegno di un singolo viaggio: traccia tra le tappe + percorso dettagliato sbiadito. */
    fun detail(a: Analysis, t: Trip): Drawing {
        val pad = 12 * 3_600_000L
        val legs = a.legs.filter { it.b.t >= t.t0 - pad && it.a.t <= t.t1 + pad && !it.flight }
        val sub = a.pts.filter { it.t >= t.t0 - pad && it.t < t.t1 + pad }
        val tr = track(sub, a.flights)
        val faint = buildLines(legs).map { Line(it.lon, it.sinLat, it.cosLat, it.h, false, faint = true) }
        val d = drawing(tr, sub)
        return Drawing(faint + d.lines, d.pins, d.dots, d.fine, d.pinLatLon)
    }

    private fun drawing(tr: Pair<List<Line>, FloatArray>, sub: List<Pt>): Drawing {
        val pins = tr.second
        val ll = DoubleArray(pins.size / 3 * 2)
        for (k in 0 until pins.size / 3) {
            ll[2 * k] = Math.toDegrees(atan2(pins[3 * k + 1].toDouble(), pins[3 * k + 2].toDouble()))
            ll[2 * k + 1] = Math.toDegrees(pins[3 * k].toDouble())
        }
        return Drawing(
            tr.first, pins, buildDots(sub.filter { it.src != Src.TIMELINE }, 10.0),
            buildDots(sub, 300.0), ll
        )
    }

    /**
     * Traccia da tappa a tappa: trova i posti dove ti sei fermato (almeno 45 minuti o una foto),
     * li unisce in luoghi (raggio 25 km) e collega i luoghi in ordine di tempo.
     * Ritorna le linee e i segnaposto (lon, sinLat, cosLat).
     */
    fun track(pts: List<Pt>, flights: List<Flight>): Pair<List<Line>, FloatArray> {
        class Stop(val lat: Double, val lon: Double, val t0: Long, val t1: Long)
        val stops = ArrayList<Stop>()
        var sLat = 0.0
        var sLon = 0.0
        var cnt = 0
        var t0 = 0L
        var t1 = 0L
        var photo = false
        fun close() {
            if (cnt > 0 && (t1 - t0 >= 45 * 60_000L || photo)) stops.add(Stop(sLat / cnt, sLon / cnt, t0, t1))
            cnt = 0
        }
        for (p in pts) {
            if (cnt > 0 && dist(sLat / cnt, sLon / cnt, p.lat, p.lon) > 20.0) close()
            if (cnt == 0) {
                sLat = 0.0; sLon = 0.0; t0 = p.t; photo = false
            }
            sLat += p.lat; sLon += p.lon; cnt++; t1 = p.t
            if (p.src != Src.TIMELINE) photo = true
        }
        close()

        // luoghi (griglia per cercare velocemente quelli vicini)
        val places = ArrayList<DoubleArray>()
        val grid = HashMap<Long, MutableList<Int>>()
        fun cell(a: Long, b: Long) = a * 100_000L + b
        fun placeOf(lat: Double, lon: Double): Int {
            val ci = Math.round(lat * 4)
            val cj = Math.round(lon * 4)
            for (di in -1L..1L) for (dj in -1L..1L) {
                grid[cell(ci + di, cj + dj)]?.forEach { k ->
                    if (dist(lat, lon, places[k][0], places[k][1]) < 25.0) return k
                }
            }
            places.add(doubleArrayOf(lat, lon))
            val k = places.size - 1
            grid.getOrPut(cell(ci, cj)) { ArrayList() }.add(k)
            return k
        }
        val ids = stops.map { placeOf(it.lat, it.lon) }

        // collegamenti tra luoghi diversi, senza doppioni
        val edges = LinkedHashMap<Long, Boolean>()
        for (i in 1 until stops.size) {
            val a = ids[i - 1]
            val b = ids[i]
            if (a == b) continue
            val s1 = stops[i - 1]
            val s2 = stops[i]
            val d = dist(places[a][0], places[a][1], places[b][0], places[b][1])
            val h = (s2.t0 - s1.t1) / 3.6e6
            val fast = d >= 150 && (h <= 0 || d / h >= 220)
            val fl = d >= 100 && (fast || flights.any { it.t0 < s2.t0 && it.t1 > s1.t1 })
            val key = minOf(a, b) * 1_000_000L + maxOf(a, b)
            edges[key] = (edges[key] ?: false) || fl
        }
        val lines = edges.map { (key, fl) ->
            val a = places[(key / 1_000_000L).toInt()]
            val b = places[(key % 1_000_000L).toInt()]
            arc(a[0], a[1], b[0], b[1], fl)
        }
        val pins = FloatArray(places.size * 3)
        places.forEachIndexed { k, p ->
            val la = Math.toRadians(p[0])
            pins[3 * k] = Math.toRadians(p[1]).toFloat()
            pins[3 * k + 1] = sin(la).toFloat()
            pins[3 * k + 2] = cos(la).toFloat()
        }
        return lines to pins
    }

    /** Un punto per cella; res = celle per grado (10 = ~10 km, 300 = ~300 m). */
    private fun buildDots(pts: List<Pt>, res: Double): FloatArray {
        val seen = HashSet<Long>()
        val out = ArrayList<Float>()
        for (p in pts) {
            val k = Math.round(p.lat * res) * 10_000_000L + Math.round(p.lon * res)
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
                out.add(arc(l.a.lat, l.a.lon, l.b.lat, l.b.lon, true))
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

    /** Arco di cerchio massimo; se è un volo è sollevato al centro. */
    private fun arc(aLat: Double, aLon: Double, bLat: Double, bLon: Double, flight: Boolean): Line {
        val km = dist(aLat, aLon, bLat, bLon)
        val steps = if (km < 50) 2 else 48
        val la1 = Math.toRadians(aLat); val lo1 = Math.toRadians(aLon)
        val la2 = Math.toRadians(bLat); val lo2 = Math.toRadians(bLon)
        val x1 = cos(la1) * cos(lo1); val y1 = cos(la1) * sin(lo1); val z1 = sin(la1)
        val x2 = cos(la2) * cos(lo2); val y2 = cos(la2) * sin(lo2); val z2 = sin(la2)
        val dot = (x1 * x2 + y1 * y2 + z1 * z2).coerceIn(-1.0, 1.0)
        val om = Math.acos(dot)
        val peak = if (flight) (0.02 + km / 40000.0).coerceAtMost(0.12).toFloat() else 0f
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
        return Line(lo, sl, cl, if (flight) h else null, flight)
    }
}
