package com.navier.app.ui

import com.navier.app.core.Cell
import com.navier.app.core.Trend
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
        return if (motion.speedKmh < 5) "Quasi ferma" else "Verso ${Geo.compass(motion.bearingDeg)} a ${motion.speedKmh.roundToInt()} km/h"
    }

    fun trend(trend: Trend) = when (trend) {
        Trend.UP -> "In crescita"
        Trend.STEADY -> "Stabile"
        Trend.DOWN -> "In calo"
    }

    fun count(n: Int, one: String, many: String) = "$n ${if (n == 1) one else many}"
}
