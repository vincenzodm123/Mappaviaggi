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
import androidx.compose.foundation.background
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

    val selTrip = vm.trip
    val drawing = if (selTrip != null) vm.tripDrawing else period?.drawing ?: Drawing.EMPTY
    val visited = period?.countries ?: emptySet()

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
                Globe(vm.world, visited, drawing, cam, Modifier.fillMaxSize())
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
private fun SheetContent(vm: MainVM, period: Period?, onImport: () -> Unit, onTrip: (Trip) -> Unit) {
    @Suppress("UNUSED_VARIABLE")
    val refresh = vm.titles // ricompone quando arrivano i nomi dei luoghi
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 760.dp).padding(horizontal = 20.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 22.dp)) {
                Stat(pct(period?.worldPct ?: 0.0), "Del mondo", Modifier.weight(1f))
                Stat((period?.trips?.size ?: 0).toString(), "Viaggi", Modifier.weight(1f))
                Stat((period?.countries?.size ?: 0).toString(), "Paesi", Modifier.weight(1f))
            }
        }
        val trips = period?.trips ?: emptyList()
        if (trips.isEmpty()) {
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
            item { TripCard(trips, onTrip) }
        } else {
            val byYear = trips.groupBy { it.start.year }
            for ((y, list) in byYear) {
                item(key = "h$y") { Header(yearLabel(y), list.sumOf { it.km }, list.sumOf { it.flights }) }
                item(key = "c$y") { TripCard(list, onTrip) }
            }
        }
        val cd = period?.countryDays ?: emptyList()
        if (cd.isNotEmpty()) {
            item { Header("Paesi", -1.0, 0) }
            item {
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(CardBg)) {
                    cd.forEachIndexed { i, (c, days) ->
                        if (i > 0) HorizontalDivider(Modifier.padding(start = 92.dp), color = Color(0xFF2A2A2C))
                        Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(48.dp).clip(CircleShape).background(Color(0xFF2C2C2E)), contentAlignment = Alignment.Center) {
                                Text(WorldLoader.flag(c.iso2), fontSize = 26.sp)
                            }
                            Spacer(Modifier.width(16.dp))
                            Text(c.name, fontSize = 18.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(if (days == 1) "1 giorno" else "$days giorni", color = Grey, fontSize = 15.sp)
                        }
                    }
                }
            }
        }
        item { Spacer(Modifier.height(40.dp).navigationBarsPadding()) }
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
private fun TripCard(trips: List<Trip>, onTrip: (Trip) -> Unit) {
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
                    val sub = (if (days == 1L) "1 giorno" else "$days giorni") + if (t.flights > 0) " · ✈" else ""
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

private val DM = DateTimeFormatter.ofPattern("d MMM", Locale.ITALIAN)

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
