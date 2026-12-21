package com.navier.app.ui.map

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import com.navier.app.engine.RadarFrame
import com.navier.app.engine.RadarShader
import com.navier.app.geo.Geo
import com.navier.app.source.MeteoField
import com.navier.app.source.MeteoGrid

object Bitmaps {
    val empty: Bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)

    fun radar(frame: RadarFrame, reuse: Bitmap? = null, rowBuffer: IntArray? = null): Bitmap {
        val w = frame.grid.width
        val h = frame.grid.height
        val reused = reuse != null && reuse.width == w && reuse.height == h && !reuse.isRecycled
        val bitmap = if (reused) reuse.also { it.eraseColor(0) } else Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val row = if (rowBuffer != null && rowBuffer.size == w) rowBuffer else IntArray(w)
        for (y in 0 until h) {
            val base = y * w
            var lit = false
            for (x in 0 until w) {
                val v = frame.shade[base + x].toInt() and 0xFF
                if (v != 0) lit = true
                row[x] = RadarShader.palette[v]
            }
            if (lit) bitmap.setPixels(row, 0, w, 0, y, w, 1)
        }
        return bitmap
    }

    fun meteo(grid: MeteoGrid, field: MeteoField, hour: Int): Bitmap {
        val w = 180
        val h = 220
        val top = Geo.mercatorY(grid.north)
        val bottom = Geo.mercatorY(grid.south)
        val pixels = IntArray(w * h)
        for (y in 0 until h) {
            val lat = Geo.latOf(top + (bottom - top) * (y + 0.5) / h)
            for (x in 0 until w) {
                val lon = grid.west + (grid.east - grid.west) * (x + 0.5) / w
                pixels[y * w + x] = MeteoScale.color(grid.interpolate(field, hour, lon, lat) / field.top)
            }
        }
        return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
    }

    fun puck(density: Float, arrow: Boolean): Bitmap {
        val size = (58 * density).toInt()
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val c = size / 2f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.maskFilter = BlurMaskFilter(6 * density, BlurMaskFilter.Blur.NORMAL)
        paint.color = 0x80000000.toInt()
        canvas.drawCircle(c, c + density, 18 * density, paint)
        paint.maskFilter = null
        paint.shader = RadialGradient(c, c - 10 * density, 34 * density, 0xFF3C5CB8.toInt(), 0xFF1B2A5A.toInt(), Shader.TileMode.CLAMP)
        canvas.drawCircle(c, c, 18 * density, paint)
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2.2f * density
        paint.color = Color.WHITE
        canvas.drawCircle(c, c, 18 * density, paint)
        paint.style = Paint.Style.FILL
        if (arrow) {
            val path = Path().apply {
                moveTo(c, c - 10.5f * density)
                lineTo(c + 7.5f * density, c + 8 * density)
                lineTo(c, c + 4.2f * density)
                lineTo(c - 7.5f * density, c + 8 * density)
                close()
            }
            canvas.drawPath(path, paint)
        } else {
            canvas.drawCircle(c, c, 5.5f * density, paint)
        }
        return bitmap
    }

    fun pin(density: Float): Bitmap {
        val size = (30 * density).toInt()
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val c = size / 2f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = 0x55FFFFFF
        canvas.drawCircle(c, c, 13 * density, paint)
        paint.color = Color.WHITE
        canvas.drawCircle(c, c, 7.5f * density, paint)
        paint.color = 0xFF232C47.toInt()
        canvas.drawCircle(c, c, 3.2f * density, paint)
        return bitmap
    }
}

object MeteoScale {
    private val stops = arrayOf(
        0.00f to 0x002B4590, 0.05f to 0x002B4590, 0.14f to 0x782B4590, 0.32f to 0xA84C74DE.toInt(),
        0.52f to 0xB89DB4F2.toInt(), 0.70f to 0xC4EFC75E.toInt(), 0.86f to 0xCCF2914A.toInt(), 1.00f to 0xD6F0565B.toInt(),
    )
    val bar: List<Int> = List(24) { color(0.12 + it / 23.0 * 0.88) or (0xFF shl 24) }

    fun color(value: Double): Int {
        val t = value.coerceIn(0.0, 1.0).toFloat()
        val i = stops.indexOfLast { it.first <= t }.coerceIn(0, stops.size - 2)
        val (from, a) = stops[i]
        val (to, b) = stops[i + 1]
        val f = (t - from) / (to - from)
        fun part(shift: Int) = ((a ushr shift and 0xFF) + ((b ushr shift and 0xFF) - (a ushr shift and 0xFF)) * f).toInt()
        return (part(24) shl 24) or (part(16) shl 16) or (part(8) shl 8) or part(0)
    }
}
