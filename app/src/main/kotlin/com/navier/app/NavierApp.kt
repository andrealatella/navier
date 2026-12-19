package com.navier.app

import android.app.Application
import com.navier.app.copilot.Budget
import com.navier.app.copilot.Copilot
import com.navier.app.core.Alert
import com.navier.app.core.Cell
import com.navier.app.core.LonLat
import com.navier.app.core.PositionSource
import com.navier.app.core.PrefsStore
import com.navier.app.device.ChaseService
import com.navier.app.device.LocationTracker
import com.navier.app.device.NetworkWatch
import com.navier.app.device.OfflineAreas
import com.navier.app.engine.Engine
import com.navier.app.engine.Mode
import com.navier.app.route.RouteDesk
import com.navier.app.session.Playback
import com.navier.app.session.Recorder
import com.navier.app.session.SessionLibrary
import com.navier.app.voice.Listener
import com.navier.app.voice.Speaker
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class NavierApp : Application() {
    lateinit var graph: Graph
        private set

    override fun onCreate() {
        super.onCreate()
        ChaseService.createChannels(this)
        graph = Graph(this)
    }
}

class Graph(private val app: Application) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val sessionsDir = File(app.filesDir, "sessions")

    val prefs = PrefsStore(app, scope)
    val library = SessionLibrary(sessionsDir)
    val offline = OfflineAreas(app)
    val recorder = Recorder(scope, sessionsDir)
    val engine = Engine(scope, { prefs.state.value.radarFrames }, recorder, Playback(library))
    val routes = RouteDesk(scope) { prefs.state.value.orsKey }
    val speaker = Speaker(app, { prefs.state.value.voice }, { prefs.state.value.voiceRate })

    val copilot = Copilot(
        scope = scope,
        prefs = prefs.state,
        world = engine.world,
        live = { engine.mode.value == Mode.Live },
        outlook = { engine.outlook.value?.reading },
        routeMinutes = { routes.state.value.route?.durationMin },
        budget = Budget(
            load = { prefs.state.value.let { it.callsDay to it.callsCount } },
            save = { day, count -> prefs.update { it.copy(callsDay = day, callsCount = count) } },
        ),
        speak = speaker::copilot,
        onMessage = { recorder.chat(engine.clock.now(), it) },
    )

    val listener = Listener(app) { heard ->
        if (heard == null) copilot.notUnderstood() else copilot.ask(heard, voice = true)
    }

    private val manualState = MutableStateFlow(false)
    val manualPosition: StateFlow<Boolean> = manualState

    val location = LocationTracker(app) { position -> if (!manualState.value) engine.setUser(position) }

    private val chaseState = MutableStateFlow(false)
    val chasing: StateFlow<Boolean> = chaseState

    private val alertLog = MutableStateFlow(emptyList<Alert>())
    val alertHistory: StateFlow<List<Alert>> = alertLog

    private var visible = false
    private var sleep: Job? = null

    init {
        copilot.start()
        NetworkWatch(app) { engine.wakeup.signal() }
        scope.launch {
            engine.fired.collect { alert ->
                alertLog.update { (it + alert).takeLast(200) }
                if (engine.mode.value != Mode.Live) return@collect
                speaker.alert(alert)
                copilot.onAlert(alert)
                if (!visible && alert.priority <= 2) ChaseService.notify(app, alert)
            }
        }
        scope.launch {
            engine.outlook.filterNotNull().collect { map ->
                if (map.reading == null) copilot.read(map)?.let { engine.shareOutlook(map.with(it)) }
            }
        }
        scope.launch {
            prefs.state.first { it.loaded }
            prefs.state.map { it.radarMinutes }.distinctUntilChangedBy { it }.drop(1).collect {
                if (engine.mode.value == Mode.Live) engine.switchTo(Mode.Live)
            }
        }
    }

    fun onVisible() {
        visible = true
        sleep?.cancel()
        location.start()
        scope.launch {
            prefs.state.first { it.loaded }
            if (visible) {
                engine.start()
                engine.wakeup.signal()
            }
        }
    }

    fun onHidden() {
        visible = false
        sleep?.cancel()
        sleep = scope.launch(Dispatchers.Main) {
            delay(GRACE_MS)
            if (!chaseState.value && recorder.state.value == null) {
                engine.stop()
                location.stop()
            }
        }
    }

    fun beginChase() {
        chaseState.value = true
        ChaseService.start(app)
    }

    fun endChase() {
        chaseState.value = false
        syncService()
    }

    fun finish() {
        if (recorder.state.value != null) toggleRecording()
        endChase()
    }

    fun toggleRecording() {
        if (recorder.state.value == null) {
            recorder.start(engine.clock.now(), engine.radar.value.images)
            ChaseService.start(app)
        } else {
            recorder.stop()
            scope.launch {
                recorder.state.first { it == null }
                syncService()
            }
        }
    }

    private fun syncService() {
        if (chaseState.value || recorder.state.value != null) return
        ChaseService.stop(app)
        if (!visible) onHidden()
    }

    fun placeManually(point: LonLat) {
        manualState.value = true
        engine.manualPosition(point)
    }

    fun useGps() {
        val wasManual = manualState.value
        manualState.value = false
        if (wasManual && engine.world.value.user?.source == PositionSource.MANUAL) {
            location.stop()
            engine.setUser(null)
        }
        location.start()
    }

    fun target(cell: Cell?, intercept: Boolean = true) {
        engine.setTarget(cell?.id)
        if (cell == null) routes.clear() else routes.toCell(engine.world.value, cell, intercept)
    }

    fun watch(mode: Mode) {
        routes.clear()
        if (mode != Mode.Live) recorder.stop()
        engine.switchTo(mode)
    }

    private companion object {
        const val GRACE_MS = 20_000L
    }
}
