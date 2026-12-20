package com.navier.app.ui

import androidx.annotation.DrawableRes
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.navier.app.Graph
import com.navier.app.R
import com.navier.app.core.Cell
import com.navier.app.core.LonLat
import com.navier.app.core.Route
import com.navier.app.engine.Mode
import com.navier.app.source.MeteoField
import com.navier.app.ui.map.MapStage
import com.navier.app.ui.overlay.focusCell

enum class Panel(val title: String, @DrawableRes val icon: Int) {
    CELLS("Celle", R.drawable.ic_cells),
    FORECAST("Previsione", R.drawable.ic_forecast),
    COPILOT("Co-pilota", R.drawable.ic_copilot),
    JOURNAL("Diario", R.drawable.ic_journal),
    LAYERS("Livelli", R.drawable.ic_layers),
    SETTINGS("Impostazioni", R.drawable.ic_settings),
}

@Stable
class HomeState(val graph: Graph, val stage: MapStage) : MapStage.Events {
    var panel by mutableStateOf<Panel?>(null)
        private set
    var selected by mutableStateOf<Int?>(null)
    var frame by mutableStateOf<Int?>(null)
    var playing by mutableStateOf(false)
    var field by mutableStateOf<MeteoField?>(null)
    var hour by mutableIntStateOf(0)
    var following by mutableStateOf(false)
    var held by mutableStateOf<LonLat?>(null)
    var framing by mutableStateOf<List<LonLat>?>(null)
    var dismissed by mutableStateOf(emptySet<String>())
    var wide by mutableStateOf(false)
    var asking by mutableStateOf(false)
    var introducing by mutableStateOf(false)
    var blocked by mutableStateOf(false)

    fun open(next: Panel?) {
        panel = next
        held = null
        if (next != Panel.CELLS) selected = null
    }

    fun toggle(next: Panel) = open(if (panel == next) null else next)

    fun select(cell: Cell?) {
        selected = cell?.id
        if (cell != null) {
            panel = Panel.CELLS
            following = false
            stage.focus(cell.center, 9.2)
        }
    }

    fun beginChase() {
        open(null)
        field = null
        graph.location.start()
        graph.beginChase()
        following = true
        graph.engine.world.value.user?.let { stage.follow(it, 1600) }
    }

    fun endChase() {
        graph.endChase()
        following = false
        graph.engine.world.value.user?.let { stage.focus(it.point, 9.5) }
    }

    fun recenter() {
        val user = graph.engine.world.value.user
        when {
            graph.chasing.value && user != null -> {
                following = true
                if (graph.pilot.escort.value == null) stage.follow(user, 1200) else overview()
            }
            user != null -> stage.focus(user.point, 10.2)
            else -> stage.italy()
        }
    }

    fun depart(route: Route) {
        open(null)
        field = null
        asking = false
        graph.location.start()
        graph.depart(route)
        following = true
        overview()
    }

    fun overview() {
        val world = graph.engine.world.value
        val cell = focusCell(world)
        stage.fit(listOfNotNull(world.user?.point, graph.routes.state.value.route?.destination) + (cell?.outline ?: emptyList()))
    }

    fun target(cell: Cell, intercept: Boolean) {
        graph.target(cell, intercept)
        following = false
    }

    fun watch(mode: Mode, around: List<LonLat> = emptyList()) {
        frame = null
        playing = false
        field = null
        selected = null
        dismissed = emptySet()
        graph.watch(mode)
        open(null)
        if (mode != Mode.Live) framing = around.ifEmpty { MapStage.ITALY }
    }

    override fun onTap(cellId: Int?) {
        if (held != null) {
            held = null
            return
        }
        if (cellId != null) select(graph.engine.world.value.cell(cellId)) else if (!wide) open(null)
    }

    override fun onLongPress(point: LonLat) {
        held = point
    }

    override fun onGesture() {
        following = false
    }
}
