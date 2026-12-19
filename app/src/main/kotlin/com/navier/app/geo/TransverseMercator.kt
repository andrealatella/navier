package com.navier.app.geo

import kotlin.math.asin
import kotlin.math.asinh
import kotlin.math.atan2
import kotlin.math.atanh
import kotlin.math.cos
import kotlin.math.cosh
import kotlin.math.sin
import kotlin.math.sinh
import kotlin.math.sqrt

class TransverseMercator(lat0: Double, private val lon0: Double) {
    private val n = F / (2 - F)
    private val radius: Double
    private val e = 2 * sqrt(n) / (1 + n)
    private val alpha: DoubleArray
    private val beta: DoubleArray
    private val delta: DoubleArray
    private val northing0: Double

    init {
        val n2 = n * n
        val n3 = n2 * n
        val n4 = n3 * n
        radius = A / (1 + n) * (1 + n2 / 4 + n4 / 64)
        alpha = doubleArrayOf(
            n / 2 - 2 * n2 / 3 + 5 * n3 / 16 + 41 * n4 / 180,
            13 * n2 / 48 - 3 * n3 / 5 + 557 * n4 / 1440,
            61 * n3 / 240 - 103 * n4 / 140,
            49561 * n4 / 161280,
        )
        beta = doubleArrayOf(
            n / 2 - 2 * n2 / 3 + 37 * n3 / 96 - n4 / 360,
            n2 / 48 + n3 / 15 - 437 * n4 / 1440,
            17 * n3 / 480 - 37 * n4 / 840,
            4397 * n4 / 161280,
        )
        delta = doubleArrayOf(
            2 * n - 2 * n2 / 3 - 2 * n3 + 116 * n4 / 45,
            7 * n2 / 3 - 8 * n3 / 5 - 227 * n4 / 45,
            56 * n3 / 15 - 136 * n4 / 35,
            4279 * n4 / 630,
        )
        northing0 = rawNorthing(lat0)
    }

    private fun rawNorthing(lat: Double): Double {
        val xi = atan2(conformal(Geo.rad(lat)), 1.0)
        var sum = xi
        for (j in 1..4) sum += alpha[j - 1] * sin(2 * j * xi)
        return radius * sum
    }

    private fun conformal(phi: Double): Double {
        val s = sin(phi)
        return sinh(atanh(s) - e * atanh(e * s))
    }

    fun forward(lon: Double, lat: Double, out: DoubleArray) {
        val t = conformal(Geo.rad(lat))
        val l = Geo.rad(lon - lon0)
        val xi = atan2(t, cos(l))
        val eta = asinh(sin(l) / sqrt(t * t + cos(l) * cos(l)))
        var x = eta
        var y = xi
        for (j in 1..4) {
            x += alpha[j - 1] * cos(2 * j * xi) * sinh(2 * j * eta)
            y += alpha[j - 1] * sin(2 * j * xi) * cosh(2 * j * eta)
        }
        out[0] = radius * x
        out[1] = radius * y - northing0
    }

    fun inverse(easting: Double, northing: Double, out: DoubleArray) {
        val xi0 = (northing + northing0) / radius
        val eta0 = easting / radius
        var xi = xi0
        var eta = eta0
        for (j in 1..4) {
            xi -= beta[j - 1] * sin(2 * j * xi0) * cosh(2 * j * eta0)
            eta -= beta[j - 1] * cos(2 * j * xi0) * sinh(2 * j * eta0)
        }
        val chi = asin(sin(xi) / cosh(eta))
        var phi = chi
        for (j in 1..4) phi += delta[j - 1] * sin(2 * j * chi)
        out[0] = lon0 + Geo.deg(atan2(sinh(eta), cos(xi)))
        out[1] = Geo.deg(phi)
    }

    private companion object {
        const val A = 6378137.0
        const val F = 1 / 298.257223563
    }
}
