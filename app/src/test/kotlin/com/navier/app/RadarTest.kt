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
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
}
