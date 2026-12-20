package com.navier.app.ui.kit

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlin.math.min

@Stable
class Backdrop(val layer: GraphicsLayer) {
    private val ticks = mutableIntStateOf(0)
    var origin = Offset.Zero

    fun tick() {
        ticks.intValue++
    }

    fun observe() = ticks.intValue
}

@Composable
fun rememberBackdrop(): Backdrop {
    val layer = rememberGraphicsLayer()
    return remember(layer) { Backdrop(layer) }
}

fun Modifier.backdropSource(backdrop: Backdrop) = drawWithContent {
    backdrop.layer.record { this@drawWithContent.drawContent() }
    drawLayer(backdrop.layer)
}

val LocalBackdrop = compositionLocalOf<Backdrop?> { null }
val LocalLiquid = compositionLocalOf { true }

enum class Glass(
    val blur: Dp,
    val scale: Float,
    val lens: Dp,
    val bend: Dp,
    val tint: Color,
    val solid: Color,
    val saturation: Float,
) {
    CLEAR(5.dp, 0.5f, 15.dp, 20.dp, Color(0x6B0E1730), Color(0xFF151E36), 1.35f),
    FROSTED(26.dp, 0.25f, 20.dp, 16.dp, Color(0xB80B1223), Color(0xFF0E1629), 1.5f),
    ALERT(20.dp, 0.25f, 18.dp, 16.dp, Color(0xB05A1520), Color(0xFF561722), 1.3f),
    WATCH(20.dp, 0.25f, 18.dp, 16.dp, Color(0xB0463312), Color(0xFF453313), 1.3f),
}

fun Modifier.glass(kind: Glass = Glass.FROSTED, corner: Dp = 30.dp, lift: Dp = 14.dp): Modifier = composed {
    val backdrop = LocalBackdrop.current
    val liquid = LocalLiquid.current && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val shape = RoundedCornerShape(corner)
    this
        .shadow(lift, shape, clip = false, ambientColor = Color(0x99000000), spotColor = Color(0xB3000000))
        .then(GlassElement(backdrop.takeIf { liquid }, kind, corner))
        .clip(shape)
        .pointerInput(Unit) {}
}

private data class GlassElement(val backdrop: Backdrop?, val kind: Glass, val corner: Dp) : ModifierNodeElement<GlassNode>() {
    override fun create() = GlassNode(backdrop, kind, corner)

    override fun update(node: GlassNode) {
        node.backdrop = backdrop
        node.kind = kind
        node.corner = corner
        node.invalidateDraw()
    }
}

private class GlassNode(var backdrop: Backdrop?, var kind: Glass, var corner: Dp) :
    Modifier.Node(), DrawModifierNode, GlobalPositionAwareModifierNode {
    private var soft: GraphicsLayer? = null
    private var optic: GraphicsLayer? = null
    private var lens: Lens? = null
    private var position = Offset.Zero
    private var signature: Any? = null

    override fun onAttach() {
        val context = requireGraphicsContext()
        soft = context.createGraphicsLayer()
        optic = context.createGraphicsLayer()
    }

    override fun onDetach() {
        val context = requireGraphicsContext()
        soft?.let(context::releaseGraphicsLayer)
        optic?.let(context::releaseGraphicsLayer)
        soft = null
        optic = null
        lens = null
        signature = null
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        val next = coordinates.positionInRoot()
        if (next != position) {
            position = next
            invalidateDraw()
        }
    }

    override fun ContentDrawScope.draw() {
        val source = backdrop
        val radius = min(corner.toPx(), size.minDimension / 2)
        if (source == null || size.minDimension < 1f || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            drawRoundRect(kind.solid, cornerRadius = CornerRadius(radius))
            drawRim(radius)
        } else {
            source.observe()
            drawGlass(source, radius)
        }
        drawContent()
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun ContentDrawScope.drawGlass(source: Backdrop, radius: Float) {
        val soft = soft ?: return
        val optic = optic ?: return
        val factor = kind.scale
        val pad = kind.blur.toPx()
        val small = IntSize(ceil((size.width + 2 * pad) * factor).toInt(), ceil((size.height + 2 * pad) * factor).toInt())
        val full = IntSize(ceil(size.width).toInt(), ceil(size.height).toInt())
        val shift = position - source.origin

        val next = listOf(full, radius, kind)
        if (next != signature) {
            signature = next
            val sigma = (pad * factor).coerceAtLeast(0.5f)
            soft.renderEffect = RenderEffect.createBlurEffect(sigma, sigma, Shader.TileMode.CLAMP).asComposeRenderEffect()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val shader = lens ?: Lens().also { lens = it }
                optic.renderEffect = shader.effect(size, radius, kind.lens.toPx(), kind.bend.toPx(), kind, density).asComposeRenderEffect()
            }
        }

        soft.record(size = small) {
            drawRect(Ink.Night)
            scale(factor, factor, Offset.Zero) {
                translate(pad - shift.x, pad - shift.y) { drawLayer(source.layer) }
            }
        }
        optic.record(size = full) {
            translate(-pad, -pad) {
                scale(1 / factor, 1 / factor, Offset.Zero) { drawLayer(soft) }
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            drawLayer(optic)
        } else {
            optic.clip = true
            optic.setRoundRectOutline(cornerRadius = radius)
            drawLayer(optic)
            drawRoundRect(kind.tint.copy(alpha = kind.tint.alpha.coerceAtLeast(0.6f)), cornerRadius = CornerRadius(radius))
            drawRim(radius)
        }
    }

}

private fun DrawScope.drawRim(radius: Float) {
    val width = 1.dp.toPx()
    drawRoundRect(
        brush = Brush.linearGradient(
            0f to Color(0x4DFFFFFF), 0.35f to Color(0x14FFFFFF), 0.7f to Color(0x0FFFFFFF), 1f to Color(0x33FFFFFF),
            start = Offset.Zero, end = Offset(size.width, size.height),
        ),
        topLeft = Offset(width / 2, width / 2),
        size = Size(size.width - width, size.height - width),
        cornerRadius = CornerRadius(radius - width / 2),
        style = Stroke(width),
    )
}

fun Modifier.rim(corner: Dp) = drawWithContent {
    drawContent()
    drawRim(corner.toPx())
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private class Lens {
    private val shader = RuntimeShader(SOURCE)

    fun effect(size: Size, radius: Float, depth: Float, bend: Float, kind: Glass, density: Float): RenderEffect {
        val reach = min(depth, size.minDimension / 2)
        shader.setFloatUniform("size", size.width, size.height)
        shader.setFloatUniform("radius", radius)
        shader.setFloatUniform("depth", reach)
        shader.setFloatUniform("bend", min(bend, size.minDimension / 2.5f))
        shader.setFloatUniform("tint", kind.tint.red, kind.tint.green, kind.tint.blue, kind.tint.alpha)
        shader.setFloatUniform("saturation", kind.saturation)
        shader.setFloatUniform("density", density)
        return RenderEffect.createRuntimeShaderEffect(shader, "content")
    }

    private companion object {
        const val SOURCE = """
            uniform shader content;
            uniform float2 size;
            uniform float radius;
            uniform float depth;
            uniform float bend;
            uniform float4 tint;
            uniform float saturation;
            uniform float density;

            float shape(float2 p) {
                float2 q = abs(p - size * 0.5) - size * 0.5 + radius;
                return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - radius;
            }

            float noise(float2 p) {
                return fract(sin(dot(p, float2(12.9898, 78.233))) * 43758.5453) - 0.5;
            }

            half4 main(float2 p) {
                float d = shape(p);
                if (d > 1.0) return half4(0.0);
                float e = 1.0;
                float2 slope = float2(
                    shape(p + float2(e, 0.0)) - shape(p - float2(e, 0.0)),
                    shape(p + float2(0.0, e)) - shape(p - float2(0.0, e)));
                float2 normal = slope / max(length(slope), 0.0001);
                float inside = max(-d, 0.0);
                float edge = clamp(1.0 - inside / depth, 0.0, 1.0);
                float curve = 1.0 - sqrt(max(1.0 - edge * edge, 0.0));
                float2 push = normal * curve * bend;
                float2 low = float2(0.5);
                float2 high = size - 0.5;
                float3 color = float3(
                    content.eval(clamp(p - push * 1.10, low, high)).r,
                    content.eval(clamp(p - push, low, high)).g,
                    content.eval(clamp(p - push * 0.90, low, high)).b);
                float grey = dot(color, float3(0.2126, 0.7152, 0.0722));
                color = mix(float3(grey), color, saturation);
                color = mix(color, tint.rgb, tint.a);
                float2 light = normalize(float2(-0.55, -0.83));
                float facing = dot(normal, light);
                float line = smoothstep(1.6 * density, 0.3 * density, inside);
                float glow = pow(edge, 3.0);
                color += line * (0.10 + 0.42 * pow(max(facing, 0.0), 1.5) + 0.20 * pow(max(-facing, 0.0), 2.0));
                color += glow * (0.05 + 0.06 * max(facing, 0.0));
                color += (1.0 - p.y / size.y) * 0.018;
                color += noise(p) * 0.010;
                float alpha = clamp(0.5 - d, 0.0, 1.0);
                return half4(half3(clamp(color, 0.0, 1.0) * alpha), alpha);
            }
        """
    }
}
