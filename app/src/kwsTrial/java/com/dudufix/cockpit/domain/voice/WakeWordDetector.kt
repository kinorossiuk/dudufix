package com.dudufix.cockpit.domain.voice

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin

/**
 * Streaming, standalone "픽스" / "픽스야" detector. One instance per microphone session.
 * tools/kws/train.py exports a temporal CNN with batch normalization folded into
 * its weights. No microphone data or intermediate features are written to disk.
 */
internal class WakeWordDetector(model: ByteArray, diagnostics: WakeMonitor? = null) {
    private val monitor = diagnostics?.let { Monitor(it) }
    private val threshold: Float
    private val layers: List<Layer>
    private val output: FloatArray
    private val spectrum = Spectrum()
    private val overlap = FloatArray(FFT)
    private val mel = Array(BLOCKS * 2) { FloatArray(BANDS) }
    private val energy = FloatArray(BLOCKS)
    private val logMel = Array(FRAMES) { FloatArray(BANDS) }
    private val means = FloatArray(BANDS)
    private val input = FloatArray(STEPS * BANDS)
    private var next = 0
    private var phase = 0
    private val history = VoiceAudioHistory(60 * FFT)
    private var hits = 0
    private var candidates = 0
    private var cooldown = 0
    private val endpoint = WakeEndpoint()

    init {
        val data = ByteBuffer.wrap(model).order(ByteOrder.LITTLE_ENDIAN)
        require(data.int == 0x31595846) // FXY1
        threshold = data.float
        require(threshold.isFinite())
        val weights = data.asFloatBuffer()
        fun floats(n: Int) = FloatArray(n).also { weights.get(it) }
        var width = BANDS
        var steps = STEPS
        layers = listOf(48, 64, 64, 64).map { size ->
            steps /= 2
            Layer(width, size, floats(size * KERNEL * width), floats(size), FloatArray(steps * size))
                .also { width = size }
        }
        output = floats(2 * width + 1)
        require(!weights.hasRemaining() && data.remaining() % 4 == 0)
    }

    fun reset() {
        monitor?.reset()
        next = 0
        phase = 0
        hits = 0
        candidates = 0
        cooldown = 0
        endpoint.reset()
        history.reset()
        overlap.fill(0f)
        energy.fill(0f)
        mel.forEach { it.fill(0f) }
    }

    fun directSamples(): FloatArray = history.recent()

    /** Accept 32 ms of mono 16 kHz PCM. Reuse both 16 ms hops on the next pass. */
    fun accept(block: FloatArray): WakeDecision {
        require(block.size == FFT)
        history.append(block)
        block.copyInto(overlap, FFT / 2, 0, FFT / 2)
        spectrum.compute(overlap, mel[next * 2])
        energy[next] = spectrum.compute(block, mel[next * 2 + 1])
        block.copyInto(overlap, 0, FFT / 2)
        next = (next + 1) % BLOCKS
        if (++phase < 4) return WakeDecision.Wait
        phase = 0
        var peak = 0f
        var tail = 0f
        var floor = Float.POSITIVE_INFINITY
        for (i in 0 until BLOCKS) {
            val power = energy[(next + i) % BLOCKS]
            peak = maxOf(peak, power)
            if (i >= BLOCKS - 13) {
                tail = maxOf(tail, power)
                floor = minOf(floor, power)
            }
        }
        // Require two adjacent matches and a further 512 ms to rule out continuing speech.
        // Compare speech-band energy so a low engine rumble need not stop first.
        val strong = hits and 3 == 3
        val quiet = endpoint.observe(peak, tail, floor, strong)
        val weak = candidates and 3 == 3
        val score = if (peak > 0f) score() else Float.NEGATIVE_INFINITY
        hits = (hits ushr 1) or (if (score >= threshold) SCORE_BIT else 0)
        candidates = (candidates ushr 1) or (if (score >= VERIFY_THRESHOLD) SCORE_BIT else 0)
        if (cooldown > 0) cooldown--
        monitor?.observe(score, threshold, quiet, strong, weak, cooldown)
        if (quiet && strong) return WakeDecision.Accept
        if (quiet && weak && cooldown == 0) {
            // Do not transcribe multiple overlapping windows of the same candidate.
            cooldown = 16
            return WakeDecision.Verify(history.recent())
        }
        return WakeDecision.Wait
    }

    /** Observe the existing decision without changing the detector or logging every frame. */
    private class Monitor(private val trace: WakeMonitor) {
        private val previous = FloatArray(SCORE_HISTORY) { Float.NEGATIVE_INFINITY }
        private var windows = 0
        private var noEnergy = 0
        private var below = 0
        private var single = 0
        private var continuing = 0
        private var suppressed = 0
        private var best = Float.NEGATIVE_INFINITY

        fun observe(score: Float, threshold: Float, quiet: Boolean, strong: Boolean, weak: Boolean, cooldown: Int) {
            // Bits 0 and 1 correspond to the oldest two entries in the score history.
            if (score.isFinite()) best = maxOf(best, score) else noEnergy++
            when {
                (strong || weak) && !quiet -> continuing++
                quiet && (strong || (weak && cooldown == 0)) ->
                    trace.candidate(previous[0], previous[1], threshold, direct = strong)
                weak -> suppressed++
                previous[0] >= VERIFY_THRESHOLD -> single++
                previous[0].isFinite() -> below++
            }
            previous.copyInto(previous, startIndex = 1)
            previous[previous.lastIndex] = score
            if (++windows == 469) flush() // approximately one minute of standby audio
        }

        fun reset() {
            flush()
            previous.fill(Float.NEGATIVE_INFINITY)
        }

        private fun flush() {
            if (windows == 0) return
            trace.standby(windows, noEnergy, below, single, continuing, suppressed, best, VERIFY_THRESHOLD)
            windows = 0
            noEnergy = 0
            below = 0
            single = 0
            continuing = 0
            suppressed = 0
            best = Float.NEGATIVE_INFINITY
        }
    }

    private fun score(): Float {
        // The first overlap straddles the left boundary of the 1.472 s window.
        val start = next * 2 + 1
        var floor = 1e-15f
        for (i in 0 until FRAMES) {
            for (value in mel[(start + i) % mel.size]) floor = maxOf(floor, value * 1e-6f)
        }
        means.fill(0f)
        for (i in 0 until FRAMES) {
            val frame = mel[(start + i) % mel.size]
            for (b in 0 until BANDS) {
                val value = ln(maxOf(floor, frame[b]))
                logMel[i][b] = value
                means[b] += value
            }
        }
        for (i in 0 until STEPS) {
            val position = i * (FRAMES - 1).toFloat() / (STEPS - 1)
            val left = position.toInt()
            val frac = position - left
            val a = logMel[left]
            val b = logMel[minOf(left + 1, FRAMES - 1)]
            for (j in 0 until BANDS) {
                input[i * BANDS + j] = (a[j] + (b[j] - a[j]) * frac - means[j] / FRAMES) * .25f
            }
        }
        var x = input
        for (layer in layers) x = layer.apply(x)
        val channels = layers.last().size
        val length = x.size / channels
        var result = output.last()
        for (channel in 0 until channels) {
            var sum = 0f
            var max = 0f
            for (step in 0 until length) {
                val value = x[step * channels + channel]
                sum += value
                max = maxOf(max, value)
            }
            result += sum / length * output[channel] + max * output[channel + channels]
        }
        return result
    }

    private class Layer(
        val width: Int, val size: Int, val kernel: FloatArray, val bias: FloatArray, val out: FloatArray
    ) {
        fun apply(x: FloatArray): FloatArray {
            for (step in 0 until out.size / size) {
                val from = (2 * step - KERNEL / 2) * width
                val first = maxOf(0, from)
                val end = minOf(from + KERNEL * width, x.size)
                for (channel in 0 until size) {
                    var value = bias[channel]
                    var weight = channel * KERNEL * width + first - from
                    for (i in first until end) value += x[i] * kernel[weight++]
                    out[step * size + channel] = maxOf(0f, value)
                }
            }
            return out
        }
    }

    private companion object {
        const val VERIFY_THRESHOLD = -1f
        const val SCORE_HISTORY = 5
        const val SCORE_BIT = 1 shl (SCORE_HISTORY - 1)
        const val BLOCKS = 46
        const val FRAMES = BLOCKS * 2 - 1
        const val STEPS = 96
        const val KERNEL = 5
    }
}

// A steady fan can mask the end of the word. Never relax the gate for a weak
// candidate or when the last 416 ms contain an energy burst from a new syllable.
internal fun wakeTailQuiet(peak: Float, tail: Float, floor: Float, strong: Boolean): Boolean =
    peak > 0f && (tail < peak * .12f || (strong && tail < peak * .18f && tail < floor * 2.8f))

/** Compare three overlapping 416 ms tails. A strong pair may end in background sound
 * already present 1.792 s earlier. A fresh syllable after a quiet lead-in still blocks it. */
internal class WakeEndpoint {
    private val tails = FloatArray(14)
    private var next = 0
    private var lastPeak = 0f
    private var earlierPeak = 0f
    private var quiet = 0
    private var steady = 0

    fun reset() {
        tails.fill(0f)
        next = 0
        lastPeak = 0f
        earlierPeak = 0f
        quiet = 0
        steady = 0
    }

    fun observe(peak: Float, tail: Float, floor: Float, strong: Boolean): Boolean {
        val before = tails[next]
        val end = maxOf(tail, tails[(next + tails.size - 1) % tails.size], tails[(next + tails.size - 2) % tails.size])
        val background = before < earlierPeak * .75f && end < earlierPeak * .30f && end < before * 2.5f
        tails[next] = tail
        next = (next + 1) % tails.size
        earlierPeak = lastPeak
        lastPeak = peak
        quiet = ((quiet shl 1) or if (wakeTailQuiet(peak, tail, floor, false)) 1 else 0) and 7
        steady = ((steady shl 1) or if (wakeTailQuiet(peak, tail, floor, true)) 1 else 0) and 7
        return quiet == 7 || (strong && (steady == 7 || background))
    }
}

private const val FFT = 512
private const val BANDS = 40

/** Hann window, radix-2 FFT and triangular Mel filters matching tools/kws/audio.py. */
private class Spectrum {
    private val real = FloatArray(FFT)
    private val imag = FloatArray(FFT)
    private val window = FloatArray(FFT) { (.5 - .5 * cos(2 * PI * it / (FFT - 1))).toFloat() }
    private val reverse = IntArray(FFT) { Integer.reverse(it) ushr (32 - Integer.numberOfTrailingZeros(FFT)) }
    private val cosine = FloatArray(FFT / 2) { cos(-2 * PI * it / FFT).toFloat() }
    private val sine = FloatArray(FFT / 2) { sin(-2 * PI * it / FFT).toFloat() }
    private val low = IntArray(FFT / 2 + 1)
    private val fraction = FloatArray(low.size)

    init {
        val edges = DoubleArray(BANDS + 2) { 800 * (8300.0 / 800).pow(it.toDouble() / (BANDS + 1)) - 700 }
        for (i in low.indices) {
            val hz = 16000.0 * i / FFT
            val j = edges.indexOfLast { it <= hz }
            low[i] = j - 1
            if (j in 0..BANDS) fraction[i] = ((hz - edges[j]) / (edges[j + 1] - edges[j])).toFloat()
            else low[i] = BANDS
        }
    }

    fun compute(x: FloatArray, bands: FloatArray): Float {
        imag.fill(0f)
        for (i in x.indices) real[reverse[i]] = x[i] * window[i]
        var half = 1
        while (half < FFT) {
            val stride = FFT / (2 * half)
            for (base in 0 until FFT step 2 * half) {
                for (i in base until base + half) {
                    val j = i + half
                    val k = (i - base) * stride
                    val re = real[j] * cosine[k] - imag[j] * sine[k]
                    val im = real[j] * sine[k] + imag[j] * cosine[k]
                    real[j] = real[i] - re
                    imag[j] = imag[i] - im
                    real[i] += re
                    imag[i] += im
                }
            }
            half *= 2
        }
        var energy = 0f
        bands.fill(0f)
        for (i in low.indices) {
            val power = real[i] * real[i] + imag[i] * imag[i]
            if (i in 10..119) energy += power
            val j = low[i]
            if (j in bands.indices) bands[j] += power * (1 - fraction[i])
            if (j + 1 in bands.indices) bands[j + 1] += power * fraction[i]
        }
        return energy
    }
}
