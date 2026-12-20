package com.navier.app.ui.panels

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.navier.app.R
import com.navier.app.core.Cell
import com.navier.app.core.RouteState
import com.navier.app.core.Trend
import com.navier.app.core.World
import com.navier.app.engine.Mode
import com.navier.app.geo.Geo
import com.navier.app.ui.Format
import com.navier.app.ui.HomeState
import com.navier.app.ui.Panel
import com.navier.app.ui.kit.Action
import com.navier.app.ui.kit.Computing
import com.navier.app.ui.kit.Icon
import com.navier.app.ui.kit.Ink
import com.navier.app.ui.kit.Meter
import com.navier.app.ui.kit.Segmented
import com.navier.app.ui.kit.SmallIcon
import com.navier.app.ui.kit.Spark
import com.navier.app.ui.kit.Stat
import com.navier.app.ui.kit.Tile
import com.navier.app.ui.kit.Tone
import com.navier.app.ui.kit.Txt
import com.navier.app.ui.kit.Type
import com.navier.app.ui.kit.measure
import com.navier.app.ui.kit.tap
import kotlin.math.roundToInt

private enum class Order { SEVERITY, DISTANCE }

val PanelPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 24.dp)

@Composable
fun CellsPanel(state: HomeState, world: World, route: RouteState, onDepart: () -> Unit) {
    val cell = world.cell(state.selected)
    BackHandler(enabled = cell != null) { state.selected = null }
    AnimatedContent(
        targetState = cell?.id,
        transitionSpec = {
            val way = if (targetState != null) 1 else -1
            (fadeIn() + slideInHorizontally { it / 8 * way }) togetherWith (fadeOut() + slideOutHorizontally { -it / 8 * way })
        },
        label = "cells",
    ) { id ->
        val shown = world.cell(id)
        if (shown != null) CellDetail(state, world, shown, route, onDepart) else CellList(state, world)
    }
}

@Composable
private fun CellList(state: HomeState, world: World) {
    var order by rememberSaveable { mutableStateOf(Order.SEVERITY) }
    val here = world.user?.point
    val cells = if (order == Order.DISTANCE && here != null) world.cells.sortedBy { Geo.distanceKm(here, it.center) }
    else world.cells.sortedByDescending { it.severity }
    if (cells.isEmpty()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(PanelPadding)) {
            val waiting = world.radarAgeS == null
            if (!state.wide) Txt(if (waiting) "Un momento" else "Nessuna cella", style = Type.Display)
            Txt(
                if (waiting) "Sto analizzando le ultime immagini radar." else "Qui compaiono i temporali oltre 45 dBZ rilevati dal radar, con intensità, direzione e tempo di arrivo.",
                Modifier.padding(top = 8.dp, bottom = 22.dp), color = Ink.Muted,
            )
            Action("Rivivi un temporale passato", Modifier.fillMaxWidth(), R.drawable.ic_history, Tone.QUIET) { state.open(Panel.JOURNAL) }
        }
        return
    }
    LazyColumn(contentPadding = PanelPadding, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        item {
            if (!state.wide) Txt(Format.count(cells.size, "cella attiva", "celle attive"), style = Type.Display)
            if (here != null && cells.size > 1) {
                Segmented(listOf(Order.SEVERITY to "Più intense", Order.DISTANCE to "Più vicine"), order, Modifier.padding(top = 14.dp)) { order = it }
            }
            Spacer(Modifier.height(10.dp))
        }
        items(cells, key = { it.id }) { cell -> CellRow(cell, world, Modifier.animateItem()) { state.select(cell) } }
    }
}

@Composable
private fun CellRow(cell: Cell, world: World, modifier: Modifier, onClick: () -> Unit) {
    val color = Ink.severity(cell.severity)
    Row(
        modifier.fillMaxWidth().tap("Apri cella ${cell.id}", shrink = 0.98f, onClick = onClick).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(54.dp).background(color.copy(alpha = 0.16f), RoundedCornerShape(18.dp)),
            contentAlignment = Alignment.Center,
        ) { Txt(cell.severity.toString(), style = Type.Number, color = color) }
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Txt("Cella ${cell.id}", style = Type.Label, lines = 1)
                if (cell.supercell) Txt("possibile supercella", Modifier.padding(start = 8.dp), style = Type.Tiny, color = Ink.Severe, lines = 1)
                else if (cell.jump) Txt("salto di fulmini", Modifier.padding(start = 8.dp), style = Type.Tiny, color = Ink.Watch, lines = 1)
            }
            Txt("${cell.maxDbz.roundToInt()} dBZ, ${Format.motion(cell).replaceFirstChar { it.lowercase() }}", style = Type.Small, color = Ink.Muted, lines = 1)
        }
        Column(horizontalAlignment = Alignment.End) {
            world.user?.let { Txt(measure(Format.km(Geo.distanceKm(it.point, cell.center)), "km", unitSize = 12.sp), style = Type.Number, lines = 1) }
            val eta = cell.etaMin
            if (eta != null) Txt("arriva in ${eta.roundToInt()} min", style = Type.Tiny, color = Ink.Strong, lines = 1)
            else if (world.user == null) Spark(cell.history, color, Modifier.size(54.dp, 20.dp))
        }
    }
}

@Composable
private fun CellDetail(state: HomeState, world: World, cell: Cell, route: RouteState, onDepart: () -> Unit) {
    val color = Ink.severity(cell.severity)
    val followed = world.targetId == cell.id
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(PanelPadding)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SmallIcon(R.drawable.ic_back, "Torna alle celle") { state.selected = null }
            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                Txt("Cella ${cell.id}", style = Type.Title)
                Txt(Format.motion(cell), style = Type.Small, color = Ink.Muted, lines = 1)
            }
            if (cell.history.size > 1) Spark(cell.history, color, Modifier.size(84.dp, 28.dp))
        }
        if (followed) {
            Spacer(Modifier.height(16.dp))
            Followed(state, cell, route, onDepart)
        }
        Row(Modifier.padding(top = 16.dp), verticalAlignment = Alignment.Bottom) {
            Txt(cell.severity.toString(), style = Type.Hero, color = color)
            Column(Modifier.padding(start = 12.dp, bottom = 9.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val icon = when (cell.trend) {
                        Trend.UP -> R.drawable.ic_trend_up
                        Trend.DOWN -> R.drawable.ic_trend_down
                        Trend.STEADY -> R.drawable.ic_trend_steady
                    }
                    Icon(icon, size = 16.dp, color = Ink.Muted)
                    Txt(Format.trend(cell.trend), Modifier.padding(start = 6.dp), style = Type.Small, color = Ink.Muted)
                }
                Txt("gravità su 100", style = Type.Small, color = Ink.Faint)
            }
        }
        Meter(cell.severity / 100f, color, Modifier.padding(top = 10.dp))
        if (cell.supercell) Notice(
            "Comportamento da supercella",
            "È longeva, intensa e devia di ${kotlin.math.abs(cell.deviationDeg ?: 0.0).roundToInt()}° dal flusso in quota. È una stima: nessuno ha osservato una rotazione.",
        )
        if (!followed) {
            Spacer(Modifier.height(18.dp))
            Action("Segui questa cella", Modifier.fillMaxWidth(), R.drawable.ic_target) { state.target(cell, true) }
        }
        Spacer(Modifier.height(20.dp))
        val user = world.user
        val stats = buildList {
            add(Triple("Riflettività", cell.maxDbz.roundToInt().toString(), "dBZ"))
            if (user != null) add(Triple("Distanza, ${Geo.compass(Geo.bearing(user.point, cell.center))}", Format.km(Geo.distanceKm(user.point, cell.center)), "km"))
            if (world.lightningAgeS != null) add(Triple("Fulmini", cell.strikesPerMin.roundToInt().toString(), "al min"))
            add(Triple("Estensione", cell.areaKm2.roundToInt().toString(), "km²"))
            cell.etaMin?.let { add(Triple("Arrivo su di te", it.roundToInt().toString(), "min")) }
            cell.poh?.let { add(Triple("Prob. grandine", (it * 100).roundToInt().toString(), "%")) }
            cell.cape?.let { add(Triple("CAPE", it.roundToInt().toString(), "J/kg")) }
        }
        for (row in stats.chunked(3)) Row(Modifier.padding(bottom = 16.dp)) {
            for ((label, value, unit) in row) Stat(label, value, unit, Modifier.weight(1f))
            repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

@Composable
private fun Followed(state: HomeState, cell: Cell, route: RouteState, onDepart: () -> Unit) {
    val mode by state.graph.engine.mode.collectAsStateWithLifecycle()
    val line = route.route?.takeIf { it.cellId == cell.id }
    val now = remember(line) { state.graph.engine.clock.now() }
    Tile(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Txt("Cella seguita", Modifier.weight(1f), style = Type.Label)
            Txt("Smetti", Modifier.tap("Smetti di seguire") { state.graph.target(null) }.padding(8.dp), style = Type.Small, color = Ink.AccentSoft)
        }
        Segmented(
            listOf(true to "Intercetta", false to "Vai al centro"), line?.intercept ?: true,
            Modifier.padding(top = 10.dp),
        ) { state.target(cell, it) }
        when {
            route.loading -> Computing(Modifier.padding(top = 14.dp))
            route.error != null -> Txt(route.error, Modifier.padding(top = 14.dp), color = Ink.Watch)
            line != null -> {
                if (!line.intercept) Notice("La meta è dentro la cella", "Grandine, vento forte e fulmini. Con Intercetta resti a distanza.")
                else if (line.crossedCells.isNotEmpty()) Notice(Format.crossing(line), "Non ho trovato un giro più sicuro. Valuta di aspettare o di scegliere un'altra cella.")
                else if (line.late(now)) Notice("Non arrivi in tempo", "Saresti lì alle ${Format.clock(line.arrival(now))}, la cella passa alle ${Format.clock(line.meetAt ?: now)}.")
                if (mode == Mode.Live) Action("Parti", Modifier.fillMaxWidth().padding(top = 14.dp), R.drawable.ic_navigate, onClick = onDepart)
                Row(Modifier.padding(top = 16.dp)) {
                    Stat("Strada", Format.km(line.distanceKm), "km", Modifier.weight(1f))
                    Stat("Durata", Format.minutes(line.durationMin), "", Modifier.weight(1f))
                }
                line.note?.let { Txt(it, Modifier.padding(top = 10.dp), style = Type.Small, color = Ink.Muted) }
                line.vista?.let { Txt(Format.vista(it), Modifier.padding(top = 6.dp), style = Type.Small, color = if (it.chosen) Ink.AccentSoft else Ink.Muted) }
                if (line.via != null) Txt("Con una tappa intermedia per girare intorno al temporale.", Modifier.padding(top = 6.dp), style = Type.Small, color = Ink.AccentSoft)
            }
        }
    }
}

@Composable
fun Notice(title: String, text: String, modifier: Modifier = Modifier) = Row(
    modifier.fillMaxWidth().padding(top = 14.dp).background(Ink.Strong.copy(alpha = 0.14f), RoundedCornerShape(18.dp)).padding(14.dp),
) {
    Icon(R.drawable.ic_warning, size = 19.dp, color = Ink.Strong)
    Spacer(Modifier.width(12.dp))
    Column {
        Txt(title, style = Type.Label)
        Txt(text, Modifier.padding(top = 2.dp), style = Type.Small, color = Ink.Muted)
    }
}
