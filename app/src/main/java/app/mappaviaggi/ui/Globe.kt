package app.mappaviaggi.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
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
import app.mappaviaggi.geo.RenderRing
import app.mappaviaggi.geo.World
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

const val MAX_ZOOM = 600f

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
        launch { zoom.animateTo(z.coerceIn(0.7f, MAX_ZOOM), tween(1000)) }
    }
}

/** Proiezione ortografica (globo visto da lontano). */
class Proj(w: Float, h: Float, zoom: Float, lonDeg: Float, latDeg: Float) {
    val cx = w / 2f
    val cy = h / 2f
    val r = min(w, h) * 0.44f * zoom
    private val lam0 = Math.toRadians(lonDeg.toDouble())
    private val phi0 = Math.toRadians(latDeg.toDouble())
    private val lam0f = lam0.toFloat()
    private val sP = sin(phi0).toFloat()
    private val cP = cos(phi0).toFloat()

    // centro della vista come vettore e ampiezza visibile, per saltare ciò che non si vede
    private val vx = (cos(phi0) * cos(lam0)).toFloat()
    private val vy = (cos(phi0) * sin(lam0)).toFloat()
    private val vz = sin(phi0).toFloat()
    private val viewAngle: Float = hypot(w, h).let { diag ->
        val dd = diag / 2f / r
        if (dd >= 1f) (Math.PI / 2).toFloat() else asin(dd)
    }

    val xy = FloatArray(2)

    fun visible(ring: RenderRing): Boolean {
        val dot = (ring.cx * vx + ring.cy * vy + ring.cz * vz).coerceIn(-1f, 1f)
        return acos(dot) <= viewAngle + ring.rad
    }

    /** Ritorna false se il punto è dietro il globo. h = altezza (archi dei voli). */
    fun project(lon: Float, sinLat: Float, cosLat: Float, h: Float): Boolean {
        val dl = lon - lam0f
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

    /** Dal punto sullo schermo a (lat, lon), o null se fuori dal globo. */
    fun inverse(px: Float, py: Float): DoubleArray? {
        val x = ((px - cx) / r).toDouble()
        val y = (-(py - cy) / r).toDouble()
        val rho = sqrt(x * x + y * y)
        if (rho > 1.0) return null
        if (rho < 1e-12) return doubleArrayOf(Math.toDegrees(phi0), Math.toDegrees(lam0))
        val c = asin(rho)
        val sc = sin(c)
        val cc = cos(c)
        val lat = asin(cc * sin(phi0) + y * sc * cos(phi0) / rho)
        var lon = Math.toDegrees(lam0 + atan2(x * sc, rho * cos(phi0) * cc - y * sin(phi0) * sc))
        while (lon > 180) lon -= 360.0
        while (lon < -180) lon += 360.0
        return doubleArrayOf(Math.toDegrees(lat), lon)
    }
}

private val Ocean1 = Color(0xFF101A70)
private val Ocean2 = Color(0xFF070D3D)
private val Ocean3 = Color(0xFF02041A)
private val Land = Color(0xFF040509)
private val LandBorder = Color(0xFF1C2460)
private val Visited = Color(0xFFCDD0DB)
private val VisitedBorder = Color(0xFF7C8199)
private val Selected = Color(0xFF9FB0FF)
private val RegionDark = Color(0xFF1A2050)
private val Rim = Color(0xFF3550FF)
private val FlightColor = Color(0xFF8E9CFF)
private val PinColor = Color(0xFFFF5A5F)

class GlobeStyle(
    val visited: Set<String>,
    val selected: String?,
    val regionRings: List<RenderRing>,
    val visitedRegions: Set<String>
)

/** onTap: (lat, lon) del punto toccato, oppure l'indice del segnaposto toccato (altrimenti -1). */
@Composable
fun Globe(
    world: World?,
    style: GlobeStyle,
    drawing: Drawing,
    cam: GlobeCamera,
    onTap: (lat: Double?, lon: Double?, pin: Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    val pins by rememberUpdatedState(drawing.pins)
    val tap by rememberUpdatedState(onTap)
    Canvas(
        modifier
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoomCh, _ ->
                    val base = min(size.width, size.height) * 0.44f
                    val r = base * cam.zoom.value
                    val newZoom = (cam.zoom.value * zoomCh).coerceIn(0.7f, MAX_ZOOM)
                    val newLon = cam.lon.value - pan.x / r * 57.29578f
                    val newLat = (cam.lat.value + pan.y / r * 57.29578f).coerceIn(-85f, 85f)
                    scope.launch {
                        cam.zoom.snapTo(newZoom)
                        cam.lon.snapTo(newLon)
                        cam.lat.snapTo(newLat)
                    }
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onDoubleTap = {
                        scope.launch { cam.zoom.animateTo((cam.zoom.value * 2.5f).coerceAtMost(MAX_ZOOM), tween(300)) }
                    },
                    onTap = { o ->
                        val p = Proj(size.width.toFloat(), size.height.toFloat(), cam.zoom.value, cam.lon.value, cam.lat.value)
                        val pp = pins
                        var best = -1
                        var bestD = 28f * density
                        var k = 0
                        while (k + 2 < pp.size) {
                            if (p.project(pp[k], pp[k + 1], pp[k + 2], 0f)) {
                                val dd = hypot(p.xy[0] - o.x, p.xy[1] - 12f * density - o.y)
                                if (dd < bestD) {
                                    bestD = dd; best = k / 3
                                }
                            }
                            k += 3
                        }
                        if (best >= 0) {
                            tap(null, null, best)
                        } else {
                            val ll = p.inverse(o.x, o.y)
                            tap(ll?.get(0), ll?.get(1), -1)
                        }
                    }
                )
            }
    ) {
        val p = Proj(size.width, size.height, cam.zoom.value, cam.lon.value, cam.lat.value)
        drawGlobe(world, style, drawing, p, cam.zoom.value)
    }
}

private fun ringPath(path: Path, ring: RenderRing, p: Proj, tmp: FloatArray) {
    val n = ring.lon.size
    var vis = false
    for (k in 0 until n) {
        if (p.project(ring.lon[k], ring.sinLat[k], ring.cosLat[k], 0f)) vis = true
        tmp[2 * k] = p.xy[0]
        tmp[2 * k + 1] = p.xy[1]
    }
    if (!vis) return
    path.moveTo(tmp[0], tmp[1])
    for (k in 1 until n) path.lineTo(tmp[2 * k], tmp[2 * k + 1])
    path.close()
}

fun DrawScope.drawGlobe(world: World?, style: GlobeStyle, drawing: Drawing, p: Proj, zoom: Float) {
    val d = density
    val r = p.r
    val c0 = Offset(p.cx, p.cy)

    // alone blu
    drawCircle(Rim.copy(alpha = 0.10f), r + 14 * d, c0, style = Stroke(22 * d))
    drawCircle(Rim.copy(alpha = 0.30f), r + 4 * d, c0, style = Stroke(7 * d))

    // oceano
    drawCircle(
        Brush.radialGradient(listOf(Ocean1, Ocean2, Ocean3), center = Offset(p.cx + r * 0.25f, p.cy - r * 0.3f), radius = r * 1.35f),
        r, c0
    )

    if (world != null) {
        val rings = if (zoom > 3f) world.renderFine else world.render
        var maxN = 0
        for (ring in rings) if (ring.lon.size > maxN) maxN = ring.lon.size
        for (ring in style.regionRings) if (ring.lon.size > maxN) maxN = ring.lon.size
        val tmp = FloatArray(maxN * 2)
        val land = Path().apply { fillType = PathFillType.EvenOdd }
        val vis = Path().apply { fillType = PathFillType.EvenOdd }
        val sel = Path().apply { fillType = PathFillType.EvenOdd }
        for (ring in rings) {
            if (!p.visible(ring)) continue
            val path = when {
                ring.key == style.selected -> sel
                ring.key in style.visited -> vis
                else -> land
            }
            ringPath(path, ring, p, tmp)
        }
        drawPath(land, Land)
        drawPath(land, LandBorder, style = Stroke(0.6f * d))
        drawPath(vis, Visited)
        drawPath(vis, VisitedBorder, style = Stroke(0.6f * d))
        if (style.selected != null) {
            if (style.regionRings.isNotEmpty()) {
                val rv = Path().apply { fillType = PathFillType.EvenOdd }
                val ro = Path().apply { fillType = PathFillType.EvenOdd }
                for (ring in style.regionRings) {
                    if (!p.visible(ring)) continue
                    ringPath(if (ring.key in style.visitedRegions) rv else ro, ring, p, tmp)
                }
                drawPath(ro, RegionDark)
                drawPath(rv, Selected)
                drawPath(ro, Selected.copy(alpha = 0.5f), style = Stroke(0.8f * d))
                drawPath(rv, Color.White, style = Stroke(0.8f * d))
            } else {
                drawPath(sel, Selected)
            }
            drawPath(sel, Color.White, style = Stroke(1.6f * d))
        }
    }

    // ombra: lato in basso a sinistra più scuro (sparisce quando sei vicino)
    val shade = (0.65f / zoom).coerceIn(0f, 0.65f)
    if (shade > 0.02f) {
        drawCircle(
            Brush.radialGradient(
                listOf(Color.Transparent, Color.Transparent, Color.Black.copy(alpha = shade)),
                center = Offset(p.cx + r * 0.35f, p.cy - r * 0.4f), radius = r * 1.75f
            ),
            r, c0
        )
    }

    // tragitti
    for (line in drawing.lines) {
        val path = Path()
        var pen = false
        for (k in line.lon.indices) {
            val h = line.h?.get(k) ?: 0f
            val v = p.project(line.lon[k], line.sinLat[k], line.cosLat[k], h)
            if (!v) {
                pen = false; continue
            }
            if (!pen) path.moveTo(p.xy[0], p.xy[1]) else path.lineTo(p.xy[0], p.xy[1])
            pen = true
        }
        when {
            line.flight -> {
                drawPath(path, FlightColor.copy(alpha = 0.25f), style = Stroke(6 * d, cap = StrokeCap.Round, join = StrokeJoin.Round))
                drawPath(path, FlightColor, style = Stroke(1.8f * d, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            line.faint -> drawPath(path, Color.White.copy(alpha = 0.30f), style = Stroke(1f * d, cap = StrokeCap.Round, join = StrokeJoin.Round))
            else -> drawPath(path, Color.White.copy(alpha = 0.85f), style = Stroke(1.6f * d, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }

    // punti: da vicino tutti i punti precisi, da lontano un puntino per zona
    val pts = if (zoom > 6f && drawing.fine.isNotEmpty()) drawing.fine else drawing.dots
    if (pts.isNotEmpty()) {
        val list = ArrayList<Offset>()
        var k = 0
        while (k + 2 < pts.size) {
            if (p.project(pts[k], pts[k + 1], pts[k + 2], 0f)) {
                val x = p.xy[0]
                val y = p.xy[1]
                if (x >= -10 && y >= -10 && x <= size.width + 10 && y <= size.height + 10) list.add(Offset(x, y))
            }
            k += 3
        }
        val w = if (zoom > 6f) 4f else 3f
        drawPoints(list, PointMode.Points, Color(0xFFFFD27A).copy(alpha = 0.75f), strokeWidth = w * d, cap = StrokeCap.Round)
    }

    // segnaposto dei luoghi (i più in basso disegnati per ultimi)
    val pins = drawing.pins
    if (pins.isNotEmpty()) {
        val pos = ArrayList<Offset>(pins.size / 3)
        var k = 0
        while (k + 2 < pins.size) {
            if (p.project(pins[k], pins[k + 1], pins[k + 2], 0f)) pos.add(Offset(p.xy[0], p.xy[1]))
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
