package app.mappaviaggi.data

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

object Src {
    const val PHOTO = 0
    const val TIMELINE = 1
    const val GALLERY = 2
}

class Pt(val t: Long, val lat: Double, val lon: Double, val src: Int)

class Flight(val t0: Long, val t1: Long)

/** Raccoglie i punti letti durante un'importazione. */
class Collector {
    val pts = ArrayList<Pt>()
    val flights = ArrayList<Flight>()
    val moods = HashMap<Long, MutableList<Int>>() // giorno -> voti umore (1-5) da Daylio

    @Synchronized
    fun mood(day: Long, score: Int) {
        moods.getOrPut(day) { ArrayList() }.add(score)
    }

    @Synchronized
    fun pt(t: Long, lat: Double, lon: Double, src: Int) {
        if (lat.isNaN() || lon.isNaN()) return
        if (lat == 0.0 && lon == 0.0) return
        if (lat < -90 || lat > 90 || lon < -180 || lon > 180) return
        if (t < 315_532_800_000L) return // prima del 1980: data sbagliata
        pts.add(Pt(t, lat, lon, src))
    }

    @Synchronized
    fun flight(t0: Long, t1: Long) {
        if (t1 > t0) flights.add(Flight(t0, t1))
    }
}

/** Salva i punti in locale, in un file binario semplice. Niente server. */
class Store(dir: File) {
    private val pf = File(dir, "points.bin")
    private val ff = File(dir, "flights.bin")
    private val mf = File(dir, "moods.bin")

    var points: List<Pt> = emptyList()
        private set
    var flights: List<Flight> = emptyList()
        private set
    var moods: Map<Long, Float> = emptyMap()
        private set

    private data class K(val s: Long, val a: Long, val b: Long)

    @Synchronized
    fun load() {
        points = readPoints()
        flights = readFlights()
        moods = readMoods()
    }

    /** Unisce i nuovi dati, toglie i doppioni e salva. Ritorna quanti punti nuovi. */
    @Synchronized
    fun add(c: Collector): Int {
        val before = points.size
        val seen = HashSet<K>(before + c.pts.size)
        val out = ArrayList<Pt>(before + c.pts.size)
        for (p in points) if (seen.add(key(p))) out.add(p)
        for (p in c.pts) if (seen.add(key(p))) out.add(p)
        out.sortBy { it.t }
        val fl = (flights + c.flights).distinctBy { it.t0 to it.t1 }.sortedBy { it.t0 }
        write(out, fl)
        points = out
        flights = fl
        if (c.moods.isNotEmpty()) {
            val m = HashMap(moods)
            for ((d, l) in c.moods) m[d] = l.average().toFloat()
            writeMoods(m)
            moods = m
        }
        return out.size - before
    }

    @Synchronized
    fun clear() {
        pf.delete()
        ff.delete()
        mf.delete()
        points = emptyList()
        flights = emptyList()
        moods = emptyMap()
    }

    private fun key(p: Pt) = K(p.t / 1000, Math.round(p.lat * 1e4), Math.round(p.lon * 1e4))

    private fun write(p: List<Pt>, f: List<Flight>) {
        val tp = File(pf.path + ".tmp")
        DataOutputStream(BufferedOutputStream(FileOutputStream(tp))).use { o ->
            o.writeInt(p.size)
            for (x in p) {
                o.writeLong(x.t); o.writeDouble(x.lat); o.writeDouble(x.lon); o.writeByte(x.src)
            }
        }
        tp.renameTo(pf)
        val tf = File(ff.path + ".tmp")
        DataOutputStream(BufferedOutputStream(FileOutputStream(tf))).use { o ->
            o.writeInt(f.size)
            for (x in f) {
                o.writeLong(x.t0); o.writeLong(x.t1)
            }
        }
        tf.renameTo(ff)
    }

    private fun readPoints(): List<Pt> {
        if (!pf.exists()) return emptyList()
        return try {
            DataInputStream(BufferedInputStream(FileInputStream(pf))).use { i ->
                val n = i.readInt()
                val out = ArrayList<Pt>(n)
                repeat(n) {
                    val t = i.readLong()
                    val la = i.readDouble()
                    val lo = i.readDouble()
                    val s = i.readByte().toInt()
                    out.add(Pt(t, la, lo, s))
                }
                out
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun writeMoods(m: Map<Long, Float>) {
        DataOutputStream(BufferedOutputStream(FileOutputStream(mf))).use { o ->
            o.writeInt(m.size)
            for ((d, v) in m) {
                o.writeLong(d); o.writeFloat(v)
            }
        }
    }

    private fun readMoods(): Map<Long, Float> {
        if (!mf.exists()) return emptyMap()
        return try {
            DataInputStream(BufferedInputStream(FileInputStream(mf))).use { i ->
                val n = i.readInt()
                val out = HashMap<Long, Float>(n)
                repeat(n) {
                    val d = i.readLong()
                    val v = i.readFloat()
                    out[d] = v
                }
                out
            }
        } catch (e: Exception) {
            emptyMap()
        }
    }

    /** Backup: zip con i file dei dati + le case scelte. */
    @Synchronized
    fun exportTo(out: java.io.OutputStream, homes: String) {
        java.util.zip.ZipOutputStream(BufferedOutputStream(out)).use { z ->
            for (f in listOf(pf, ff, mf)) {
                if (!f.exists()) continue
                z.putNextEntry(java.util.zip.ZipEntry(f.name))
                FileInputStream(f).use { it.copyTo(z) }
                z.closeEntry()
            }
            z.putNextEntry(java.util.zip.ZipEntry("homes.txt"))
            z.write(homes.toByteArray(Charsets.UTF_8))
            z.closeEntry()
        }
    }

    /** Ripristina un backup unendolo ai dati attuali. Ritorna il testo delle case, se presente. */
    @Synchronized
    fun importFrom(input: java.io.InputStream, dir: File): String? {
        val tmp = File(dir, "restore").apply { deleteRecursively(); mkdirs() }
        var homes: String? = null
        java.util.zip.ZipInputStream(BufferedInputStream(input)).use { z ->
            var e = z.nextEntry
            while (e != null) {
                val name = File(e.name).name
                if (name == "homes.txt") homes = z.readBytes().toString(Charsets.UTF_8)
                else if (name in setOf("points.bin", "flights.bin", "moods.bin")) FileOutputStream(File(tmp, name)).use { z.copyTo(it) }
                e = z.nextEntry
            }
        }
        val other = Store(tmp)
        other.load()
        val c = Collector()
        c.pts.addAll(other.points)
        c.flights.addAll(other.flights)
        for ((d, v) in other.moods) c.moods[d] = mutableListOf(Math.round(v))
        add(c)
        tmp.deleteRecursively()
        return homes
    }

    private fun readFlights(): List<Flight> {
        if (!ff.exists()) return emptyList()
        return try {
            DataInputStream(BufferedInputStream(FileInputStream(ff))).use { i ->
                val n = i.readInt()
                val out = ArrayList<Flight>(n)
                repeat(n) {
                    val a = i.readLong()
                    val b = i.readLong()
                    out.add(Flight(a, b))
                }
                out
            }
        } catch (e: Exception) {
            emptyList()
        }
    }
}
