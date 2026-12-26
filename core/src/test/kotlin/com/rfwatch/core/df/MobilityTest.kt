package com.rfwatch.core.df

import com.rfwatch.core.model.Band
import com.rfwatch.core.model.RadioObservation
import java.util.Random
import kotlin.math.hypot
import kotlin.math.log10
import org.junit.Assert.assertEquals
import org.junit.Test

class MobilityTest {

    @Test
    fun thresholdsClassifyDirectly() {
        assertEquals(MobilityClass.STATIONARY, Mobility.classify(3.0, null))
        assertEquals(MobilityClass.MOBILE, Mobility.classify(12.0, null))
        assertEquals(MobilityClass.MOBILE, Mobility.classify(3.0, 200.0))
    }

    @Test
    fun stationaryEmitterFitsLowResidual() {
        val rng = Random(1)
        val ex = 10.0; val en = -20.0
        val samples = (0 until 20).map {
            val e = -150.0 + it * 15.0
            val nth = if (it < 10) -70.0 else 60.0
            val d = hypot(e - ex, nth - en).coerceAtLeast(1.0)
            EnuSample(e, nth, -40.0 - 10 * 2.7 * log10(d) + rng.nextGaussian() * 3.0)
        }
        val fit = PathLossLocalizer.locate(samples)
        assertEquals(MobilityClass.STATIONARY, Mobility.classify(fit.rmsResidualDb, null))
    }

    @Test
    fun movingEmitterRaisesResidual() {
        // User walks two passes across the same corridor; the emitter relocates from the west end
        // on pass 1 to the east end on pass 2. No single fixed (x, y, P0, n) can explain both
        // passes (theoretical noiseless best RMS > 12 dB), so the classifier calls it MOBILE.
        val rng = Random(2)
        val samples = (0 until 20).map {
            val userE = -150.0 + (it % 10) * 33.0
            val userN = if (it < 10) -60.0 else 60.0
            val emitterE = if (it < 10) -140.0 else 140.0
            val emitterN = if (it < 10) -55.0 else 55.0
            val d = hypot(userE - emitterE, userN - emitterN).coerceAtLeast(1.0)
            EnuSample(userE, userN, -40.0 - 10 * 2.7 * log10(d) + rng.nextGaussian() * 2.0)
        }
        val fit = PathLossLocalizer.locate(samples)
        assertEquals(MobilityClass.MOBILE, Mobility.classify(fit.rmsResidualDb, null))
    }

    @Test
    fun risingRssiIsApproaching() {
        val obs = (0 until 30).map {
            RadioObservation("x", Band.BLE, rssi = -90 + it, timestampMs = it * 2000L)
        }
        assertEquals(RssiTrend.APPROACHING, Mobility.trend(obs, nowMs = 58_000L))
    }

    @Test
    fun fallingRssiIsReceding() {
        val obs = (0 until 30).map {
            RadioObservation("x", Band.BLE, rssi = -50 - it, timestampMs = it * 2000L)
        }
        assertEquals(RssiTrend.RECEDING, Mobility.trend(obs, nowMs = 58_000L))
    }

    @Test
    fun flatRssiIsSteady() {
        val rng = Random(3)
        val obs = (0 until 30).map {
            RadioObservation("x", Band.BLE, rssi = -70 + rng.nextInt(3) - 1, timestampMs = it * 2000L)
        }
        assertEquals(RssiTrend.STEADY, Mobility.trend(obs, nowMs = 58_000L))
    }

    @Test
    fun shortSpanReturnsUnknown() {
        val obs = (0 until 10).map {
            RadioObservation("x", Band.BLE, rssi = -90 + it * 3, timestampMs = it * 1000L)
        }
        assertEquals(RssiTrend.UNKNOWN, Mobility.trend(obs, nowMs = 9_000L))
    }
}
