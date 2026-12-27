package com.ndev.calmit

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin

/**
 * Turns the audio that Calmit itself is playing into frequency bands. It reads the player's own
 * samples, so no microphone permission is needed.
 *
 * Samples arrive before they are heard, so results wait in a queue until their time comes.
 */
@OptIn(UnstableApi::class)
object Spectrum : TeeAudioProcessor.AudioBufferSink {
    const val BANDS = 48
    private const val SIZE = 2048
    private const val HOP = 1024
    private const val MAX_QUEUE = 400

    private class Frame(val timeMs: Double, val bands: FloatArray)

    private val lock = Any()
    private val queue = ArrayDeque<Frame>()
    private var generation = 0

    // Audio thread only
    private var rate = 44100
    private var channels = 2
    private var encoding = C.ENCODING_PCM_16BIT
    private val ring = FloatArray(SIZE)
    private var ringPos = 0
    private var sinceHop = 0
    private var frames = 0L
    private val re = FloatArray(SIZE)
    private val im = FloatArray(SIZE)
    private val window = FloatArray(SIZE) { (0.5 - 0.5 * cos(2 * PI * it / SIZE)).toFloat() }
    private val cosTable = FloatArray(SIZE / 2) { cos(2 * PI * it / SIZE).toFloat() }
    private val sinTable = FloatArray(SIZE / 2) { sin(2 * PI * it / SIZE).toFloat() }

    // UI thread only
    private var seenGeneration = -1
    private var clockMs = 0.0

    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
        rate = sampleRateHz
        channels = channelCount
        this.encoding = encoding
        ring.fill(0f)
        ringPos = 0
        sinceHop = 0
        frames = 0
        synchronized(lock) {
            queue.clear()
            generation++
        }
    }

    override fun handleBuffer(buffer: ByteBuffer) {
        val data = buffer.asReadOnlyBuffer().order(ByteOrder.nativeOrder())
        val isFloat = encoding == C.ENCODING_PCM_FLOAT
        if (!isFloat && encoding != C.ENCODING_PCM_16BIT) return
        val frameBytes = channels * if (isFloat) 4 else 2
        while (data.remaining() >= frameBytes) {
            var sum = 0f
            repeat(channels) { sum += if (isFloat) data.float else data.short / 32768f }
            ring[ringPos] = sum / channels
            ringPos = (ringPos + 1) % SIZE
            frames++
            if (++sinceHop == HOP) {
                sinceHop = 0
                analyse()
            }
        }
    }

    private fun analyse() {
        for (i in 0 until SIZE) {
            re[i] = ring[(ringPos + i) % SIZE] * window[i]
            im[i] = 0f
        }
        fft()
        val bands = FloatArray(BANDS)
        val hzPerBin = rate.toFloat() / SIZE
        for (b in 0 until BANDS) {
            val from = (LOW_HZ * RANGE.pow(b / BANDS.toFloat()) / hzPerBin).toInt().coerceIn(1, SIZE / 2 - 1)
            val to = (LOW_HZ * RANGE.pow((b + 1) / BANDS.toFloat()) / hzPerBin).toInt().coerceIn(from, SIZE / 2 - 1)
            var peak = 0f
            for (i in from..to) peak = maxOf(peak, hypot(re[i], im[i]))
            // 0 dB is a full-scale tone. High notes are naturally quieter, so lift them a little.
            val db = 20 * log10(peak / (SIZE / 4) + 1e-7f) + 18f * b / BANDS
            bands[b] = ((db + 55f) / 50f).coerceIn(0f, 1f)
        }
        val time = (frames - SIZE / 2) * 1000.0 / rate
        synchronized(lock) {
            queue.addLast(Frame(time, bands))
            if (queue.size > MAX_QUEUE) queue.removeFirst()
        }
    }

    private fun fft() {
        var j = 0
        for (i in 1 until SIZE) {
            var bit = SIZE shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val t = re[i]; re[i] = re[j]; re[j] = t
            }
        }
        var len = 2
        while (len <= SIZE) {
            val half = len / 2
            val step = SIZE / len
            for (start in 0 until SIZE step len) {
                for (k in 0 until half) {
                    val wr = cosTable[k * step]
                    val wi = -sinTable[k * step]
                    val a = start + k
                    val b = a + half
                    val xr = re[b] * wr - im[b] * wi
                    val xi = re[b] * wi + im[b] * wr
                    re[b] = re[a] - xr; im[b] = im[a] - xi
                    re[a] += xr; im[a] += xi
                }
            }
            len *= 2
        }
    }

    /** Copies the bands being heard right now into [out]. Call once per drawn frame. */
    fun read(elapsedMs: Double, playing: Boolean, out: FloatArray) {
        synchronized(lock) {
            if (seenGeneration != generation) {
                seenGeneration = generation
                clockMs = 0.0
            }
            if (!playing) {
                out.fill(0f)
                return
            }
            val newest = queue.lastOrNull()
            if (newest != null) clockMs = minOf(clockMs + elapsedMs, newest.timeMs)
            while (queue.size > 1 && queue[1].timeMs <= clockMs) queue.removeFirst()
            queue.firstOrNull()?.bands?.copyInto(out) ?: out.fill(0f)
        }
    }

    private const val LOW_HZ = 45f
    private const val RANGE = 300f // up to 13.5 kHz
}
