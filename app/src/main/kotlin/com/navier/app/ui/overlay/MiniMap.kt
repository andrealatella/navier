package com.navier.app.ui.overlay

import android.graphics.Bitmap
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.navier.app.core.Cell
import com.navier.app.core.Config
import com.navier.app.core.LonLat
import com.navier.app.core.World
import com.navier.app.engine.RadarFrame
import com.navier.app.engine.RadarShader
import com.navier.app.engine.RadarSource
import com.navier.app.engine.RadarTimeline
import com.navier.app.geo.Geo
import com.navier.app.ui.kit.Ink
import com.navier.app.ui.kit.Txt
import com.navier.app.ui.kit.Type
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val PATCH_KM = 340.0
private const val PATCH_MOVE_KM = 15.0
private const val RANGE_MIN_KM = 14.0
private const val RANGE_IDLE_KM = 40.0
private const val RANGE_FAR_KM = 100.0
private const val RANGE_MAX_KM = 150.0
private val NoteHeight = 26.dp
private val Ground = Color(0xFF0A1122)

private class Patch(val image: ImageBitmap, val west: Double, val north: Double, val span: Double, val t: Long, val around: LonLat)

private fun crop(frame: RadarFrame, around: LonLat): Patch {
    val grid = frame.grid
    val half = (PATCH_KM * 1000 / cos(Geo.rad(around.lat)) / grid.pixel).roundToInt()
    val side = 2 * half
    val left = ((Geo.mercatorX(around.lon) - grid.left) / grid.pixel).roundToInt() - half
    val top = ((grid.top - Geo.mercatorY(around.lat)) / grid.pixel).roundToInt() - half
    val pixels = IntArray(side * side)
    for (y in maxOf(0, -top) until minOf(side, grid.height - top)) for (x in maxOf(0, -left) until minOf(side, grid.width - left)) {
        pixels[y * side + x] = RadarShader.palette[frame.shade[(y + top) * grid.width + x + left].toInt() and 0xFF]
    }
    val bitmap = Bitmap.createBitmap(pixels, side, side, Bitmap.Config.ARGB_8888)
    return Patch(bitmap.asImageBitmap(), grid.left + left * grid.pixel, grid.top - top * grid.pixel, side * grid.pixel, frame.t, around)
}

@Composable
fun MiniMap(world: World, radar: RadarTimeline, focus: Cell?, turn: Float, modifier: Modifier = Modifier) {
    val here = world.user?.point
    val frame = radar.images.lastOrNull()?.takeIf { radar.source == RadarSource.DPC }
    val patch by produceState<Patch?>(null, frame, here) {
        val shown = value
        if (frame == null || here == null) value = null
        else if (shown == null || shown.t != frame.t || Geo.distanceKm(shown.around, here) > PATCH_MOVE_KM) {
            value = withContext(Dispatchers.Default) { crop(frame, here) }
        }
    }
    val wide = if (here == null || focus == null) RANGE_IDLE_KM
    else (Geo.distanceKm(here, focus.center) / 2 + (focus.outline.maxOfOrNull { Geo.distanceKm(focus.center, it) } ?: 0.0)) * 1.2
    val pair = focus?.takeIf { here != null && wide <= RANGE_MAX_KM }
    val range by animateFloatAsState((if (wide > RANGE_MAX_KM) RANGE_FAR_KM else wide.coerceAtLeast(RANGE_MIN_KM)).toFloat(), spring(1f, 80f), label = "range")
    val east by animateFloatAsState(if (here == null || pair == null) 0f else ((Geo.mercatorX(pair.center.lon) - Geo.mercatorX(here.lon)) / 2).toFloat(), spring(1f, 80f), label = "east")
    val north by animateFloatAsState(if (here == null || pair == null) 0f else ((Geo.mercatorY(pair.center.lat) - Geo.mercatorY(here.lat)) / 2).toFloat(), spring(1f, 80f), label = "north")
    val note = when {
        here == null -> "In attesa del GPS"
        frame == null -> "Radar assente"
        (world.radarAgeS ?: 0.0) > Config.STALE_RADAR_S -> "Radar di ${((world.radarAgeS ?: 0.0) / 60).roundToInt()} min fa"
        else -> null
    }

    Box(modifier.background(Ground).clipToBounds()) {
        if (here != null) Canvas(Modifier.fillMaxSize()) {
            val tall = size.height - if (note == null) 0f else NoteHeight.toPx()
            val middle = Offset(size.width / 2, tall / 2)
            val perMeter = minOf(size.width, tall) / 2 / (range * 1000) * cos(Geo.rad(here.lat))
            val x0 = Geo.mercatorX(here.lon) + east
            val y0 = Geo.mercatorY(here.lat) + north
            fun spot(x: Double, y: Double) = Offset((middle.x + (x - x0) * perMeter).toFloat(), (middle.y + (y0 - y) * perMeter).toFloat())
            fun spot(p: LonLat) = spot(Geo.mercatorX(p.lon), Geo.mercatorY(p.lat))
            rotate(-turn, middle) {
                patch?.let {
                    val corner = spot(it.west, it.north)
                    val side = (it.span * perMeter).roundToInt()
                    drawImage(
                        it.image, dstOffset = IntOffset(corner.x.roundToInt(), corner.y.roundToInt()), dstSize = IntSize(side, side),
                        filterQuality = FilterQuality.Medium,
                    )
                }
                if (focus != null) drawCell(focus, ::spot)
                spot(here).let { rotate(turn, it) { drawPuck(it, world.user.headingDeg != null) } }
            }
        }
        if (note != null) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(NoteHeight).background(Ground), Alignment.Center) {
            Txt(note, style = Type.Small, color = Ink.Watch, lines = 1)
        }
    }
}

private fun DrawScope.drawCell(cell: Cell, spot: (LonLat) -> Offset) {
    val color = Ink.severity(cell.severity)
    if (cell.outline.size > 2) {
        val ring = Path()
        cell.outline.forEachIndexed { i, p -> spot(p).let { if (i == 0) ring.moveTo(it.x, it.y) else ring.lineTo(it.x, it.y) } }
        ring.close()
        drawPath(ring, Color(0xB3070B16), style = Stroke(4.dp.toPx(), join = StrokeJoin.Round))
        drawPath(ring, color, style = Stroke(2.dp.toPx(), join = StrokeJoin.Round))
    }
    val motion = cell.motion?.takeIf { cell.moving } ?: return
    val from = spot(cell.center)
    val toward = spot(Geo.destination(cell.center, motion.bearingDeg, 10.0)) - from
    val length = toward.getDistance().takeIf { it > 0f } ?: return
    val way = toward / length
    val tip = from + way * 20.dp.toPx()
    val side = Offset(-way.y, way.x)
    val wing = 6.dp.toPx()
    val arrow = Path().apply {
        moveTo(from.x, from.y)
        lineTo(tip.x, tip.y)
        (tip - way * wing + side * wing).let { moveTo(it.x, it.y) }
        lineTo(tip.x, tip.y)
        (tip - way * wing - side * wing).let { lineTo(it.x, it.y) }
    }
    drawPath(arrow, Color(0xB3070B16), style = Stroke(5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    drawPath(arrow, Color.White, style = Stroke(2.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
}

private fun DrawScope.drawPuck(at: Offset, directed: Boolean) {
    val unit = 1.dp.toPx()
    drawCircle(Color.White, 10 * unit, at)
    drawCircle(Ink.Accent, 8 * unit, at)
    if (!directed) {
        drawCircle(Color.White, 3 * unit, at)
        return
    }
    drawPath(
        Path().apply {
            moveTo(at.x, at.y - 5.6f * unit)
            lineTo(at.x + 4.2f * unit, at.y + 4.4f * unit)
            lineTo(at.x, at.y + 2.2f * unit)
            lineTo(at.x - 4.2f * unit, at.y + 4.4f * unit)
            close()
        },
        Color.White,
    )
}
