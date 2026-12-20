package com.navier.app.ui.kit

import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

fun Modifier.tap(
    label: String? = null,
    enabled: Boolean = true,
    role: Role = Role.Button,
    shrink: Float = 0.95f,
    onClick: () -> Unit,
): Modifier = composed {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val haptic = LocalHapticFeedback.current
    val scale by animateFloatAsState(
        if (pressed) shrink else 1f,
        spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMediumLow),
        label = "press",
    )
    graphicsLayer {
        scaleX = scale
        scaleY = scale
    }.clickable(source, indication = null, enabled = enabled, role = role, onClickLabel = label) {
        haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
        onClick()
    }
}

@Composable
fun Icon(@DrawableRes id: Int, modifier: Modifier = Modifier, size: Dp = 22.dp, color: Color = Ink.Text, label: String? = null) = Image(
    painter = painterResource(id),
    contentDescription = label,
    modifier = modifier.size(size),
    colorFilter = ColorFilter.tint(color),
)

@Composable
fun RoundGlass(
    @DrawableRes icon: Int,
    label: String,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    size: Dp = 50.dp,
    onClick: () -> Unit,
) = Box(
    modifier
        .tap(label, onClick = onClick)
        .size(size)
        .glass(Glass.CLEAR, corner = size / 2, lift = 10.dp),
    contentAlignment = Alignment.Center,
) {
    if (active) Box(Modifier.size(size - 10.dp).background(Color.White, CircleShape))
    Icon(icon, color = if (active) Ink.Navy else Ink.Text, label = label)
}

enum class Tone { PRIMARY, ACCENT, QUIET, DANGER }

@Composable
fun Action(
    text: String,
    modifier: Modifier = Modifier,
    @DrawableRes icon: Int? = null,
    tone: Tone = Tone.PRIMARY,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val back = when (tone) {
        Tone.PRIMARY -> Color.White
        Tone.ACCENT -> Ink.Accent
        Tone.QUIET -> Ink.Fill
        Tone.DANGER -> Ink.Severe.copy(alpha = 0.22f)
    }
    val front = when (tone) {
        Tone.PRIMARY -> Ink.Navy
        Tone.DANGER -> Color(0xFFFFC9CB)
        else -> Ink.Text
    }
    Row(
        modifier
            .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
            .tap(text, enabled = enabled, shrink = 0.97f, onClick = onClick)
            .heightIn(min = 50.dp)
            .background(back, RoundedCornerShape(17.dp))
            .padding(horizontal = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(9.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, size = 19.dp, color = front)
        Txt(text, style = Type.Label, color = front, lines = 1)
    }
}

@Composable
fun SmallIcon(@DrawableRes icon: Int, label: String, modifier: Modifier = Modifier, color: Color = Ink.Text, onClick: () -> Unit) = Box(
    modifier
        .tap(label, onClick = onClick)
        .size(48.dp)
        .padding(4.dp)
        .background(Ink.Fill, CircleShape),
    contentAlignment = Alignment.Center,
) { Icon(icon, size = 19.dp, color = color, label = label) }

@Composable
fun <T> Segmented(options: List<Pair<T, String>>, selected: T, modifier: Modifier = Modifier, onSelect: (T) -> Unit) {
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(46.dp)
            .background(Ink.Fill, RoundedCornerShape(16.dp))
            .padding(4.dp),
    ) {
        val each = maxWidth / options.size
        val index = options.indexOfFirst { it.first == selected }
        val shift by animateDpAsState(each * index.coerceAtLeast(0), spring(0.78f, 420f), label = "segment")
        if (index >= 0) Box(Modifier.offset { androidx.compose.ui.unit.IntOffset(shift.roundToPx(), 0) }.width(each).fillMaxHeight().background(Ink.Accent, RoundedCornerShape(12.dp)))
        Row(Modifier.fillMaxWidth()) {
            for ((value, label) in options) {
                val color by animateColorAsState(if (value == selected) Ink.Text else Ink.Muted, label = "segmentText")
                Box(
                    Modifier.width(each).fillMaxHeight().tap(label, role = Role.Tab) { onSelect(value) },
                    contentAlignment = Alignment.Center,
                ) { Txt(label, style = Type.Label, color = color, lines = 1) }
            }
        }
    }
}

@Composable
fun Switch(checked: Boolean) {
    val shift by animateDpAsState(if (checked) 20.dp else 0.dp, spring(0.7f, 500f), label = "switch")
    val back by animateColorAsState(if (checked) Color(0xFF4568C4) else Ink.FillStrong, label = "switchBack")
    Box(Modifier.width(50.dp).height(30.dp).background(back, CircleShape).padding(3.dp)) {
        Box(Modifier.offset { androidx.compose.ui.unit.IntOffset(shift.roundToPx(), 0) }.size(24.dp).background(Color.White, CircleShape))
    }
}

@Composable
fun ToggleRow(title: String, checked: Boolean, modifier: Modifier = Modifier, detail: String? = null, onChange: (Boolean) -> Unit) = Row(
    modifier
        .fillMaxWidth()
        .toggleable(checked, remember { MutableInteractionSource() }, null, role = Role.Switch, onValueChange = onChange)
        .heightIn(min = 56.dp)
        .padding(vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f).padding(end = 14.dp)) {
        Txt(title)
        if (detail != null) Txt(detail, style = Type.Small, color = Ink.Faint)
    }
    Switch(checked)
}

@Composable
fun Slider(
    value: Float,
    label: String,
    modifier: Modifier = Modifier,
    range: ClosedFloatingPointRange<Float> = 0f..1f,
    ticks: Int = 0,
    onChange: (Float) -> Unit,
) {
    val change by rememberUpdatedState(onChange)
    val span = range.endInclusive - range.start
    val fraction = if (span <= 0f) 0f else ((value - range.start) / span).coerceIn(0f, 1f)
    Box(
        modifier
            .fillMaxWidth()
            .height(44.dp)
            .semantics {
                contentDescription = label
                progressBarRangeInfo = ProgressBarRangeInfo(value, range)
                setProgress {
                    change(it.coerceIn(range))
                    true
                }
            }
            .pointerInput(range) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    fun emit(x: Float) = change(range.start + (x / size.width).coerceIn(0f, 1f) * span)
                    emit(down.position.x)
                    down.consume()
                    horizontalDrag(down.id) {
                        emit(it.position.x)
                        it.consume()
                    }
                }
            }
            .drawBehind {
                val middle = size.height / 2
                val knob = 11.dp.toPx()
                val from = knob
                val to = size.width - knob
                val at = from + (to - from) * fraction
                val line = 4.dp.toPx()
                drawLine(Ink.FillStrong, Offset(from, middle), Offset(to, middle), line, StrokeCap.Round)
                drawLine(Ink.AccentSoft, Offset(from, middle), Offset(at, middle), line, StrokeCap.Round)
                if (ticks > 1) for (i in 0 until ticks) {
                    val x = from + (to - from) * i / (ticks - 1)
                    drawLine(Ink.Line, Offset(x, middle + 9.dp.toPx()), Offset(x, middle + 14.dp.toPx()), 1.dp.toPx())
                }
                drawCircle(Color.White, knob, Offset(at, middle))
            },
    )
}

@Composable
fun Field(
    value: String,
    hint: String,
    modifier: Modifier = Modifier,
    options: KeyboardOptions = KeyboardOptions.Default,
    actions: KeyboardActions = KeyboardActions.Default,
    transform: VisualTransformation = VisualTransformation.None,
    style: TextStyle = Type.Body,
    singleLine: Boolean = true,
    trailing: @Composable RowScope.() -> Unit = {},
    onChange: (String) -> Unit,
) = Row(
    modifier
        .fillMaxWidth()
        .heightIn(min = 52.dp)
        .background(Ink.Fill, RoundedCornerShape(18.dp))
        .padding(start = 17.dp, end = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Box(Modifier.weight(1f).padding(vertical = 10.dp)) {
        if (value.isEmpty()) Txt(hint, style = style, color = Ink.Faint, lines = 1)
        BasicTextField(
            value = value,
            onValueChange = onChange,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = hint },
            textStyle = style,
            cursorBrush = SolidColor(Ink.AccentSoft),
            singleLine = singleLine,
            maxLines = if (singleLine) 1 else 4,
            keyboardOptions = options,
            keyboardActions = actions,
            visualTransformation = transform,
        )
    }
    trailing()
}

@Composable
fun Tile(modifier: Modifier = Modifier, corner: Dp = 22.dp, padding: Dp = 16.dp, color: Color = Ink.Fill, content: @Composable ColumnScope.() -> Unit) =
    Column(modifier.clip(RoundedCornerShape(corner)).background(color).padding(padding), content = content)

@Composable
fun Stat(label: String, value: String, unit: String, modifier: Modifier = Modifier, color: Color = Ink.Text) = Column(modifier) {
    Txt(measure(value, unit, unitSize = androidx.compose.ui.unit.TextUnit(13f, androidx.compose.ui.unit.TextUnitType.Sp)), style = Type.Number, color = color, lines = 1)
    Txt(label, style = Type.Tiny, color = Ink.Faint, lines = 1)
}

@Composable
fun Dot(color: Color, modifier: Modifier = Modifier, size: Dp = 8.dp) = Spacer(modifier.size(size).background(color, CircleShape))

@Composable
fun Spinner(modifier: Modifier = Modifier) {
    val turn by rememberInfiniteTransition(label = "spinner").animateFloat(0f, 360f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "turn")
    Spacer(
        modifier.size(18.dp).semantics { progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate }.drawBehind {
            val line = 2.4.dp.toPx()
            val corner = Offset(line / 2, line / 2)
            val ring = Size(size.width - line, size.height - line)
            drawArc(Ink.FillStrong, 0f, 360f, false, corner, ring, style = Stroke(line))
            drawArc(Ink.AccentSoft, turn - 90f, 100f, false, corner, ring, style = Stroke(line, cap = StrokeCap.Round))
        },
    )
}

@Composable
fun Computing(modifier: Modifier = Modifier, detail: Boolean = true) = Row(modifier, verticalAlignment = Alignment.CenterVertically) {
    Spinner()
    Column(Modifier.padding(start = 12.dp)) {
        Txt("Calcolo la strada", style = Type.Label, lines = 1)
        if (detail) Txt("Ci vuole qualche secondo", style = Type.Small, color = Ink.Muted, lines = 1)
    }
}

@Composable
fun Section(title: String, modifier: Modifier = Modifier) = Txt(title, modifier.padding(top = 26.dp, bottom = 8.dp), style = Type.Title)

@Composable
fun Spark(values: List<Int>, color: Color, modifier: Modifier = Modifier) = Spacer(
    modifier.drawBehind {
        if (values.size < 2) return@drawBehind
        val low = values.min().toFloat()
        val span = (values.max() - low).coerceAtLeast(12f)
        val step = size.width / (values.size - 1)
        val path = Path()
        values.forEachIndexed { i, v ->
            val x = i * step
            val y = size.height - (v - low) / span * size.height
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, color, style = Stroke(1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        val lastY = size.height - (values.last() - low) / span * size.height
        drawCircle(color, 2.6.dp.toPx(), Offset(size.width, lastY))
    },
)

@Composable
fun Meter(fraction: Float, color: Color, modifier: Modifier = Modifier) = Spacer(
    modifier.fillMaxWidth().height(22.dp).drawBehind {
        val step = 5.dp.toPx()
        val width = 1.6.dp.toPx()
        val count = (size.width / step).toInt()
        val lit = (count * fraction.coerceIn(0f, 1f)).toInt()
        for (i in 0..count) {
            val tall = if (i == lit) size.height else size.height * 0.62f
            drawRoundRect(
                color = if (i <= lit) color else Ink.FillStrong,
                topLeft = Offset(i * step, (size.height - tall) / 2),
                size = Size(width, tall),
                cornerRadius = CornerRadius(width),
            )
        }
    },
)
