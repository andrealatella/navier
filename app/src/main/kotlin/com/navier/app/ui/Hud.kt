package com.navier.app.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.navier.app.R
import com.navier.app.core.Cell
import com.navier.app.core.LonLat
import com.navier.app.core.RouteState
import com.navier.app.core.Strike
import com.navier.app.core.World
import com.navier.app.engine.Mode
import com.navier.app.geo.Geo
import com.navier.app.session.RecordingState
import com.navier.app.ui.kit.Computing
import com.navier.app.ui.kit.Dot
import com.navier.app.ui.kit.Glass
import com.navier.app.ui.kit.Icon
import com.navier.app.ui.kit.Ink
import com.navier.app.ui.kit.Txt
import com.navier.app.ui.kit.Type
import com.navier.app.ui.kit.glass
import com.navier.app.ui.kit.measure
import com.navier.app.ui.kit.tap
import com.navier.app.ui.overlay.CellFigure
import com.navier.app.ui.overlay.StrikeFigure
import com.navier.app.ui.overlay.focusCell
import com.navier.app.ui.overlay.rememberTurn
import com.navier.app.voice.Hearing
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

private const val TICKS = 72
private const val REACH_KM = 60.0

private fun bins(world: World, strikes: List<Strike>): FloatArray {
    val here = world.user?.point ?: return FloatArray(TICKS)
    val sums = FloatArray(TICKS)
    for (strike in strikes) {
        if (world.t - strike.t > 600_000) continue
        val at = LonLat(strike.lon, strike.lat)
        val distance = Geo.distanceKm(here, at)
        if (distance > REACH_KM) continue
        val slot = (Geo.bearing(here, at) / 360 * TICKS).roundToInt() % TICKS
        val weight = (1 - distance / REACH_KM).toFloat()
        for (k in -2..2) sums[(slot + k + TICKS) % TICKS] += weight * (3 - abs(k)) / 3f
    }
    return FloatArray(TICKS) { min(1f, sqrt(sums[it] / 6f)) }
}

@Composable
fun Dial(world: World, strikes: List<Strike>, destination: LonLat?, modifier: Modifier = Modifier) {
    val here = world.user?.point
    val levels = remember(strikes, here) { bins(world, strikes) }
    val smooth = rememberTurn(world.user?.headingDeg)
    val aim = if (here != null && destination != null) Geo.bearing(here, destination).toFloat() else null

    Box(
        modifier.aspectRatio(1f).drawBehind {
            val c = Offset(size.width / 2, size.height / 2)
            val outer = size.minDimension / 2 - 9.dp.toPx()
            for (i in 0 until TICKS) {
                val angle = (i * 360f / TICKS - smooth - 90f) * PI.toFloat() / 180f
                val level = levels[i]
                val major = i % 18 == 0
                val long = (if (major) 9.dp else 6.5.dp).toPx() + level * 11.dp.toPx()
                val direction = Offset(cos(angle), sin(angle))
                val color = if (level > 0.02f) lerp(Color(0xFFEFD9A0), Ink.Strong, level)
                else Color.White.copy(alpha = if (major) 0.62f else 0.26f)
                drawLine(color, c + direction * outer, c + direction * (outer - long), 2.dp.toPx(), StrokeCap.Round)
            }
            if (aim != null) {
                val angle = (aim - smooth - 90f) * PI.toFloat() / 180f
                val direction = Offset(cos(angle), sin(angle))
                val side = Offset(-direction.y, direction.x) * 6.dp.toPx()
                val tip = c + direction * (outer - 3.dp.toPx())
                val base = c + direction * (outer + 9.dp.toPx())
                val marker = Path().apply {
                    moveTo(tip.x, tip.y)
                    lineTo(base.x + side.x, base.y + side.y)
                    lineTo(base.x - side.x, base.y - side.y)
                    close()
                }
                drawPath(marker, Color.White)
            }
        },
        contentAlignment = Alignment.Center,
    ) {
        val nearest = world.nearestStrikeKm
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (nearest != null) {
                Txt(measure(Format.km(nearest), "km", unitSize = 13.sp), style = Type.Figure, color = if (nearest <= 8) Ink.Severe else Ink.Text)
                Txt("fulmine\npiù vicino", style = Type.Tiny, color = Ink.Muted, align = TextAlign.Center)
            } else {
                Icon(R.drawable.ic_bolt, color = Ink.Faint, size = 24.dp)
                Spacer(Modifier.height(5.dp))
                val note = when {
                    here == null -> "in attesa\ndel GPS"
                    world.lightningAgeS == null -> "fulmini non\ndisponibili"
                    else -> "nessun\nfulmine vicino"
                }
                Txt(note, style = Type.Tiny, color = Ink.Muted, align = TextAlign.Center)
            }
        }
    }
}

@Composable
fun Hud(
    state: HomeState,
    world: World,
    strikes: List<Strike>,
    route: RouteState,
    recording: RecordingState?,
    hearing: Hearing,
    onMic: () -> Unit,
    onDepart: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val escort by state.graph.pilot.escort.collectAsStateWithLifecycle()
    val mode by state.graph.engine.mode.collectAsStateWithLifecycle()
    val target = world.cell(world.targetId)
    val line = route.route
    val ready = line != null && !route.loading && mode == Mode.Live
    Column(modifier.glass(Glass.FROSTED, corner = 34.dp, lift = 18.dp).padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Dial(world, strikes, line?.destination ?: target?.center, Modifier.size(150.dp))
            Column(Modifier.weight(1f).padding(start = 16.dp, end = 4.dp)) {
                when {
                    target != null -> TargetSummary(world, target)
                    route.loading -> Txt("Destinazione", style = Type.Label)
                    line != null -> {
                        Txt("Destinazione", style = Type.Label)
                        Txt(measure(Format.km(line.distanceKm), "km", unitSize = 14.sp), style = Type.Figure)
                    }
                    else -> {
                        Txt("Nessun obiettivo", style = Type.Title)
                        Txt("Tocca una cella sulla mappa per seguirla.", Modifier.padding(top = 4.dp), style = Type.Small, color = Ink.Muted)
                    }
                }
                route.error?.let { Txt(it, Modifier.padding(top = 4.dp), style = Type.Small, color = Ink.Watch) }
                if (route.loading) Computing(Modifier.padding(top = 8.dp))
                else if (line != null) {
                    val risky = line.crossedCells.isNotEmpty()
                    Txt(
                        if (risky) Format.crossing(line) else "Arrivo in ${Format.minutes(line.durationMin)}",
                        Modifier.padding(top = 4.dp), style = Type.Small, color = if (risky) Ink.Strong else Ink.AccentSoft, lines = 2,
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            HudKey(R.drawable.ic_close, "Termina", onClick = state::endChase)
            HudKey(
                R.drawable.ic_record, if (recording == null) "Registra" else "In corso", enabled = mode == Mode.Live,
                tint = if (recording == null) Ink.Text else Ink.Severe, onClick = state.graph::toggleRecording,
            )
            Mic(hearing, 68.dp, onMic)
            HudKey(
                R.drawable.ic_navigate, if (escort == null) "Parti" else "Maps", enabled = escort != null || ready,
                lit = escort == null && ready, onClick = onDepart,
            )
            HudKey(R.drawable.ic_locate, "Centra", enabled = !state.following, onClick = state::recenter)
        }
    }
}

@Composable
fun SlimHud(state: HomeState, world: World, hearing: Hearing, onMic: () -> Unit, modifier: Modifier = Modifier) {
    val turn = rememberTurn(world.user?.headingDeg)
    val route by state.graph.routes.state.collectAsStateWithLifecycle()
    Row(modifier.glass(Glass.FROSTED, corner = 30.dp, lift = 14.dp).padding(start = 18.dp, top = 8.dp, bottom = 8.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            CellFigure(world, focusCell(world), turn)
            StrikeFigure(world, Modifier.padding(top = 2.dp))
            if (route.loading) Computing(Modifier.padding(top = 4.dp), detail = false)
        }
        Mic(hearing, 58.dp, onMic)
        Box(
            Modifier.padding(start = 8.dp).tap("Termina la caccia", onClick = state::endChase).size(50.dp).background(Ink.Fill, CircleShape),
            contentAlignment = Alignment.Center,
        ) { Icon(R.drawable.ic_close, size = 20.dp, label = "Termina la caccia") }
    }
}

@Composable
private fun TargetSummary(world: World, target: Cell) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Dot(Ink.severity(target.severity))
        Txt("Cella ${target.id}", Modifier.padding(start = 8.dp), style = Type.Label)
    }
    world.user?.let { user ->
        val unit = "km a ${Geo.compass(Geo.bearing(user.point, target.center))}"
        Txt(measure(Format.km(Geo.distanceKm(user.point, target.center)), unit, unitSize = 14.sp), style = Type.Figure, lines = 1)
    }
    Txt("${target.maxDbz.roundToInt()} dBZ, ${Format.trend(target.trend).lowercase()}", style = Type.Small, color = Ink.Muted)
    Txt(Format.motion(target), style = Type.Small, color = Ink.Muted, lines = 1)
}

@Composable
private fun HudKey(icon: Int, label: String, enabled: Boolean = true, tint: Color = Ink.Text, lit: Boolean = false, onClick: () -> Unit) = Column(
    Modifier.width(62.dp).tap(label, enabled = enabled, onClick = onClick),
    horizontalAlignment = Alignment.CenterHorizontally,
) {
    Box(Modifier.size(50.dp).background(if (lit) Ink.Accent else Ink.Fill, CircleShape), contentAlignment = Alignment.Center) {
        Icon(icon, size = 20.dp, color = if (enabled) tint else Ink.Faint)
    }
    Txt(label, Modifier.padding(top = 5.dp), style = Type.Tiny, color = if (enabled) Ink.Muted else Ink.Faint, lines = 1)
}

@Composable
fun Mic(hearing: Hearing, size: Dp, onClick: () -> Unit) {
    val level by animateFloatAsState(if (hearing.active) 0.25f + hearing.level * 0.75f else 0f, spring(0.7f, 300f), label = "mic")
    Box(
        Modifier
            .tap(if (hearing.active) "Termina ascolto" else "Parla con il co-pilota", onClick = onClick)
            .size(size)
            .drawBehind { if (level > 0.01f) drawCircle(Ink.AccentSoft.copy(alpha = 0.35f), this.size.minDimension / 2 * (1f + level * 0.32f)) }
            .background(if (hearing.active) Ink.AccentSoft else Color.White, CircleShape),
        contentAlignment = Alignment.Center,
    ) { Icon(R.drawable.ic_mic, size = size * 0.38f, color = Ink.Navy) }
}
