package app.mappaviaggi.ui

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.widget.RemoteViews
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import app.mappaviaggi.MainActivity
import app.mappaviaggi.R
import app.mappaviaggi.analysis.Period
import app.mappaviaggi.geo.World
import java.io.File
import java.io.FileOutputStream
import kotlin.math.atan2

/** Widget della schermata home: il globo dell'anno con paesi e viaggi. */
class GlobeWidget : AppWidgetProvider() {

    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        push(ctx, mgr, ids)
    }

    companion object {
        private const val SIZE = 640

        fun render(ctx: Context, world: World?, p: Period, title: String) {
            // centro: media dei luoghi dell'anno
            val pins = p.drawing.pins
            var lat = 42.0
            var lon = 12.0
            if (pins.size >= 3) {
                var sl = 0.0
                var so = 0.0
                var n = 0
                var k = 0
                while (k + 2 < pins.size) {
                    so += Math.toDegrees(pins[k].toDouble())
                    sl += Math.toDegrees(atan2(pins[k + 1].toDouble(), pins[k + 2].toDouble()))
                    n++; k += 3
                }
                lat = sl / n; lon = so / n
            }
            val img = ImageBitmap(SIZE, SIZE)
            val style = GlobeStyle(p.countries, null, emptyList(), emptySet())
            CanvasDrawScope().draw(Density(1.6f), LayoutDirection.Ltr, Canvas(img), Size(SIZE.toFloat(), SIZE.toFloat())) {
                drawGlobe(world, style, p.drawing, Proj(SIZE.toFloat(), SIZE.toFloat(), 1f, lon.toFloat(), lat.toFloat()), 1f)
            }
            val bmp = img.asAndroidBitmap()
            FileOutputStream(File(ctx.filesDir, "widget.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            val text = "$title · ${p.countries.size} paesi · ${p.trips.size} viaggi"
            ctx.getSharedPreferences("widget", Context.MODE_PRIVATE).edit().putString("text", text).apply()
            val mgr = AppWidgetManager.getInstance(ctx)
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, GlobeWidget::class.java))
            if (ids.isNotEmpty()) push(ctx, mgr, ids)
        }

        private fun push(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
            val f = File(ctx.filesDir, "widget.png")
            val text = ctx.getSharedPreferences("widget", Context.MODE_PRIVATE).getString("text", "Apri l'app per aggiornare")
            val open = PendingIntent.getActivity(
                ctx, 0, Intent(ctx, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            for (id in ids) {
                val v = RemoteViews(ctx.packageName, R.layout.widget_globe)
                if (f.exists()) BitmapFactory.decodeFile(f.path)?.let { v.setImageViewBitmap(R.id.widget_img, it) }
                v.setTextViewText(R.id.widget_text, text)
                v.setOnClickPendingIntent(R.id.widget_root, open)
                mgr.updateAppWidget(id, v)
            }
        }
    }
}
