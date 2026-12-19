package com.navier.app

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.navier.app.ui.HomeScreen
import com.navier.app.ui.HomeState
import com.navier.app.ui.Requests
import com.navier.app.ui.map.MapStage
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val graph by lazy { (application as NavierApp).graph }
    private lateinit var stage: MapStage
    private lateinit var state: HomeState
    private var pending: (() -> Unit)? = null

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        graph.location.start()
        pending?.invoke()
        pending = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        window.isNavigationBarContrastEnforced = false
        stage = MapStage(this)
        stage.view.onCreate(null)
        state = HomeState(graph, stage)
        stage.events = state
        stage.open()
        setContent {
            HomeScreen(
                state,
                Requests(
                    locate = { withPermissions(LOCATION) { locate() } },
                    chase = { withPermissions(LOCATION + notifications()) { state.beginChase() } },
                    mic = {
                        withPermissions(listOf(Manifest.permission.RECORD_AUDIO)) {
                            if (granted(Manifest.permission.RECORD_AUDIO)) graph.listener.toggle()
                        }
                    },
                    start = {
                        graph.prefs.update { it.copy(onboarded = true) }
                        withPermissions(LOCATION + notifications()) { locate() }
                    },
                ),
            )
        }
        lifecycleScope.launch {
            graph.chasing.collect { chasing ->
                if (chasing) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }

    private fun locate() {
        graph.useGps()
        state.recenter()
    }

    private fun notifications() =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList()

    private fun granted(permission: String) =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun withPermissions(wanted: List<String>, action: () -> Unit) {
        val missing = wanted.filterNot(::granted)
        if (missing.isEmpty()) {
            action()
        } else {
            pending = action
            permissions.launch(missing.toTypedArray())
        }
    }

    override fun onStart() {
        super.onStart()
        stage.view.onStart()
        graph.onVisible()
    }

    override fun onResume() {
        super.onResume()
        stage.view.onResume()
    }

    override fun onPause() {
        stage.view.onPause()
        super.onPause()
    }

    override fun onStop() {
        graph.listener.cancel()
        stage.view.onStop()
        graph.onHidden()
        super.onStop()
    }

    override fun onDestroy() {
        stage.view.onDestroy()
        super.onDestroy()
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onLowMemory() {
        super.onLowMemory()
        stage.view.onLowMemory()
    }

    private companion object {
        val LOCATION = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    }
}
