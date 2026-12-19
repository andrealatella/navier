package com.navier.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.navier.app.ui.kit.Glass
import com.navier.app.ui.kit.Ink
import com.navier.app.ui.kit.glass
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private val SETTLE = spring<Float>(0.86f, 420f)

@Composable
fun Sheet(
    panel: Panel?,
    room: Dp,
    rest: Float,
    onClose: () -> Unit,
    onSettled: (Dp) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (Panel) -> Unit,
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val close by rememberUpdatedState(onClose)
    val settled by rememberUpdatedState(onSettled)
    val full = with(density) { room.toPx() }
    val half = full * rest
    var height by remember { mutableFloatStateOf(half) }
    val motion = remember { arrayOfNulls<Job>(1) }
    val shown = remember { Animatable(0f) }
    var current by remember { mutableStateOf(panel) }

    suspend fun glide(goal: Float, velocity: Float = 0f) = animate(height, goal, velocity, SETTLE) { value, _ -> height = value }

    LaunchedEffect(panel, full, half) {
        if (panel != null) {
            val fresh = current == null || shown.value == 0f
            current = panel
            if (fresh) height = half
            launch { shown.animateTo(1f, spring(0.82f, 380f)) }
            if (height < half || height > full) glide(half)
            settled(with(density) { half.toDp() })
        } else {
            settled(0.dp)
            shown.animateTo(0f, spring(1f, 520f))
            current = null
        }
    }

    val keyboard = WindowInsets.ime
    val typing by remember(keyboard, density) { derivedStateOf { keyboard.getBottom(density) > 0 } }
    LaunchedEffect(typing) { if (typing && panel != null) glide(full) }

    BackHandler(enabled = panel != null) { onClose() }

    fun drag(delta: Float): Float {
        motion[0]?.cancel()
        val before = height
        height = (before - delta).coerceIn(half * 0.25f, full)
        return before - height
    }

    fun settle(velocity: Float) {
        val ahead = height - velocity * 0.14f
        if (ahead < half * 0.68f) {
            close()
            return
        }
        val goal = if (abs(ahead - half) < abs(ahead - full)) half else full
        settled(with(density) { half.toDp() })
        motion[0] = scope.launch { glide(goal, -velocity) }
    }

    val nested = remember(full, half) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (available.y >= 0 || height >= full || source != NestedScrollSource.UserInput) return Offset.Zero
                return Offset(0f, drag(available.y))
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (available.y <= 0 || source != NestedScrollSource.UserInput) return Offset.Zero
                return Offset(0f, drag(available.y))
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                val resting = abs(height - half) < 1 || abs(height - full) < 1
                if (resting) return Velocity.Zero
                settle(available.y)
                return available
            }
        }
    }

    val visible = current ?: return
    Column(
        modifier
            .fillMaxWidth()
            .offset { IntOffset(0, ((1 - shown.value) * 70.dp.toPx()).roundToInt()) }
            .graphicsLayer { alpha = shown.value.coerceIn(0f, 1f) }
            .layout { measurable, constraints ->
                val tall = height.roundToInt()
                val placeable = measurable.measure(Constraints.fixed(constraints.maxWidth, tall))
                layout(placeable.width, tall) { placeable.place(0, 0) }
            }
            .glass(Glass.FROSTED, corner = 32.dp, lift = 18.dp)
            .nestedScroll(nested),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(26.dp)
                .draggable(
                    rememberDraggableState { drag(it) }, Orientation.Vertical,
                    onDragStopped = { settle(it) },
                ),
            contentAlignment = Alignment.Center,
        ) { Box(Modifier.padding(top = 4.dp).size(38.dp, 4.dp).background(Ink.FillStrong, CircleShape)) }
        Box(Modifier.weight(1f)) { content(visible) }
    }
}
