package com.navier.app.ui.overlay

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.navier.app.R
import com.navier.app.core.Cell
import com.navier.app.core.Config
import com.navier.app.core.World
import com.navier.app.engine.RadarTimeline
import com.navier.app.geo.Geo
import com.navier.app.route.Proposal
import com.navier.app.ui.Format
import com.navier.app.ui.Mic
import com.navier.app.ui.kit.Action
import com.navier.app.ui.kit.Icon
import com.navier.app.ui.kit.Ink
import com.navier.app.ui.kit.Tone
import com.navier.app.ui.kit.Txt
import com.navier.app.ui.kit.Type
import com.navier.app.ui.kit.measure
import com.navier.app.ui.kit.tap
import com.navier.app.voice.Hearing
import kotlin.math.ceil

private const val STRIKE_ALARM_KM = 8.0
val OverlayWidth = 184.dp
val ProposalWidth = 264.dp
val ProposalWideWidth = 240.dp

@Composable
fun rememberTurn(heading: Double?): Float {
    val turn = remember { mutableFloatStateOf(0f) }
    val goal = if (heading == null) turn.floatValue
    else turn.floatValue + Geo.signedDeviation(heading, turn.floatValue.toDouble()).toFloat()
    SideEffect { turn.floatValue = goal }
    val smooth by animateFloatAsState(goal, spring(1f, 60f), label = "heading")
    return smooth
}

fun focusCell(world: World): Cell? = world.cell(world.targetId) ?: world.user?.let { user ->
    world.cells.minByOrNull { Geo.distanceKm(user.point, it.center) }
}

@Composable
private fun Needle(angle: Float, size: Dp, color: Color, modifier: Modifier = Modifier) = Canvas(modifier.size(size).rotate(angle)) {
    val w = this.size.width
    drawPath(
        Path().apply {
            moveTo(w * 0.5f, w * 0.04f)
            lineTo(w * 0.88f, w * 0.94f)
            lineTo(w * 0.5f, w * 0.72f)
            lineTo(w * 0.12f, w * 0.94f)
            close()
        },
        color,
    )
}

@Composable
fun CellFigure(world: World, cell: Cell?, turn: Float, modifier: Modifier = Modifier) = Row(modifier, verticalAlignment = Alignment.CenterVertically) {
    val here = world.user?.point
    if (here == null || cell == null) {
        Txt(if (here == null) "GPS in attesa" else "Nessuna cella", style = Type.Label, color = Ink.Muted, lines = 1)
        return@Row
    }
    val bearing = Geo.bearing(here, cell.center)
    val stale = (world.radarAgeS ?: 0.0) > Config.STALE_RADAR_S
    val color = if (stale) Ink.Watch else Ink.Text
    Needle(bearing.toFloat() - turn, 24.dp, color)
    Txt(
        measure(Format.km(Geo.distanceKm(here, cell.center)), "km ${Geo.compass(bearing)}", Ink.Muted, 14.sp),
        Modifier.padding(start = 8.dp), style = Type.Figure.copy(fontSize = 30.sp, lineHeight = 34.sp), color = color, lines = 1,
    )
}

@Composable
fun StrikeFigure(world: World, modifier: Modifier = Modifier) = Row(modifier, verticalAlignment = Alignment.CenterVertically) {
    val nearest = world.nearestStrikeKm
    val blind = world.lightningAgeS == null || world.lightningAgeS > Config.STALE_LIGHTNING_S
    val color = when {
        blind -> Ink.Watch
        nearest == null -> Ink.Muted
        nearest <= STRIKE_ALARM_KM -> Ink.Severe
        else -> Ink.Text
    }
    Icon(R.drawable.ic_bolt, size = 22.dp, color = color)
    if (nearest != null && !blind) Txt(measure(Format.km(nearest), "km", Ink.Muted, 14.sp), Modifier.padding(start = 9.dp), style = Type.Number, color = color, lines = 1)
    else Txt(if (blind) "n.d." else "nessuno", Modifier.padding(start = 9.dp), style = Type.Body, color = color, lines = 1)
}

@Composable
fun Companion(world: World, radar: RadarTimeline, hearing: Hearing, small: Boolean, onOpen: () -> Unit, onMic: () -> Unit, onResize: () -> Unit) {
    val turn = rememberTurn(world.user?.headingDeg)
    val cell = focusCell(world)
    Column(Modifier.width(OverlayWidth)) {
        Column(Modifier.tap("Apri Navier", shrink = 0.98f, onClick = onOpen)) {
            if (!small) MiniMap(
                world, radar, cell, turn,
                Modifier.padding(start = 6.dp, end = 6.dp, top = 6.dp).fillMaxWidth().height(124.dp).clip(RoundedCornerShape(20.dp)),
            )
            CellFigure(world, cell, turn, Modifier.padding(start = 14.dp, top = 8.dp, end = 8.dp))
        }
        Row(Modifier.padding(start = 14.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            StrikeFigure(world, Modifier.weight(1f).tap("Apri Navier", shrink = 0.98f, onClick = onOpen).padding(vertical = 14.dp))
            Mic(hearing, 54.dp, onMic)
        }
        Box(Modifier.fillMaxWidth().tap(if (small) "Mostra la mappa" else "Riduci", onClick = onResize).height(34.dp), contentAlignment = Alignment.Center) {
            Icon(R.drawable.ic_down, Modifier.rotate(if (small) 0f else 180f), size = 20.dp, color = Ink.Muted)
        }
    }
}

@Composable
fun ProposalCard(proposal: Proposal, now: () -> Long, onAccept: () -> Unit, onRefuse: () -> Unit, modifier: Modifier = Modifier) = Column(modifier.padding(16.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        val color = if (proposal.danger) Ink.Severe else Ink.AccentSoft
        Icon(if (proposal.danger) R.drawable.ic_warning else R.drawable.ic_route, size = 24.dp, color = color)
        Txt(proposal.title, Modifier.padding(start = 12.dp), style = Type.Title, lines = 2)
    }
    Txt(proposal.detail, Modifier.padding(top = 6.dp, bottom = 14.dp), color = Ink.Muted, lines = 2)
    if (proposal.auto) Cancel(proposal.deadline, now, onRefuse)
    else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Action("Cambia", Modifier.weight(1f).height(56.dp), onClick = onAccept)
        Action("Ignora", Modifier.weight(1f).height(56.dp), tone = Tone.QUIET, onClick = onRefuse)
    }
}

@Composable
private fun Cancel(deadline: Long?, now: () -> Long, onRefuse: () -> Unit) {
    val left = remember { Animatable(1f) }
    LaunchedEffect(deadline) {
        if (deadline == null) return@LaunchedEffect
        val ms = (deadline - now()).coerceAtLeast(0)
        left.snapTo(ms.toFloat() / Config.STEER_CANCEL_MS)
        left.animateTo(0f, tween(ms.toInt(), easing = LinearEasing))
    }
    Box(
        Modifier.fillMaxWidth().tap("Annulla", shrink = 0.97f, onClick = onRefuse).height(60.dp).clip(RoundedCornerShape(19.dp))
            .drawBehind {
                drawRect(Color(0xFFB9C4E4))
                drawRect(Color.White, size = Size(size.width * left.value, size.height))
            },
        contentAlignment = Alignment.Center,
    ) {
        val seconds = ceil(left.value * Config.STEER_CANCEL_MS / 1000).toInt()
        Txt(if (deadline == null) "Annulla" else "Annulla, $seconds s", style = Type.Title, color = Ink.Navy, lines = 1, align = TextAlign.Center)
    }
}
