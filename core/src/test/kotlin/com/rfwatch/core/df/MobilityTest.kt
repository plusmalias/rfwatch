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
        // A vehicle weaving in traffic: alternately ~30 m and ~300 m from the user's L-shaped
        // drive. No single fixed position can explain RSSI swinging ±25 dB between neighbouring
        // samples, so the fit residual is large and the classifier should call it MOBILE.
        //
        // (This used to be an emitter sliding parallel to a straight road. That case is
        // indistinguishable from a stationary emitter — d_fit = (15/7)·d_true is absorbed by P0 —
        // and only "passed" because the solver stalled on the road at its initial guess.)
        val rng = Random(2)
        val samples = (0 until 20).map {
            val userE = if (it < 10) -150.0 + it * 30.0 else 150.0
            val userN = if (it < 10) -70.0 else -70.0 + (it - 10) * 20.0
            val range = if (it % 2 == 0) 30.0 else 300.0
            EnuSample(userE, userN, -40.0 - 10 * 2.7 * log10(range) + rng.nextGaussian() * 2.0)
        }
        val fit = PathLossLocalizer.locate(samples)
        assertEquals("rms ${fit.rmsResidualDb}", MobilityClass.MOBILE, Mobility.classify(fit.rmsResidualDb, null))
    }

    @Test
    fun rmsResidualIsInDecibels() {
        // Regression: rmsResidualDb used to be sqrt(reduced χ²) with σ = 4 dB, i.e. 4× too small.
        // With 3 dB Gaussian noise on a well-conditioned 2-D drive the dB RMS must be ≈ 3.
        val rng = Random(11)
        val samples = (0 until 40).map {
            val e = if (it < 20) -150.0 + it * 15.0 else 150.0
            val nth = if (it < 20) -70.0 else -70.0 + (it - 20) * 10.0
            val d = hypot(e, nth).coerceAtLeast(1.0)
            EnuSample(e, nth, -40.0 - 27.0 * log10(d) + rng.nextGaussian() * 3.0)
        }
        val fit = PathLossLocalizer.locate(samples)
        org.junit.Assert.assertTrue("rms ${fit.rmsResidualDb} dB should be ≈ 3 dB", fit.rmsResidualDb in 2.2..3.8)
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
}
