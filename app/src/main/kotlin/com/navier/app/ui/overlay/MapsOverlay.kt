package com.navier.app.ui.overlay

import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Point
import android.graphics.PointF
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.Window
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.ComponentDialog
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.navier.app.Graph
import com.navier.app.MainActivity
import com.navier.app.R
import com.navier.app.ui.kit.rim
import java.util.function.Consumer
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class MapsOverlay(private val app: Application, private val graph: Graph) {
    private var dialog: ComponentDialog? = null
    private var frame: DragFrame? = null
    private var blurWatch: Consumer<Boolean>? = null
    private val shownState = MutableStateFlow(false)

    val shown: StateFlow<Boolean> = shownState

    fun show() {
        if (dialog != null) return
        val display = app.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        val screen = app.createDisplayContext(display)
        val context = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) screen.createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null) else screen
        val next = ComponentDialog(context, R.style.Theme_Navier_Overlay)
        val window = next.window ?: return
        val prefs = graph.prefs.state.value
        val root = DragFrame(context, window, PointF(prefs.overlayX, prefs.overlayY), PointF(prefs.overlayWideX, prefs.overlayWideY)) { wide, x, y ->
            graph.prefs.update { if (wide) it.copy(overlayWideX = x, overlayWideY = y) else it.copy(overlayX = x, overlayY = y) }
        }
        root.addView(ComposeView(context).apply { setContent { Body() } })
        window.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        window.setGravity(Gravity.TOP or Gravity.LEFT)
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)
        next.setCancelable(false)
        next.setContentView(root)
        window.setLayout(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT)
        watchBlur(context, window)
        if (runCatching { next.show() }.isFailure) {
            stopBlur(context)
            return
        }
        dialog = next
        frame = root
        shownState.value = true
    }

    fun hide() {
        val open = dialog ?: return
        stopBlur(open.context)
        dialog = null
        frame = null
        shownState.value = false
        runCatching { open.dismiss() }
    }

    private fun watchBlur(context: Context, window: Window) {
        val glass = graph.prefs.state.value.liquidGlass
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !glass) {
            paint(window, context, blurred = false)
            return
        }
        val manager = context.getSystemService(WindowManager::class.java)
        val watch = Consumer<Boolean> { enabled ->
            window.setBackgroundBlurRadius(if (enabled) (BLUR_DP * context.resources.displayMetrics.density).roundToInt() else 0)
            paint(window, context, enabled)
        }
        paint(window, context, manager.isCrossWindowBlurEnabled)
        manager.addCrossWindowBlurEnabledListener(watch)
        blurWatch = watch
    }

    private fun stopBlur(context: Context) {
        val watch = blurWatch ?: return
        blurWatch = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) context.getSystemService(WindowManager::class.java).removeCrossWindowBlurEnabledListener(watch)
    }

    private fun paint(window: Window, context: Context, blurred: Boolean) = window.setBackgroundDrawable(
        GradientDrawable().apply {
            cornerRadius = CORNER_DP * context.resources.displayMetrics.density
            setColor(if (blurred) 0xC20B1223.toInt() else 0xF20E1629.toInt())
        },
    )

    private fun open() {
        app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    @Composable
    private fun Body() {
        val world by graph.engine.world.collectAsStateWithLifecycle()
        val radar by graph.engine.radar.collectAsStateWithLifecycle()
        val escort by graph.pilot.escort.collectAsStateWithLifecycle()
        val hearing by graph.listener.state.collectAsStateWithLifecycle()
        val prefs by graph.prefs.state.collectAsStateWithLifecycle()
        val proposal = escort?.proposal
        Box(Modifier.rim(CORNER_DP.dp)) {
            AnimatedContent(
                proposal, contentKey = { it == null }, label = "overlay",
                transitionSpec = { (fadeIn(tween(220)) togetherWith fadeOut(snap())).using(SizeTransform { _, _ -> snap() }) },
            ) { shown ->
                if (shown != null) ProposalCard(shown, graph.engine.clock::now, graph.pilot::accept, graph.pilot::refuse, Modifier.width(if (LocalConfiguration.current.screenWidthDp > LocalConfiguration.current.screenHeightDp) ProposalWideWidth else ProposalWidth))
                else Companion(world, radar, hearing, prefs.overlaySmall, ::open, graph::talk) { graph.prefs.update { it.copy(overlaySmall = !it.overlaySmall) } }
            }
        }
    }

    private companion object {
        const val CORNER_DP = 28
        const val BLUR_DP = 22
    }
}

@SuppressLint("ViewConstructor")
private class DragFrame(
    context: Context,
    private val window: Window,
    private val tall: PointF,
    private val wide: PointF,
    private val onPlaced: (Boolean, Float, Float) -> Unit,
) : FrameLayout(context) {
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val margin = (8 * resources.displayMetrics.density).roundToInt()
    private var downX = 0f
    private var downY = 0f
    private var fromX = 0
    private var fromY = 0

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        place()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        post(::place)
    }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        post(::place)
    }

    private fun area(): Point {
        val manager = context.getSystemService(WindowManager::class.java)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = manager.currentWindowMetrics
            val bars = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            Point(metrics.bounds.width() - bars.left - bars.right, metrics.bounds.height() - bars.top - bars.bottom)
        } else {
            Point(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
        }
    }

    private fun room(): Point {
        val area = area()
        return Point((area.x - width - 2 * margin).coerceAtLeast(1), (area.y - height - 2 * margin).coerceAtLeast(1))
    }

    private fun place() {
        if (!isAttachedToWindow) return
        val room = room()
        val spot = spot()
        move(margin + (spot.x * room.x).roundToInt(), margin + (spot.y * room.y).roundToInt())
    }

    private fun spot() = area().let { if (it.x > it.y) wide else tall }

    private fun move(x: Int, y: Int) {
        val place = window.attributes
        if (place.x == x && place.y == y) return
        place.x = x
        place.y = y
        window.attributes = place
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> grab(event)
            MotionEvent.ACTION_MOVE -> return abs(event.rawX - downX) > slop || abs(event.rawY - downY) > slop
        }
        return false
    }

    private fun grab(event: MotionEvent) {
        downX = event.rawX
        downY = event.rawY
        fromX = window.attributes.x
        fromY = window.attributes.y
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val room = room()
                val x = (fromX + event.rawX - downX).roundToInt().coerceIn(margin, margin + room.x)
                val y = (fromY + event.rawY - downY).roundToInt().coerceIn(margin, margin + room.y)
                spot().set((x - margin) / room.x.toFloat(), (y - margin) / room.y.toFloat())
                move(x, y)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> spot().let { onPlaced(it === wide, it.x, it.y) }
        }
        return true
    }
}
