package nz.bushline.shared.geo

import kotlin.math.asinh
import kotlin.math.atan
import kotlin.math.atanh
import kotlin.math.cos
import kotlin.math.cosh
import kotlin.math.sin
import kotlin.math.sinh
import kotlin.math.sqrt
import kotlin.math.tan

data class NztmPoint(val easting: Double, val northing: Double)

/**
 * New Zealand Transverse Mercator 2000 (EPSG:2193) on GRS80, using the Krüger series
 * to n^6 (Karney 2011), which is sub-millimetre within New Zealand.
 */
object Nztm {
    /** The mainland map region where Bushline displays NZTM grid references. The outlying
     * islands have different grids. Keep their coordinates in decimal degrees. */
    val mapRegion = BoundingBox(165.9, -48.0, 180.0, -33.0)

    private const val A = 6_378_137.0
    private const val F = 1 / 298.257222101
    private const val K0 = 0.9996
    private const val LON0 = 173.0
    private const val FE = 1_600_000.0
    private const val FN = 10_000_000.0

    private val n = F / (2 - F)
    private val n2 = n * n
    private val n3 = n2 * n
    private val n4 = n3 * n
    private val n5 = n4 * n
    private val n6 = n5 * n
    private val e = sqrt(F * (2 - F))
    private val rectifyingRadius = A / (1 + n) * (1 + n2 / 4 + n4 / 64 + n6 / 256)

    private val alpha = doubleArrayOf(
        n / 2 - 2 * n2 / 3 + 5 * n3 / 16 + 41 * n4 / 180 - 127 * n5 / 288 + 7891 * n6 / 37800,
        13 * n2 / 48 - 3 * n3 / 5 + 557 * n4 / 1440 + 281 * n5 / 630 - 1983433 * n6 / 1935360,
        61 * n3 / 240 - 103 * n4 / 140 + 15061 * n5 / 26880 + 167603 * n6 / 181440,
        49561 * n4 / 161280 - 179 * n5 / 168 + 6601661 * n6 / 7257600,
        34729 * n5 / 80640 - 3418889 * n6 / 1995840,
        212378941 * n6 / 319334400,
    )
    private val beta = doubleArrayOf(
        n / 2 - 2 * n2 / 3 + 37 * n3 / 96 - n4 / 360 - 81 * n5 / 512 + 96199 * n6 / 604800,
        n2 / 48 + n3 / 15 - 437 * n4 / 1440 + 46 * n5 / 105 - 1118711 * n6 / 3870720,
        17 * n3 / 480 - 37 * n4 / 840 - 209 * n5 / 4480 + 5569 * n6 / 90720,
        4397 * n4 / 161280 - 11 * n5 / 504 - 830251 * n6 / 7257600,
        4583 * n5 / 161280 - 108847 * n6 / 3991680,
        20648693 * n6 / 638668800,
    )

    fun forward(p: LatLon): NztmPoint {
        val phi = Geodesy.toRadians(p.lat)
        val lam = Geodesy.toRadians(p.lon - LON0)
        val tau = tan(phi)
        val sigma = sinh(e * atanh(e * tau / sqrt(1 + tau * tau)))
        val tauP = tau * sqrt(1 + sigma * sigma) - sigma * sqrt(1 + tau * tau)
        val xiP = kotlin.math.atan2(tauP, cos(lam))
        val etaP = asinh(sin(lam) / sqrt(tauP * tauP + cos(lam) * cos(lam)))
        var xi = xiP
        var eta = etaP
        for (j in 1..6) {
            xi += alpha[j - 1] * sin(2 * j * xiP) * cosh(2 * j * etaP)
            eta += alpha[j - 1] * cos(2 * j * xiP) * sinh(2 * j * etaP)
        }
        return NztmPoint(FE + K0 * rectifyingRadius * eta, FN + K0 * rectifyingRadius * xi)
    }

    fun inverse(p: NztmPoint): LatLon {
        val xi = (p.northing - FN) / (K0 * rectifyingRadius)
        val eta = (p.easting - FE) / (K0 * rectifyingRadius)
        var xiP = xi
        var etaP = eta
        for (j in 1..6) {
            xiP -= beta[j - 1] * sin(2 * j * xi) * cosh(2 * j * eta)
            etaP -= beta[j - 1] * cos(2 * j * xi) * sinh(2 * j * eta)
        }
        val tauP = sin(xiP) / sqrt(sinh(etaP) * sinh(etaP) + cos(xiP) * cos(xiP))
        val lam = kotlin.math.atan2(sinh(etaP), cos(xiP))
        // Newton iteration from conformal to geodetic latitude.
        var tau = tauP
        repeat(5) {
            val sigma = sinh(e * atanh(e * tau / sqrt(1 + tau * tau)))
            val tauI = tau * sqrt(1 + sigma * sigma) - sigma * sqrt(1 + tau * tau)
            val dTau = (tauP - tauI) / sqrt(1 + tauI * tauI) *
                (1 + (1 - e * e) * tau * tau) / ((1 - e * e) * sqrt(1 + tau * tau))
            tau += dTau
        }
        // The Chathams are on the other side of the date line.
        return LatLon(Geodesy.toDegrees(atan(tau)), Geodesy.longitudeDelta(0.0, LON0 + Geodesy.toDegrees(lam)))
    }
}
