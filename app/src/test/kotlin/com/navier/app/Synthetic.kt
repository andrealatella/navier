package com.navier.app

import com.navier.app.core.LonLat
import com.navier.app.core.Strike
import com.navier.app.engine.EchoGrid
import com.navier.app.engine.GridFrame
import com.navier.app.geo.Geo
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.roundToInt

const val MINUTE = 60_000L

object Synthetic {
    private const val SIZE = 180
    private val frame = GridFrame(SIZE, SIZE, Geo.mercatorX(8.0), Geo.mercatorY(46.0), 1000.0)

    class Blob(val col: Double, val row: Double, val peak: Double, val radius: Double = 13.0)

    fun echo(vararg blobs: Blob): EchoGrid {
        val out = ByteArray(SIZE * SIZE)
        for (row in 0 until SIZE) for (col in 0 until SIZE) {
            var dbz = 0.0
            for (b in blobs) {
                val d2 = (col - b.col) * (col - b.col) + (row - b.row) * (row - b.row)
                dbz = max(dbz, b.peak * exp(-d2 / (2 * b.radius * b.radius)))
            }
            if (dbz >= 10) out[row * SIZE + col] = (dbz * 2).roundToInt().toByte()
        }
        return EchoGrid(frame, out)
    }

    fun burst(n: Int, at: LonLat, t: Long, spread: Double = 0.02) = List(n) { i ->
        Strike(t, at.lat + ((i / 5) % 5 - 2) * spread, at.lon + ((i % 5) - 2) * spread)
    }

    fun resource(name: String): ByteArray =
        checkNotNull(javaClass.classLoader?.getResourceAsStream(name)).use { it.readBytes() }
}
