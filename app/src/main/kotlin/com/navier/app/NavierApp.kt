package com.navier.app

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.navier.app.copilot.Budget
import com.navier.app.copilot.Copilot
import com.navier.app.core.Alert
import com.navier.app.core.Cell
import com.navier.app.core.LonLat
import com.navier.app.core.PositionSource
import com.navier.app.core.PrefsStore
import com.navier.app.core.Route
import com.navier.app.device.ChaseService
import com.navier.app.device.LocationTracker
import com.navier.app.device.Maps
import com.navier.app.device.NetworkWatch
import com.navier.app.device.OfflineAreas
import com.navier.app.engine.Engine
import com.navier.app.engine.Mode
import com.navier.app.route.Goal
import com.navier.app.route.Pilot
import com.navier.app.route.Proposal
import com.navier.app.route.RoadRouter
import com.navier.app.route.RouteDesk
import com.navier.app.route.Scout
import com.navier.app.session.Playback
import com.navier.app.session.Recorder
import com.navier.app.session.SessionLibrary
import com.navier.app.source.ElevationSource
import com.navier.app.ui.overlay.MapsOverlay
import com.navier.app.voice.Listener
import com.navier.app.voice.Speaker
import java.io.File
import java.lang.ref.WeakReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class NavierApp : Application() {
    lateinit var graph: Graph
        private set

    override fun onCreate() {
        super.onCreate()
        ChaseService.prepare(this)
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
    val engine = Engine(scope, { prefs.state.value.radarFrames }, recorder, Playback(library), File(app.cacheDir, "meteo"))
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
            save = { day, count ->
                prefs.update {
                    val merged = if (it.callsDay == day) maxOf(it.callsCount, count) else count
                    it.copy(callsDay = day, callsCount = merged)
                }
            },
        ),
        speak = speaker::copilot,
        onMessage = { recorder.chat(engine.clock.now(), it) },
    )

    val listener = Listener(app) { heard ->
        if (heard == null) copilot.notUnderstood() else copilot.ask(heard, voice = true)
    }

    private val visibleState = MutableStateFlow(false)
    @Volatile
    private var activeHost: WeakReference<Activity>? = null
    private val scout = Scout(RoadRouter { prefs.state.value.orsKey }, ElevationSource(File(app.cacheDir, "elevation")))
    val routes = RouteDesk(scope, scout, { engine.world.value }, engine.clock::now)

    fun useBeside(multiWindow: Boolean = false) = multiWindow || (prefs.state.value.beside ?: Maps.large(app))

    val pilot = Pilot(
        scope = scope,
        desk = routes,
        scout = scout,
        world = engine.world,
        now = engine.clock::now,
        canSend = { visibleState.value || (!useBeside() && Maps.canOverlay(app)) },
        automatic = { prefs.state.value.let { it.steerAlone && it.voice } && speaker.available.value },
        send = { route ->
            val host = activeHost?.get()
            if (host != null && visibleState.value) Maps.navigate(host, route, useBeside(host.isInMultiWindowMode))
            else Maps.navigate(app, route)
        },
        announce = { text, urgent ->
            withTimeoutOrNull(LISTENING_LIMIT_MS) { listener.state.first { !it.active } }
            if (!speaker.announce(text, urgent) && prefs.state.value.voice) speaker.announce(text, urgent)
        },
    )

    private val manualState = MutableStateFlow(false)
    val manualPosition: StateFlow<Boolean> = manualState

    val location = LocationTracker(app) { position -> if (!manualState.value) engine.setUser(position) }

    private val chaseState = MutableStateFlow(false)
    val chasing: StateFlow<Boolean> = chaseState
    val engaged get() = chaseState.value || recorder.state.value != null

    private val alertLog = MutableStateFlow(emptyList<Alert>())
    val alertHistory: StateFlow<List<Alert>> = alertLog

    private var sleep: Job? = null
    private val overlay = MapsOverlay(app, this)

    init {
        copilot.start()
        pilot.start()
        scope.launch(Dispatchers.Main) {
            var lastProposed: Proposal? = null
            combine(visibleState, pilot.escort, prefs.state.map { it.beside }.distinctUntilChanged()) { visible, escort, beside ->
                Triple(visible, escort, beside)
            }.collect { (visible, escort, beside) ->
                val useSplit = beside ?: Maps.large(app)
                if (!visible && escort != null && !useSplit && Maps.canOverlay(app)) overlay.show() else overlay.hide()
                val offer = escort?.proposal?.copy(deadline = null)?.takeIf { !visible && !overlay.shown.value }
                if (offer != lastProposed) {
                    lastProposed = offer
                    ChaseService.propose(app, offer)
                }
            }
        }
        NetworkWatch(app) { engine.wakeup.signal() }
        scope.launch {
            engine.fired.collect { alert ->
                alertLog.update { (it + alert).takeLast(200) }
                if (engine.mode.value != Mode.Live) return@collect
                speaker.alert(alert)
                copilot.onAlert(alert)
                if (!visibleState.value && alert.priority <= 2) ChaseService.notify(app, alert)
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

    fun onVisible(host: Activity? = null) {
        if (host != null) activeHost = WeakReference(host)
        visibleState.value = true
        sleep?.cancel()
        engine.markResumed()
        location.start()
        scope.launch {
            prefs.state.first { it.loaded }
            if (visibleState.value) {
                engine.start()
                engine.wakeup.signal()
            }
        }
    }

    fun onHidden(host: Activity? = null) {
        if (host == null || activeHost?.get() === host) activeHost = null
        visibleState.value = false
        sleep?.cancel()
        sleep = scope.launch(Dispatchers.Main) {
            delay(GRACE_MS)
            if (!engaged) {
                engine.stop()
                location.stop()
            }
        }
    }

    fun beginChase() {
        chaseState.value = true
        ChaseService.start(app)
    }

    fun depart(route: Route) {
        if (manualState.value) useGps()
        beginChase()
        pilot.depart(route)
    }

    fun canTalk() = prefs.state.value.geminiKey.isNotBlank() &&
        ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun talk() {
        when {
            canTalk() -> listener.toggle()
            prefs.state.value.geminiKey.isBlank() -> speaker.say("Per il co-pilota serve una chiave Gemini. Aggiungila nelle impostazioni quando sei fermo.")
            else -> speaker.say("Navier non può usare il microfono. Consentilo quando sei fermo.")
        }
    }

    fun endChase() {
        if (recorder.state.value != null) toggleRecording()
        chaseState.value = false
        pilot.release()
        syncService()
    }

    fun onSwipedAway() {
        if (prefs.state.value.background) return
        endChase()
        engine.stop()
        location.stop()
        speaker.hush()
    }

    fun onServiceTimeout() {
        endChase()
        if (!visibleState.value) {
            engine.stop()
            location.stop()
        }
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
        if (engaged) return
        ChaseService.stop(app)
        if (!visibleState.value) onHidden()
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
        pilot.release()
        if (cell == null) routes.clear() else routes.aim(Goal(cellId = cell.id, intercept = intercept))
    }

    fun target(point: LonLat) {
        engine.setTarget(null)
        pilot.release()
        routes.aim(Goal(point = point))
    }

    fun watch(mode: Mode) {
        pilot.release()
        routes.clear()
        if (mode != Mode.Live) recorder.stop()
        engine.switchTo(mode)
    }

    private companion object {
        const val GRACE_MS = 20_000L
        const val LISTENING_LIMIT_MS = 15_000L
    }
}
