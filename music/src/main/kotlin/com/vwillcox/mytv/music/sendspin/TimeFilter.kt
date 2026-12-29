package com.vwillcox.mytv.music.sendspin

import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Sendspin's Kalman filter: how far the server's clock is from this one, and how fast that changes. Times are in
 * microseconds. The steps and constants are the specification's (section 9.1), so speakers of any make agree.
 */
class TimeFilter {
    private var offset = 0.0
    private var drift = 0.0
    private var poo = Double.POSITIVE_INFINITY
    private var pod = 0.0
    private var pdd = 0.0
    private var last = 0L
    private var useDrift = false

    @get:Synchronized
    var count = 0
        private set

    @Synchronized
    fun update(measurement: Long, maxError: Long, at: Long) {
        if (at <= last || maxError <= 0) return
        val dt = (at - last).toDouble()
        last = at
        val r = (0.5 * maxError).let { it * it }
        if (count == 0) {
            offset = measurement.toDouble(); poo = r; drift = 0.0; count = 1
            return
        }
        if (count == 1) {
            drift = (measurement - offset) / dt; pdd = (poo + r) / (dt * dt)
            offset = measurement.toDouble(); poo = r; count = 2
            return
        }
        val o = offset + drift * dt
        var a = poo + 2 * pod * dt + pdd * dt * dt
        var b = pod + pdd * dt
        var c = pdd + DRIFT_NOISE * DRIFT_NOISE * dt
        val y = measurement - o
        if (count < MIN_SAMPLES) count++
        else if (abs(y) > 3.0 * maxError) { a *= FORGET; b *= FORGET; c *= FORGET }
        val s = a + r
        val ko = a / s
        val kd = b / s
        offset = o + ko * y
        drift += kd * y
        poo = a - ko * a
        pod = b - kd * a
        pdd = c - kd * b
        useDrift = drift * drift > 4.0 * pdd
    }

    /** When something the server timed at [serverUs] happens on this device's clock. */
    @Synchronized
    fun toClient(serverUs: Long): Long {
        val d = if (useDrift) drift else 0.0
        // Taken from `last`, not from zero: a clock's full value in a double would round away the microseconds.
        return last + ((serverUs - last - offset) / (1 + d)).roundToLong()
    }

    private companion object {
        const val DRIFT_NOISE = 1e-11
        const val FORGET = 4.0
        const val MIN_SAMPLES = 100
    }
}
