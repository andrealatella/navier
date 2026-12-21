package com.navier.app.geo

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Inflater

class Raster(
    val width: Int,
    val height: Int,
    val originX: Double,
    val originY: Double,
    val pixel: Double,
    val values: FloatArray,
)

object GeoTiff {
    private const val WIDTH = 256
    private const val HEIGHT = 257
    private const val BITS = 258
    private const val COMPRESSION = 259
    private const val STRIP_OFFSETS = 273
    private const val SAMPLES = 277
    private const val ROWS_PER_STRIP = 278
    private const val STRIP_BYTES = 279
    private const val PREDICTOR = 317
    private const val SAMPLE_FORMAT = 339
    private const val PIXEL_SCALE = 33550
    private const val TIE_POINT = 33922
    private const val MAX_PIXELS = 64_000_000L
    private val TYPE_SIZES = intArrayOf(0, 1, 1, 2, 4, 8, 1, 1, 2, 4, 8, 4, 8)

    fun decode(bytes: ByteArray): Raster {
        require(bytes.size >= 8) { "file TIFF troppo corto" }
        val buffer = ByteBuffer.wrap(bytes)
        buffer.order(
            when (String(bytes, 0, 2, Charsets.US_ASCII)) {
                "II" -> ByteOrder.LITTLE_ENDIAN
                "MM" -> ByteOrder.BIG_ENDIAN
                else -> error("formato TIFF non riconosciuto")
            },
        )
        require(buffer.getShort(2).toInt() == 42) { "versione TIFF non supportata" }
        val tags = readTags(buffer)
        val width = tags.int(WIDTH)
        val height = tags.int(HEIGHT)
        require(width > 0 && height > 0 && width.toLong() * height.toLong() <= MAX_PIXELS) { "dimensioni TIFF non valide" }
        require(tags.int(BITS) == 32 && tags.int(SAMPLE_FORMAT, 1) == 3) { "campioni TIFF non float32" }
        require(tags.int(SAMPLES, 1) == 1) { "TIFF multibanda" }
        val predictor = tags.int(PREDICTOR, 1)
        require(predictor == 1 || predictor == 3) { "predittore TIFF non supportato" }
        val offsets = tags[STRIP_OFFSETS] ?: error("TIFF a tile non supportato")
        val counts = tags[STRIP_BYTES] ?: error("tag TIFF $STRIP_BYTES mancante")
        require(offsets.size == counts.size) { "strip TIFF incoerenti" }
        val rawRowsPerStrip = tags[ROWS_PER_STRIP]?.firstOrNull()?.toLong() ?: height.toLong()
        val rowsPerStrip = rawRowsPerStrip.coerceIn(1L, height.toLong()).toInt()
        val compression = tags.int(COMPRESSION, 1)
        val values = FloatArray(width * height)
        val strip = ByteArray(rowsPerStrip * width * 4)
        val lzw = Lzw()
        var row = 0
        for (s in offsets.indices) {
            if (row >= height) break
            val rows = minOf(rowsPerStrip, height - row)
            val size = rows * width * 4
            val start = offsets[s].toLong()
            val count = counts[s].toLong()
            require(start >= 0 && count >= 0 && start + count <= bytes.size) { "strip TIFF fuori limite" }
            when (compression) {
                1 -> {
                    require(count >= size) { "strip TIFF troncata" }
                    System.arraycopy(bytes, start.toInt(), strip, 0, size)
                }
                5 -> lzw.decode(bytes, start.toInt(), count.toInt(), strip, size)
                8, 32946 -> inflate(bytes, start.toInt(), count.toInt(), strip, size)
                else -> error("compressione TIFF $compression non supportata")
            }
            if (predictor == 3) undoFloatPredictor(strip, rows, width, buffer.order())
            ByteBuffer.wrap(strip, 0, size).order(buffer.order()).asFloatBuffer().get(values, row * width, rows * width)
            row += rows
        }
        require(row == height) { "righe TIFF incomplete" }
        val scale = tags[PIXEL_SCALE]?.takeIf { it.size >= 2 } ?: error("TIFF senza georeferenziazione")
        val tie = tags[TIE_POINT]?.takeIf { it.size >= 6 } ?: error("TIFF senza georeferenziazione")
        return Raster(width, height, tie[3] - tie[0] * scale[0], tie[4] + tie[1] * scale[1], scale[0], values)
    }

    private fun Map<Int, DoubleArray>.int(tag: Int, default: Int? = null): Int =
        this[tag]?.firstOrNull()?.toInt() ?: default ?: error("tag TIFF $tag mancante")

    private fun readTags(buffer: ByteBuffer): Map<Int, DoubleArray> {
        val limit = buffer.limit()
        val ifd = buffer.getInt(4)
        require(ifd in 8..limit - 2) { "IFD TIFF non valido" }
        val entries = buffer.getShort(ifd).toInt() and 0xFFFF
        require(ifd + 2L + entries * 12L <= limit) { "IFD TIFF troncato" }
        val tags = HashMap<Int, DoubleArray>(entries)
        for (i in 0 until entries) {
            val at = ifd + 2 + i * 12
            val tag = buffer.getShort(at).toInt() and 0xFFFF
            val type = buffer.getShort(at + 2).toInt()
            val count = buffer.getInt(at + 4)
            val size = TYPE_SIZES.getOrElse(type) { 0 }
            if (size == 0 || count < 0 || type == 2 || type == 5 || type == 10) continue
            val bytesNeeded = size.toLong() * count.toLong()
            val base = if (bytesNeeded <= 4L) at + 8 else buffer.getInt(at + 8)
            require(base >= 0 && base + bytesNeeded <= limit) { "tag TIFF $tag fuori limite" }
            tags[tag] = DoubleArray(count) { k ->
                val p = base + k * size
                when (type) {
                    1, 6, 7 -> (buffer.get(p).toInt() and 0xFF).toDouble()
                    3, 8 -> (buffer.getShort(p).toInt() and 0xFFFF).toDouble()
                    4, 9 -> (buffer.getInt(p).toLong() and 0xFFFFFFFFL).toDouble()
                    11 -> buffer.getFloat(p).toDouble()
                    else -> buffer.getDouble(p)
                }
            }
        }
        return tags
    }

    private fun inflate(source: ByteArray, start: Int, count: Int, target: ByteArray, size: Int) {
        val inflater = Inflater()
        try {
            inflater.setInput(source, start, count)
            var done = 0
            while (done < size) {
                val read = inflater.inflate(target, done, size - done)
                if (read == 0) break
                done += read
            }
            require(done == size) { "strip TIFF troncata" }
        } finally {
            inflater.end()
        }
    }

    private fun undoFloatPredictor(strip: ByteArray, rows: Int, width: Int, order: ByteOrder) {
        val stride = width * 4
        val line = ByteArray(stride)
        for (r in 0 until rows) {
            val base = r * stride
            for (i in 1 until stride) strip[base + i] = (strip[base + i] + strip[base + i - 1]).toByte()
            System.arraycopy(strip, base, line, 0, stride)
            for (x in 0 until width) for (b in 0..3) {
                val slot = if (order == ByteOrder.BIG_ENDIAN) b else 3 - b
                strip[base + x * 4 + slot] = line[b * width + x]
            }
        }
    }

    private class Lzw {
        private val prefix = IntArray(4096)
        private val suffix = ByteArray(4096)
        private val length = IntArray(4096)

        init {
            for (i in 0..255) {
                suffix[i] = i.toByte()
                length[i] = 1
            }
        }

        fun decode(source: ByteArray, start: Int, count: Int, target: ByteArray, size: Int) {
            val end = start + count
            var at = start
            var bits = 0
            var held = 0
            var codeSize = 9
            var next = 258
            var previous = -1
            var out = 0
            while (out < size) {
                while (held < codeSize) {
                    require(at < end) { "strip TIFF troncata" }
                    bits = (bits shl 8) or (source[at++].toInt() and 0xFF)
                    held += 8
                }
                held -= codeSize
                val code = (bits ushr held) and ((1 shl codeSize) - 1)
                bits = bits and ((1 shl held) - 1)
                if (code == 257) break
                if (code == 256) {
                    codeSize = 9
                    next = 258
                    previous = -1
                    continue
                }
                if (previous == -1) {
                    require(code < 256) { "codice LZW non valido" }
                    target[out++] = code.toByte()
                    previous = code
                    continue
                }
                require(code in 0..next && code < 4096) { "codice LZW non valido" }
                val known = code < next
                val entry = if (known) code else previous
                val span = length[entry]
                require(span > 0) { "codice LZW non valido" }
                var node = entry
                var write = out + span - 1
                while (write >= out) {
                    if (write < size) target[write] = suffix[node]
                    node = prefix[node]
                    write--
                }
                val first = target[out]
                out += span
                if (!known && out < size) target[out++] = first
                if (next < 4096) {
                    prefix[next] = previous
                    suffix[next] = first
                    length[next] = length[previous] + 1
                    next++
                }
                if (next + 1 >= (1 shl codeSize) && codeSize < 12) codeSize++
                previous = code
            }
            require(out >= size) { "strip TIFF troncata" }
        }
    }
}
