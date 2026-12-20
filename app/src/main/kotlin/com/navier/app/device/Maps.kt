package com.navier.app.device

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.WindowManager
import com.navier.app.core.Config
import com.navier.app.core.Route
import com.navier.app.route.Planner
import kotlin.math.min

object Maps {
    fun installed(context: Context) = context.packageManager.getLaunchIntentForPackage(Config.MAPS_PACKAGE) != null

    fun navigate(context: Context, route: Route, beside: Boolean = false): Boolean {
        val intent = if (installed(context)) {
            Intent(Intent.ACTION_VIEW, Uri.parse(Planner.navigation(route))).setPackage(Config.MAPS_PACKAGE).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
        } else {
            Intent(Intent.ACTION_VIEW, Uri.parse(Planner.mapsLink(route)))
        }
        return launch(context, intent, beside)
    }

    fun resume(context: Context, beside: Boolean): Boolean =
        context.packageManager.getLaunchIntentForPackage(Config.MAPS_PACKAGE)?.let { launch(context, it, beside) } == true

    private fun launch(context: Context, intent: Intent, beside: Boolean): Boolean {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (beside && context is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)
        return runCatching { context.startActivity(intent) }.isSuccess
    }

    fun canOverlay(context: Context) = Settings.canDrawOverlays(context)

    fun overlaySettings(context: Context) =
        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))

    fun appInfo(context: Context) =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))

    fun large(context: Context): Boolean {
        val density = context.resources.displayMetrics.density
        val manager = context.getSystemService(WindowManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = manager.maximumWindowMetrics.bounds
            return min(bounds.width(), bounds.height()) / density >= LARGE_DP
        }
        return context.applicationContext.resources.configuration.smallestScreenWidthDp >= LARGE_DP
    }

    private const val LARGE_DP = 600
}
