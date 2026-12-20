package com.navier.app.ui

import com.navier.app.core.Cell
import com.navier.app.core.Config
import com.navier.app.core.Route
import com.navier.app.core.Trend
import com.navier.app.core.Vista
import com.navier.app.geo.Geo
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

object Format {
    private val clock = DateTimeFormatter.ofPattern("HH:mm", Locale.ITALY)
    private val dayClock = DateTimeFormatter.ofPattern("EEE d MMM, HH:mm", Locale.ITALY)
    private val weekClock = DateTimeFormatter.ofPattern("EEE HH:mm", Locale.ITALY)

    private fun at(t: Long) = Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault())

    fun clock(t: Long): String = clock.format(at(t))
    fun weekClock(t: Long): String = weekClock.format(at(t)).replaceFirstChar { it.uppercase() }
    fun dayClock(t: Long): String = dayClock.format(at(t)).replaceFirstChar { it.uppercase() }

    fun km(value: Double) = if (value < 10) String.format(Locale.ITALY, "%.1f", value) else value.roundToInt().toString()

    fun minutes(value: Double): String {
        val total = value.roundToInt()
        return if (total < 60) "$total min" else "${total / 60} h ${total % 60} min"
    }

    fun spokenMinutes(total: Int): String {
        val hours = total / 60
        val rest = total % 60
        return listOfNotNull(
            hours.takeIf { it > 0 }?.let { count(it, "ora", "ore") },
            rest.takeIf { it > 0 || hours == 0 }?.let { count(it, "minuto", "minuti") },
        ).joinToString(" e ")
    }

    fun duration(seconds: Long) = if (seconds < 60) "$seconds s" else minutes(seconds / 60.0)

    fun bytes(value: Long) = when {
        value < 1_000_000 -> "${value / 1_000} kB"
        value < 1_000_000_000 -> String.format(Locale.ITALY, "%.1f MB", value / 1e6)
        else -> String.format(Locale.ITALY, "%.2f GB", value / 1e9)
    }

    fun ago(t: Long, now: Long): String {
        val minutes = ((now - t) / 60_000).coerceAtLeast(0)
        return when {
            minutes < 1 -> "adesso"
            minutes < 60 -> "$minutes min fa"
            else -> "${minutes / 60} h fa"
        }
    }

    fun motion(cell: Cell): String {
        val motion = cell.motion ?: return "Moto in calcolo"
        return if (!cell.moving) "Quasi ferma" else "Verso ${Geo.compass(motion.bearingDeg)} a ${motion.speedKmh.roundToInt()} km/h"
    }

    fun crossing(route: Route) =
        if (route.crossedCells.size == 1) "Passa nella cella ${route.crossedCells.single()}" else "Passa in ${route.crossedCells.size} celle"

    fun vista(vista: Vista): String {
        val height = "a ${(vista.elevationM / 10).roundToInt() * 10} m di quota"
        val hidden = "i rilievi coprono la cella fino a circa ${(vista.hiddenM / 100).roundToInt() * 100} m dal suolo."
        val clear = vista.hiddenM <= Config.VANTAGE_CLEAR_M
        return when {
            vista.chosen && clear -> "Punto scelto per la vista, $height: libera verso la cella."
            vista.chosen -> "Punto scelto per la vista, $height: $hidden"
            clear -> "Vista libera verso la cella, $height."
            vista.open < 0.5 -> "Vista coperta, $height: $hidden"
            else -> "Vista coperta in parte, $height: $hidden"
        }
    }

    fun trend(trend: Trend) = when (trend) {
        Trend.UP -> "In crescita"
        Trend.STEADY -> "Stabile"
        Trend.DOWN -> "In calo"
    }

    fun count(n: Int, one: String, many: String) = "$n ${if (n == 1) one else many}"
}
