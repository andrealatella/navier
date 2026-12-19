package com.navier.app.device

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Bundle
import android.os.Looper
import androidx.core.content.ContextCompat
import com.navier.app.core.PositionSource
import com.navier.app.core.UserPosition
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class LocationTracker(private val context: Context, private val onPosition: (UserPosition) -> Unit) {
    private val manager = context.getSystemService(LocationManager::class.java)
    private val activeState = MutableStateFlow(false)
    val active: StateFlow<Boolean> = activeState

    private var last: Location? = null

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) = accept(location)
        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit

        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
    }

    fun permitted() = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        .any { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

    @SuppressLint("MissingPermission")
    fun start() {
        if (activeState.value || !permitted()) return
        val fused = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && manager.hasProvider(LocationManager.FUSED_PROVIDER)
        val providers = if (fused) listOf(LocationManager.FUSED_PROVIDER)
        else listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).filter { it in manager.allProviders }
        for (provider in providers) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val request = LocationRequest.Builder(INTERVAL_MS).setQuality(LocationRequest.QUALITY_HIGH_ACCURACY).build()
                manager.requestLocationUpdates(provider, request, ContextCompat.getMainExecutor(context), listener)
            } else {
                manager.requestLocationUpdates(provider, INTERVAL_MS, 0f, listener, Looper.getMainLooper())
            }
        }
        activeState.value = providers.isNotEmpty()
        providers.mapNotNull { manager.getLastKnownLocation(it) }
            .maxByOrNull { it.time }
            ?.takeIf { System.currentTimeMillis() - it.time < RECENT_MS }
            ?.let(::accept)
    }

    fun stop() {
        manager.removeUpdates(listener)
        activeState.value = false
        last = null
    }

    private fun accept(location: Location) {
        val previous = last
        if (previous != null && previous.provider != location.provider &&
            location.time - previous.time < 10_000 && location.accuracy > previous.accuracy
        ) return
        last = location
        val speed = if (location.hasSpeed()) location.speed * 3.6 else null
        onPosition(
            UserPosition(
                lat = location.latitude,
                lon = location.longitude,
                speedKmh = speed,
                headingDeg = if (location.hasBearing() && (speed ?: 0.0) > 4) location.bearing.toDouble() else null,
                source = PositionSource.GPS,
                t = location.time,
            ),
        )
    }

    private companion object {
        const val RECENT_MS = 1_800_000L
        const val INTERVAL_MS = 2_000L
    }
}

class NetworkWatch(context: Context, onReconnect: () -> Unit) {
    init {
        var lost = false
        context.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (lost) onReconnect()
                    lost = false
                }

                override fun onLost(network: Network) {
                    lost = true
                }
            },
        )
    }
}
