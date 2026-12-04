package app.mappaviaggi.ui

import android.Manifest
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetScaffold
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetScaffoldState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.mappaviaggi.analysis.Drawing
import app.mappaviaggi.analysis.Period
import app.mappaviaggi.analysis.Trip
import app.mappaviaggi.geo.WorldLoader
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

private val SheetBg = Color(0xFF121212)
private val CardBg = Color(0xFF1C1C1E)
private val Grey = Color(0xFF9A9AA0)
private val ButtonBg = Color(0xFF1E1E20)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Home(vm: MainVM = viewModel()) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val cam = remember { GlobeCamera() }
    val a = vm.analysis
    val period: Period? = vm.period
    var showHomes by remember { mutableStateOf(false) }
    var showBackup by remember { mutableStateOf(false) }
    var showImport by remember { mutableStateOf(false) }
    var showYears by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    val sheet = rememberBottomSheetScaffoldState()
    val layer = rememberGraphicsLayer()

    LaunchedEffect(Unit) {
        vm.messages.collect { Toast.makeText(ctx, it, Toast.LENGTH_LONG).show() }
    }

    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) vm.importFiles(uris)
    }
    val perms = if (Build.VERSION.SDK_INT >= 33) {
        arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.ACCESS_MEDIA_LOCATION)
    } else if (Build.VERSION.SDK_INT >= 29) {
        arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.ACCESS_MEDIA_LOCATION)
    } else {
        arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }
    val askPerms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        if (res.values.any { it }) vm.importGallery()
        else Toast.makeText(ctx, "Serve il permesso per leggere le foto", Toast.LENGTH_LONG).show()
    }

    val driveAuth = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        try {
            val r = Identity.getAuthorizationClient(ctx).getAuthorizationResultFromIntent(res.data)
            val tok = r.accessToken
            if (tok != null) vm.importDrive(tok) else Toast.makeText(ctx, "Accesso a Drive non concesso", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(ctx, "Accesso a Drive non concesso", Toast.LENGTH_LONG).show()
        }
    }
    val startDrive: () -> Unit = {
        val req = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope("https://www.googleapis.com/auth/drive.readonly")))
            .build()
        Identity.getAuthorizationClient(ctx).authorize(req)
            .addOnSuccessListener { r ->
                val pi = r.pendingIntent
                if (r.hasResolution() && pi != null) {
                    driveAuth.launch(IntentSenderRequest.Builder(pi.intentSender).build())
                } else {
                    r.accessToken?.let { vm.importDrive(it) }
                }
            }
            .addOnFailureListener {
                Toast.makeText(ctx, "Drive non configurato: " + (it.message ?: ""), Toast.LENGTH_LONG).show()
            }
    }

    val saveBackup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { u ->
        if (u != null) vm.exportBackup(u)
    }
    val openBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) vm.restoreBackup(u)
    }

    val selTrip = vm.trip
    val drawing = if (selTrip != null) vm.tripDrawing else period?.drawing ?: Drawing.EMPTY
    val visited = period?.countries ?: emptySet()
    val selCountry = vm.country
    val style = GlobeStyle(
        visited, selCountry,
        selCountry?.let { vm.world?.regions?.render(it) } ?: emptyList(),
        selCountry?.let { c -> period?.regionDays?.get(c)?.map { it.first.key }?.toSet() } ?: emptySet()
    )
    val focusCountry: (String?) -> Unit = { a3 ->
        vm.selectCountry(a3)
        val c = a3?.let { vm.world?.byA3?.get(it) }
        if (c != null) {
            val span = maxOf(c.bbox[2] - c.bbox[0], c.bbox[3] - c.bbox[1]).coerceAtLeast(1.0)
            val z = (60.0 / span).coerceIn(1.0, 12.0).toFloat()
            scope.launch { cam.focus((c.bbox[1] + c.bbox[3]) / 2, (c.bbox[0] + c.bbox[2]) / 2, z) }
        }
    }

    BottomSheetScaffold(
        scaffoldState = sheet,
        sheetPeekHeight = 320.dp,
        sheetContainerColor = SheetBg,
        sheetContentColor = Color.White,
        sheetShape = RoundedCornerShape(topStart = 36.dp, topEnd = 36.dp),
        sheetDragHandle = {
            Box(
                Modifier.padding(top = 12.dp, bottom = 6.dp).size(48.dp, 5.dp)
                    .clip(RoundedCornerShape(3.dp)).background(Color(0xFF3A3A3C))
            )
        },
        containerColor = Color.Black,
        sheetContent = {
            SheetContent(
                vm = vm, period = period,
                onImport = { showImport = true },
                onCountry = focusCountry,
                onTrip = { t ->
                    vm.selectTrip(t)
                    scope.launch { cam.focus(t.focusLat, t.focusLon, 3.2f) }
                }
            )
        }
    ) { _ ->
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            Box(
                Modifier.fillMaxWidth().fillMaxHeight(0.66f).statusBarsPadding().padding(top = 56.dp)
                    .drawWithContent {
                        layer.record { this@drawWithContent.drawContent() }
                        drawLayer(layer)
                    }
            ) {
                Globe(
                    vm.world, style, drawing, cam,
                    onTap = { lat, lon, pin ->
                        if (pin >= 0) {
                            vm.openPin(pin, drawing)
                        } else if (lat != null && lon != null) {
                            val c = vm.world?.find(lat, lon)
                            if (c == null || c.a3 == vm.country) focusCountry(null)
                            else if (c.a3 in visited) focusCountry(c.a3)
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }

            // barra in alto
            Row(
                Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box {
                    Pill(onClick = { showYears = true }) {
                        Text(yearLabel(vm.year), fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                        Icon(Icons.Filled.ArrowDropDown, null)
                    }
                    DropdownMenu(expanded = showYears, onDismissRequest = { showYears = false }) {
                        DropdownMenuItem(text = { Text("Tutti gli anni") }, onClick = {
                            vm.setFilter(null, null); showYears = false
                        })
                        a?.years?.forEach { y ->
                            DropdownMenuItem(text = { Text(y.toString()) }, onClick = {
                                vm.setFilter(y, null); showYears = false
                            })
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
                RoundButton(Icons.Filled.Add) { showImport = true }
                Spacer(Modifier.width(10.dp))
                Surface(
                    onClick = {
                        period?.let { p ->
                            scope.launch {
                                val bmp = layer.toImageBitmap().asAndroidBitmap()
                                Share.share(ctx, bmp, periodLabel(vm.year, vm.month), p)
                            }
                        }
                    },
                    shape = RoundedCornerShape(50), color = Color.White, contentColor = Color.Black
                ) {
                    Row(Modifier.padding(horizontal = 18.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Share, null, Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Condividi", fontSize = 17.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }

            // mesi dell'anno scelto
            val y = vm.year
            val months = y?.let { a?.months?.get(it) } ?: emptyList()
            if (y != null && selTrip == null && months.isNotEmpty()) {
                LazyRow(
                    Modifier.fillMaxWidth().statusBarsPadding().padding(top = 76.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    item { Chip("Tutto l'anno", vm.month == null) { vm.setFilter(y, null) } }
                    items(months) { m -> Chip(monthShort(m), vm.month == m) { vm.setFilter(y, m) } }
                }
            }

            // viaggio selezionato
            if (selTrip != null) {
                Box(Modifier.fillMaxWidth().statusBarsPadding().padding(top = 72.dp), contentAlignment = Alignment.Center) {
                    Pill(onClick = {
                        vm.selectTrip(null)
                        scope.launch { cam.focus(cam.lat.value.toDouble(), cam.lon.value.toDouble(), 1f) }
                    }) {
                        Text(WorldLoader.flag(selTrip.iso2) + "  " + selTrip.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.width(6.dp))
                        Icon(Icons.Filled.Close, null, Modifier.size(18.dp))
                    }
                }
            }

            vm.busy?.let { msg ->
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)), contentAlignment = Alignment.Center) {
                    Column(
                        Modifier.clip(RoundedCornerShape(24.dp)).background(CardBg).padding(28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        CircularProgressIndicator(color = Color.White)
                        Spacer(Modifier.height(16.dp))
                        Text(msg, color = Color.White)
                    }
                }
            }
        }
    }

    if (showImport) {
        ModalBottomSheet(
            onDismissRequest = { showImport = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = SheetBg, contentColor = Color.White
        ) {
            Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 24.dp).navigationBarsPadding()) {
                Text("Aggiungi dati", fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(16.dp))
                ImportRow(
                    "🗺️", "Cronologia di Google Maps",
                    "Sul telefono: Impostazioni > Posizione > Servizi di localizzazione > Cronologia > Esporta. Poi scegli il file."
                ) { showImport = false; pickFiles.launch(arrayOf("*/*")) }
                ImportRow(
                    "☁️", "Google Foto da Drive",
                    "Takeout di Google Foto con destinazione \"Aggiungi a Drive\". Leggo solo i dati dal cloud, senza scaricare le foto."
                ) { showImport = false; startDrive() }
                ImportRow(
                    "📦", "File o zip dal telefono",
                    "Export della Cronologia, Spostamenti, zip di Takeout o metadata.csv di Google Photos Toolkit."
                ) { showImport = false; pickFiles.launch(arrayOf("*/*")) }
                ImportRow(
                    "📱", "Foto sul telefono",
                    "Legge la posizione dalle foto salvate sul telefono."
                ) { showImport = false; askPerms.launch(perms) }
                ImportRow(
                    "😊", "Diario Daylio",
                    "In Daylio: Altro > Esporta voci (CSV). Poi scegli il file: vedi l'umore dei viaggi."
                ) { showImport = false; pickFiles.launch(arrayOf("*/*")) }
                ImportRow(
                    "💾", "Backup",
                    "Salva tutti i dati in un file, o ripristinali su un altro telefono."
                ) { showImport = false; showBackup = true }
                ImportRow(
                    "🏠", "Residenza e domicilio",
                    "Scegli dove abiti: i viaggi partono da lì."
                ) { showImport = false; showHomes = true }
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = { showImport = false; confirmClear = true }) {
                    Text("Cancella tutti i dati", color = Color(0xFFFF6B6B))
                }
                Text(
                    "Tutto resta sul telefono: nessun dato viene inviato a server.",
                    color = Grey, fontSize = 13.sp
                )
            }
        }
    }

    if (showHomes) {
        HomesSheet(vm) { showHomes = false }
    }

    if (showBackup) {
        AlertDialog(
            onDismissRequest = { showBackup = false },
            title = { Text("Backup") },
            text = { Text("Salva i tuoi luoghi in un file (es. su Drive) o ripristina un backup.") },
            confirmButton = {
                TextButton(onClick = { showBackup = false; saveBackup.launch("mappaviaggi-backup.zip") }) { Text("Salva") }
            },
            dismissButton = {
                TextButton(onClick = { showBackup = false; openBackup.launch(arrayOf("application/zip", "*/*")) }) { Text("Ripristina") }
            }
        )
    }

    vm.pinInfo?.let { info -> PinSheet(info) { vm.closePin() } }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Cancellare tutto?") },
            text = { Text("Togli tutti i luoghi importati. Potrai importarli di nuovo.") },
            confirmButton = { TextButton(onClick = { confirmClear = false; vm.clearAll() }) { Text("Cancella") } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Annulla") } }
        )
    }
}

@Composable
private fun SheetContent(
    vm: MainVM,
    period: Period?,
    onImport: () -> Unit,
    onCountry: (String?) -> Unit,
    onTrip: (Trip) -> Unit
) {
    @Suppress("UNUSED_VARIABLE")
    val refresh = vm.titles // ricompone quando arrivano i nomi dei luoghi
    val sel = vm.country
    val selC = sel?.let { vm.world?.byA3?.get(it) }
    val allTrips = period?.trips ?: emptyList()
    val trips = if (sel == null) allTrips else allTrips.filter { sel in it.countries }
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 760.dp).padding(horizontal = 20.dp)) {
        if (selC != null) {
            item {
                Row(Modifier.fillMaxWidth().padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(WorldLoader.flag(selC.iso2), fontSize = 34.sp)
                    Spacer(Modifier.width(12.dp))
                    Text(selC.name, fontSize = 26.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    RoundButton(Icons.Filled.Close) { onCountry(null) }
                }
            }
            val regs = period?.regionDays?.get(sel) ?: emptyList()
            val days = period?.countryDays?.firstOrNull { it.first.a3 == sel }?.second ?: 0
            item {
                Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 22.dp)) {
                    Stat(days.toString(), "Giorni", Modifier.weight(1f))
                    Stat(trips.size.toString(), "Viaggi", Modifier.weight(1f))
                    Stat(regs.size.toString(), "Regioni", Modifier.weight(1f))
                }
            }
            if (trips.isNotEmpty()) {
                item { Header("Viaggi", trips.sumOf { it.km }, trips.sumOf { it.flights }) }
                item { TripCard(trips, vm.moods, onTrip) }
            }
            if (regs.isNotEmpty()) {
                item { Header("Regioni", -1.0, 0) }
                item {
                    ListCard(regs.map { (r, d) -> Triple("📍", r.name, daysText(d)) }) {}
                }
            }
        } else {
            item {
                Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 22.dp)) {
                    Stat(pct(period?.worldPct ?: 0.0), "Del mondo", Modifier.weight(1f))
                    Stat((period?.trips?.size ?: 0).toString(), "Viaggi", Modifier.weight(1f))
                    Stat((period?.countries?.size ?: 0).toString(), "Paesi", Modifier.weight(1f))
                }
            }
            if (vm.onThisDay.isNotEmpty() && period?.month == null) {
                item {
                    Column(
                        Modifier.fillMaxWidth().padding(bottom = 18.dp).clip(RoundedCornerShape(28.dp))
                            .background(Color(0xFF1B2152)).padding(18.dp)
                    ) {
                        Text("Un giorno come oggi", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(6.dp))
                        vm.onThisDay.take(4).forEach { (y, place) ->
                            Text("$y - eri a $place", color = Color(0xFFC9CEFF), fontSize = 15.sp)
                        }
                    }
                }
            }
            if (allTrips.isEmpty()) {
                item {
                    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
                        Text(
                            if (vm.analysis?.years.isNullOrEmpty()) "Nessun dato ancora" else "Nessun viaggio in questo periodo",
                            fontSize = 20.sp, fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.height(8.dp))
                        Text("Importa la Cronologia di Maps, Google Foto o le foto del telefono.", color = Grey)
                        Spacer(Modifier.height(16.dp))
                        Surface(onClick = onImport, shape = RoundedCornerShape(50), color = Color.White, contentColor = Color.Black) {
                            Text("Aggiungi dati", Modifier.padding(horizontal = 22.dp, vertical = 12.dp), fontWeight = FontWeight.Medium)
                        }
                    }
                }
            } else if (period?.year != null) {
                item { Header(periodLabel(period.year, period.month), period.km, period.flights) }
                item { TripCard(allTrips, vm.moods, onTrip) }
            } else {
                val byYear = allTrips.groupBy { it.start.year }
                for ((y, list) in byYear) {
                    item(key = "h$y") { Header(yearLabel(y), list.sumOf { it.km }, list.sumOf { it.flights }) }
                    item(key = "c$y") { TripCard(list, vm.moods, onTrip) }
                }
            }
            val cd = period?.countryDays ?: emptyList()
            if (cd.isNotEmpty()) {
                item { Header("Paesi", -1.0, 0) }
                item {
                    ListCard(cd.map { (c, d) -> Triple(WorldLoader.flag(c.iso2), c.name, daysText(d)) }) { i -> onCountry(cd[i].first.a3) }
                }
            }
            if (period != null && allTrips.isNotEmpty()) {
                item { Header("Statistiche", -1.0, 0) }
                item { StatsCard(period, vm.moods) }
            }
        }
        item { Spacer(Modifier.height(40.dp).navigationBarsPadding()) }
    }
}

private fun daysText(d: Int) = if (d == 1) "1 giorno" else "$d giorni"

@Composable
private fun ListCard(rows: List<Triple<String, String, String>>, onClick: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(CardBg)) {
        rows.forEachIndexed { i, (icon, title, right) ->
            if (i > 0) HorizontalDivider(Modifier.padding(start = 84.dp), color = Color(0xFF2A2A2C))
            Row(
                Modifier.fillMaxWidth().clickable { onClick(i) }.padding(horizontal = 18.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.size(48.dp).clip(CircleShape).background(Color(0xFF2C2C2E)), contentAlignment = Alignment.Center) {
                    Text(icon, fontSize = 24.sp)
                }
                Spacer(Modifier.width(16.dp))
                Text(title, fontSize = 18.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(right, color = Grey, fontSize = 15.sp)
            }
        }
    }
}

@Composable
private fun StatsCard(p: Period, moods: Map<Long, Float>) {
    val trips = p.trips
    val longest = trips.maxByOrNull { ChronoUnit.DAYS.between(it.start, it.end) }
    val farthest = trips.maxByOrNull { it.km }
    val topForeign = p.countryDays.drop(1).firstOrNull()
    val rows = ArrayList<Triple<String, String, String>>()
    rows.add(Triple("✈️", "In aereo", kmText(p.flightKm) + " · ${p.flights} voli"))
    rows.add(Triple("🚗", "A terra", kmText((p.km - p.flightKm).coerceAtLeast(0.0))))
    if (longest != null) rows.add(Triple("🗓️", "Viaggio più lungo", longest.title + " · " + daysText((ChronoUnit.DAYS.between(longest.start, longest.end) + 1).toInt())))
    if (farthest != null) rows.add(Triple("📏", "Più km", farthest.title + " · " + kmText(farthest.km)))
    if (topForeign != null) rows.add(Triple(WorldLoader.flag(topForeign.first.iso2), "Paese estero preferito", topForeign.first.name))
    if (moods.isNotEmpty()) {
        val tripDays = HashSet<Long>()
        for (t in trips) {
            var d = t.start.toEpochDay()
            while (d <= t.end.toEpochDay()) { tripDays.add(d); d++ }
        }
        val inTrip = moods.filterKeys { it in tripDays }.values
        val home = moods.filterKeys { it !in tripDays }.values
        if (inTrip.isNotEmpty() && home.isNotEmpty()) {
            rows.add(Triple(moodEmoji(inTrip.average()), "Umore in viaggio", moodEmoji(inTrip.average()) + " vs casa " + moodEmoji(home.average())))
        }
    }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(CardBg)) {
        rows.forEachIndexed { i, (icon, title, value) ->
            if (i > 0) HorizontalDivider(Modifier.padding(start = 84.dp), color = Color(0xFF2A2A2C))
            Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(48.dp).clip(CircleShape).background(Color(0xFF2C2C2E)), contentAlignment = Alignment.Center) {
                    Text(icon, fontSize = 22.sp)
                }
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, color = Grey, fontSize = 14.sp)
                    Text(value, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

fun moodEmoji(v: Double): String = when {
    v >= 4.5 -> "😄"
    v >= 3.5 -> "🙂"
    v >= 2.5 -> "😐"
    v >= 1.5 -> "🙁"
    else -> "😞"
}

fun tripMood(t: Trip, moods: Map<Long, Float>): Double? {
    if (moods.isEmpty()) return null
    val v = (t.start.toEpochDay()..t.end.toEpochDay()).mapNotNull { moods[it] }
    return if (v.isEmpty()) null else v.average()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PinSheet(info: PinInfo, onClose: () -> Unit) {
    val ctx = LocalContext.current
    ModalBottomSheet(onDismissRequest = onClose, containerColor = SheetBg, contentColor = Color.White) {
        Column(Modifier.padding(horizontal = 20.dp).navigationBarsPadding()) {
            Text("📍 " + info.name, fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
            val f = info.first
            val l = info.last
            if (f != null && l != null) {
                Text(
                    (if (f == l) DM.format(f) + " " + f.year else DM.format(f) + " " + f.year + " - " + DM.format(l) + " " + l.year) +
                        " · " + daysText(info.days),
                    color = Grey, fontSize = 15.sp
                )
            }
            Spacer(Modifier.height(14.dp))
            if (info.photos.isEmpty()) {
                Text("Nessuna foto del telefono scattata qui.", color = Grey)
                Spacer(Modifier.height(24.dp))
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    modifier = Modifier.fillMaxWidth().heightIn(max = 520.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    items(info.photos) { uri ->
                        val bmp by produceState<android.graphics.Bitmap?>(null, uri) {
                            value = withContext(Dispatchers.IO) { PhotoQuery.thumb(ctx, uri, 300) }
                        }
                        Box(
                            Modifier.aspectRatio(1f).clip(RoundedCornerShape(8.dp)).background(CardBg).clickable {
                                try {
                                    ctx.startActivity(
                                        Intent(Intent.ACTION_VIEW).setDataAndType(uri, "image/*")
                                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    )
                                } catch (e: Exception) {
                                }
                            }
                        ) {
                            bmp?.let {
                                Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun Stat(value: String, label: String, modifier: Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, fontSize = 40.sp, fontWeight = FontWeight.Bold)
        Text(label, color = Grey, fontSize = 15.sp)
    }
}

@Composable
private fun Header(title: String, km: Double, flights: Int) {
    Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        if (km >= 0) {
            val extra = if (flights > 0) " · ✈ $flights" else ""
            Text(kmText(km) + extra, color = Grey, fontSize = 16.sp)
        }
    }
}

@Composable
private fun TripCard(trips: List<Trip>, moods: Map<Long, Float>, onTrip: (Trip) -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(CardBg).padding(bottom = 4.dp)) {
        trips.forEachIndexed { i, t ->
            if (i > 0) HorizontalDivider(Modifier.padding(start = 92.dp), color = Color(0xFF2A2A2C))
            Row(
                Modifier.fillMaxWidth().clickable { onTrip(t) }.padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.size(56.dp).clip(CircleShape).background(Color(0xFF2C2C2E)), contentAlignment = Alignment.Center) {
                    Text(WorldLoader.flag(t.iso2), fontSize = 30.sp)
                }
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(t.title, fontSize = 19.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(dates(t.start, t.end), color = Grey, fontSize = 15.sp)
                }
                Spacer(Modifier.width(8.dp))
                Column(horizontalAlignment = Alignment.End) {
                    Text(kmText(t.km), fontSize = 17.sp)
                    val days = ChronoUnit.DAYS.between(t.start, t.end) + 1
                    val mood = tripMood(t, moods)?.let { " " + moodEmoji(it) } ?: ""
                    val sub = (if (days == 1L) "1 giorno" else "$days giorni") + (if (t.flights > 0) " · ✈" else "") + mood
                    Text(sub, color = Grey, fontSize = 14.sp)
                }
            }
        }
    }
}

@Composable
private fun ImportRow(emoji: String, title: String, sub: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp).clip(RoundedCornerShape(20.dp)).background(CardBg)
            .clickable(onClick = onClick).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(emoji, fontSize = 28.sp)
        Spacer(Modifier.width(14.dp))
        Column {
            Text(title, fontSize = 17.sp, fontWeight = FontWeight.Medium)
            Text(sub, color = Grey, fontSize = 13.sp)
        }
    }
}

@Composable
private fun Pill(onClick: () -> Unit, content: @Composable () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(50), color = ButtonBg, contentColor = Color.White) {
        Row(
            Modifier.padding(start = 18.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) { content() }
    }
}

@Composable
private fun RoundButton(icon: ImageVector, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = CircleShape, color = ButtonBg, contentColor = Color.White, modifier = Modifier.size(52.dp)) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, null, Modifier.size(28.dp)) }
    }
}

internal val DM = DateTimeFormatter.ofPattern("d MMM", Locale.ITALIAN)

fun dates(s: LocalDate, e: LocalDate): String = when {
    s == e -> DM.format(s)
    s.month == e.month && s.year == e.year -> "${s.dayOfMonth} - ${DM.format(e)}"
    else -> "${DM.format(s)} - ${DM.format(e)}"
}

fun kmText(km: Double): String = String.format(Locale.ITALIAN, "%,d km", Math.round(km))

fun pct(p: Double): String = when {
    p <= 0.0 -> "0%"
    p < 1.0 -> String.format(Locale.ITALIAN, "%.1f%%", p)
    else -> "${Math.round(p)}%"
}

private val MONTHS = listOf("gen", "feb", "mar", "apr", "mag", "giu", "lug", "ago", "set", "ott", "nov", "dic")
private val MONTHS_LONG = listOf(
    "Gennaio", "Febbraio", "Marzo", "Aprile", "Maggio", "Giugno",
    "Luglio", "Agosto", "Settembre", "Ottobre", "Novembre", "Dicembre"
)

fun monthShort(m: Int) = MONTHS[(m - 1).coerceIn(0, 11)]

fun periodLabel(y: Int?, m: Int?): String =
    if (y != null && m != null) "${MONTHS_LONG[(m - 1).coerceIn(0, 11)]} $y" else yearLabel(y)

@Composable
private fun Chip(text: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick, shape = RoundedCornerShape(50),
        color = if (selected) Color.White else ButtonBg,
        contentColor = if (selected) Color.Black else Color.White
    ) {
        Text(text, Modifier.padding(horizontal = 16.dp, vertical = 9.dp), fontSize = 15.sp, fontWeight = FontWeight.Medium)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomesSheet(vm: MainVM, onClose: () -> Unit) {
    var query by remember { mutableStateOf("") }
    var found by remember { mutableStateOf<Triple<Double, Double, String>?>(null) }
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = SheetBg, contentColor = Color.White
    ) {
        LazyColumn(Modifier.padding(horizontal = 20.dp).navigationBarsPadding()) {
            item {
                Text("Residenza e domicilio", fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                Text("Quando sei lontano più di 100 km da questi posti, è un viaggio.", color = Grey, fontSize = 14.sp)
                Spacer(Modifier.height(16.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = query, onValueChange = { query = it }, singleLine = true,
                        placeholder = { Text("Cerca una città") }, modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    Surface(
                        onClick = { if (query.isNotBlank()) vm.searchPlace(query.trim()) { la, lo, n -> found = Triple(la, lo, n) } },
                        shape = RoundedCornerShape(50), color = Color.White, contentColor = Color.Black
                    ) { Text("Cerca", Modifier.padding(horizontal = 18.dp, vertical = 12.dp)) }
                }
                Spacer(Modifier.height(12.dp))
            }
            found?.let { f ->
                item { HomeRow(vm, f.first, f.second, f.third, null) }
            }
            if (vm.homes.isNotEmpty()) {
                item { Text("Scelti", color = Grey, modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)) }
                items(vm.homes) { h -> HomeRow(vm, h.lat, h.lon, h.name, null) }
            }
            val cands = vm.analysis?.candidates ?: emptyList()
            if (cands.isNotEmpty()) {
                item { Text("Dove passi più giorni", color = Grey, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp)) }
                items(cands) { p ->
                    val name = vm.placeNames[vm.placeKey(p.lat, p.lon)]
                        ?: String.format(Locale.ITALIAN, "%.2f, %.2f", p.lat, p.lon)
                    HomeRow(vm, p.lat, p.lon, name, p.days)
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@Composable
private fun HomeRow(vm: MainVM, lat: Double, lon: Double, name: String, days: Int?) {
    val cur = vm.homes.firstOrNull { app.mappaviaggi.analysis.Analyzer.dist(it.lat, it.lon, lat, lon) <= 5.0 }?.type ?: -1
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp).clip(RoundedCornerShape(20.dp)).background(CardBg).padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(name, fontSize = 17.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            if (days != null) Text("$days giorni", color = Grey, fontSize = 14.sp)
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Residenza", "Domicilio", "Abituale").forEachIndexed { t, label ->
                Chip(label, cur == t) { vm.setHome(lat, lon, name, if (cur == t) -1 else t) }
            }
        }
    }
}

fun yearLabel(y: Int?): String = when (y) {
    null -> "Tutti"
    LocalDate.now().year -> "Quest'anno"
    else -> y.toString()
}
