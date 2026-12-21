package com.navier.app.ui.map

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.PointF
import android.graphics.RectF
import android.view.animation.LinearInterpolator
import androidx.core.animation.doOnEnd
import com.navier.app.core.Basemap
import com.navier.app.core.Cell
import com.navier.app.core.HydroLevel
import com.navier.app.core.LonLat
import com.navier.app.core.Route
import com.navier.app.core.Strike
import com.navier.app.core.UserPosition
import com.navier.app.core.World
import com.navier.app.engine.GridFrame
import com.navier.app.engine.RadarFrame
import com.navier.app.geo.Geo
import com.navier.app.source.Bulletin
import com.navier.app.source.MeteoField
import com.navier.app.source.MeteoGrid
import com.navier.app.source.TileFrame
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.geometry.LatLngQuad
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory as P
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.layers.TransitionOptions
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.style.sources.ImageSource
import org.maplibre.android.style.sources.RasterSource
import org.maplibre.android.style.sources.TileSet
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon

class MapStage(private val context: Context) {
    interface Events {
        fun onTap(cellId: Int?)
        fun onLongPress(point: LonLat)
        fun onGesture()
    }

    private val density = context.resources.displayMetrics.density
    private val readyState = MutableStateFlow(false)
    val ready: StateFlow<Boolean> = readyState
    val view: MapView

    var events: Events? = null
    var onFrame: () -> Unit = {}

    private var map: MapLibreMap? = null
    private var style: Style? = null
    private var padding = doubleArrayOf(0.0, 0.0, 0.0, 0.0)
    private var radarSide = 0
    private var radarOpacity = 0f
    private var shownFrame: Long? = null
    private val radarLock = Mutex()
    private val radarBuffers = arrayOfNulls<Bitmap>(2)
    private var radarRow: IntArray? = null
    private var tiles = emptyList<TileFrame>()
    private var puckAt: LonLat? = null
    private var puckTurn = 0.0
    private var puckMotion: ValueAnimator? = null
    private var flashMotion: ValueAnimator? = null
    private var lastStrike = Long.MAX_VALUE

    init {
        MapLibre.getInstance(context)
        OfflineManager.getInstance(context).setMaximumAmbientCacheSize(CACHE_BYTES, null)
        val options = MapLibreMapOptions.createFromAttributes(context)
            .textureMode(true)
            .logoEnabled(false)
            .attributionEnabled(false)
            .compassEnabled(false)
            .foregroundLoadColor(0xFF0B1120.toInt())
            .camera(CameraPosition.Builder().target(LatLng(42.4, 12.6)).zoom(4.9).build())
        view = MapView(context, options)
        view.addOnDidFinishRenderingFrameListener { _: Boolean, _: Double, _: Double -> onFrame() }
    }

    fun open() {
        view.getMapAsync { created ->
            map = created
            created.uiSettings.apply {
                isCompassEnabled = false
                isAttributionEnabled = false
                isLogoEnabled = false
            }
            created.setMinZoomPreference(4.0)
            created.setMaxZoomPreference(17.0)
            created.addOnMapClickListener { at ->
                events?.onTap(cellAt(created.projection.toScreenLocation(at)))
                true
            }
            created.addOnMapLongClickListener { at ->
                events?.onLongPress(LonLat(at.longitude, at.latitude))
                true
            }
            created.addOnCameraMoveStartedListener { reason ->
                if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) events?.onGesture()
            }
            created.setStyle(Style.Builder().fromUri("asset://map/navier.json")) { loaded ->
                style = loaded
                build(loaded)
                readyState.value = true
            }
        }
    }

    private fun cellAt(p: PointF): Int? {
        val reach = 22 * density
        val area = RectF(p.x - reach, p.y - reach, p.x + reach, p.y + reach)
        return map?.queryRenderedFeatures(area, "cell-fill", "cell-label")
            ?.firstOrNull { it.hasProperty("id") }?.getNumberProperty("id")?.toInt()
    }

    private fun build(s: Style) {
        s.addImage("puck", Bitmaps.puck(density, arrow = false))
        s.addImage("puck-arrow", Bitmaps.puck(density, arrow = true))
        s.addImage("pin", Bitmaps.pin(density))
        val nowhere = LatLngQuad(LatLng(1.0, 0.0), LatLng(1.0, 1.0), LatLng(0.0, 1.0), LatLng(0.0, 0.0))
        for (id in listOf("meteo", "radar-0", "radar-1")) s.addSource(ImageSource(id, nowhere, Bitmaps.empty))
        for (id in listOf("zones", "cones", "cells", "centers", "arrows", "strikes", "flash", "route", "pin", "ring", "user")) {
            s.addSource(GeoJsonSource(id))
        }

        fun under(layer: Layer) = s.addLayerBelow(layer, "road-ref")
        val byColor = Expression.get("color")

        under(RasterLayer("meteo", "meteo").withProperties(P.rasterOpacity(0f), P.rasterFadeDuration(0f)))
        under(FillLayer("zones-fill", "zones").withProperties(P.fillColor(byColor), P.fillOpacity(0.2f), P.fillAntialias(false)))
        under(LineLayer("zones-line", "zones").withProperties(P.lineColor(byColor), P.lineWidth(1.1f), P.lineOpacity(0.6f)))
        for (side in 0..1) under(RasterLayer("radar-$side", "radar-$side").withProperties(
            P.rasterOpacity(0f), P.rasterFadeDuration(0f), P.rasterResampling(Property.RASTER_RESAMPLING_LINEAR),
        ).apply { rasterOpacityTransition = TransitionOptions(FADE_MS, 0) })
        under(FillLayer("cones-fill", "cones").withProperties(P.fillColor(byColor), P.fillOpacity(0.10f), P.fillAntialias(false)))
        under(LineLayer("cones-line", "cones").withProperties(
            P.lineColor(byColor), P.lineWidth(1.2f), P.lineOpacity(0.75f), P.lineDasharray(arrayOf(2.5f, 2.5f)),
        ))
        under(FillLayer("cell-fill", "cells").withProperties(P.fillColor(byColor), P.fillOpacity(Expression.get("fill"))))
        under(LineLayer("cell-line", "cells").withProperties(P.lineColor(byColor), P.lineWidth(Expression.get("width")), P.lineJoin("round")))
        val age = Expression.get("age")
        val tone = Expression.interpolate(
            Expression.linear(), age,
            Expression.stop(0, Expression.literal("#FFF8E3")), Expression.stop(3, Expression.literal("#FFD97F")),
            Expression.stop(8, Expression.literal("#B79BFF")), Expression.stop(15, Expression.literal("#5566B8")),
        )
        under(CircleLayer("strike-glow", "strikes").withProperties(
            P.circleColor(tone), P.circleBlur(1f),
            P.circleRadius(Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(5, 3), Expression.stop(10, 12))),
            P.circleOpacity(Expression.interpolate(Expression.linear(), age, Expression.stop(0, 0.6f), Expression.stop(5, 0.2f), Expression.stop(15, 0.05f))),
        ))
        under(CircleLayer("strike-core", "strikes").withProperties(
            P.circleColor(tone),
            P.circleRadius(Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(5, 1.1f), Expression.stop(10, 3.2f))),
            P.circleOpacity(Expression.interpolate(Expression.linear(), age, Expression.stop(0, 1f), Expression.stop(15, 0.45f))),
        ))
        under(CircleLayer("flash", "flash").withProperties(
            P.circleColor("#FFF8E3"), P.circleOpacity(0f), P.circleRadius(0f), P.circleStrokeColor("#FFFFFF"), P.circleStrokeOpacity(0f), P.circleStrokeWidth(1.4f),
        ))

        s.addLayer(LineLayer("route-case", "route").withProperties(
            P.lineColor("#0B1430"), P.lineOpacity(0.75f), P.lineWidth(9f), P.lineCap("round"), P.lineJoin("round"),
        ))
        s.addLayer(LineLayer("route-line", "route").withProperties(P.lineColor("#FFFFFF"), P.lineWidth(4.6f), P.lineCap("round"), P.lineJoin("round")))
        s.addLayer(LineLayer("ring", "ring").withProperties(
            P.lineColor("#FFFFFF"), P.lineWidth(1.3f), P.lineOpacity(0.6f), P.lineDasharray(arrayOf(3f, 3f)),
        ))
        s.addLayer(LineLayer("arrows", "arrows").withProperties(P.lineColor("#FFFFFF"), P.lineWidth(1.8f), P.lineCap("round"), P.lineJoin("round")))
        s.addLayer(SymbolLayer("pin", "pin").withProperties(P.iconImage("pin"), P.iconAllowOverlap(true)))
        s.addLayer(SymbolLayer("cell-label", "centers").withProperties(
            P.textField(Expression.get("label")), P.textFont(arrayOf("Noto Sans Bold")), P.textSize(12.5f),
            P.textVariableAnchor(arrayOf("bottom", "top", "left", "right")), P.textRadialOffset(0.9f), P.textJustify("auto"), P.textLineHeight(1.15f),
            P.textColor("#FFFFFF"), P.textHaloColor("rgba(10,15,30,0.9)"), P.textHaloWidth(1.6f),
            P.symbolSortKey(Expression.get("order")),
        ))
        s.addLayer(SymbolLayer("user", "user").withProperties(
            P.iconImage(Expression.get("icon")), P.iconRotate(Expression.get("turn")),
            P.iconRotationAlignment("map"), P.iconAllowOverlap(true), P.iconIgnorePlacement(true),
        ))
    }

    private fun geo(id: String, features: List<Feature>) {
        style?.getSourceAs<GeoJsonSource>(id)?.setGeoJson(FeatureCollection.fromFeatures(features))
    }

    private fun set(layer: String, vararg properties: org.maplibre.android.style.layers.PropertyValue<*>) {
        style?.getLayer(layer)?.setProperties(*properties)
    }

    fun setBasemap(basemap: Basemap) {
        val satellite = basemap == Basemap.SATELLITE
        val s = style ?: return
        s.getLayer("satellite")?.setProperties(P.visibility(if (satellite) Property.VISIBLE else Property.NONE))
        for (layer in s.layers) if (layer.id.startsWith("relief-") || layer.id in SOLID) {
            layer.setProperties(P.visibility(if (satellite) Property.NONE else Property.VISIBLE))
        }
    }

    suspend fun showRadar(frame: RadarFrame, opacity: Float) {
        radarLock.withLock {
            val s = style ?: return@withLock
            if (frame.t != shownFrame) {
                val nextSide = 1 - radarSide
                val reuse = radarBuffers[nextSide]
                val row = radarRow?.takeIf { it.size == frame.grid.width } ?: IntArray(frame.grid.width).also { radarRow = it }
                val bitmap = withContext(Dispatchers.Default) { Bitmaps.radar(frame, reuse, row) }
                radarBuffers[nextSide] = bitmap
                val source = s.getSourceAs<ImageSource>("radar-$nextSide") ?: return@withLock
                source.setCoordinates(quad(frame.grid))
                source.setImage(bitmap)
                radarSide = nextSide
                shownFrame = frame.t
            }
            radarOpacity = opacity
            set("radar-$radarSide", P.rasterOpacity(opacity))
            set("radar-${1 - radarSide}", P.rasterOpacity(0f))
        }
    }

    fun hideRadar() {
        set("radar-0", P.rasterOpacity(0f))
        set("radar-1", P.rasterOpacity(0f))
        shownFrame = null
    }

    fun release() {
        puckMotion?.cancel()
        flashMotion?.cancel()
        radarBuffers.fill(null)
        radarRow = null
    }

    fun showTiles(frames: List<TileFrame>, index: Int, opacity: Float) {
        val s = style ?: return
        if (frames != tiles) {
            for (old in tiles - frames.toSet()) {
                s.removeLayer("rain-${old.t}")
                s.removeSource("rain-${old.t}")
            }
            for (added in frames - tiles.toSet()) {
                val id = "rain-${added.t}"
                val set = TileSet("2.2.0", added.template).apply { setMaxZoom(com.navier.app.core.Config.RAINVIEWER_MAX_ZOOM) }
                s.addSource(RasterSource(id, set, 512))
                s.addLayerBelow(
                    RasterLayer(id, id).withProperties(P.rasterOpacity(0f), P.rasterFadeDuration(0f), P.rasterSaturation(-0.3f), P.rasterBrightnessMax(0.82f))
                        .apply { rasterOpacityTransition = TransitionOptions(FADE_MS, 0) },
                    "radar-0",
                )
            }
            tiles = frames
        }
        frames.forEachIndexed { i, frame -> set("rain-${frame.t}", P.rasterOpacity(if (i == index) opacity else 0f)) }
    }

    suspend fun showMeteo(grid: MeteoGrid?, field: MeteoField?, hour: Int) {
        val s = style ?: return
        if (grid == null || field == null) {
            set("meteo", P.rasterOpacity(0f))
            return
        }
        val bitmap = withContext(Dispatchers.Default) { Bitmaps.meteo(grid, field, hour) }
        s.getSourceAs<ImageSource>("meteo")?.apply {
            setCoordinates(quad(grid.west, grid.south, grid.east, grid.north))
            setImage(bitmap)
        }
        set("meteo", P.rasterOpacity(0.72f))
    }

    private fun quad(grid: GridFrame) = quad(grid.west, grid.south, grid.east, grid.north)

    private fun quad(w: Double, s: Double, e: Double, n: Double) = LatLngQuad(LatLng(n, w), LatLng(n, e), LatLng(s, e), LatLng(s, w))

    suspend fun showZones(bulletin: Bulletin?) {
        val features = withContext(Dispatchers.Default) {
            bulletin?.alerted.orEmpty().flatMap { zone ->
                zone.polygons.map { polygon ->
                    Feature.fromGeometry(polygon(polygon)).apply { addStringProperty("color", hydroColor(zone.shown)) }
                }
            }
        }
        geo("zones", features)
    }

    private fun hydroColor(level: HydroLevel) = when (level) {
        HydroLevel.GREEN -> "#7FD1AE"
        HydroLevel.YELLOW -> "#EFC75E"
        HydroLevel.ORANGE -> "#F2914A"
        HydroLevel.RED -> "#F0565B"
    }

    private fun severityColor(value: Int) = when {
        value >= 80 -> "#F0565B"
        value >= 60 -> "#F2914A"
        value >= 40 -> "#EFC75E"
        else -> "#8FB8E8"
    }

    private fun polygon(rings: List<List<LonLat>>) = Polygon.fromLngLats(rings.map { ring -> ring.map(::point) })

    private fun point(p: LonLat): Point = Point.fromLngLat(p.lon, p.lat)

    fun showCells(world: World, visible: Boolean, selected: Int?) {
        val cells = if (visible) world.cells else emptyList()
        geo("cells", cells.map { cell ->
            val chosen = cell.id == world.targetId || cell.id == selected
            Feature.fromGeometry(polygon(listOf(cell.outline))).apply {
                addNumberProperty("id", cell.id)
                addStringProperty("color", severityColor(cell.severity))
                addNumberProperty("fill", if (chosen) 0.24 else 0.10)
                addNumberProperty("width", if (chosen) 2.8 else 1.6)
            }
        })
        val focused = cells.filter { it.severity >= 40 || it.id == world.targetId || it.id == selected }
        geo("cones", focused.flatMap { cell ->
            listOf(60, 30).mapNotNull { horizon ->
                cell.cone(horizon).takeIf { it.isNotEmpty() }?.let { ring ->
                    Feature.fromGeometry(polygon(listOf(ring))).apply { addStringProperty("color", severityColor(cell.severity)) }
                }
            }
        })
        geo("arrows", focused.mapNotNull(::arrow))
        geo("centers", cells.map { cell ->
            Feature.fromGeometry(point(cell.center)).apply {
                addNumberProperty("id", cell.id)
                addNumberProperty("order", -cell.severity)
                addStringProperty("label", "Cella ${cell.id}\n${Math.round(cell.maxDbz)} dBZ")
            }
        })
    }

    private fun arrow(cell: Cell): Feature? {
        val motion = cell.motion?.takeIf { cell.moving } ?: return null
        val length = motion.speedKmh / 4
        val tip = Geo.destination(cell.center, motion.bearingDeg, length)
        val wing = length * 0.22
        val left = Geo.destination(tip, motion.bearingDeg + 150, wing)
        val right = Geo.destination(tip, motion.bearingDeg - 150, wing)
        return Feature.fromGeometry(LineString.fromLngLats(listOf(cell.center, tip, left, tip, right).map(::point)))
    }

    suspend fun showStrikes(strikes: List<Strike>, now: Long, visible: Boolean) {
        val features = withContext(Dispatchers.Default) {
            if (!visible) emptyList() else strikes.map { strike ->
                Feature.fromGeometry(Point.fromLngLat(strike.lon, strike.lat)).apply {
                    addNumberProperty("age", (now - strike.t).coerceAtLeast(0) / 60_000.0)
                }
            }
        }
        geo("strikes", features)
        val newest = strikes.lastOrNull()?.t ?: return
        val fresh = if (visible) strikes.takeLast(40).filter { it.t > lastStrike && now - it.t < 30_000 } else emptyList()
        lastStrike = newest
        if (fresh.isNotEmpty()) flash(fresh)
    }

    private fun flash(strikes: List<Strike>) {
        geo("flash", strikes.map { Feature.fromGeometry(Point.fromLngLat(it.lon, it.lat)) })
        flashMotion?.cancel()
        flashMotion = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 750
            addUpdateListener {
                val t = it.animatedValue as Float
                set("flash", P.circleRadius(4f + 26f * t), P.circleOpacity(0.5f * (1 - t) * (1 - t)), P.circleStrokeOpacity(0.9f * (1 - t)))
            }
            doOnEnd { geo("flash", emptyList()) }
            start()
        }
    }

    fun showRoute(route: Route?) {
        geo("route", listOfNotNull(route?.let { Feature.fromGeometry(LineString.fromLngLats(it.path.map(::point))) }))
    }

    fun showPins(points: List<LonLat>) = geo("pin", points.map { Feature.fromGeometry(point(it)) })

    fun showUser(user: UserPosition?) {
        puckMotion?.cancel()
        if (user == null) {
            puckAt = null
            geo("user", emptyList())
            geo("ring", emptyList())
            return
        }
        val to = user.point
        val from = puckAt
        val turnTo = user.headingDeg
        if (from == null || Geo.distanceKm(from, to) > 3 || Geo.distanceKm(from, to) < 0.002) {
            puckTurn = turnTo ?: puckTurn
            placeUser(to, turnTo != null)
            return
        }
        val turnFrom = puckTurn
        val swing = if (turnTo == null) 0.0 else Geo.signedDeviation(turnTo, turnFrom)
        puckMotion = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = GLIDE_MS.toLong()
            interpolator = LinearInterpolator()
            addUpdateListener {
                val t = it.animatedFraction.toDouble()
                puckTurn = turnFrom + swing * t
                placeUser(LonLat(from.lon + (to.lon - from.lon) * t, from.lat + (to.lat - from.lat) * t), turnTo != null)
            }
            start()
        }
    }

    private fun placeUser(at: LonLat, directed: Boolean) {
        puckAt = at
        geo("user", listOf(Feature.fromGeometry(point(at)).apply {
            addStringProperty("icon", if (directed) "puck-arrow" else "puck")
            addNumberProperty("turn", if (directed) puckTurn else 0.0)
        }))
        geo("ring", listOf(Feature.fromGeometry(LineString.fromLngLats(Geo.circle(at, RING_KM, 96).map(::point)))))
    }

    fun setPadding(left: Int, top: Int, right: Int, bottom: Int) {
        padding = doubleArrayOf(left.toDouble(), top.toDouble(), right.toDouble(), bottom.toDouble())
    }

    fun focus(at: LonLat, zoom: Double, ms: Int = 1100) = move(at, zoom, 0.0, 0.0, ms)

    fun follow(user: UserPosition, ms: Int = GLIDE_MS) {
        val speed = user.speedKmh ?: 0.0
        val zoom = (13.2 - speed / 60.0).coerceIn(10.8, 13.2)
        val map = map ?: return
        val bearing = user.headingDeg ?: map.cameraPosition.bearing
        val position = CameraPosition.Builder()
            .target(LatLng(user.lat, user.lon)).zoom(zoom).bearing(bearing).tilt(48.0).padding(padding).build()
        if (ms > GLIDE_MS) map.animateCamera(CameraUpdateFactory.newCameraPosition(position), ms)
        else map.easeCamera(CameraUpdateFactory.newCameraPosition(position), ms, false)
    }

    private fun move(at: LonLat, zoom: Double, bearing: Double, tilt: Double, ms: Int) {
        val position = CameraPosition.Builder()
            .target(LatLng(at.lat, at.lon)).zoom(zoom).bearing(bearing).tilt(tilt).padding(padding).build()
        map?.animateCamera(CameraUpdateFactory.newCameraPosition(position), ms)
    }

    fun fit(points: List<LonLat>, ms: Int = 1100) {
        if (points.isEmpty()) return
        val bounds = LatLngBounds.from(
            points.maxOf { it.lat }, points.maxOf { it.lon }, points.minOf { it.lat }, points.minOf { it.lon },
        )
        val target = map ?: return
        if (abs(bounds.latitudeSpan) < 1e-4 && abs(bounds.longitudeSpan) < 1e-4) {
            focus(points.first(), 10.0, ms)
            return
        }
        val margin = 44 * density
        val camera = target.getCameraForLatLngBounds(
            bounds,
            intArrayOf(
                (padding[0] + margin).toInt(), (padding[1] + margin).toInt(), (padding[2] + margin).toInt(), (padding[3] + margin).toInt(),
            ),
            0.0, 0.0,
        ) ?: return
        val at = camera.target ?: return
        val position = CameraPosition.Builder().target(at).zoom(camera.zoom.coerceAtMost(12.5)).bearing(0.0).tilt(0.0)
            .padding(camera.padding ?: padding).build()
        target.animateCamera(CameraUpdateFactory.newCameraPosition(position), ms)
    }

    fun italy(ms: Int = 1400) = fit(ITALY, ms)

    fun visibleBounds(): LatLngBounds? = map?.projection?.visibleRegion?.latLngBounds

    companion object {
        val ITALY = listOf(LonLat(6.6, 36.6), LonLat(18.6, 47.1))
        private const val CACHE_BYTES = 512L * 1024 * 1024
        private const val FADE_MS = 160L
        private const val GLIDE_MS = 1_000
        private const val RING_KM = 5.0
        private val SOLID = setOf("water", "coast", "building")
    }
}
