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

class MainVM(app: Application) : AndroidViewModel(app) {
    private val store = Store(app.filesDir)

    var world: World? by mutableStateOf(null)
        private set
    var analysis: Analysis? by mutableStateOf(null)
        private set
    var year: Int? by mutableStateOf(null)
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

    init {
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
        val a = withContext(Dispatchers.Default) { Analyzer.run(store.points, store.flights, world) }
        analysis = a
        if (firstLoad || (year != null && year !in a.years)) {
            year = a.years.firstOrNull()
            firstLoad = false
        }
        trip = null
        busy = null
        nameTrips(a)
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
                val gc = Geocoder(ctx, Locale.ITALIAN)
                for (t in todo) {
                    val key = String.format(Locale.US, "%.2f,%.2f", t.focusLat, t.focusLon)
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
