package com.navier.app.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.navier.app.R
import com.navier.app.engine.RadarSource
import com.navier.app.engine.RadarTimeline
import com.navier.app.source.MeteoField
import com.navier.app.source.MeteoGrid
import com.navier.app.ui.kit.Glass
import com.navier.app.ui.kit.Icon
import com.navier.app.ui.kit.Ink
import com.navier.app.ui.kit.Slider
import com.navier.app.ui.kit.Txt
import com.navier.app.ui.kit.Type
import com.navier.app.ui.kit.glass
import com.navier.app.ui.kit.tap
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.delay

@Composable
fun Timeline(state: HomeState, radar: RadarTimeline, now: Long, modifier: Modifier = Modifier) {
    val times = radar.times
    val last = times.lastIndex
    val index = (state.frame ?: last).coerceIn(-1, last)

    LaunchedEffect(state.playing, last) {
        if (!state.playing || last < 1) return@LaunchedEffect
        while (true) {
            val at = state.frame ?: last
            if (at >= last) {
                delay(700)
                state.frame = 0
            } else {
                state.frame = at + 1
            }
            delay(230)
        }
    }

    Row(
        modifier.fillMaxWidth().height(60.dp).glass(Glass.CLEAR, corner = 30.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.padding(start = 6.dp).tap(if (state.playing) "Pausa" else "Anima il radar", enabled = last > 0) {
                state.playing = !state.playing
                if (!state.playing) state.frame = null
            }.size(48.dp),
            contentAlignment = Alignment.Center,
        ) {
            Icon(if (state.playing) R.drawable.ic_pause else R.drawable.ic_play, size = 18.dp, color = if (last > 0) Ink.Text else Ink.Faint)
        }
        if (last < 0) {
            Txt("Radar in arrivo", Modifier.weight(1f).padding(end = 20.dp), style = Type.Small, color = Ink.Muted)
        } else {
            Bars(state, radar, index, Modifier.weight(1f).fillMaxHeight())
            Column(Modifier.width(82.dp).padding(end = 18.dp), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.Center) {
                Txt(Format.clock(times[index]), style = Type.Label.copy(fontFeatureSettings = "tnum"), align = TextAlign.End)
                val note = if (index == last) Format.ago(times[last], now) else "${(times[index] - times[last]) / 60_000} min"
                Txt(note, style = Type.Tiny, color = Ink.Muted, align = TextAlign.End, lines = 1)
            }
        }
    }
}

@Composable
fun FieldBar(state: HomeState, meteo: MeteoGrid?, modifier: Modifier = Modifier) {
    val field = state.field ?: return
    Row(
        modifier.fillMaxWidth().height(60.dp).glass(Glass.CLEAR, corner = 30.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.padding(start = 6.dp).tap("Torna al radar") { state.field = null }.size(48.dp),
            contentAlignment = Alignment.Center,
        ) { Icon(R.drawable.ic_close, size = 18.dp) }
        if (meteo == null) {
            Txt("Modello in arrivo", Modifier.weight(1f).padding(end = 20.dp), style = Type.Small, color = Ink.Muted)
        } else {
            val first = meteo.hourIndex(System.currentTimeMillis())
            val hour = state.hour.coerceIn(first, meteo.times.lastIndex)
            Slider(hour.toFloat(), "Ora della previsione", Modifier.weight(1f), first.toFloat()..meteo.times.lastIndex.toFloat()) {
                state.hour = it.roundToInt()
            }
            Column(Modifier.width(96.dp).padding(end = 18.dp), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.Center) {
                Txt(Format.weekClock(meteo.times[hour]), style = Type.Label.copy(fontFeatureSettings = "tnum"), align = TextAlign.End, lines = 1)
                Txt(if (field == MeteoField.CAPE) "Energia" else "Shear", style = Type.Tiny, color = Ink.Muted, align = TextAlign.End, lines = 1)
            }
        }
    }
}

@Composable
private fun Bars(state: HomeState, radar: RadarTimeline, index: Int, modifier: Modifier) {
    val count = radar.times.size
    val haptic = LocalHapticFeedback.current
    val marker by animateFloatAsState(index.toFloat(), spring(0.8f, 700f), label = "marker")
    val total by rememberUpdatedState(count)
    val current by rememberUpdatedState(index)
    val weights = if (radar.source == RadarSource.DPC) {
        val peak = max(400f, radar.images.maxOf { it.strongPixels }.toFloat())
        radar.images.map { sqrt(it.strongPixels / peak) }
    } else {
        List(count) { 0.25f }
    }
    Spacer(
        modifier
            .semantics { contentDescription = "Cronologia radar" }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    fun scrub(x: Float) {
                        val next = (x / size.width * total).toInt().coerceIn(0, total - 1)
                        state.playing = false
                        if (next != current) haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        state.frame = next.takeIf { it < total - 1 }
                    }
                    scrub(down.position.x)
                    down.consume()
                    horizontalDrag(down.id) {
                        scrub(it.position.x)
                        it.consume()
                    }
                }
            }
            .drawBehind {
                val slot = size.width / count
                val middle = size.height / 2
                val thin = 2.2.dp.toPx()
                weights.forEachIndexed { i, weight ->
                    val x = slot * (i + 0.5f)
                    val tall = 7.dp.toPx() + weight * 20.dp.toPx()
                    val color = Color.White.copy(alpha = if (i <= index) 0.80f else 0.28f)
                    drawRoundRect(color, Offset(x - thin / 2, middle - tall / 2), Size(thin, tall), CornerRadius(thin))
                    if (i < count - 1) for (k in 1..2) {
                        val minor = x + slot * k / 3
                        val h = 4.dp.toPx()
                        drawRoundRect(
                            Color.White.copy(alpha = 0.16f),
                            Offset(minor - 0.6.dp.toPx(), middle - h / 2), Size(1.2.dp.toPx(), h), CornerRadius(2f),
                        )
                    }
                }
                val x = slot * (marker + 0.5f)
                val wide = 3.4.dp.toPx()
                val tall = 36.dp.toPx()
                drawRoundRect(
                    Ink.AccentSoft.copy(alpha = 0.22f),
                    Offset(x - 8.dp.toPx(), middle - tall / 2), Size(16.dp.toPx(), tall), CornerRadius(8.dp.toPx()),
                )
                drawRoundRect(Color.White, Offset(x - wide / 2, middle - tall / 2), Size(wide, tall), CornerRadius(wide))
            },
    )
}
