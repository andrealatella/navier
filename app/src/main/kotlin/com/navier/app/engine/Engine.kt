package com.navier.app.engine

import com.navier.app.core.Alert
import com.navier.app.core.Cell
import com.navier.app.core.Cluster
import com.navier.app.core.Config
import com.navier.app.core.LonLat
import com.navier.app.core.PositionSource
import com.navier.app.core.SourceId
import com.navier.app.core.Strike
import com.navier.app.core.UserPosition
import com.navier.app.core.World
import com.navier.app.geo.Geo
import com.navier.app.session.Playback
import com.navier.app.session.Recorder
import com.navier.app.source.BlitzortungSource
import com.navier.app.source.Bulletin
import com.navier.app.source.BulletinSource
import com.navier.app.source.DpcProductsSource
import com.navier.app.source.DpcRadarSource
import com.navier.app.source.HealthBoard
import com.navier.app.source.MeteoGrid
import com.navier.app.source.OpenMeteoSource
import com.navier.app.source.OutlookMap
import com.navier.app.source.OutlookSource
import com.navier.app.source.RainViewerSource
import com.navier.app.source.TileFrame
import com.navier.app.source.Wakeup
import java.io.File
import kotlin.math.max
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class RadarSource(val label: String) { DPC("Radar DPC"), RAINVIEWER("RainViewer") }

data class RadarTimeline(
    val source: RadarSource? = null,
    val images: List<RadarFrame> = emptyList(),
    val tiles: List<TileFrame> = emptyList(),
) {
    val times: List<Long> = if (source == RadarSource.RAINVIEWER) tiles.map { it.t } else images.map { it.t }
}

sealed interface Mode {
    data object Live : Mode
    data class Archive(val start: Long, val speed: Int) : Mode
    data class Replay(val session: String, val speed: Int) : Mode
}

class Clock {
    private data class Anchor(val virtual: Long, val real: Long, val speed: Int)

    @Volatile
    private var anchor: Anchor? = null

    fun live() {
        anchor = null
    }

    fun play(from: Long, speed: Int) {
        anchor = Anchor(from, System.currentTimeMillis(), speed)
    }

    fun now(): Long = anchor?.let { it.virtual + (System.currentTimeMillis() - it.real) * it.speed } ?: System.currentTimeMillis()
}

class Engine(
    private val scope: CoroutineScope,
    private val historyFrames: () -> Int,
    private val recorder: Recorder,
    private val playback: Playback,
    private val meteoCacheDir: File? = null,
) {
    val clock = Clock()
    val health = HealthBoard()
    val wakeup = Wakeup()

    private val worldState = MutableStateFlow(World())
    private val radarState = MutableStateFlow(RadarTimeline())
    private val strikeState = MutableStateFlow(emptyList<Strike>())
    private val meteoState = MutableStateFlow<MeteoGrid?>(null)
    private val bulletinState = MutableStateFlow<Bulletin?>(null)
    private val outlookState = MutableStateFlow<OutlookMap?>(null)
    private val modeState = MutableStateFlow<Mode>(Mode.Live)
    private val firedAlerts = MutableSharedFlow<Alert>(extraBufferCapacity = 16)

    val world: StateFlow<World> = worldState
    val radar: StateFlow<RadarTimeline> = radarState
    val strikes: StateFlow<List<Strike>> = strikeState
    val meteo: StateFlow<MeteoGrid?> = meteoState
    val bulletin: StateFlow<Bulletin?> = bulletinState
    val outlook: StateFlow<OutlookMap?> = outlookState
    val mode: StateFlow<Mode> = modeState
    val fired: SharedFlow<Alert> = firedAlerts

    private val lane = Dispatchers.Default.limitedParallelism(1)
    private val switching = Mutex()
    private var job: Job? = null

    private var tracker = CellTracker()
    private var analyzer = LightningAnalyzer()
    private var alerts = AlertEngine()
    private var cells = emptyList<Cell>()
    private var clusters = emptyList<Cluster>()
    private var hail: ProductGrid? = null
    private var rain: ProductGrid? = null
    private var echoTime: Long? = null
    private var images = emptyList<RadarFrame>()
    private var tiles = emptyList<TileFrame>()
    private var target: Int? = null

    @Volatile
    private var user: UserPosition? = null

    @Volatile
    private var heartbeat: Long? = null

    @Volatile
    private var resumedAt = 0L

    val running get() = job?.isActive == true

    fun markResumed() {
        if (!running) resumedAt = System.currentTimeMillis()
    }

    fun start() {
        if (!running) resumedAt = System.currentTimeMillis()
        scope.launch {
            switching.withLock { if (!running) launchMode(modeState.value) }
        }
    }

    fun stop() {
        scope.launch {
            switching.withLock {
                job?.cancelAndJoin()
                job = null
            }
        }
    }

    fun switchTo(mode: Mode) {
        scope.launch {
            switching.withLock {
                job?.cancelAndJoin()
                withContext(lane) { clear() }
                modeState.value = mode
                launchMode(mode)
            }
        }
    }

    fun setUser(position: UserPosition?) {
        user = position
        scope.launch(lane) { if (modeState.value !is Mode.Replay) rebuild() }
    }

    fun setTarget(id: Int?) {
        scope.launch(lane) {
            target = id
            worldState.value = worldState.value.copy(targetId = id)
            if (modeState.value !is Mode.Replay) rebuild()
        }
    }

    fun shareOutlook(map: OutlookMap) {
        outlookState.value = map
    }

    private fun clear() {
        tracker = CellTracker()
        analyzer = LightningAnalyzer()
        alerts = AlertEngine()
        cells = emptyList()
        clusters = emptyList()
        hail = null
        rain = null
        echoTime = null
        images = emptyList()
        tiles = emptyList()
        target = null
        heartbeat = null
        strikeState.value = emptyList()
        radarState.value = RadarTimeline()
        worldState.value = World(user = user)
        health.reset()
    }

    private fun launchMode(mode: Mode) {
        job = scope.launch {
            when (mode) {
                Mode.Live -> {
                    clock.live()
                    resumedAt = System.currentTimeMillis()
                    runLive()
                }
                is Mode.Archive -> {
                    clock.play(mode.start, mode.speed)
                    runArchive(mode)
                }
                is Mode.Replay -> {
                    listOf(SourceId.RAINVIEWER, SourceId.PRODUCTS, SourceId.LIGHTNING, SourceId.RADAR).forEach { health.off(it, "Replay") }
                    playback.run(
                        mode.session, mode.speed, clock,
                        onWorld = { worldState.value = it },
                        onFrames = { radarState.value = RadarTimeline(RadarSource.DPC, it) },
                        onStrikes = { batch -> strikeState.value = prune(strikeState.value + batch) },
                        onRestart = {
                            strikeState.value = emptyList()
                            radarState.value = RadarTimeline()
                        },
                    )
                }
            }
        }
    }

    private suspend fun runLive() = supervisorScope {
        launch {
            DpcRadarSource(health, wakeup, historyFrames, onFrame = ::addFrame, onEcho = ::addEcho).run()
        }
        launch {
            RainViewerSource(health, wakeup, historyFrames) { frames ->
                withContext(lane) {
                    tiles = frames
                    publishRadar()
                }
            }.run()
        }
        launch {
            DpcProductsSource(
                health, wakeup,
                needsHail = { worldState.value.cells.isNotEmpty() },
                needsRain = { user != null },
                onHail = ::addHail,
                onRain = ::addRain,
            ).run()
        }
        launch {
            BlitzortungSource(health, wakeup, onHeartbeat = { heartbeat = it }) { batch ->
                withContext(lane) { strikeState.value = prune(strikeState.value + batch) }
                recorder.strikes(clock.now(), batch)
            }.run()
        }
        launch { OpenMeteoSource(health, wakeup, meteoCacheDir) { meteoState.value = it }.run() }
        launch { BulletinSource(health, wakeup) { bulletinState.value = it }.run() }
        launch { OutlookSource(health, wakeup) { outlookState.value = it }.run() }
        launch { tick(Config.TICK_MS) }
    }

    private suspend fun runArchive(mode: Mode.Archive) = supervisorScope {
        health.off(SourceId.LIGHTNING, "Non disponibile in archivio")
        health.off(SourceId.RAINVIEWER, "Non disponibile in archivio")
        health.off(SourceId.METEO, "Non disponibile in archivio")
        val slot = { clock.now() / Config.RADAR_SLOT_MS * Config.RADAR_SLOT_MS }
        val poll = max(1_000L, Config.RADAR_SLOT_MS / mode.speed / 3)
        launch {
            DpcRadarSource(
                health, wakeup, historyFrames, poll,
                probe = { slot().coerceAtMost(System.currentTimeMillis() - Config.RADAR_SLOT_MS) },
                onFrame = ::addFrame,
                onEcho = ::addEcho,
            ).run()
        }
        launch {
            DpcProductsSource(
                health, wakeup,
                needsHail = { worldState.value.cells.isNotEmpty() },
                needsRain = { user != null },
                pollMs = poll,
                probe = { slot() },
                onHail = ::addHail,
                onRain = ::addRain,
            ).run()
        }
        launch { tick(2_000L) }
    }

    private suspend fun tick(periodMs: Long) {
        while (currentScopeActive()) {
            delay(periodMs)
            withContext(lane) {
                strikeState.value = prune(strikeState.value)
                clusters = analyzer.analyze(strikeState.value, clock.now())
                publishRadar()
                rebuild(record = true)
            }
        }
    }

    private suspend fun currentScopeActive() = kotlin.coroutines.coroutineContext.isActive

    private suspend fun addFrame(frame: RadarFrame) {
        withContext(lane) {
            images = (images.filter { it.t != frame.t } + frame).sortedBy { it.t }.takeLast(historyFrames())
            publishRadar()
        }
        if (modeState.value == Mode.Live) recorder.frame(clock.now(), frame)
    }

    private suspend fun addEcho(t: Long, echo: EchoGrid, settled: Boolean) = withContext(lane) {
        val meteo = meteoState.value.takeIf { modeState.value == Mode.Live }
        val now = clock.now()
        val tracked = tracker.update(
            t = t,
            grid = echo,
            clusters = if (settled) clusters else emptyList(),
            capeAt = { meteo?.cape(it, now) },
            flowAt = { meteo?.flow(it, now) },
            windAt = { meteo?.surfaceWind(it, now) },
            shearAt = { meteo?.shear(it, now) },
            user = user?.point,
            now = now,
        )
        if (!settled) return@withContext
        cells = tracked
        echoTime = t
        applyProducts()
        rebuild()
    }

    private suspend fun addHail(grid: ProductGrid) = withContext(lane) {
        hail = grid
        applyProducts()
        rebuild()
    }

    private suspend fun addRain(grid: ProductGrid) = withContext(lane) {
        rain = grid
        applyProducts()
        rebuild()
    }

    private fun applyProducts() {
        val hailGrid = fresh(hail)
        val rainGrid = fresh(rain)
        cells = cells.map { cell ->
            val radius = max(2.0, sqrt(max(cell.areaKm2, 1.0) / Math.PI))
            cell.copy(
                poh = hailGrid?.maxWithin(cell.center, radius),
                sriMmh = rainGrid?.maxWithin(cell.center, radius),
            )
        }
    }

    private fun fresh(grid: ProductGrid?) = grid?.takeIf { clock.now() - it.t <= Config.PRODUCTS_STALE_MS }

    private fun prune(strikes: List<Strike>): List<Strike> {
        val cutoff = clock.now() - Config.STRIKE_WINDOW_MS
        return strikes.filter { it.t >= cutoff }.takeLast(MAX_STRIKES)
    }

    private fun publishRadar() {
        val stale = images.isEmpty() || clock.now() - images.last().t > Config.RADAR_STALE_MS
        val source = when {
            !stale -> RadarSource.DPC
            tiles.isNotEmpty() -> RadarSource.RAINVIEWER
            images.isNotEmpty() -> RadarSource.DPC
            else -> null
        }
        val current = radarState.value
        if (current.source != source || current.images !== images || current.tiles !== tiles) {
            radarState.value = RadarTimeline(source, images, tiles)
        }
    }

    private fun rebuild(record: Boolean = false) {
        val now = clock.now()
        val here = user?.point
        val live = modeState.value == Mode.Live
        val meteo = meteoState.value.takeIf { live }
        cells = CellTracker.refresh(cells, clusters, here, now)
        val fused = World(
            t = now,
            cells = cells,
            clusters = clusters,
            user = user,
            nearestStrikeKm = here?.let { nearestStrike(it, now) },
            radarAgeS = echoTime?.let { (now - it) / 1000.0 },
            lightningAgeS = heartbeat?.takeIf { live }?.let { (now - it) / 1000.0 },
            cape = here?.let { meteo?.cape(it, now) },
            shearMs = here?.let { meteo?.shear(it, now) },
            sriMmh = here?.let { fresh(rain)?.maxWithin(it, Config.SRI_SAMPLE_RADIUS_KM) },
            hydroLevel = here?.let { bulletinState.value.takeIf { live }?.hydroAt(it) },
            targetId = target,
            targetDrop = tracker.severityDrop(target, Config.WEAKENING_WINDOW_S),
            radarAt = echoTime,
        )
        val catchingUp = live && now - resumedAt < Config.STALE_GRACE_MS
        val outcome = alerts.evaluate(if (catchingUp) fused.copy(radarAgeS = null, lightningAgeS = null) else fused, now)
        val next = fused.copy(alerts = outcome.active)
        worldState.value = next
        outcome.fired.forEach { firedAlerts.tryEmit(it) }
        if (live && (record || outcome.fired.isNotEmpty())) recorder.world(now, next)
    }

    private fun nearestStrike(here: LonLat, now: Long): Double? = strikeState.value
        .filter { now - it.t <= Config.LIGHTNING_NEAR_WINDOW_MS }
        .minOfOrNull { Geo.distanceKm(here, LonLat(it.lon, it.lat)) }

    fun manualPosition(point: LonLat) =
        setUser(UserPosition(point.lat, point.lon, source = PositionSource.MANUAL, t = System.currentTimeMillis()))

    private companion object {
        const val MAX_STRIKES = 8_000
    }
}
