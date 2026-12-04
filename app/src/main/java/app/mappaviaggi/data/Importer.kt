package app.mappaviaggi.data

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.JsonReader
import android.util.JsonToken
import androidx.exifinterface.media.ExifInterface
import org.apache.commons.compress.archivers.zip.ZipFile
import java.io.BufferedInputStream
import java.io.FileInputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.time.Instant
import java.time.OffsetDateTime
import java.util.zip.ZipInputStream

/**
 * Legge:
 * - export della Cronologia di Google Maps (nuovo formato Android/iOS e vecchio Takeout)
 * - export Takeout di Google Foto (zip o singoli .json): legge solo i .json, mai le foto
 * - foto salvate sul telefono (posizione dai dati EXIF)
 */
object Importer {

    private val STREAM_KEYS = setOf("semanticSegments", "timelineObjects", "locations", "rawSignals")
    private val NUM = Regex("-?\\d+(?:\\.\\d+)?")
    private const val SAMPLE_MS = 15 * 60_000L

    private var lastRecordT = 0L
    private var lastRawT = 0L

    fun importUri(ctx: Context, uri: Uri, c: Collector, progress: (String) -> Unit) {
        lastRecordT = 0L
        lastRawT = 0L
        val cr = ctx.contentResolver
        val head = ByteArray(4)
        val n = cr.openInputStream(uri)?.use { it.read(head) } ?: -1
        val isZip = n >= 2 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()
        val firstLine = if (isZip) "" else cr.openInputStream(uri)?.use { s ->
            val b = ByteArray(300)
            val k = s.read(b)
            if (k > 0) String(b, 0, k, Charsets.UTF_8).removePrefix("\uFEFF").substringBefore('\n') else ""
        } ?: ""
        if (firstLine.contains("mediaKey") && firstLine.contains("latitude")) {
            progress("Leggo il CSV…")
            cr.openInputStream(uri)?.use { importGptkCsv(it, c) }
        } else if (firstLine.contains("full_date") && firstLine.contains("mood")) {
            progress("Leggo Daylio…")
            cr.openInputStream(uri)?.use { importDaylio(it, c) }
        } else if (isZip) {
            importZip(ctx, uri, c, progress)
        } else {
            progress("Leggo il file…")
            cr.openInputStream(uri)?.use { importJson(BufferedInputStream(it), c) }
        }
    }

    // ---------- ZIP ----------

    private fun importZip(ctx: Context, uri: Uri, c: Collector, progress: (String) -> Unit) {
        try {
            // Accesso diretto: legge solo l'indice dello zip e i .json, salta le foto.
            val pfd = ctx.contentResolver.openFileDescriptor(uri, "r") ?: throw IllegalStateException()
            pfd.use {
                FileInputStream(it.fileDescriptor).channel.use { ch ->
                    ZipFile.builder().setSeekableByteChannel(ch).get().use { zf ->
                        var k = 0
                        for (e in zf.entries) {
                            if (e.isDirectory || !e.name.lowercase().endsWith(".json")) continue
                            try {
                                zf.getInputStream(e).use { s -> importJson(BufferedInputStream(s), c) }
                            } catch (x: Exception) {
                            }
                            k++
                            if (k % 250 == 0) progress("Letti $k file di dati…")
                        }
                    }
                }
            }
        } catch (ex: Exception) {
            // Ripiego: lettura sequenziale (più lenta, scorre tutto lo zip).
            progress("Leggo lo zip…")
            ctx.contentResolver.openInputStream(uri)?.use { ins ->
                ZipInputStream(BufferedInputStream(ins)).use { z ->
                    var k = 0
                    var e = z.nextEntry
                    while (e != null) {
                        if (!e.isDirectory && e.name.lowercase().endsWith(".json")) {
                            try {
                                importJson(NoClose(z), c)
                            } catch (x: Exception) {
                            }
                            k++
                            if (k % 250 == 0) progress("Letti $k file di dati…")
                        }
                        e = z.nextEntry
                    }
                }
            }
        }
    }

    private class NoClose(s: InputStream) : FilterInputStream(s) {
        override fun close() {}
    }

    // ---------- JSON ----------

    fun importJson(input: InputStream, c: Collector) {
        val r = JsonReader(InputStreamReader(input, Charsets.UTF_8))
        r.isLenient = true
        when (r.peek()) {
            JsonToken.BEGIN_ARRAY -> {
                r.beginArray()
                while (r.hasNext()) asMap(readAny(r))?.let { handle(it, c) }
                r.endArray()
            }
            JsonToken.BEGIN_OBJECT -> {
                val rest = HashMap<String, Any?>()
                r.beginObject()
                while (r.hasNext()) {
                    val name = r.nextName()
                    if (name in STREAM_KEYS && r.peek() == JsonToken.BEGIN_ARRAY) {
                        r.beginArray()
                        while (r.hasNext()) asMap(readAny(r))?.let { handle(it, c) }
                        r.endArray()
                    } else {
                        rest[name] = readAny(r)
                    }
                }
                r.endObject()
                if (rest.containsKey("photoTakenTime")) photo(rest, c)
            }
            else -> {}
        }
    }

    private fun readAny(r: JsonReader): Any? = when (r.peek()) {
        JsonToken.BEGIN_OBJECT -> {
            val m = HashMap<String, Any?>()
            r.beginObject()
            while (r.hasNext()) {
                val k = r.nextName()
                m[k] = readAny(r)
            }
            r.endObject()
            m
        }
        JsonToken.BEGIN_ARRAY -> {
            val l = ArrayList<Any?>()
            r.beginArray()
            while (r.hasNext()) l.add(readAny(r))
            r.endArray()
            l
        }
        JsonToken.STRING -> r.nextString()
        JsonToken.NUMBER -> r.nextString().toDoubleOrNull()
        JsonToken.BOOLEAN -> r.nextBoolean()
        JsonToken.NULL -> {
            r.nextNull(); null
        }
        else -> {
            r.skipValue(); null
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun asMap(v: Any?): Map<String, Any?>? = v as? Map<String, Any?>

    private fun handle(m: Map<String, Any?>, c: Collector) {
        when {
            m.containsKey("activitySegment") || m.containsKey("placeVisit") -> legacy(m, c)
            m.containsKey("latitudeE7") -> record(m, c)
            m.containsKey("position") -> raw(m, c)
            else -> segment(m, c)
        }
    }

    /** Nuovo formato della Cronologia (export dal telefono). */
    private fun segment(m: Map<String, Any?>, c: Collector) {
        val st = time(m["startTime"])
        val et = time(m["endTime"])
        (m["timelinePath"] as? List<*>)?.forEach { p ->
            val pm = asMap(p) ?: return@forEach
            val ll = latLng(pm["point"]) ?: return@forEach
            val t = time(pm["time"])
                ?: num(pm["durationMinutesOffsetFromStartTime"])?.let { off -> st?.plus((off * 60_000).toLong()) }
                ?: return@forEach
            c.pt(t, ll.first, ll.second, Src.TIMELINE)
        }
        asMap(m["visit"])?.let { v ->
            val pl = asMap(v["topCandidate"])?.get("placeLocation")
            val ll = latLng(asMap(pl)?.get("latLng") ?: pl)
            if (ll != null) {
                if (st != null) c.pt(st, ll.first, ll.second, Src.TIMELINE)
                if (et != null) c.pt(et, ll.first, ll.second, Src.TIMELINE)
            }
        }
        asMap(m["activity"])?.let { a ->
            val s = latLng(asMap(a["start"])?.get("latLng") ?: a["start"])
            val e = latLng(asMap(a["end"])?.get("latLng") ?: a["end"])
            if (st != null && s != null) c.pt(st, s.first, s.second, Src.TIMELINE)
            if (et != null && e != null) c.pt(et, e.first, e.second, Src.TIMELINE)
            val type = asMap(a["topCandidate"])?.get("type")?.toString()?.uppercase()
            if (type == "FLYING" && st != null && et != null) c.flight(st, et)
        }
    }

    /** Vecchio formato Takeout (Semantic Location History). */
    private fun legacy(m: Map<String, Any?>, c: Collector) {
        asMap(m["activitySegment"])?.let { a ->
            val d = asMap(a["duration"])
            val st = time(d?.get("startTimestamp")) ?: num(d?.get("startTimestampMs"))?.toLong()
            val et = time(d?.get("endTimestamp")) ?: num(d?.get("endTimestampMs"))?.toLong()
            val s = loc(a["startLocation"])
            val e = loc(a["endLocation"])
            if (st != null && s != null) c.pt(st, s.first, s.second, Src.TIMELINE)
            if (et != null && e != null) c.pt(et, e.first, e.second, Src.TIMELINE)
            if (a["activityType"]?.toString()?.uppercase() == "FLYING" && st != null && et != null) c.flight(st, et)
        }
        asMap(m["placeVisit"])?.let { p ->
            val d = asMap(p["duration"])
            val st = time(d?.get("startTimestamp")) ?: num(d?.get("startTimestampMs"))?.toLong()
            val et = time(d?.get("endTimestamp")) ?: num(d?.get("endTimestampMs"))?.toLong()
            val ll = loc(p["location"]) ?: return@let
            if (st != null) c.pt(st, ll.first, ll.second, Src.TIMELINE)
            if (et != null) c.pt(et, ll.first, ll.second, Src.TIMELINE)
        }
    }

    /** Vecchio Records.json: tantissimi punti, ne tengo uno ogni 15 minuti. */
    private fun record(m: Map<String, Any?>, c: Collector) {
        val t = time(m["timestamp"]) ?: num(m["timestampMs"])?.toLong() ?: return
        if (t - lastRecordT in 0 until SAMPLE_MS) return
        lastRecordT = t
        val la = num(m["latitudeE7"])?.div(1e7) ?: return
        val lo = num(m["longitudeE7"])?.div(1e7) ?: return
        c.pt(t, la, lo, Src.TIMELINE)
    }

    private fun raw(m: Map<String, Any?>, c: Collector) {
        val p = asMap(m["position"]) ?: return
        val t = time(p["timestamp"]) ?: return
        if (t - lastRawT in 0 until SAMPLE_MS) return
        lastRawT = t
        val ll = latLng(p["LatLng"] ?: p["latLng"]) ?: return
        c.pt(t, ll.first, ll.second, Src.TIMELINE)
    }

    /** File .json di Google Foto (Takeout). */
    private fun photo(m: Map<String, Any?>, c: Collector) {
        val t = num(asMap(m["photoTakenTime"])?.get("timestamp"))?.toLong() ?: return
        val ll = geo(m["geoData"]) ?: geo(m["geoDataExif"]) ?: return
        c.pt(t * 1000, ll.first, ll.second, Src.PHOTO)
    }

    private fun geo(v: Any?): Pair<Double, Double>? {
        val g = asMap(v) ?: return null
        val la = num(g["latitude"]) ?: return null
        val lo = num(g["longitude"]) ?: return null
        return if (la == 0.0 && lo == 0.0) null else la to lo
    }

    private fun loc(v: Any?): Pair<Double, Double>? {
        val m = asMap(v) ?: return null
        val la = num(m["latitudeE7"]) ?: return null
        val lo = num(m["longitudeE7"]) ?: return null
        return la / 1e7 to lo / 1e7
    }

    private fun num(v: Any?): Double? = when (v) {
        is Double -> v
        is Number -> v.toDouble()
        is String -> v.toDoubleOrNull()
        else -> null
    }

    /** Accetta "45.07°, 7.68°" oppure "geo:45.07,7.68". */
    private fun latLng(v: Any?): Pair<Double, Double>? {
        val s = v as? String ?: return null
        val n = NUM.findAll(s).map { it.value.toDouble() }.take(2).toList()
        return if (n.size == 2) n[0] to n[1] else null
    }

    private fun time(v: Any?): Long? {
        val s = v as? String ?: return null
        return try {
            OffsetDateTime.parse(s).toInstant().toEpochMilli()
        } catch (e: Exception) {
            try {
                Instant.parse(s).toEpochMilli()
            } catch (e2: Exception) {
                null
            }
        }
    }

    // ---------- CSV di Google Photos Toolkit (metadata.csv) ----------

    /** Colonne usate: takenAt (ISO), latitude, longitude. */
    fun importGptkCsv(input: InputStream, c: Collector) {
        val br = input.bufferedReader(Charsets.UTF_8)
        val header = splitCsv(br.readLine()?.removePrefix("\uFEFF") ?: return)
        val iT = header.indexOf("takenAt")
        val iLa = header.indexOf("latitude")
        val iLo = header.indexOf("longitude")
        if (iT < 0 || iLa < 0 || iLo < 0) return
        while (true) {
            val line = br.readLine() ?: break
            val f = splitCsv(line)
            if (f.size <= maxOf(iT, iLa, iLo)) continue
            val t = time(f[iT]) ?: continue
            var la = f[iLa].toDoubleOrNull() ?: continue
            var lo = f[iLo].toDoubleOrNull() ?: continue
            if (kotlin.math.abs(la) > 360) la /= 1e7
            if (kotlin.math.abs(lo) > 360) lo /= 1e7
            c.pt(t, la, lo, Src.PHOTO)
        }
    }

    /** CSV di Daylio: full_date (aaaa-mm-gg) e mood. */
    fun importDaylio(input: InputStream, c: Collector) {
        val br = input.bufferedReader(Charsets.UTF_8)
        val header = splitCsv(br.readLine()?.removePrefix("\uFEFF") ?: return)
        val iD = header.indexOf("full_date")
        val iM = header.indexOf("mood")
        if (iD < 0 || iM < 0) return
        while (true) {
            val line = br.readLine() ?: break
            val f = splitCsv(line)
            if (f.size <= maxOf(iD, iM)) continue
            val d = try {
                java.time.LocalDate.parse(f[iD].trim()).toEpochDay()
            } catch (e: Exception) {
                continue
            }
            val m = moodScore(f[iM]) ?: continue
            c.mood(d, m)
        }
    }

    fun moodScore(raw: String): Int? {
        val m = raw.trim().lowercase()
        if (m.isEmpty()) return null
        m.toIntOrNull()?.let { if (it in 1..5) return it }
        val levels = listOf(
            1 to listOf("awful", "malissimo", "terribile", "pessimo", "orribile", "horrible"),
            5 to listOf("rad", "super", "fantastic", "ottimo", "eccellente", "radioso", "great"),
            4 to listOf("good", "bene", "buono", "felice", "happy"),
            3 to listOf("meh", "così", "cosi", "normale", "ok", "neutral"),
            2 to listOf("bad", "male", "triste", "sad")
        )
        for ((score, words) in levels) if (words.any { m.contains(it) }) return score
        return null
    }

    private fun splitCsv(line: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var q = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            when {
                q && ch == '"' && i + 1 < line.length && line[i + 1] == '"' -> { sb.append('"'); i++ }
                ch == '"' -> q = !q
                ch == ',' && !q -> { out.add(sb.toString()); sb.setLength(0) }
                else -> sb.append(ch)
            }
            i++
        }
        out.add(sb.toString())
        return out
    }

    // ---------- GALLERIA DEL TELEFONO ----------

    fun importGallery(ctx: Context, c: Collector, progress: (String) -> Unit) {
        val base = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val proj = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DATE_TAKEN,
            MediaStore.Images.Media.DATE_ADDED
        )
        ctx.contentResolver.query(base, proj, null, null, null)?.use { cur ->
            val idI = cur.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val takenI = cur.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_TAKEN)
            val addedI = cur.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
            val total = cur.count
            var i = 0
            while (cur.moveToNext()) {
                i++
                if (i % 100 == 0) progress("Foto $i di $total…")
                val id = cur.getLong(idI)
                var u = ContentUris.withAppendedId(base, id)
                if (Build.VERSION.SDK_INT >= 29) {
                    u = try {
                        MediaStore.setRequireOriginal(u)
                    } catch (e: Exception) {
                        u
                    }
                }
                val t = cur.getLong(takenI).takeIf { it > 0 } ?: (cur.getLong(addedI) * 1000)
                try {
                    ctx.contentResolver.openInputStream(u)?.use { s ->
                        val ll = ExifInterface(s).latLong
                        if (ll != null) c.pt(t, ll[0], ll[1], Src.GALLERY)
                    }
                } catch (e: Exception) {
                }
            }
        }
    }
}
