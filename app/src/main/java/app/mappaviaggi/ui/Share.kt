package app.mappaviaggi.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.core.content.FileProvider
import app.mappaviaggi.analysis.Period
import java.io.File
import java.io.FileOutputStream

object Share {
    fun share(ctx: Context, globeRaw: Bitmap, title: String, p: Period) {
        val globe = globeRaw.copy(Bitmap.Config.ARGB_8888, false)
        val w = 1080
        val h = 1350
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        cv.drawColor(android.graphics.Color.BLACK)

        val scale = minOf(w.toFloat() / globe.width, 920f / globe.height)
        val gw = globe.width * scale
        val gh = globe.height * scale
        cv.drawBitmap(globe, null, RectF((w - gw) / 2, 40f, (w + gw) / 2, 40f + gh), null)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val grey = Paint(paint).apply {
            color = 0xFF9A9AA0.toInt()
            typeface = Typeface.DEFAULT
        }
        paint.textSize = 60f
        cv.drawText(title, w / 2f, 1010f, paint)

        val stats = listOf(pct(p.worldPct) to "Del mondo", p.trips.size.toString() to "Viaggi", p.countries.size.toString() to "Paesi")
        stats.forEachIndexed { i, (v, l) ->
            val x = w * (i * 2 + 1) / 6f
            paint.textSize = 88f
            cv.drawText(v, x, 1150f, paint)
            grey.textSize = 38f
            cv.drawText(l, x, 1205f, grey)
        }
        grey.textSize = 30f
        cv.drawText(kmText(p.km) + " percorsi", w / 2f, 1300f, grey)

        val dir = File(ctx.cacheDir, "shared").apply { mkdirs() }
        val f = File(dir, "mappaviaggi.png")
        FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
        val send = Intent(Intent.ACTION_SEND)
            .setType("image/png")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ctx.startActivity(Intent.createChooser(send, "Condividi"))
    }
}
