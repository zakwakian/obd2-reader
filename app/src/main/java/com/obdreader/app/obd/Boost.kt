package com.obdreader.app.obd

/**
 * Boost pressure: manifold pressure (PID 0B) minus the air pressure outside (barometric
 * pressure, PID 33). Above zero the turbo or supercharger is pushing air in; below zero is
 * the vacuum a non-boosted engine pulls. Cars that don't report the outside pressure use
 * sea level (101.3 kPa), so the reading is marked as an estimate. Cars that don't report manifold
 * pressure as PID 0B may give it as PID 87, or the turbo's own pressure as PID 70, as many turbo
 * diesels do ([CarCoverage.STAND_INS]).
 */
object Boost {
    const val KEY = "BOOST"
    const val LABEL = "Boost"
    const val ESTIMATE_LABEL = "Boost (est.)"
    const val SEA_LEVEL_KPA = 101.3
    const val MIN = -100.0
    const val MAX = 150.0

    /** Barometric pressure: read now and then, only to work out boost. */
    val BAROMETRIC = Pid(0x33, "Barometric pressure", "kPa", 0, 1, false, 70.0, 110.0, null) { it[0].toDouble() }

    /** Boost in kPa from manifold pressure and, if the car gives it, the outside pressure. */
    fun from(manifoldKpa: Double, baroKpa: Double?): Double {
        val outside = baroKpa?.takeIf { it in 50.0..115.0 } ?: SEA_LEVEL_KPA
        return manifoldKpa - outside
    }
}

/**
 * Checks the turbo's pressure (PID 70) before it's used as manifold pressure. It should be absolute,
 * so about the outside air pressure at idle, but a few engines (Cummins diesels in Ram trucks) give
 * the boost alone, near zero at idle. That can't be shown as manifold pressure, so once it's clear,
 * the reading is left out for the rest of the connection rather than shown wrong.
 */
class ChargePressureCheck {
    private var lows = 0

    /** Whether this car gives the boost alone. */
    var relative = false
        private set

    /** [kpa] if it can be an absolute pressure, otherwise null. [rpm]: the engine speed, if known. */
    fun check(kpa: Double?, rpm: Double?): Double? {
        if (kpa == null || relative) return null
        if (kpa >= LOWEST_KPA) { lows = 0; return kpa }
        // With the engine off or starting, the sensor may not be awake yet.
        if ((rpm ?: 0.0) >= RUNNING_RPM && ++lows >= LOWS) relative = true
        return null
    }

    private companion object {
        /** Below any outside air pressure: about 50 kPa on the highest roads there are. */
        const val LOWEST_KPA = 40.0
        const val RUNNING_RPM = 400.0
        const val LOWS = 5
    }
}
