package app.mappaviaggi.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import app.mappaviaggi.analysis.Drawing
import app.mappaviaggi.geo.World
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

class GlobeCamera {
    val lon = Animatable(12f)
    val lat = Animatable(38f)
    val zoom = Animatable(1f)

    suspend fun focus(la: Double, lo: Double, z: Float) = coroutineScope {
        val cur = lon.value
        var target = lo.toFloat()
        while (target - cur > 180f) target -= 360f
        while (target - cur < -180f) target += 360f
        val tLon = target
        launch { lon.animateTo(tLon, tween(1000)) }
        launch { lat.animateTo(la.toFloat().coerceIn(-80f, 80f), tween(1000)) }
        launch { zoom.animateTo(z, tween(1000)) }
    }
}

private val Ocean1 = Color(0xFF101A70)
private val Ocean2 = Color(0xFF070D3D)
private val Ocean3 = Color(0xFF02041A)
private val Land = Color(0xFF040509)
private val LandBorder = Color(0xFF1C2460)
private val Visited = Color(0xFFCDD0DB)
private val VisitedBorder = Color(0xFF7C8199)
private val Rim = Color(0xFF3550FF)
private val FlightColor = Color(0xFF8E9CFF)
private val PinColor = Color(0xFFFF5A5F)

@Composable
fun Globe(
    world: World?,
    visited: Set<String>,
    drawing: Drawing,
    cam: GlobeCamera,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    Canvas(
        modifier.pointerInput(Unit) {
            detectTransformGestures { _, pan, zoomCh, _ ->
                val base = min(size.width, size.height) * 0.44f
                val r = base * cam.zoom.value
                val newZoom = (cam.zoom.value * zoomCh).coerceIn(0.7f, 40f)
                val newLon = cam.lon.value - pan.x / r * 57.29578f
                val newLat = (cam.lat.value + pan.y / r * 57.29578f).coerceIn(-85f, 85f)
                scope.launch {
                    cam.zoom.snapTo(newZoom)
                    cam.lon.snapTo(newLon)
                    cam.lat.snapTo(newLat)
                }
            }
        }
    ) {
        drawGlobe(world, visited, drawing, cam.lon.value, cam.lat.value, cam.zoom.value)
    }
}

private fun DrawScope.drawGlobe(
    world: World?,
    visited: Set<String>,
    drawing: Drawing,
    lonDeg: Float,
    latDeg: Float,
    zoom: Float
) {
    val d = density
    val r = min(size.width, size.height) * 0.44f * zoom
    val cx = size.width / 2f
    val cy = size.height / 2f
    val c0 = Offset(cx, cy)
    val lam0 = Math.toRadians(lonDeg.toDouble()).toFloat()
    val phi0 = Math.toRadians(latDeg.toDouble())
    val sP = sin(phi0).toFloat()
    val cP = cos(phi0).toFloat()

    // alone blu
    drawCircle(Rim.copy(alpha = 0.10f), r + 14 * d, c0, style = Stroke(22 * d))
    drawCircle(Rim.copy(alpha = 0.30f), r + 4 * d, c0, style = Stroke(7 * d))

    // oceano
    drawCircle(
        Brush.radialGradient(listOf(Ocean1, Ocean2, Ocean3), center = Offset(cx + r * 0.25f, cy - r * 0.3f), radius = r * 1.35f),
        r, c0
    )

    val xy = FloatArray(2)

    // proiezione ortografica; ritorna false se il punto è dietro il globo
    fun proj(lon: Float, sinLat: Float, cosLat: Float, h: Float): Boolean {
        val dl = lon - lam0
        val cdl = cos(dl)
        val x = cosLat * sin(dl)
        val y = cP * sinLat - sP * cosLat * cdl
        val c = sP * sinLat + cP * cosLat * cdl
        val s = 1f + h
        var vis = c >= 0f
        if (!vis && h > 0f) vis = (x * x + y * y) * s * s > 1f
        if (!vis && h == 0f) {
            val nn = sqrt(x * x + y * y).coerceAtLeast(1e-6f)
            xy[0] = cx + r * x / nn
            xy[1] = cy - r * y / nn
            return false
        }
        xy[0] = cx + r * x * s
        xy[1] = cy - r * y * s
        return vis
    }

    if (world != null) {
        val land = Path().apply { fillType = PathFillType.EvenOdd }
        val vis = Path().apply { fillType = PathFillType.EvenOdd }
        for (ring in world.render) {
            val n = ring.lon.size
            var any = false
            for (k in 0 until n) {
                val dl = ring.lon[k] - lam0
                if (sP * ring.sinLat[k] + cP * ring.cosLat[k] * cos(dl) >= 0f) {
                    any = true; break
                }
            }
            if (!any) continue
            val p = if (ring.a3 in visited) vis else land
            for (k in 0 until n) {
                proj(ring.lon[k], ring.sinLat[k], ring.cosLat[k], 0f)
                if (k == 0) p.moveTo(xy[0], xy[1]) else p.lineTo(xy[0], xy[1])
            }
            p.close()
        }
        drawPath(land, Land)
        drawPath(land, LandBorder, style = Stroke(0.6f * d))
        drawPath(vis, Visited)
        drawPath(vis, VisitedBorder, style = Stroke(0.6f * d))
    }

    // ombra: lato in basso a sinistra più scuro
    drawCircle(
        Brush.radialGradient(
            listOf(Color.Transparent, Color.Transparent, Color.Black.copy(alpha = 0.65f)),
            center = Offset(cx + r * 0.35f, cy - r * 0.4f), radius = r * 1.75f
        ),
        r, c0
    )

    // tragitti
    for (line in drawing.lines) {
        val path = Path()
        var pen = false
        val n = line.lon.size
        for (k in 0 until n) {
            val h = line.h?.get(k) ?: 0f
            val v = proj(line.lon[k], line.sinLat[k], line.cosLat[k], h)
            if (!v) {
                pen = false; continue
            }
            if (!pen) path.moveTo(xy[0], xy[1]) else path.lineTo(xy[0], xy[1])
            pen = true
        }
        if (line.flight) {
            drawPath(path, FlightColor.copy(alpha = 0.25f), style = Stroke(6 * d, cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawPath(path, FlightColor, style = Stroke(1.8f * d, cap = StrokeCap.Round, join = StrokeJoin.Round))
        } else if (line.faint) {
            drawPath(path, Color.White.copy(alpha = 0.30f), style = Stroke(1f * d, cap = StrokeCap.Round, join = StrokeJoin.Round))
        } else {
            drawPath(path, Color.White.copy(alpha = 0.85f), style = Stroke(1.6f * d, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }

    // luoghi delle foto
    val dots = drawing.dots
    if (dots.isNotEmpty()) {
        val list = ArrayList<Offset>(dots.size / 3)
        var k = 0
        while (k + 2 < dots.size) {
            if (proj(dots[k], dots[k + 1], dots[k + 2], 0f)) list.add(Offset(xy[0], xy[1]))
            k += 3
        }
        drawPoints(list, PointMode.Points, Color(0xFFFFD27A).copy(alpha = 0.7f), strokeWidth = 3f * d, cap = StrokeCap.Round)
    }

    // segnaposto dei luoghi (i più in basso disegnati per ultimi)
    val pins = drawing.pins
    if (pins.isNotEmpty()) {
        val pos = ArrayList<Offset>(pins.size / 3)
        var k = 0
        while (k + 2 < pins.size) {
            if (proj(pins[k], pins[k + 1], pins[k + 2], 0f)) pos.add(Offset(xy[0], xy[1]))
            k += 3
        }
        pos.sortBy { it.y }
        val s = (0.8f + 0.12f * min(zoom, 5f)) * d
        val head = 6f * s
        for (o in pos) {
            val body = Path().apply {
                moveTo(o.x, o.y)
                lineTo(o.x - head * 0.8f, o.y - head * 1.7f)
                lineTo(o.x + head * 0.8f, o.y - head * 1.7f)
                close()
            }
            val hc = Offset(o.x, o.y - head * 2f)
            drawCircle(Color.Black.copy(alpha = 0.5f), head + 1.2f * d, hc)
            drawPath(body, PinColor)
            drawCircle(PinColor, head, hc)
            drawCircle(Color.White, head * 0.42f, hc)
        }
    }

    // bordo
    drawCircle(Rim, r, c0, style = Stroke(1.6f * d))
}
