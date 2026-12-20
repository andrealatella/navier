package com.navier.app.source

import android.graphics.BitmapFactory
import com.navier.app.core.Config
import com.navier.app.core.LonLat
import com.navier.app.core.Workers
import com.navier.app.geo.Relief
import com.navier.app.geo.TileRange
import java.io.File
import java.io.IOException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

fun interface Ground {
    suspend fun around(points: List<LonLat>): Relief?
}

class ElevationSource(private val folder: File, private val decode: (ByteArray) -> IntArray = ::pixels) : Ground {
    @Volatile
    private var latest: Relief? = null

    override suspend fun around(points: List<LonLat>): Relief? {
        val range = TileRange.around(points, Config.ELEVATION_ZOOM)
        latest?.takeIf { it.range == range }?.let { return it }
        if (range.columns * range.rows > MAX_TILES) return null
        val tiles = coroutineScope {
            (range.top..range.bottom).flatMap { y -> (range.left..range.right).map { x -> async { tile(x, y) } } }.awaitAll()
        }
        return withContext(Workers.heavy) { assemble(range, tiles) }.also { latest = it }
    }

    private suspend fun tile(x: Int, y: Int): IntArray {
        val file = File(folder, "${Config.ELEVATION_ZOOM}-$x-$y.png")
        withContext(Workers.heavy) { if (file.exists()) runCatching { decode(file.readBytes()) }.getOrNull() else null }?.let { return it }
        val bytes = Net.bytes("${Config.ELEVATION_URL}/${Config.ELEVATION_ZOOM}/$x/$y.png")
        return withContext(Workers.heavy) { decode(bytes).also { save(bytes, file) } }
    }

    private fun save(bytes: ByteArray, file: File) {
        try {
            folder.mkdirs()
            val draft = File.createTempFile("tile", null, folder)
            draft.writeBytes(bytes)
            if (!draft.renameTo(file)) draft.delete()
        } catch (_: IOException) {
        }
    }

    private fun assemble(range: TileRange, tiles: List<IntArray>): Relief {
        val width = range.columns * Relief.TILE
        val heights = FloatArray(width * range.rows * Relief.TILE)
        tiles.forEachIndexed { index, pixels ->
            val left = index % range.columns * Relief.TILE
            val top = index / range.columns * Relief.TILE
            for (row in 0 until Relief.TILE) for (col in 0 until Relief.TILE) {
                heights[(top + row) * width + left + col] = Relief.terrarium(pixels[row * Relief.TILE + col])
            }
        }
        return Relief(range, heights)
    }

    private companion object {
        const val MAX_TILES = 30

        fun pixels(bytes: ByteArray): IntArray {
            val bitmap = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size)) { "quote non leggibili" }
            check(bitmap.width == Relief.TILE && bitmap.height == Relief.TILE) { "quote non leggibili" }
            return IntArray(Relief.TILE * Relief.TILE).also { bitmap.getPixels(it, 0, Relief.TILE, 0, 0, Relief.TILE, Relief.TILE) }
        }
    }
}
