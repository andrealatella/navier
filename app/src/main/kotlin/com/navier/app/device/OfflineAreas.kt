package com.navier.app.device

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.offline.OfflineRegion
import org.maplibre.android.offline.OfflineRegionError
import org.maplibre.android.offline.OfflineRegionStatus
import org.maplibre.android.offline.OfflineTilePyramidRegionDefinition

data class OfflineArea(val id: Long, val name: String, val progress: Float, val bytes: Long, val complete: Boolean)

class OfflineAreas(private val context: Context) {
    private val manager by lazy { OfflineManager.getInstance(context).also(::seedStyle) }
    private val regions = HashMap<Long, OfflineRegion>()
    private val areas = MutableStateFlow(emptyList<OfflineArea>())
    private val problem = MutableStateFlow<String?>(null)
    val state: StateFlow<List<OfflineArea>> = areas
    val error: StateFlow<String?> = problem

    fun refresh() = manager.listOfflineRegions(object : OfflineManager.ListOfflineRegionsCallback {
        override fun onList(offlineRegions: Array<OfflineRegion>?) {
            offlineRegions.orEmpty().filter { it.id !in regions }.forEach(::watch)
        }

        override fun onError(error: String) {
            problem.value = FAILED
        }
    })

    fun download(name: String, bounds: LatLngBounds) {
        problem.value = null
        if (bounds.latitudeSpan > MAX_SPAN || bounds.longitudeSpan > MAX_SPAN * 1.5) {
            problem.value = "Area troppo grande: avvicina la mappa alla zona che ti serve."
            return
        }
        val definition = OfflineTilePyramidRegionDefinition(
            STYLE_URL, bounds, 5.0, 13.0, context.resources.displayMetrics.density,
        )
        manager.createOfflineRegion(definition, name.encodeToByteArray(), object : OfflineManager.CreateOfflineRegionCallback {
            override fun onCreate(offlineRegion: OfflineRegion) {
                watch(offlineRegion)
            }

            override fun onError(error: String) {
                problem.value = FAILED
            }
        })
    }

    fun delete(id: Long) {
        val region = regions[id] ?: return
        region.setDownloadState(OfflineRegion.STATE_INACTIVE)
        region.delete(object : OfflineRegion.OfflineRegionDeleteCallback {
            override fun onDelete() {
                regions.remove(id)
                areas.update { list -> list.filter { it.id != id } }
            }

            override fun onError(error: String) {
                problem.value = "Non riesco a eliminare l'area."
            }
        })
    }

    private fun seedStyle(target: OfflineManager) {
        val style = context.assets.open("map/offline.json").use { it.readBytes() }
        val now = System.currentTimeMillis() / 1000
        target.putResourceWithUrl(STYLE_URL, style, now, now + STYLE_LIFE_S, null, false)
    }

    private fun watch(region: OfflineRegion) {
        regions[region.id] = region
        region.setObserver(object : OfflineRegion.OfflineRegionObserver {
            override fun onStatusChanged(status: OfflineRegionStatus) {
                publish(region, status)
                if (status.isComplete) region.setDownloadState(OfflineRegion.STATE_INACTIVE)
            }

            override fun onError(error: OfflineRegionError) {
                problem.value = "Download in attesa di una connessione."
            }

            override fun mapboxTileCountLimitExceeded(limit: Long) {
                problem.value = "Limite di mappe offline raggiunto: elimina un'area."
            }
        })
        region.getStatus(object : OfflineRegion.OfflineRegionStatusCallback {
            override fun onStatus(status: OfflineRegionStatus?) {
                if (status == null) return
                publish(region, status)
                if (!status.isComplete) region.setDownloadState(OfflineRegion.STATE_ACTIVE)
            }

            override fun onError(error: String?) = Unit
        })
    }

    private fun publish(region: OfflineRegion, status: OfflineRegionStatus) {
        val required = status.requiredResourceCount.coerceAtLeast(1)
        val area = OfflineArea(
            id = region.id,
            name = region.metadata.decodeToString(),
            progress = (status.completedResourceCount.toFloat() / required).coerceIn(0f, 1f),
            bytes = status.completedResourceSize,
            complete = status.isComplete,
        )
        areas.update { list -> (list.filter { it.id != area.id } + area).sortedBy { it.id } }
        if (status.isComplete) problem.value = null
    }

    private companion object {
        const val STYLE_URL = "https://navier.invalid/offline.json"
        const val STYLE_LIFE_S = 315_360_000L
        const val MAX_SPAN = 2.0
        const val FAILED = "Non riesco a scaricare l'area."
    }
}
