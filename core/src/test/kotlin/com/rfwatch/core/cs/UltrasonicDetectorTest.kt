package com.rfwatch.core.cs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

class UltrasonicDetectorTest {

    private val sr = 48_000
    private val rnd = Random(7)

    /** [seconds] of low background noise plus tones: each (freq, amplitude, on(tSeconds)). */
    private fun signal(seconds: Double, vararg tones: Triple<Double, Double, (Double) -> Boolean>): FloatArray {
        val n = (seconds * sr).toInt()
        return FloatArray(n) { i ->
            val t = i.toDouble() / sr
            var v = (rnd.nextDouble() - 0.5) * 0.002
            tones.forEach { (f, a, on) -> if (on(t)) v += a * sin(2 * PI * f * t) }
            v.toFloat()
        }
    }

    private fun run(x: FloatArray): UltrasonicResult = UltrasonicDetector(sr).apply { feed(x) }.result()

    @Test fun quietRoomHasNoTones() {
        val r = run(signal(5.0))
        assertTrue(r.tones.isEmpty())
        assertFalse(r.beaconLike)
    }

    @Test fun speechBandOnlyIsIgnored() {
        val r = run(signal(5.0, Triple(1_000.0, 0.3, { _: Double -> true }), Triple(3_200.0, 0.2, { _: Double -> true })))
        assertTrue(r.tones.isEmpty())
    }

    @Test fun steadyWhineIsSteadyNotBeacon() {
        val r = run(signal(5.0, Triple(20_000.0, 0.01, { _: Double -> true })))
        assertEquals(1, r.tones.size)
        assertEquals(ToneKind.STEADY, r.tones[0].kind)
        assertTrue(abs(r.tones[0].freqHz - 20_000) < 30)
        assertFalse(r.beaconLike)
    }

    @Test fun loudSteadyToneWithFaintSpursIsNotABeacon() {
        // On-device finding: a loud steady tone plus faint flickering spurs nearby (distortion).
        val r = run(
            signal(
                6.0,
                Triple(19_000.0, 0.3, { _: Double -> true }),
                Triple(18_850.0, 0.0006, { t: Double -> (t % 0.37) < 0.08 }),
                Triple(19_440.0, 0.0006, { t: Double -> (t % 0.29) < 0.06 }),
            ),
        )
        assertFalse(r.summary(), r.beaconLike)
        assertEquals(r.summary(), listOf(ToneKind.STEADY), r.tones.map { it.kind })
    }

    @Test fun burstsAreBeaconLike() {
        // 19 kHz, 200 ms on / 400 ms off.
        val r = run(signal(6.0, Triple(19_000.0, 0.01, { t: Double -> (t % 0.6) < 0.2 })))
        assertTrue(r.summary(), r.beaconLike)
        assertTrue(r.tones[0].bursts >= 5)
    }

    @Test fun alternatingTonesAreDataLike() {
        // FSK-ish: 18.5 / 19.0 kHz alternate every 300 ms.
        val r = run(
            signal(
                6.0,
                Triple(18_500.0, 0.01, { t: Double -> ((t / 0.3).toInt() % 2) == 0 }),
                Triple(19_000.0, 0.01, { t: Double -> ((t / 0.3).toInt() % 2) == 1 }),
            ),
        )
        assertTrue(r.summary(), r.alternatingGroup)
        assertTrue(r.beaconLike)
        assertEquals(2, r.tones.size)
    }

    @Test fun singleClickIsNotATone() {
        val x = signal(5.0)
        for (i in 100_000 until 100_050) x[i] = if (i % 2 == 0) 0.9f else -0.9f
        assertFalse(run(x).beaconLike)
    }

    @Test fun fftFindsBin() {
        val n = 1024
        val re = DoubleArray(n) { sin(2 * PI * 64 * it / n) }
        val im = DoubleArray(n)
        UltrasonicDetector.fft(re, im)
        val mags = DoubleArray(n / 2) { re[it] * re[it] + im[it] * im[it] }
        assertEquals(64, mags.indices.maxByOrNull { mags[it] })
    }

    @Test fun driftingSteadyTvWhineIsMergedAndNotBeaconLike() {
        // Tone shifts by 70 Hz halfway through 6 s (one A->B step, within ±100 Hz merge band).
        val r = run(
            signal(
                6.0,
                Triple(19_000.0, 0.01, { t: Double -> t < 3.0 }),
                Triple(19_070.0, 0.01, { t: Double -> t >= 3.0 }),
            ),
        )
        assertFalse(r.summary(), r.alternatingGroup)
        assertFalse(r.summary(), r.beaconLike)
        assertEquals(1, r.tones.size)
        assertEquals(ToneKind.STEADY, r.tones[0].kind)
    }

    @Test fun singleStepBetweenTwoDistantTonesDoesNotTriggerAlternating() {
        // 18.5 kHz for first 3 s then 19.0 kHz for last 3 s: only 1 transition (< 4 required).
        val r = run(
            signal(
                6.0,
                Triple(18_500.0, 0.01, { t: Double -> t < 3.0 }),
                Triple(19_000.0, 0.01, { t: Double -> t >= 3.0 }),
            ),
        )
        assertFalse(r.summary(), r.alternatingGroup)
        assertFalse(r.summary(), r.beaconLike)
    }

    /** Five tones one after another, once, inside 20 s of noise: the shape of a SilverPush beacon. */
    private fun oneBeacon(freqs: List<Double>, each: Double, vararg more: Triple<Double, Double, (Double) -> Boolean>) =
        run(signal(20.0, *freqs.mapIndexed { i, f -> Triple(f, 0.01, { t: Double -> t >= 7.0 + i * each && t < 7.0 + (i + 1) * each }) }.toTypedArray(), *more))

    @Test fun oneShortRunOfFiveTonesIsBeaconLike() {
        val r = oneBeacon(listOf(18_000.0, 19_200.0, 18_480.0, 19_840.0, 18_880.0), 0.3)
        assertTrue(r.summary(), r.dataLike)
        assertTrue(r.summary(), r.summary().startsWith("Beacon-like ultrasonic signal found"))
    }

    @Test fun neighbouringLettersAreStillBeaconLike() {
        // 26 letters between 18 and 20 kHz are about 80 Hz apart.
        val r = oneBeacon(listOf(18_000.0, 18_080.0, 18_160.0, 18_240.0, 18_320.0), 0.3)
        assertTrue(r.summary(), r.dataLike)
    }

    @Test fun aBeaconIsFoundOverAChargerWhine() {
        val r = oneBeacon(listOf(18_000.0, 19_200.0, 18_480.0, 19_600.0, 18_880.0), 0.3, Triple(20_500.0, 0.01, { _: Double -> true }))
        assertTrue(r.summary(), r.dataLike)
    }

    @Test fun faintSteadyWhineThatFlickersIsNotABeacon() {
        // Levels around the detection limit: some frames miss it, but it never stops.
        for (amp in listOf(0.00010, 0.00012, 0.00014, 0.00017, 0.0002)) {
            val r = run(signal(10.0, Triple(20_000.0, amp, { _: Double -> true })))
            assertFalse("$amp ${r.summary()}", r.beaconLike)
        }
    }

    @Test fun aGlidingToneIsNotASequence() {
        for (hzPerSecond in listOf(40.0, 150.0, 400.0, 1_500.0)) {
            val x = signal(3.0)
            for (i in x.indices) { val t = i.toDouble() / sr; x[i] += (0.01 * sin(2 * PI * (18_000 * t + hzPerSecond * t * t / 2))).toFloat() }
            val r = run(x)
            assertEquals("$hzPerSecond ${r.summary()}", 0, r.sequencePitches)
        }
    }

    @Test fun rattlingKeysAreNotASequence() {
        // Many short ringing tones at once, at random pitches.
        val x = signal(10.0)
        val pick = Random(3)
        repeat(60) {
            val at = pick.nextInt(x.size - 6_000)
            repeat(5) {
                val f = 17_200 + pick.nextDouble() * 4_300
                for (i in 0 until 6_000) x[at + i] += (0.02 * Math.exp(-i / 1_200.0) * sin(2 * PI * f * i / sr)).toFloat()
            }
        }
        assertEquals(0, run(x).sequencePitches)
    }

    @Test fun aSinglePulsingToneIsNotCalledData() {
        val r = run(signal(6.0, Triple(19_000.0, 0.01, { t: Double -> (t % 0.6) < 0.2 })))
        assertFalse(r.summary(), r.dataLike)
        assertTrue(r.summary(), r.summary().startsWith("Pulsing ultrasonic tone"))
    }

    @Test fun aShortToneIsNotCalledNothing() {
        val chirp = run(signal(20.0, Triple(19_000.0, 0.01, { t: Double -> t in 7.0..7.5 })))
        assertTrue(chirp.summary(), chirp.tones.isEmpty() && chirp.shortTone)
        assertTrue(chirp.summary(), chirp.summary().startsWith("Brief ultrasonic blips"))
        val two = oneBeacon(listOf(18_500.0, 19_500.0), 0.4)
        assertTrue(two.summary(), two.summary().startsWith("Brief ultrasonic blips"))
    }

    @Test fun aQuietRoomOrAClickIsNotAShortTone() {
        val x = signal(20.0)
        assertFalse(run(x).shortTone)
        for (i in 100_000 until 100_050) x[i] = if (i % 2 == 0) 0.9f else -0.9f
        val r = run(x)
        assertTrue(r.summary(), r.summary().startsWith("No ultrasonic tones"))
    }

    @Test fun aShortFaintToneBesideALoudOneIsPartOfIt() {
        val r = run(signal(20.0, Triple(19_000.0, 0.3, { _: Double -> true }), Triple(19_440.0, 0.0006, { t: Double -> t in 7.0..7.5 })))
        assertFalse(r.summary(), r.shortTone)
    }

    @Test fun aMicNotRatedForTheBandIsSaid() {
        val r = run(signal(3.0))
        assertFalse(r.summary(), "mic may not hear" in r.copy(micRated = true).summary())
        assertTrue("mic may not hear" in r.copy(micRated = false).summary())
    }
}
