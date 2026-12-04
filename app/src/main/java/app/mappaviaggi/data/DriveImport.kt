package app.mappaviaggi.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.SequenceInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/**
 * Legge gli zip di Takeout salvati su Google Drive senza scaricarli:
 * prende solo l'indice dello zip e i file .json (pochi KB l'uno), salta le foto.
 */
object DriveImport {

    class DFile(val id: String, val name: String, val size: Long)
    private class Entry(val name: String, val method: Int, val comp: Long, val off: Long)

    private const val API = "https://www.googleapis.com/drive/v3/files"

    fun listTakeout(token: String): List<DFile> {
        val q = "name contains 'takeout' and trashed = false"
        val out = ArrayList<DFile>()
        var page: String? = null
        do {
            var url = "$API?pageSize=200&fields=nextPageToken,files(id,name,size)&q=" + URLEncoder.encode(q, "UTF-8")
            if (page != null) url += "&pageToken=" + URLEncoder.encode(page, "UTF-8")
            val js = JSONObject(String(request(url, token, null), Charsets.UTF_8))
            val arr = js.optJSONArray("files")
            if (arr != null) for (i in 0 until arr.length()) {
                val f = arr.getJSONObject(i)
                val name = f.optString("name")
                val size = f.optString("size").toLongOrNull() ?: 0L
                if (name.lowercase().endsWith(".zip") && size > 0) out.add(DFile(f.getString("id"), name, size))
            }
            page = js.optString("nextPageToken").ifBlank { null }
        } while (page != null)
        return out.sortedBy { it.name }
    }

    suspend fun importFile(f: DFile, token: String, c: Collector, progress: (String) -> Unit) {
        val entries = entries(f, token).filter { it.name.lowercase().endsWith(".json") }
        val done = AtomicInteger(0)
        val sem = Semaphore(12)
        coroutineScope {
            entries.map { e ->
                async(Dispatchers.IO) {
                    sem.withPermit {
                        try {
                            readEntry(f, token, e, c)
                        } catch (x: Exception) {
                        }
                        val n = done.incrementAndGet()
                        if (n % 100 == 0 || n == entries.size) progress("${f.name}: $n di ${entries.size}")
                    }
                }
            }.awaitAll()
        }
    }

    // ---------- HTTP ----------

    private fun connect(url: String, token: String, range: String?): HttpURLConnection {
        var wait = 1000L
        repeat(4) { attempt ->
            val c = URL(url).openConnection() as HttpURLConnection
            c.setRequestProperty("Authorization", "Bearer $token")
            if (range != null) c.setRequestProperty("Range", "bytes=$range")
            c.connectTimeout = 20_000
            c.readTimeout = 60_000
            val code = c.responseCode
            if (code in 200..299) return c
            c.disconnect()
            if (code == 401 || code == 403 && attempt > 1) throw IOException("Accesso negato ($code)")
            if (code != 429 && code < 500 && code != 403) throw IOException("HTTP $code")
            Thread.sleep(wait)
            wait *= 2
        }
        throw IOException("Drive non risponde")
    }

    private fun request(url: String, token: String, range: String?): ByteArray {
        val c = connect(url, token, range)
        try {
            return c.inputStream.use { it.readBytes() }
        } finally {
            c.disconnect()
        }
    }

    private fun media(id: String) = "$API/$id?alt=media"

    private fun bytes(f: DFile, token: String, from: Long, to: Long) = request(media(f.id), token, "$from-$to")

    // ---------- ZIP ----------

    private fun u16(b: ByteArray, i: Int) = (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8)
    private fun u32(b: ByteArray, i: Int) = u16(b, i).toLong() or (u16(b, i + 2).toLong() shl 16)
    private fun u64(b: ByteArray, i: Int) = u32(b, i) or (u32(b, i + 4) shl 32)

    private fun entries(f: DFile, token: String): List<Entry> {
        val tailLen = minOf(f.size, 66_000L + 100)
        val tailStart = f.size - tailLen
        val tail = bytes(f, token, tailStart, f.size - 1)
        var e = -1
        for (i in tail.size - 22 downTo 0) if (u32(tail, i) == 0x06054b50L) {
            e = i; break
        }
        if (e < 0) throw IOException("${f.name} non è uno zip valido")
        var cdSize = u32(tail, e + 12)
        var cdOff = u32(tail, e + 16)
        if (cdOff == 0xFFFFFFFFL || cdSize == 0xFFFFFFFFL || u16(tail, e + 10) == 0xFFFF) {
            val loc = e - 20
            if (loc >= 0 && u32(tail, loc) == 0x07064b50L) {
                val z = u64(tail, loc + 8)
                val rec = bytes(f, token, z, z + 55)
                cdSize = u64(rec, 40)
                cdOff = u64(rec, 48)
            }
        }
        val cd = bytes(f, token, cdOff, cdOff + cdSize - 1)
        val out = ArrayList<Entry>()
        var p = 0
        while (p + 46 <= cd.size && u32(cd, p) == 0x02014b50L) {
            val method = u16(cd, p + 10)
            var comp = u32(cd, p + 20)
            var uncomp = u32(cd, p + 24)
            val n = u16(cd, p + 28)
            val x = u16(cd, p + 30)
            val k = u16(cd, p + 32)
            var off = u32(cd, p + 42)
            val name = String(cd, p + 46, n, Charsets.UTF_8)
            var q = p + 46 + n
            val end = q + x
            while (q + 4 <= end) {
                val id = u16(cd, q)
                val sz = u16(cd, q + 2)
                if (id == 1) {
                    var r = q + 4
                    if (uncomp == 0xFFFFFFFFL) {
                        uncomp = u64(cd, r); r += 8
                    }
                    if (comp == 0xFFFFFFFFL) {
                        comp = u64(cd, r); r += 8
                    }
                    if (off == 0xFFFFFFFFL) {
                        off = u64(cd, r)
                    }
                }
                q += 4 + sz
            }
            out.add(Entry(name, method, comp, off))
            p += 46 + n + x + k
        }
        return out
    }

    private fun readEntry(f: DFile, token: String, e: Entry, c: Collector) {
        val last = minOf(f.size - 1, e.off + 30 + e.name.length * 4 + 512 + e.comp)
        val con = connect(media(f.id), token, "${e.off}-$last")
        try {
            val ins = BufferedInputStream(con.inputStream, 16 * 1024)
            val hdr = readN(ins, 30)
            if (u32(hdr, 0) != 0x04034b50L) return
            val skip = u16(hdr, 26) + u16(hdr, 28)
            readN(ins, skip)
            val body: InputStream = Bounded(ins, e.comp)
            val data: InputStream = when (e.method) {
                8 -> InflaterInputStream(SequenceInputStream(body, ByteArrayInputStream(byteArrayOf(0))), Inflater(true), 16 * 1024)
                0 -> body
                else -> return
            }
            Importer.importJson(BufferedInputStream(data), c)
        } finally {
            con.disconnect()
        }
    }

    private fun readN(ins: InputStream, n: Int): ByteArray {
        val b = ByteArray(n)
        var o = 0
        while (o < n) {
            val r = ins.read(b, o, n - o)
            if (r < 0) throw IOException("fine inattesa")
            o += r
        }
        return b
    }

    private class Bounded(s: InputStream, private var left: Long) : FilterInputStream(s) {
        override fun read(): Int {
            if (left <= 0) return -1
            val r = super.read()
            if (r >= 0) left--
            return r
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left <= 0) return -1
            val r = super.read(b, off, minOf(len.toLong(), left).toInt())
            if (r > 0) left -= r
            return r
        }

        override fun close() {}
    }
}
