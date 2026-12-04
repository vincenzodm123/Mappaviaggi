package app.mappaviaggi.ui

import android.app.Application
import android.content.Context
import android.location.Geocoder
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.mappaviaggi.analysis.Analysis
import app.mappaviaggi.analysis.Analyzer
import app.mappaviaggi.analysis.Drawing
import app.mappaviaggi.analysis.Home
import app.mappaviaggi.analysis.Period
import app.mappaviaggi.analysis.Trip
import app.mappaviaggi.data.Collector
import app.mappaviaggi.data.DriveImport
import app.mappaviaggi.data.Importer
import app.mappaviaggi.data.Store
import app.mappaviaggi.geo.World
import app.mappaviaggi.geo.WorldLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class PinInfo(
    val name: String,
    val first: java.time.LocalDate?,
    val last: java.time.LocalDate?,
    val days: Int,
    val photos: List<Uri>
)

class MainVM(app: Application) : AndroidViewModel(app) {
    private val store = Store(app.filesDir)

    var world: World? by mutableStateOf(null)
        private set
    var analysis: Analysis? by mutableStateOf(null)
        private set
    var period: Period? by mutableStateOf(null)
        private set
    var year: Int? by mutableStateOf(null)
        private set
    var month: Int? by mutableStateOf(null)
        private set
    var homes: List<Home> by mutableStateOf(emptyList())
        private set
    var placeNames: Map<String, String> by mutableStateOf(emptyMap())
        private set
    var country: String? by mutableStateOf(null)
        private set
    var moods: Map<Long, Float> by mutableStateOf(emptyMap())
        private set
    var onThisDay: List<Pair<Int, String>> by mutableStateOf(emptyList())
        private set
    var pinInfo: PinInfo? by mutableStateOf(null)
        private set
    var trip: Trip? by mutableStateOf(null)
        private set
    var tripDrawing: Drawing by mutableStateOf(Drawing.EMPTY)
        private set
    var busy: String? by mutableStateOf(null)
        private set
    var titles by mutableIntStateOf(0)
        private set

    val messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    private var firstLoad = true

    private val prefs = app.getSharedPreferences("homes", Context.MODE_PRIVATE)

    init {
        homes = loadHomes()
        viewModelScope.launch {
            busy = "Preparo la mappa…"
            val w = withContext(Dispatchers.IO) {
                store.load()
                WorldLoader.load(getApplication())
            }
            world = w
            if (w == null) messages.tryEmit("Confini dei paesi non trovati")
            reanalyze()
        }
    }

    private fun postBusy(msg: String?) {
        viewModelScope.launch(Dispatchers.Main) { busy = msg }
    }

    private suspend fun reanalyze() {
        busy = "Calcolo viaggi…"
        val h = homes
        val a = withContext(Dispatchers.Default) { Analyzer.run(store.points, store.flights, world, h) }
        analysis = a
        moods = store.moods
        if (country != null && country !in a.ctry.mapNotNull { it?.a3 }.toSet()) country = null
        if (firstLoad || (year != null && year !in a.years)) {
            year = a.years.firstOrNull()
            month = null
            firstLoad = false
        }
        trip = null
        tripDrawing = Drawing.EMPTY
        updatePeriod()
        busy = null
        nameTrips(a)
        namePlaces(a)
        computeOnThisDay(a)
        updateWidget(a)
    }

    fun selectCountry(a3: String?) {
        country = a3
        selectTrip(null)
    }

    private fun computeOnThisDay(a: Analysis) {
        val ctx = getApplication<Application>()
        viewModelScope.launch {
            val list = withContext(Dispatchers.IO) {
                Analyzer.onThisDay(a, java.time.LocalDate.now()).map { (y, p) ->
                    y to (geoName(ctx, p.lat, p.lon) ?: world?.find(p.lat, p.lon)?.name ?: "")
                }
            }
            onThisDay = list.filter { it.second.isNotBlank() }
        }
    }

    private fun geoName(ctx: Context, lat: Double, lon: Double): String? {
        val cache = ctx.getSharedPreferences("places", Context.MODE_PRIVATE)
        val key = placeKey(lat, lon)
        cache.getString(key, null)?.let { return it }
        if (!Geocoder.isPresent()) return null
        val name = try {
            @Suppress("DEPRECATION")
            val ad = Geocoder(ctx, Locale.getDefault()).getFromLocation(lat, lon, 1)?.firstOrNull()
            ad?.locality ?: ad?.subAdminArea ?: ad?.adminArea
        } catch (e: Exception) {
            null
        }
        if (name != null) cache.edit().putString(key, name).apply()
        return name
    }

    // ---------- foto del segnaposto ----------

    fun openPin(index: Int, drawing: Drawing) {
        val ll = drawing.pinLatLon
        if (2 * index + 1 >= ll.size) return
        val lat = ll[2 * index]
        val lon = ll[2 * index + 1]
        val a = analysis ?: return
        val t = trip
        val y = year
        val m = month
        val ctx = getApplication<Application>()
        viewModelScope.launch {
            val info = withContext(Dispatchers.IO) {
                val near = a.pts.filterIndexed { i, p ->
                    (t == null || p.t in t.t0 until t.t1) &&
                        (t != null || ((y == null || a.ym[i] / 100 == y) && (m == null || a.ym[i] % 100 == m))) &&
                        Analyzer.dist(p.lat, p.lon, lat, lon) < 25.0
                }
                val days = near.map { java.time.Instant.ofEpochMilli(it.t).atZone(java.time.ZoneId.systemDefault()).toLocalDate() }.toSortedSet()
                val times = near.filter { it.src == app.mappaviaggi.data.Src.GALLERY }.map { it.t }.distinct()
                PinInfo(
                    geoName(ctx, lat, lon) ?: world?.find(lat, lon)?.name ?: "Luogo",
                    days.firstOrNull(), days.lastOrNull(), days.size,
                    PhotoQuery.byTimes(ctx, times)
                )
            }
            pinInfo = info
        }
    }

    fun closePin() {
        pinInfo = null
    }

    // ---------- backup ----------

    fun exportBackup(uri: Uri) {
        val ctx = getApplication<Application>()
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                try {
                    ctx.contentResolver.openOutputStream(uri)?.use { store.exportTo(it, prefs.getString("list", "") ?: "") }
                    true
                } catch (e: Exception) {
                    false
                }
            }
            messages.tryEmit(if (ok) "Backup salvato" else "Backup non riuscito")
        }
    }

    fun restoreBackup(uri: Uri) {
        val ctx = getApplication<Application>()
        viewModelScope.launch {
            busy = "Ripristino…"
            val homesTxt = withContext(Dispatchers.IO) {
                try {
                    ctx.contentResolver.openInputStream(uri)?.use { store.importFrom(it, ctx.cacheDir) }
                } catch (e: Exception) {
                    null
                }
            }
            if (!homesTxt.isNullOrBlank() && homes.isEmpty()) {
                prefs.edit().putString("list", homesTxt).apply()
                homes = loadHomes()
            }
            messages.tryEmit("Backup ripristinato")
            reanalyze()
        }
    }

    // ---------- widget ----------

    private fun updateWidget(a: Analysis) {
        val ctx = getApplication<Application>()
        val w = world
        val y = a.years.firstOrNull() ?: return
        viewModelScope.launch(Dispatchers.Default) {
            try {
                val p = Analyzer.period(a, y, null)
                GlobeWidget.render(ctx, w, p, yearLabel(y))
            } catch (e: Exception) {
            }
        }
    }

    fun setFilter(y: Int?, m: Int?) {
        year = y
        month = if (y == null) null else m
        country = null
        selectTrip(null)
        updatePeriod()
    }

    private fun updatePeriod() {
        val a = analysis ?: return
        val y = year
        val m = month
        viewModelScope.launch {
            val p = withContext(Dispatchers.Default) { Analyzer.period(a, y, m) }
            if (year == y && month == m && analysis === a) period = p
        }
    }

    // ---------- residenza e domicilio ----------

    private fun loadHomes(): List<Home> {
        val raw = prefs.getString("list", "") ?: ""
        return raw.split("\n").mapNotNull { line ->
            val f = line.split("|")
            if (f.size < 4) null else {
                val la = f[0].toDoubleOrNull()
                val lo = f[1].toDoubleOrNull()
                val t = f[2].toIntOrNull()
                if (la == null || lo == null || t == null) null else Home(la, lo, t, f[3])
            }
        }
    }

    /** type: 0 residenza, 1 domicilio, 2 abituale, -1 togli */
    fun setHome(lat: Double, lon: Double, name: String, type: Int) {
        val rest = homes.filter { Analyzer.dist(it.lat, it.lon, lat, lon) > 5.0 && (type > 1 || it.type != type) }
        val list = if (type < 0) rest else rest + Home(lat, lon, type, name)
        homes = list
        prefs.edit().putString("list", list.joinToString("\n") { "${it.lat}|${it.lon}|${it.type}|${it.name.replace("|", " ")}" }).apply()
        viewModelScope.launch { reanalyze() }
    }

    fun searchPlace(q: String, onFound: (Double, Double, String) -> Unit) {
        val ctx = getApplication<Application>()
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) {
                try {
                    @Suppress("DEPRECATION")
                    Geocoder(ctx, Locale.getDefault()).getFromLocationName(q, 1)?.firstOrNull()
                } catch (e: Exception) {
                    null
                }
            }
            if (r == null) messages.tryEmit("Luogo non trovato") else onFound(r.latitude, r.longitude, r.locality ?: q)
        }
    }

    fun placeKey(lat: Double, lon: Double) = String.format(Locale.US, "%.2f,%.2f", lat, lon)

    private fun namePlaces(a: Analysis) {
        val ctx = getApplication<Application>()
        if (!Geocoder.isPresent()) return
        viewModelScope.launch {
            val names = withContext(Dispatchers.IO) {
                val cache = ctx.getSharedPreferences("places", Context.MODE_PRIVATE)
                val gc = Geocoder(ctx, Locale.getDefault())
                val out = HashMap<String, String>()
                for (p in a.candidates) {
                    val key = placeKey(p.lat, p.lon)
                    var name = cache.getString(key, null)
                    if (name == null) {
                        name = try {
                            @Suppress("DEPRECATION")
                            val ad = gc.getFromLocation(p.lat, p.lon, 1)?.firstOrNull()
                            ad?.locality ?: ad?.subAdminArea ?: ad?.adminArea
                        } catch (e: Exception) {
                            null
                        }
                        if (name != null) cache.edit().putString(key, name).apply()
                    }
                    if (name != null) out[key] = name
                }
                out
            }
            placeNames = names
        }
    }

    fun selectTrip(t: Trip?) {
        trip = t
        val a = analysis
        if (t == null || a == null) {
            tripDrawing = Drawing.EMPTY; return
        }
        viewModelScope.launch {
            val d = withContext(Dispatchers.Default) { Analyzer.detail(a, t) }
            if (trip === t) tripDrawing = d
        }
    }

    fun importFiles(uris: List<Uri>) {
        viewModelScope.launch {
            busy = "Importo…"
            val res = withContext(Dispatchers.IO) {
                val c = Collector()
                var errors = 0
                for (u in uris) {
                    try {
                        Importer.importUri(getApplication(), u, c) { postBusy(it) }
                    } catch (e: Exception) {
                        errors++
                    }
                }
                postBusy("Salvo…")
                Triple(store.add(c), c.flights.size, errors)
            }
            messages.tryEmit(
                "Aggiunti ${res.first} punti" + (if (res.second > 0) ", ${res.second} voli" else "") +
                    (if (res.third > 0) " (${res.third} file non letti)" else "")
            )
            reanalyze()
        }
    }

    fun importGallery() {
        viewModelScope.launch {
            busy = "Leggo le foto…"
            val added = withContext(Dispatchers.IO) {
                val c = Collector()
                try {
                    Importer.importGallery(getApplication(), c) { postBusy(it) }
                } catch (e: Exception) {
                }
                postBusy("Salvo…")
                store.add(c)
            }
            messages.tryEmit("Aggiunti $added punti dalle foto del telefono")
            reanalyze()
        }
    }

    /** Google Foto: legge gli zip di Takeout salvati su Drive, solo i .json. */
    fun importDrive(token: String) {
        viewModelScope.launch {
            busy = "Cerco gli zip di Takeout su Drive…"
            val res = withContext(Dispatchers.IO) {
                try {
                    val files = DriveImport.listTakeout(token)
                    if (files.isEmpty()) return@withContext "Nessuno zip di Takeout trovato su Drive"
                    val c = Collector()
                    var failed = 0
                    files.forEachIndexed { i, f ->
                        postBusy("Zip ${i + 1} di ${files.size}…")
                        try {
                            DriveImport.importFile(f, token, c) { postBusy(it) }
                        } catch (e: Exception) {
                            failed++
                        }
                    }
                    postBusy("Salvo…")
                    val added = store.add(c)
                    "Da Drive: $added punti da ${files.size - failed} zip" + if (failed > 0) " ($failed non letti)" else ""
                } catch (e: Exception) {
                    "Drive: " + (e.message ?: "errore")
                }
            }
            messages.tryEmit(res)
            reanalyze()
        }
    }

    fun clearAll() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { store.clear() }
            firstLoad = true
            reanalyze()
        }
    }

    /** Dà un nome ai viaggi in Italia usando il geocoder del telefono (con cache). */
    private fun nameTrips(a: Analysis) {
        val ctx = getApplication<Application>()
        val todo = a.trips.filter { it.domestic }
        if (todo.isEmpty() || !Geocoder.isPresent()) return
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val prefs = ctx.getSharedPreferences("places", Context.MODE_PRIVATE)
                val gc = Geocoder(ctx, Locale.getDefault())
                for (t in todo) {
                    val key = placeKey(t.focusLat, t.focusLon)
                    var name = prefs.getString(key, null)
                    if (name == null) {
                        name = try {
                            @Suppress("DEPRECATION")
                            val ad = gc.getFromLocation(t.focusLat, t.focusLon, 1)?.firstOrNull()
                            ad?.locality ?: ad?.subAdminArea ?: ad?.adminArea
                        } catch (e: Exception) {
                            null
                        }
                        if (name != null) prefs.edit().putString(key, name).apply()
                    }
                    if (name != null) t.title = name
                }
            }
            titles++
        }
    }
}
