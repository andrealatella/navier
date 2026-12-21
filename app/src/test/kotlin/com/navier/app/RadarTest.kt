package com.navier.app

import com.navier.app.core.LonLat
import com.navier.app.engine.CellTracker
import com.navier.app.engine.DpcProjection
import com.navier.app.engine.ProductGrid
import com.navier.app.engine.RadarShader
import com.navier.app.engine.RadarWarp
import com.navier.app.geo.GeoTiff
import com.navier.app.session.FrameFile
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class RadarTest {
    private val raster = GeoTiff.decode(Synthetic.resource("dpc_vmi_sample.tif"))
    private val warp = RadarWarp.of(raster)
    private val echo = warp.warp(raster)

    @Test
    fun projectionMatchesReference() {
        val out = DoubleArray(2)
        val cases = listOf(
            listOf(12.5, 42.0, 0.0, 0.0),
            listOf(9.19, 45.46, -258884.1588, 389763.1128),
            listOf(5.5, 36.0, -631633.3636, -643349.0124),
            listOf(20.5, 47.5, 602574.5327, 642310.6757),
        )
        for ((lon, lat, east, north) in cases) {
            DpcProjection.transverse.forward(lon, lat, out)
            assertEquals(east, out[0], 0.01)
            assertEquals(north, out[1], 0.01)
            DpcProjection.transverse.inverse(east, north, out)
            assertEquals(lon, out[0], 1e-7)
            assertEquals(lat, out[1], 1e-7)
        }
    }

    @Test
    fun warpedFrameMatchesReference() {
        val frame = echo.frame
        assertEquals(1326, frame.width)
        assertEquals(1426, frame.height)
        assertEquals(4.523391, frame.west, 1e-3)
        assertEquals(35.064431, frame.south, 1e-3)
        assertEquals(20.470718, frame.east, 1e-3)
        assertEquals(47.848989, frame.north, 1e-3)
        val values = echo.halfDbz.map { it.toInt() and 0xFF }.filter { it >= 20 }
        assertEquals(8269.0, values.size.toDouble(), 8269 * 0.01)
        assertEquals(108530.0, values.sum() / 2.0, 108530 * 0.01)
    }

    @Test
    fun fixtureContainsTheKnownCell() {
        val cell = CellTracker().update(0, echo).single()
        assertEquals(13.62944, cell.center.lon, 0.01)
        assertEquals(46.11387, cell.center.lat, 0.01)
        assertEquals(80.1, cell.areaKm2, 3.0)
        assertEquals(54.5, cell.maxDbz, 0.5)
        assertEquals(30.0, cell.severity.toDouble(), 1.0)
        assertTrue(cell.outline.size > 8)
    }

    @Test
    fun shadeKeepsPeakAndStaysTransparentWhereDry() {
        val frame = RadarShader.render(7, echo)
        assertEquals(54.5, frame.maxDbz, 0.5)
        assertTrue(frame.strongPixels > 0)
        assertEquals(0, RadarShader.palette[0] ushr 24)
        assertTrue(frame.shade.count { it.toInt() == 0 } > frame.shade.size / 2)
    }

    @Test
    fun frameSurvivesDisk() {
        val file = File.createTempFile("navier", ".bin")
        val frame = RadarShader.render(42, echo)
        FrameFile.write(file, frame)
        val read = FrameFile.read(file)
        file.delete()
        assertEquals(42, read.t)
        assertEquals(frame.grid.left, read.grid.left, 0.0)
        assertArrayEquals(frame.shade, read.shade)
    }

    @Test
    fun productGridFindsLocalMaximum() {
        val grid = ProductGrid(raster, 0)
        assertEquals(54.5, grid.maxWithin(LonLat(13.62944, 46.11387), 12.0) ?: 0.0, 0.5)
    }

    @Test
    fun geoTiffHandlesMaxRowsPerStripAndRejectsCorruptInputs() {
        val tiff = buildSingleStripFloatTiff(
            width = 2,
            height = 2,
            rowsPerStrip = 0xFFFFFFFF.toInt(),
            compression = 1,
            stripBytes = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).apply {
                putFloat(10f); putFloat(20f); putFloat(30f); putFloat(40f)
            }.array(),
        )
        val decoded = GeoTiff.decode(tiff)
        assertEquals(2, decoded.width)
        assertEquals(2, decoded.height)
        assertArrayEquals(floatArrayOf(10f, 20f, 30f, 40f), decoded.values, 0f)

        val badLzw = buildSingleStripFloatTiff(
            width = 2,
            height = 2,
            rowsPerStrip = 2,
            compression = 5,
            stripBytes = byteArrayOf(0x80.toByte(), 0x7F, 0xFF.toByte(), 0xFF.toByte()),
        )
        for (invalid in listOf(ByteArray(3), tiff.copyOf(20), badLzw)) {
            try {
                GeoTiff.decode(invalid)
                fail("attesa eccezione su TIFF invalido")
            } catch (_: IllegalArgumentException) {
            } catch (_: IllegalStateException) {
            }
        }
    }

    private fun buildSingleStripFloatTiff(
        width: Int,
        height: Int,
        rowsPerStrip: Int,
        compression: Int,
        stripBytes: ByteArray,
    ): ByteArray {
        val ifdOffset = 8
        val entryCount = 11
        val dataOffset = ifdOffset + 2 + entryCount * 12 + 4
        val scaleOffset = dataOffset
        val tieOffset = scaleOffset + 24
        val stripOffset = tieOffset + 48
        val out = ByteBuffer.allocate(stripOffset + stripBytes.size).order(ByteOrder.LITTLE_ENDIAN)
        out.put('I'.code.toByte()).put('I'.code.toByte()).putShort(42).putInt(ifdOffset)
        out.putShort(entryCount.toShort())
        fun tag(id: Int, type: Int, count: Int, value: Int) {
            out.putShort(id.toShort()).putShort(type.toShort()).putInt(count).putInt(value)
        }
        tag(256, 4, 1, width)
        tag(257, 4, 1, height)
        tag(258, 3, 1, 32)
        tag(259, 3, 1, compression)
        tag(273, 4, 1, stripOffset)
        tag(277, 3, 1, 1)
        tag(278, 4, 1, rowsPerStrip)
        tag(279, 4, 1, stripBytes.size)
        tag(339, 3, 1, 3)
        tag(33550, 12, 3, scaleOffset)
        tag(33922, 12, 6, tieOffset)
        out.putInt(0)
        out.position(scaleOffset)
        out.putDouble(1000.0).putDouble(1000.0).putDouble(0.0)
        out.position(tieOffset)
        out.putDouble(0.0).putDouble(0.0).putDouble(0.0).putDouble(0.0).putDouble(10000.0).putDouble(0.0)
        out.position(stripOffset)
        out.put(stripBytes)
        return out.array()
    }
}
