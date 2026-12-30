package com.rfwatch.core.cs

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** How a detected near-ultrasonic tone behaved over the recording. */
enum class ToneKind {
    /** On/off bursts or several tones taking turns — how data beacons (ad/TV/retail tracking) transmit. */
    BEACON_LIKE,
    /** Present nearly all the time at one pitch — usually electronics (chargers, LED drivers, TVs). */
    STEADY,
    /** Seen only briefly — not enough to call. */
    BRIEF,
}

data class UltrasonicTone(
    val freqHz: Double,
    /** Peak level above the band's noise floor. */
    val snrDb: Double,
    /** Share of analysed frames the tone was present in. */
    val presence: Double,
    /** Number of separate on-bursts. */
    val bursts: Int,
    val kind: ToneKind,
)

data class UltrasonicResult(
    val tones: List<UltrasonicTone>,
    val frames: Int,
    val sampleRate: Int,
    val bandLowHz: Double,
    val bandHighHz: Double,
    /** Median level in the ultrasonic band and in the 1–8 kHz speech band (dB, relative). */
    val bandFloorDb: Double,
    val speechFloorDb: Double,
    /** Distinct tones that alternate with each other (FSK-style data). */
    val alternatingGroup: Boolean,
    /** Different pitches played one after another, each held briefly; 0 when there was no such run. */
    val sequencePitches: Int = 0,
    /** Whether the phone's maker says its mic hears 18.5–20 kHz; null when not known. */
    val micRated: Boolean? = null,
    /** A tone too short to list in [tones] was heard. */
    val shortTone: Boolean = false,
) {
    /** Tones that take turns or follow each other, which is how beacons carry data. */
    val dataLike get() = alternatingGroup || sequencePitches > 0

    val beaconLike get() = dataLike || tones.any { it.kind == ToneKind.BEACON_LIKE }

    /** Finding nothing says little when the mic isn't known to hear these pitches. */
    val micMayMiss get() = bandMaybeDeaf || micRated == false

    companion object {
        /** In a saved line: only with this may a result that found nothing be shown as good. Never reword it. */
        const val MIC_RATED = "mic rated for 18.5-20 kHz"
    }

    /**
     * Phone mics often roll off above ~18 kHz. When the ultrasonic band sits far below the speech
     * band the mic may not hear it at all, so "nothing found" would be meaningless.
     */
    val bandMaybeDeaf get() = speechFloorDb - bandFloorDb > 45.0

    fun summary(): String = buildString {
        append(
            when {
                dataLike -> "Beacon-like ultrasonic signal found"
                beaconLike -> "Pulsing ultrasonic tone found (could be a beacon)"
                tones.any { it.kind == ToneKind.STEADY } -> "Steady ultrasonic tone only (usually electronics)"
                tones.isNotEmpty() || shortTone -> "Brief ultrasonic blips only"
                else -> "No ultrasonic tones"
            },
        )
        append(" · ${"%.1f".format(bandLowHz / 1000)}–${"%.1f".format(bandHighHz / 1000)} kHz, ${frames} frames @ ${sampleRate} Hz")
        if (micMayMiss) append(" · mic may not hear this band well")
        else if (micRated == true) append(" · $MIC_RATED")
        tones.forEach {
            append(" | ${"%.0f".format(it.freqHz)} Hz ${it.kind} +${"%.0f".format(it.snrDb)} dB, ${"%.0f".format(it.presence * 100)}% of time, ${it.bursts} burst(s)")
        }
        if (alternatingGroup) append(" | tones alternate (data-like)")
        if (sequencePitches > 0) append(" | $sequencePitches pitches one after another (data-like)")
    }
}

/**
 * Finds near-ultrasonic tones (default 17–22 kHz) in mono PCM audio: Hann-windowed FFT frames
 * with 50 % overlap, a per-frame noise floor (median of the band), narrow peaks at least
 * [MIN_SNR_DB] above it, then tracks each pitch across frames to tell bursty beacon-like signals
 * from steady electrical whine. A short run of different pitches is looked for separately, because each
 * pitch may sound only once: SilverPush beacons are five different tones between 18 and 20 kHz (Arp et
 * al., EuroS&P 2017). Pure Kotlin, no Android dependencies.
 */
class UltrasonicDetector(
    private val sampleRate: Int,
    private val fftSize: Int = 4096,
    bandLowHz: Double = 17_000.0,
    bandHighHz: Double = 22_000.0,
) {
    val bandLow = bandLowHz
    val bandHigh = min(bandHighHz, sampleRate / 2.0 - 500.0)

    private val hop = fftSize / 2
    private val window = DoubleArray(fftSize) { 0.5 - 0.5 * cos(2 * PI * it / (fftSize - 1)) }
    private val binHz = sampleRate.toDouble() / fftSize
    private val lowBin = (bandLow / binHz).toInt()
    private val highBin = (bandHigh / binHz).toInt()
    private val speechLow = (1_000.0 / binHz).toInt()
    private val speechHigh = (8_000.0 / binHz).toInt()

    /** Per-frame peaks: frame index → list of (bin, snrDb). */
    private val framePeaks = ArrayList<List<Pair<Int, Double>>>()
    /** Per-frame levels of every bin in the band, to see whether a tone really stopped between two peaks. */
    private val frameBands = ArrayList<FloatArray>()
    private val bandFloors = ArrayList<Double>()
    private val speechFloors = ArrayList<Double>()
    private val buf = FloatArray(fftSize)
    private var filled = 0

    /** Feed samples (−1..1). Can be called repeatedly with consecutive chunks. */
    fun feed(samples: FloatArray, count: Int = samples.size) {
        var i = 0
        while (i < count) {
            val n = min(count - i, fftSize - filled)
            System.arraycopy(samples, i, buf, filled, n)
            filled += n; i += n
            if (filled == fftSize) {
                analyseFrame(buf)
                System.arraycopy(buf, hop, buf, 0, fftSize - hop)
                filled = fftSize - hop
            }
        }
    }

    fun feedPcm16(buf: ShortArray, count: Int) = feed(FloatArray(count) { buf[it] / 32768f })

    private fun analyseFrame(x: FloatArray) {
        val re = DoubleArray(fftSize) { x[it] * window[it] }
        val im = DoubleArray(fftSize)
        fft(re, im)
        val mag = DoubleArray(fftSize / 2) { 10 * log10(re[it] * re[it] + im[it] * im[it] + 1e-20) }
        val band = (lowBin..highBin).map { mag[it] }.sorted()
        val floor = band[band.size / 2]
        bandFloors += floor
        frameBands += FloatArray(highBin - lowBin + 1) { mag[lowBin + it].toFloat() }
        speechFloors += (speechLow..speechHigh).map { mag[it] }.sorted().let { it[it.size / 2] }
        val localHalfBins = max(6, (LOCAL_FLOOR_HZ / binHz).toInt())
        val peaks = ArrayList<Pair<Int, Double>>()
        for (b in (lowBin + 2)..(highBin - 2)) {
            val v = mag[b]
            if (v < mag[b - 1] || v < mag[b + 1]) continue
            // Local rolling noise floor (±LOCAL_FLOOR_HZ) so sloped/shaped spectra don't cause false peaks.
            val lo = max(lowBin, b - localHalfBins)
            val hi = min(highBin, b + localHalfBins)
            val localSamples = ArrayList<Double>(hi - lo + 1)
            for (k in lo..hi) {
                if (k < b - 1 || k > b + 1) localSamples += mag[k]
            }
            val localFloor = if (localSamples.isEmpty()) floor else {
                localSamples.sort()
                localSamples[localSamples.size / 2]
            }
            if (v - localFloor < MIN_SNR_DB) continue
            // Narrow: a tone, not broadband noise / a click (which lifts everything nearby).
            val side = max(mag.getOrElse(b - 6) { v }, mag.getOrElse(b + 6) { v })
            if (v - side < NARROW_DB) continue
            peaks += b to (v - localFloor)
        }
        framePeaks += peaks
    }

    private class Track(var centre: Double, val hits: MutableList<Int>, var maxSnr: Double, var sum: Double, var n: Int)

    /**
     * The frames a tone was on. A whine close to the detection level drops below it now and then; those frames
     * still count as on, or one steady tone would look like many bursts.
     */
    private fun framesOn(t: Track): List<Int> {
        val hit = t.hits.toHashSet()
        val c = Math.round(t.centre).toInt()
        val half = max(6, (LOCAL_FLOOR_HZ / binHz).toInt())
        return (t.hits.first()..t.hits.last()).filter { f ->
            if (f in hit) return@filter true
            val band = frameBands[f]
            var level = -300f
            for (b in max(lowBin, c - TRACK_BINS)..min(highBin, c + TRACK_BINS)) level = max(level, band[b - lowBin])
            val near = band.copyOfRange(max(lowBin, c - half) - lowBin, min(highBin, c + half) - lowBin + 1).apply { sort() }
            level - near[near.size / 2] >= STILL_ON_DB
        }
    }

    /**
     * The most different pitches heard one after another, each held for a few frames with nothing else as loud
     * beside it. Gliding tones and rattling keys don't do that. [ignore] are steady tones playing underneath.
     */
    private fun longestSequence(ignore: List<Track>): Int {
        class Held(val bin: Int, val first: Int, var last: Int, var hits: Int)
        val held = ArrayList<Held>()
        framePeaks.forEachIndexed { f, all ->
            val peaks = all.filter { (bin, snr) ->
                ignore.none { val hz = abs(it.centre - bin) * binHz; hz <= MERGE_HZ || (hz <= SIDEBAND_HZ && it.maxSnr - snr >= SIDEBAND_DB) }
            }
            val top = peaks.maxByOrNull { it.second } ?: return@forEachIndexed
            if (peaks.any { abs(it.first - top.first) > TRACK_BINS && top.second - it.second < SOLO_DB }) return@forEachIndexed
            val cur = held.lastOrNull()
            if (cur != null && f - cur.last <= 2 && abs(cur.bin - top.first) <= 2) { cur.last = f; cur.hits++ }
            else held += Held(top.first, f, f, 1)
        }
        var best = 0
        var prev: Held? = null
        val pitches = ArrayList<Int>()
        for (h in held) {
            if (h.hits < HELD_FRAMES) continue
            val p = prev
            if (p == null || h.first - p.last > SEQUENCE_GAP_FRAMES || abs(h.bin - p.bin) * binHz < STEP_HZ) pitches.clear()
            if (pitches.none { abs(it - h.bin) * binHz < STEP_HZ }) pitches += h.bin
            best = max(best, pitches.size)
            prev = h
        }
        return if (best >= MIN_SEQUENCE) best else 0
    }

    fun result(): UltrasonicResult {
        val frames = framePeaks.size
        // Group peaks into pitch tracks (bins within ±TRACK_BINS of each other).
        val tracks = ArrayList<Track>()
        framePeaks.forEachIndexed { f, peaks ->
            peaks.forEach { (bin, snr) ->
                val t = tracks.firstOrNull { abs(it.centre - bin) <= TRACK_BINS }
                if (t == null) tracks += Track(bin.toDouble(), mutableListOf(f), snr, bin.toDouble(), 1)
                else {
                    if (t.hits.last() != f) t.hits += f
                    t.maxSnr = max(t.maxSnr, snr); t.sum += bin; t.n++; t.centre = t.sum / t.n
                }
            }
        }
        // Merge slowly drifting tracks within ±MERGE_HZ so a steady TV/charger whine that wanders
        // in pitch stays one track instead of splitting into two alternating-looking halves.
        while (tracks.size >= 2) {
            var bestI = -1; var bestJ = -1; var bestDist = Double.MAX_VALUE
            for (i in tracks.indices) for (j in i + 1 until tracks.size) {
                val distHz = abs(tracks[i].centre - tracks[j].centre) * binHz
                if (distHz <= MERGE_HZ && distHz < bestDist) {
                    bestDist = distHz; bestI = i; bestJ = j
                }
            }
            if (bestI < 0) break
            val a = tracks[bestI]; val b = tracks[bestJ]
            val mergedHits = (a.hits + b.hits).distinct().sorted().toMutableList()
            val totalN = a.n + b.n
            val mergedSum = a.sum + b.sum
            tracks[bestI] = Track(mergedSum / totalN, mergedHits, max(a.maxSnr, b.maxSnr), mergedSum, totalN)
            tracks.removeAt(bestJ)
        }
        val minFrames = max(3, (frames * MIN_PRESENCE).toInt())
        val present = tracks.filter { it.hits.size >= minFrames }
        // A loud tone drags faint flickering side tones along (speaker / amplifier distortion, AGC);
        // those are part of it, not separate beacons. Measured on a ZTE next to a laptop speaker:
        // a +65 dB steady 19 kHz tone came with +19–23 dB spurs within ±0.5 kHz.
        fun ownTone(t: Track) = present.none { o -> o !== t && abs(o.centre - t.centre) * binHz <= SIDEBAND_HZ && o.maxSnr - t.maxSnr >= SIDEBAND_DB }
        val real = present.filter(::ownTone)
        val shortTone = tracks.any { it.hits.size < minFrames && longestRun(it.hits) >= HELD_FRAMES && ownTone(it) }
        // FSK-style: two or more non-steady tones that mostly don't sound in the same frames and
        // genuinely switch back and forth at least MIN_ALT_TRANSITIONS times.
        val on = real.associateWith { framesOn(it) }
        val nonSteady = real.filter { on.getValue(it).size.toDouble() / max(1, frames) < STEADY_PRESENCE }
        val alternatingTracks = HashSet<Track>()
        for (i in nonSteady.indices) for (j in i + 1 until nonSteady.size) {
            val a = nonSteady[i].hits.toSet(); val b = nonSteady[j].hits.toSet()
            val overlap = a.intersect(b).size.toDouble() / min(a.size, b.size)
            if (overlap < 0.3 && countTransitions(a, b) >= MIN_ALT_TRANSITIONS) {
                alternatingTracks += nonSteady[i]
                alternatingTracks += nonSteady[j]
            }
        }
        val alternating = alternatingTracks.isNotEmpty()
        val tones = real.map { t ->
            val hits = on.getValue(t)
            val presence = hits.size.toDouble() / max(1, frames)
            var bursts = 1
            for (i in 1 until hits.size) if (hits[i] - hits[i - 1] > GAP_FRAMES) bursts++
            val baseKind = when {
                presence >= STEADY_PRESENCE && bursts <= 2 -> ToneKind.STEADY
                bursts >= MIN_BURSTS -> ToneKind.BEACON_LIKE
                else -> ToneKind.BRIEF
            }
            val kind = if (t in alternatingTracks && baseKind == ToneKind.BRIEF) ToneKind.BEACON_LIKE else baseKind
            UltrasonicTone(t.centre * binHz, t.maxSnr, presence, bursts, kind)
        }.sortedByDescending { it.snrDb }

        return UltrasonicResult(
            tones, frames, sampleRate, bandLow, bandHigh,
            bandFloors.sorted().let { if (it.isEmpty()) 0.0 else it[it.size / 2] },
            speechFloors.sorted().let { if (it.isEmpty()) 0.0 else it[it.size / 2] },
            alternating,
            longestSequence(real - nonSteady.toSet()),
            shortTone = shortTone,
        )
    }

    /** The most frames in a row in [frames], which are in order. */
    private fun longestRun(frames: List<Int>): Int {
        var run = 1
        var best = 1
        for (i in 1 until frames.size) {
            run = if (frames[i] == frames[i - 1] + 1) run + 1 else 1
            best = max(best, run)
        }
        return best
    }

    private fun countTransitions(aFrames: Set<Int>, bFrames: Set<Int>): Int {
        val timeline = (aFrames union bFrames).sorted()
        var last = 0
        var transitions = 0
        for (f in timeline) {
            val inA = f in aFrames
            val inB = f in bFrames
            val cur = when {
                inA && !inB -> 1
                inB && !inA -> 2
                else -> continue
            }
            if (last != 0 && cur != last) transitions++
            last = cur
        }
        return transitions
    }

    companion object {
        const val MIN_SNR_DB = 15.0
        const val NARROW_DB = 8.0
        const val LOCAL_FLOOR_HZ = 500.0
        const val TRACK_BINS = 3
        const val MERGE_HZ = 100.0
        const val MIN_ALT_TRANSITIONS = 4
        /** A tone must be in at least this share of frames (or 3 frames) to be listed. */
        const val MIN_PRESENCE = 0.04
        const val STEADY_PRESENCE = 0.9
        /** Frames of silence that split one burst from the next (~0.17 s at 48 kHz / 4096 / 50 %). */
        const val GAP_FRAMES = 2
        const val MIN_BURSTS = 3
        /** Between two peaks of one tone, a level this far above the noise means it never stopped. */
        const val STILL_ON_DB = 9.0
        /** A run of pitches: at least this many, each at least [HELD_FRAMES] frames (~0.2 s) and [STEP_HZ] apart. */
        const val MIN_SEQUENCE = 4
        const val HELD_FRAMES = 4
        const val STEP_HZ = 55.0
        const val SEQUENCE_GAP_FRAMES = 6
        const val SOLO_DB = 6.0
        /** Tones this much weaker than a neighbour within [SIDEBAND_HZ] are treated as its side products. */
        const val SIDEBAND_DB = 25.0
        const val SIDEBAND_HZ = 1_500.0

        /** In-place iterative radix-2 FFT. */
        fun fft(re: DoubleArray, im: DoubleArray) {
            val n = re.size
            var j = 0
            for (i in 1 until n) {
                var bit = n shr 1
                while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
                j = j xor bit
                if (i < j) { var t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t }
            }
            var len = 2
            while (len <= n) {
                val ang = -2 * PI / len
                val wr = cos(ang); val wi = sin(ang)
                var i = 0
                while (i < n) {
                    var cr = 1.0; var ci = 0.0
                    for (k in 0 until len / 2) {
                        val ur = re[i + k]; val ui = im[i + k]
                        val vr = re[i + k + len / 2] * cr - im[i + k + len / 2] * ci
                        val vi = re[i + k + len / 2] * ci + im[i + k + len / 2] * cr
                        re[i + k] = ur + vr; im[i + k] = ui + vi
                        re[i + k + len / 2] = ur - vr; im[i + k + len / 2] = ui - vi
                        val ncr = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = ncr
                    }
                    i += len
                }
                len = len shl 1
            }
        }
    }
}
