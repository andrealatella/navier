package com.navier.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.navier.app.R
import com.navier.app.core.Alert
import com.navier.app.core.Config
import com.navier.app.core.HealthState
import com.navier.app.core.LonLat
import com.navier.app.core.Prefs
import com.navier.app.core.RouteState
import com.navier.app.core.SourceId
import com.navier.app.core.World
import com.navier.app.engine.Mode
import com.navier.app.engine.RadarSource
import com.navier.app.engine.RadarTimeline
import com.navier.app.geo.Geo
import com.navier.app.route.Proposal
import com.navier.app.ui.kit.Action
import com.navier.app.ui.kit.Backdrop
import com.navier.app.ui.kit.Computing
import com.navier.app.ui.kit.Glass
import com.navier.app.ui.kit.Icon
import com.navier.app.ui.kit.Ink
import com.navier.app.ui.kit.LocalBackdrop
import com.navier.app.ui.kit.LocalLiquid
import com.navier.app.ui.kit.RoundGlass
import com.navier.app.ui.kit.SmallIcon
import com.navier.app.ui.kit.Tone
import com.navier.app.ui.kit.Txt
import com.navier.app.ui.kit.Type
import com.navier.app.ui.kit.backdropSource
import com.navier.app.ui.kit.glass
import com.navier.app.ui.kit.rememberBackdrop
import com.navier.app.ui.kit.tap
import com.navier.app.ui.overlay.ProposalCard
import com.navier.app.ui.panels.CellsPanel
import com.navier.app.ui.panels.CopilotPanel
import com.navier.app.ui.panels.ForecastPanel
import com.navier.app.ui.panels.JournalPanel
import com.navier.app.ui.panels.LayersPanel
import com.navier.app.ui.panels.SettingsPanel
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

class Requests(
    val locate: () -> Unit,
    val chase: () -> Unit,
    val mic: () -> Unit,
    val start: () -> Unit,
    val depart: () -> Unit,
    val allowOverlay: () -> Unit,
    val skipOverlay: () -> Unit,
    val appInfo: () -> Unit,
    val finish: () -> Unit,
)

private val TABS = listOf(Panel.CELLS, Panel.FORECAST, Panel.COPILOT, Panel.JOURNAL)
private val DOCK_HEIGHT = 74.dp
private val SIDE_WIDTH = 396.dp
private val LOW_PANEL = 400.dp
private val SHEET_WIDTH = 620.dp
private val SLIM_HEIGHT = 600.dp

@Composable
fun HomeScreen(state: HomeState, ask: Requests) {
    val graph = state.graph
    val prefs by graph.prefs.state.collectAsStateWithLifecycle()
    val world by graph.engine.world.collectAsStateWithLifecycle()
    val radar by graph.engine.radar.collectAsStateWithLifecycle()
    val chasing by graph.chasing.collectAsStateWithLifecycle()
    val backdrop = rememberBackdrop()
    SideEffect { state.stage.onFrame = backdrop::tick }
    if (!prefs.loaded) {
        Box(Modifier.fillMaxSize().background(Ink.Navy))
        return
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(Ink.Base)) {
        val wide = maxWidth >= 720.dp && maxHeight >= 480.dp && maxWidth > maxHeight * 0.9f
        val low = !wide && maxHeight < 480.dp && maxWidth >= 600.dp
        val slim = chasing && !wide && maxHeight < SLIM_HEIGHT && maxWidth < 600.dp
        SideEffect { state.wide = wide }
        val insets = WindowInsets.systemBars.union(WindowInsets.displayCutout).asPaddingValues()
        val top = insets.calculateTopPadding()
        val bottom = insets.calculateBottomPadding()
        var sheet by remember { mutableStateOf(0.dp) }

        MapLayer(state, backdrop, prefs, world, radar, chasing, slim)
        MapFrame(state, wide, low, slim, chasing, top, bottom, sheet)

        CompositionLocalProvider(LocalBackdrop provides backdrop, LocalLiquid provides prefs.liquidGlass) {
            val side = insets.calculateLeftPadding(LocalLayoutDirection.current)
            val end = insets.calculateRightPadding(LocalLayoutDirection.current)
            Box(Modifier.fillMaxSize().padding(start = side, end = end)) {
                when {
                    !prefs.onboarded -> Welcome(state, ask)
                    wide -> Wide(state, world, radar, prefs, chasing, ask, top, bottom)
                    else -> Compact(state, world, radar, prefs, chasing, low, slim, ask, top, bottom, this@BoxWithConstraints.maxHeight) { sheet = it }
                }
                val lift = when {
                    wide -> 100.dp + bottom
                    low -> maxOf(bottom, 10.dp) + DOCK_HEIGHT + 26.dp
                    else -> maxOf(bottom, 10.dp) + DOCK_HEIGHT + 100.dp
                }
                val left = if (wide) SIDE_WIDTH + 32.dp else 14.dp
                if (prefs.onboarded) {
                    val told = state.panel == Panel.CELLS && state.selected != null && state.selected == world.targetId
                    RoutePill(state, !chasing && state.held == null && (wide && !told || state.panel == null), lift, left, ask.depart)
                    Held(state, if (chasing && !wide && !low && !slim) lift + 120.dp else lift, left)
                    OverlayAsk(state, ask, maxOf(bottom, 10.dp) + 4.dp)
                }
            }
        }
    }
}

@Composable
private fun MapLayer(state: HomeState, backdrop: Backdrop, prefs: Prefs, world: World, radar: RadarTimeline, chasing: Boolean, slim: Boolean) {
    val stage = state.stage
    val graph = state.graph
    val ready by stage.ready.collectAsStateWithLifecycle()
    val strikes by graph.engine.strikes.collectAsStateWithLifecycle()
    val meteo by graph.engine.meteo.collectAsStateWithLifecycle()
    val bulletin by graph.engine.bulletin.collectAsStateWithLifecycle()
    val route by graph.routes.state.collectAsStateWithLifecycle()

    Box(Modifier.fillMaxSize().graphicsLayer().backdropSource(backdrop)) {
        AndroidView({ stage.view }, Modifier.fillMaxSize())
        Spacer(
            Modifier.fillMaxWidth().height(if (slim) 64.dp else 220.dp)
                .background(Brush.verticalGradient(0f to Color(0xEB070B16), 0.42f to Color(0xC2070B16), 1f to Color(0x00070B16))),
        )
        Spacer(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(190.dp)
                .background(Brush.verticalGradient(listOf(Color(0x00070B16), Color(0x80070B16)))),
        )
    }

    if (!ready) return
    LaunchedEffect(Unit) { world.user?.let { stage.focus(it.point, 8.2, 1400) } ?: stage.italy() }
    LaunchedEffect(prefs.basemap) { stage.setBasemap(prefs.basemap) }
    LaunchedEffect(radar, state.frame, prefs.showRadar, prefs.radarOpacity, state.field == null) {
        val index = (state.frame ?: radar.times.lastIndex).coerceAtMost(radar.times.lastIndex)
        val visible = prefs.showRadar && state.field == null && index >= 0
        if (visible && radar.source == RadarSource.DPC) {
            stage.showTiles(emptyList(), 0, 0f)
            stage.showRadar(radar.images[index], prefs.radarOpacity)
        } else {
            stage.hideRadar()
            stage.showTiles(if (visible) radar.tiles else emptyList(), index, prefs.radarOpacity)
        }
    }
    LaunchedEffect(world.cells, world.targetId, state.selected, prefs.showCells) { stage.showCells(world, prefs.showCells, state.selected) }
    LaunchedEffect(strikes, prefs.showStrikes) { stage.showStrikes(strikes, graph.engine.clock.now(), prefs.showStrikes) }
    LaunchedEffect(meteo, state.field, state.hour) { stage.showMeteo(meteo, state.field, state.hour) }
    LaunchedEffect(bulletin, prefs.showZones) { stage.showZones(bulletin.takeIf { prefs.showZones }) }
    LaunchedEffect(route.route) { stage.showRoute(route.route) }
    LaunchedEffect(route.request, route.route == null) {
        val line = route.route
        if (line != null && !state.following) stage.fit(line.path)
    }
    LaunchedEffect(route.route, state.held) { stage.showPins(listOfNotNull(route.route?.destination, state.held)) }
    val escorted = graph.pilot.escort.collectAsStateWithLifecycle().value != null
    LaunchedEffect(world.user) {
        stage.showUser(world.user)
        val user = world.user
        if (user != null && chasing && state.following && !escorted) stage.follow(user)
    }
    val area = world.user?.let { (it.lat * 100).roundToInt() to (it.lon * 70).roundToInt() }
    LaunchedEffect(escorted, area, world.radarAt, route.route?.destination, state.following) { if (escorted && state.following) state.overview() }
}

@Composable
private fun MapFrame(state: HomeState, wide: Boolean, low: Boolean, slim: Boolean, chasing: Boolean, top: Dp, bottom: Dp, sheet: Dp) {
    val density = LocalDensity.current
    LaunchedEffect(wide, low, slim, chasing, sheet, top, bottom, state.framing) {
        with(density) {
            when {
                wide -> state.stage.setPadding((SIDE_WIDTH + 32.dp).roundToPx(), (top + 70.dp).roundToPx(), 80.dp.roundToPx(), (bottom + 96.dp).roundToPx())
                slim -> state.stage.setPadding(0, top.roundToPx(), 0, (bottom + maxOf(sheet, 96.dp)).roundToPx())
                low -> {
                    val right = if (chasing) 446.dp else if (sheet > 0.dp) LOW_PANEL + 20.dp else 0.dp
                    state.stage.setPadding(0, (top + 50.dp).roundToPx(), right.roundToPx(), (bottom + if (chasing) 20.dp else 90.dp).roundToPx())
                }
                else -> state.stage.setPadding(0, (top + 96.dp).roundToPx(), 0, (bottom + maxOf(sheet + DOCK_HEIGHT, if (chasing) 280.dp else 150.dp)).roundToPx())
            }
        }
        val points = state.framing
        if (points != null && (wide || sheet == 0.dp)) {
            state.stage.fit(points)
            state.framing = null
        } else if (chasing && state.following && state.graph.pilot.escort.value != null) {
            state.overview()
        }
    }
}

@Composable
private fun rememberNow(state: HomeState): Long {
    val now by produceState(state.graph.engine.clock.now()) {
        while (true) {
            delay(1_000)
            value = state.graph.engine.clock.now()
        }
    }
    return now
}

@Composable
private fun PanelContent(state: HomeState, panel: Panel, world: World, prefs: Prefs, ask: Requests) {
    val graph = state.graph
    when (panel) {
        Panel.CELLS -> CellsPanel(state, world, graph.routes.state.collectAsStateWithLifecycle().value, ask.depart)
        Panel.FORECAST -> ForecastPanel(
            state, world, prefs,
            graph.engine.meteo.collectAsStateWithLifecycle().value,
            graph.engine.bulletin.collectAsStateWithLifecycle().value,
            graph.engine.outlook.collectAsStateWithLifecycle().value,
        )
        Panel.COPILOT -> CopilotPanel(
            state, prefs,
            graph.copilot.status.collectAsStateWithLifecycle().value,
            graph.copilot.messages.collectAsStateWithLifecycle().value,
            graph.listener.state.collectAsStateWithLifecycle().value,
            ask.mic,
        )
        Panel.JOURNAL -> JournalPanel(
            state,
            graph.recorder.state.collectAsStateWithLifecycle().value,
            graph.alertHistory.collectAsStateWithLifecycle().value,
            graph.engine.mode.collectAsStateWithLifecycle().value,
        )
        Panel.LAYERS -> LayersPanel(state, prefs)
        Panel.SETTINGS -> SettingsPanel(
            state, prefs,
            graph.engine.health.state.collectAsStateWithLifecycle().value,
            graph.manualPosition.collectAsStateWithLifecycle().value,
            graph.speaker.available.collectAsStateWithLifecycle().value,
        )
    }
}

@Composable
private fun BoxScope.Compact(
    state: HomeState, world: World, radar: RadarTimeline, prefs: Prefs, chasing: Boolean, low: Boolean, slim: Boolean, ask: Requests,
    top: Dp, bottom: Dp, tall: Dp, onSheet: (Dp) -> Unit,
) {
    val now = rememberNow(state)
    val base = maxOf(bottom, 10.dp) + 4.dp
    Column(Modifier.fillMaxWidth().padding(top = top + 10.dp)) {
        if (!slim) Row(Modifier.padding(horizontal = 18.dp), verticalAlignment = Alignment.Top) {
            Headline(state, world, radar, Modifier.weight(1f))
            Controls(state, ask, inline = low)
        }
        Banners(state, world, Modifier.padding(horizontal = 14.dp).padding(top = if (slim) 0.dp else 14.dp).widthIn(max = 480.dp))
    }

    if (low) {
        AnimatedVisibility(
            !chasing, Modifier.align(Alignment.BottomStart).padding(horizontal = 14.dp).padding(bottom = base),
            enter = fadeIn() + slideInVertically(spring(0.8f, 380f)) { it }, exit = fadeOut() + slideOutVertically { it },
        ) {
            Row(verticalAlignment = Alignment.Bottom) {
                Dock(state, ask.chase, Modifier.width(372.dp))
                if (state.panel == null) Column(Modifier.weight(1f).padding(start = 12.dp, bottom = 7.dp)) {
                    Credits(Modifier.padding(start = 14.dp, bottom = 6.dp))
                    TimeBar(state, radar, now)
                }
            }
        }
    } else {
        AnimatedVisibility(
            state.panel == null && !chasing,
            Modifier.align(Alignment.BottomCenter).padding(horizontal = 14.dp).padding(bottom = base + DOCK_HEIGHT + 10.dp).widthIn(max = SHEET_WIDTH),
            enter = fadeIn() + slideInVertically(spring(0.8f, 380f)) { it / 2 }, exit = fadeOut(),
        ) {
            Column {
                Credits(Modifier.padding(start = 14.dp, bottom = 6.dp))
                TimeBar(state, radar, now)
            }
        }

        AnimatedVisibility(
            !chasing, Modifier.align(Alignment.BottomCenter).padding(horizontal = 14.dp).padding(bottom = base),
            enter = fadeIn() + slideInVertically(spring(0.8f, 380f)) { it }, exit = fadeOut() + slideOutVertically { it },
        ) { Dock(state, ask.chase, Modifier.widthIn(max = 520.dp).fillMaxWidth()) }
    }

    AnimatedVisibility(
        chasing,
        Modifier.align(if (low) Alignment.BottomEnd else Alignment.BottomCenter).padding(horizontal = 12.dp).padding(bottom = base)
            .widthIn(max = if (low) 430.dp else 520.dp),
        enter = fadeIn() + slideInVertically(spring(0.8f, 320f)) { it }, exit = fadeOut() + slideOutVertically { it },
    ) {
        if (slim) SlimHud(state, world, state.graph.listener.state.collectAsStateWithLifecycle().value, ask.mic)
        else ChaseHud(state, world, ask)
    }

    val under = base + (if (chasing || low) 0.dp else DOCK_HEIGHT + 8.dp)
    Sheet(
        panel = state.panel,
        room = if (low) tall - top - base - 8.dp else tall - top - base - DOCK_HEIGHT - 20.dp,
        rest = if (low) 1f else 0.56f,
        onClose = { state.open(null) },
        onSettled = onSheet,
        modifier = Modifier.align(if (low) Alignment.BottomEnd else Alignment.BottomCenter)
            .padding(horizontal = 10.dp).padding(bottom = under)
            .consumeWindowInsets(PaddingValues(bottom = under))
            .widthIn(max = if (low) LOW_PANEL else SHEET_WIDTH),
    ) { PanelContent(state, it, world, prefs, ask) }
}

@Composable
private fun BoxScope.Wide(
    state: HomeState, world: World, radar: RadarTimeline, prefs: Prefs, chasing: Boolean, ask: Requests, top: Dp, bottom: Dp,
) {
    val now = rememberNow(state)
    val panel = state.panel ?: Panel.CELLS
    Column(
        Modifier.width(SIDE_WIDTH + 16.dp).fillMaxHeight().padding(start = 16.dp, top = top + 12.dp, bottom = maxOf(bottom, 12.dp) + 4.dp)
            .consumeWindowInsets(PaddingValues(bottom = maxOf(bottom, 12.dp) + 4.dp))
            .glass(Glass.FROSTED, corner = 34.dp, lift = 20.dp),
    ) {
        Headline(state, world, radar, Modifier.padding(start = 20.dp, end = 12.dp, top = 18.dp))
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 14.dp), Arrangement.SpaceBetween) {
            for (tab in TABS) Tab(tab, panel == tab, Modifier.weight(1f)) { state.open(tab) }
        }
        Box(Modifier.weight(1f)) { PanelContent(state, panel, world, prefs, ask) }
    }
    Box(Modifier.fillMaxSize().padding(start = SIDE_WIDTH + 32.dp, end = 16.dp, top = top + 12.dp, bottom = maxOf(bottom, 12.dp) + 4.dp)) {
        Banners(state, world, Modifier.align(Alignment.TopStart).widthIn(max = 460.dp).padding(end = 70.dp))
        Controls(state, ask, Modifier.align(Alignment.TopEnd))
        if (chasing) {
            ChaseHud(state, world, ask, Modifier.align(Alignment.BottomEnd).width(430.dp))
            Credits(Modifier.align(Alignment.BottomStart).padding(start = 6.dp))
        } else {
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
                Credits(Modifier.padding(start = 14.dp, bottom = 6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TimeBar(state, radar, now, Modifier.weight(1f))
                    Spacer(Modifier.width(12.dp))
                    Row(
                        Modifier.tap("Inizia la caccia", onClick = ask.chase).height(60.dp).background(Color.White, RoundedCornerShape(30.dp)).padding(horizontal = 24.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(R.drawable.ic_navigate, size = 18.dp, color = Ink.Navy)
                        Txt("Caccia", Modifier.padding(start = 10.dp), style = Type.Label, color = Ink.Navy)
                    }
                }
            }
        }
    }
}

@Composable
private fun TimeBar(state: HomeState, radar: RadarTimeline, now: Long, modifier: Modifier = Modifier) {
    if (state.field == null) Timeline(state, radar, now, modifier)
    else FieldBar(state, state.graph.engine.meteo.collectAsStateWithLifecycle().value, modifier)
}

@Composable
private fun ChaseHud(state: HomeState, world: World, ask: Requests, modifier: Modifier = Modifier) {
    val graph = state.graph
    Hud(
        state, world,
        graph.engine.strikes.collectAsStateWithLifecycle().value,
        graph.routes.state.collectAsStateWithLifecycle().value,
        graph.recorder.state.collectAsStateWithLifecycle().value,
        graph.listener.state.collectAsStateWithLifecycle().value,
        ask.mic, ask.depart, modifier,
    )
}

@Composable
private fun Headline(state: HomeState, world: World, radar: RadarTimeline, modifier: Modifier = Modifier) {
    val mode by state.graph.engine.mode.collectAsStateWithLifecycle()
    val health by state.graph.engine.health.state.collectAsStateWithLifecycle()
    val now = rememberNow(state)
    val (title, detail) = when (val m = mode) {
        is Mode.Archive -> "Archivio" to "${Format.dayClock(now)}, ${m.speed}×"
        is Mode.Replay -> "Replay" to "${Format.dayClock(now)}, ${m.speed}×"
        Mode.Live -> summary(world, radar, health[SourceId.RADAR]?.state)
    }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Image(
            painterResource(R.drawable.logo_mark), "Impostazioni",
            Modifier.tap("Impostazioni") { state.toggle(Panel.SETTINGS) }.size(44.dp).padding(2.dp),
        )
        Column(Modifier.weight(1f).padding(start = 10.dp, end = 8.dp)) {
            Txt(title, style = Type.Display, lines = 1)
            Txt(detail, style = Type.Small, color = Ink.Muted, lines = 2)
        }
        if (mode != Mode.Live) SmallIcon(R.drawable.ic_close, "Torna al tempo reale") { state.watch(Mode.Live) }
    }
}

private fun summary(world: World, radar: RadarTimeline, health: HealthState?): Pair<String, String> {
    if (health == HealthState.STARTING && radar.images.isEmpty()) return "Un momento" to "Scarico il radar."
    if (radar.source == RadarSource.DPC && world.radarAgeS == null) return "Un momento" to "Analizzo il radar."
    if (radar.source == null) return "Radar assente" to "Controlla la connessione, riprovo da solo."
    val old = (world.radarAgeS ?: 0.0) > Config.STALE_RADAR_S || radar.source == RadarSource.RAINVIEWER && world.cells.isEmpty()
    if (old) return "Radar in ritardo" to if (radar.source == RadarSource.RAINVIEWER) "Uso RainViewer, senza analisi delle celle." else "Ultima immagine di ${((world.radarAgeS ?: 0.0) / 60).roundToInt()} min fa."
    if (world.cells.isEmpty()) return "Cielo tranquillo" to "Nessun temporale in Italia."
    val here = world.user?.point
    val alone = world.cells.size == 1
    val detail = if (here != null) {
        val near = world.cells.minBy { Geo.distanceKm(here, it.center) }
        "${if (alone) "A" else "La più vicina a"} ${Format.km(Geo.distanceKm(here, near.center))} km da te, verso ${Geo.compass(Geo.bearing(here, near.center))}."
    } else {
        "${if (alone) "Tocca" else "La più intensa tocca"} ${world.cells.maxOf { it.maxDbz }.roundToInt()} dBZ."
    }
    return Format.count(world.cells.size, "cella attiva", "celle attive") to detail
}

@Composable
private fun Controls(state: HomeState, ask: Requests, modifier: Modifier = Modifier, inline: Boolean = false) {
    val buttons = @Composable {
        RoundGlass(R.drawable.ic_layers, "Livelli", active = state.panel == Panel.LAYERS) { state.toggle(Panel.LAYERS) }
        RoundGlass(R.drawable.ic_locate, "La mia posizione", onClick = ask.locate)
    }
    if (inline) Row(modifier, Arrangement.spacedBy(10.dp)) { buttons() } else Column(modifier, Arrangement.spacedBy(10.dp)) { buttons() }
}

@Composable
private fun Credits(modifier: Modifier = Modifier) =
    Txt("© OpenStreetMap, OpenMapTiles, Protezione Civile", modifier, style = Type.Tiny, color = Color(0x99F3F5FB), lines = 1)

@Composable
private fun Dock(state: HomeState, onChase: () -> Unit, modifier: Modifier) = Row(
    modifier.height(DOCK_HEIGHT).glass(Glass.CLEAR, corner = DOCK_HEIGHT / 2, lift = 18.dp).padding(horizontal = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Tab(TABS[0], state.panel == TABS[0], Modifier.weight(1f)) { state.toggle(TABS[0]) }
    Tab(TABS[1], state.panel == TABS[1], Modifier.weight(1f)) { state.toggle(TABS[1]) }
    Box(Modifier.width(72.dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier.tap("Inizia la caccia", shrink = 0.9f, onClick = onChase).size(56.dp).background(Color.White, CircleShape),
            contentAlignment = Alignment.Center,
        ) { Icon(R.drawable.ic_navigate, size = 23.dp, color = Ink.Navy, label = "Inizia la caccia") }
    }
    Tab(TABS[2], state.panel == TABS[2], Modifier.weight(1f)) { state.toggle(TABS[2]) }
    Tab(TABS[3], state.panel == TABS[3], Modifier.weight(1f)) { state.toggle(TABS[3]) }
}

@Composable
private fun Tab(panel: Panel, selected: Boolean, modifier: Modifier, onClick: () -> Unit) = Column(
    modifier.tap(panel.title, onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally,
) {
    Box(
        Modifier.size(50.dp, 32.dp).background(if (selected) Ink.Accent else Color.Transparent, RoundedCornerShape(16.dp)),
        contentAlignment = Alignment.Center,
    ) { Icon(panel.icon, size = 21.dp, color = if (selected) Ink.Text else Ink.Muted) }
    Txt(panel.title, Modifier.padding(top = 3.dp), style = Type.Tiny, color = if (selected) Ink.Text else Ink.Muted, lines = 1)
}

@Composable
private fun Banners(state: HomeState, world: World, modifier: Modifier = Modifier) {
    val pilot = state.graph.pilot
    val escort by pilot.escort.collectAsStateWithLifecycle()
    var offer by remember { mutableStateOf<Proposal?>(null) }
    escort?.proposal?.let { offer = it }
    AnimatedVisibility(
        escort?.proposal != null, modifier,
        enter = fadeIn() + slideInVertically(spring(0.72f, 360f)) { -it / 2 } + scaleIn(spring(0.72f, 360f), 0.94f),
        exit = fadeOut() + scaleOut(targetScale = 0.96f),
    ) {
        offer?.let { ProposalCard(it, state.graph.engine.clock::now, pilot::accept, pilot::refuse, Modifier.fillMaxWidth().glass(Glass.FROSTED, corner = 28.dp)) }
    }
    if (escort?.proposal != null) return
    val alert = world.alerts.filter { it.priority <= 2 && it.id !in state.dismissed }.minByOrNull { it.priority }
    var last by remember { mutableStateOf<Alert?>(null) }
    if (alert != null) last = alert
    AnimatedVisibility(
        alert != null, modifier,
        enter = fadeIn() + slideInVertically(spring(0.72f, 360f)) { -it / 2 } + scaleIn(spring(0.72f, 360f), 0.94f),
        exit = fadeOut() + scaleOut(targetScale = 0.96f),
    ) {
        val shown = last ?: return@AnimatedVisibility
        val urgent = shown.priority == 1
        Row(Modifier.fillMaxWidth().glass(if (urgent) Glass.ALERT else Glass.WATCH, corner = 26.dp).padding(start = 18.dp, top = 14.dp, bottom = 14.dp, end = 8.dp)) {
            Icon(R.drawable.ic_warning, Modifier.padding(top = 1.dp), color = if (urgent) Color(0xFFFFB9BC) else Ink.Watch)
            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                Txt(shown.title, style = Type.Title)
                Txt(shown.message, Modifier.padding(top = 3.dp), style = Type.Small, color = Color(0xFFE9E4EE))
            }
            SmallIcon(R.drawable.ic_close, "Nascondi") {
                state.dismissed += shown.id
                state.graph.speaker.hush()
            }
        }
    }
}

@Composable
private fun BoxScope.RoutePill(state: HomeState, allowed: Boolean, lift: Dp, left: Dp, onDepart: () -> Unit) {
    val route by state.graph.routes.state.collectAsStateWithLifecycle()
    val mode by state.graph.engine.mode.collectAsStateWithLifecycle()
    var last by remember { mutableStateOf(RouteState()) }
    val present = route.loading || route.route != null || route.error != null
    if (present) last = route
    AnimatedVisibility(
        allowed && present, Modifier.align(Alignment.BottomCenter).padding(bottom = lift, start = left, end = 14.dp),
        enter = fadeIn() + scaleIn(spring(0.7f, 420f), 0.9f), exit = fadeOut() + scaleOut(targetScale = 0.95f),
    ) {
        val line = last.route
        Row(
            Modifier.widthIn(max = 420.dp).glass(Glass.FROSTED, corner = 28.dp).padding(start = 20.dp, top = 8.dp, bottom = 8.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f, fill = false).padding(end = 14.dp)) {
                when {
                    last.error != null -> Txt(last.error.orEmpty(), style = Type.Small, color = Ink.Watch)
                    line == null || last.loading -> Computing()
                    else -> {
                        Txt("${Format.km(line.distanceKm)} km, ${Format.minutes(line.durationMin)}", style = Type.Label, lines = 1)
                        val risky = line.crossedCells.isNotEmpty()
                        val note = when {
                            risky -> Format.crossing(line)
                            line.via != null -> "Gira intorno al temporale"
                            else -> line.cellId?.let { "Verso la cella $it" } ?: "Verso il punto scelto"
                        }
                        Txt(note, style = Type.Small, color = if (risky) Ink.Strong else Ink.Muted, lines = 1)
                    }
                }
            }
            if (line != null && last.error == null && !last.loading && mode == Mode.Live) Row(
                Modifier.tap("Parti", onClick = onDepart).height(48.dp).background(Color.White, CircleShape).padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(R.drawable.ic_navigate, size = 17.dp, color = Ink.Navy)
                Txt("Parti", Modifier.padding(start = 9.dp), style = Type.Label, color = Ink.Navy)
            }
            SmallIcon(R.drawable.ic_close, "Togli il percorso", Modifier.padding(start = 6.dp)) { state.graph.target(null) }
        }
    }
}

@Composable
private fun BoxScope.Held(state: HomeState, lift: Dp, left: Dp) {
    val held = state.held
    var last by remember { mutableStateOf(LonLat(0.0, 0.0)) }
    if (held != null) last = held
    AnimatedVisibility(
        held != null, Modifier.align(Alignment.BottomCenter).padding(bottom = lift, start = left, end = 14.dp),
        enter = fadeIn() + scaleIn(spring(0.7f, 420f), 0.9f), exit = fadeOut() + scaleOut(targetScale = 0.95f),
    ) {
        Row(Modifier.glass(Glass.FROSTED, corner = 26.dp).padding(6.dp), Arrangement.spacedBy(4.dp)) {
            Choice("Portami qui", R.drawable.ic_route) {
                state.graph.target(last)
                state.held = null
            }
            Choice("Sono qui", R.drawable.ic_pin) {
                state.graph.placeManually(last)
                state.held = null
            }
        }
    }
}

@Composable
private fun BoxScope.OverlayAsk(state: HomeState, ask: Requests, lift: Dp) = AnimatedVisibility(
    state.asking, Modifier.align(Alignment.BottomCenter).padding(horizontal = 12.dp).padding(bottom = lift).widthIn(max = 460.dp),
    enter = fadeIn() + slideInVertically(spring(0.8f, 380f)) { it / 2 }, exit = fadeOut(),
) {
    BackHandler { state.asking = false }
    Column(Modifier.fillMaxWidth().glass(Glass.FROSTED, corner = 34.dp, lift = 20.dp).padding(22.dp)) {
        Txt("Navier sopra Maps", style = Type.Display)
        Txt(
            "Per mostrare cella, fulmini e microfono mentre guidi, e per aggiornare la meta da solo, Navier deve poter apparire sopra le altre app. Scegli Navier nell'elenco e attivalo.",
            Modifier.padding(top = 8.dp), color = Ink.Muted,
        )
        if (state.blocked) Restricted(ask.appInfo, Modifier.padding(top = 16.dp))
        Action("Consenti", Modifier.fillMaxWidth().padding(top = 20.dp), onClick = ask.allowOverlay)
        Action("Parti senza", Modifier.fillMaxWidth().padding(top = 8.dp), tone = Tone.QUIET, onClick = ask.skipOverlay)
        Txt("Senza, ogni cambio di meta va confermato dalla notifica.", Modifier.padding(top = 12.dp), style = Type.Small, color = Ink.Faint)
    }
}

@Composable
private fun Choice(text: String, icon: Int, onClick: () -> Unit) = Row(
    Modifier.tap(text, onClick = onClick).height(48.dp).background(Ink.Fill, RoundedCornerShape(20.dp)).padding(horizontal = 18.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Icon(icon, size = 18.dp)
    Txt(text, Modifier.padding(start = 10.dp), style = Type.Label)
}
