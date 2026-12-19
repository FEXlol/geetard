package com.example.nylon

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.tanh
import kotlin.random.Random

/** Karplus-Strong plucked string synth, voiced to sound like nylon (dark, fast-decaying highs). */
class GuitarSynth {
    private val sr = 44100
    private class Cmd(val s: Int, val freq: Double, val vel: Float)

    private class Voice {
        val buf = FloatArray(4096)
        var n = 1; var idx = 0
        var prev = 0f; var apX = 0f; var apY = 0f
        var c = 0f; var decay = 0.99f; var b = 0.55f
        var env = 0f; var age = 0
        var active = false

        fun pluck(sr: Int, freqIn: Double, vel: Float) {
            val f = freqIn.coerceIn(30.0, 4000.0)
            b = 0.55f                                   // lower = darker (nylon)
            val p = sr / f
            val d = p - (1.0 - b)                       // compensate loop-filter delay
            var nn = floor(d).toInt()
            var frac = d - nn
            if (frac < 0.5) { nn -= 1; frac += 1.0 }    // keep allpass in its stable/accurate range
            n = nn.coerceIn(2, buf.size)
            c = ((1.0 - frac) / (1.0 + frac)).toFloat()
            decay = 0.5.pow(1.0 / (f * 1.9)).coerceAtMost(0.99995).toFloat()
            // excitation: low-passed noise, DC removed
            var lp = 0f; var sum = 0f
            for (i in 0 until n) {
                lp += 0.35f * ((Random.nextFloat() * 2f - 1f) - lp)
                buf[i] = lp; sum += lp
            }
            val mean = sum / n
            for (i in 0 until n) buf[i] = (buf[i] - mean) * 2.2f * vel
            idx = 0; prev = 0f; apX = 0f; apY = 0f; env = 0f; age = 0; active = true
        }

        fun next(): Float {
            val out = buf[idx]
            val lp = (b * out + (1f - b) * prev) * decay
            prev = out
            val y = c * lp + apX - c * apY
            apX = lp; apY = y
            buf[idx] = y
            if (++idx >= n) idx = 0
            env = env * 0.9995f + abs(out) * 0.0005f
            if (++age > 4000 && env < 2e-5f) active = false
            return out
        }
    }

    private val voices = Array(6) { Voice() }
    private val queue = ConcurrentLinkedQueue<Cmd>()
    @Volatile private var running = false
    private var thread: Thread? = null

    fun pluck(string: Int, freq: Double, vel: Float) { queue.add(Cmd(string, freq, vel)) }

    @Synchronized fun start() {
        if (running) return
        running = true
        thread = Thread {
            val minBuf = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
            val track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(sr)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(max(minBuf, 512 * 4))
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .build()
            track.play()
            val out = FloatArray(256)
            while (running) {
                while (true) { val c = queue.poll() ?: break; voices[c.s].pluck(sr, c.freq, c.vel) }
                for (i in out.indices) {
                    var s = 0f
                    for (v in voices) if (v.active) s += v.next()
                    out[i] = tanh(s * 0.7f)
                }
                track.write(out, 0, out.size, AudioTrack.WRITE_BLOCKING)
            }
            track.stop(); track.release()
        }.also { it.priority = Thread.MAX_PRIORITY; it.start() }
    }

    @Synchronized fun stop() { running = false; thread?.join(500); thread = null }
}
