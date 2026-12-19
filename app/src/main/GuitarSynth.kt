package com.example.nylon

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tanh

/**
 * Plucked-string synth (Karplus-Strong) tuned for a clean nylon sound:
 *  - smooth triangular "plucked string" start instead of noise, so notes have clear pitch
 *  - strong, linear-phase loop damping on bass strings so they stay warm instead of buzzy
 *  - small body resonances + gentle top roll-off
 */
class GuitarSynth {
    private val sr = 44100
    private class Cmd(val s: Int, val freq: Double, val vel: Float, var wait: Int)

    private class Biquad(f0: Double, q: Double, sr: Int) {
        val b0: Float; val b2: Float; val a1: Float; val a2: Float
        var z1 = 0f; var z2 = 0f
        init {
            val w = 2 * PI * f0 / sr
            val al = sin(w) / (2 * q)
            val a0 = 1 + al
            b0 = (al / a0).toFloat(); b2 = (-al / a0).toFloat()
            a1 = (-2 * cos(w) / a0).toFloat(); a2 = ((1 - al) / a0).toFloat()
        }
        fun process(x: Float): Float {
            val y = b0 * x + z1
            z1 = -a1 * y + z2
            z2 = b2 * x - a2 * y
            return y
        }
    }

    private class Voice {
        val buf = FloatArray(4096)
        var n = 1; var idx = 0
        var prev1 = 0f; var prev2 = 0f
        var apX = 0f; var apY = 0f
        var c = 0f; var decay = 0.99f; var a = 0.2f
        var env = 0f; var age = 0
        var active = false

        fun pluck(sr: Int, freqIn: Double, vel: Float) {
            val f = freqIn.coerceIn(30.0, 4000.0)
            val t = ((f - 80.0) / 900.0).coerceIn(0.0, 1.0)
            a = (0.24 - 0.18 * t).toFloat()                       // more smoothing on bass = warmer
            val halfLife = 1.4 + 1.2 * ((300.0 - f) / 220.0).coerceIn(0.0, 1.0)
            decay = 0.5.pow(1.0 / (f * halfLife)).coerceAtMost(0.99995).toFloat()
            val d = sr / f - 1.0                                  // 3-tap filter delays exactly 1 sample
            var nn = floor(d).toInt()
            var frac = d - nn
            if (frac < 0.5) { nn -= 1; frac += 1.0 }
            n = nn.coerceIn(2, buf.size)
            c = ((1.0 - frac) / (1.0 + frac)).toFloat()
            // excitation: triangular displacement, plucked ~17% along the string
            val pp = 0.17f
            var sum = 0f
            for (i in 0 until n) {
                val x = i.toFloat() / n
                buf[i] = if (x < pp) x / pp else (1f - x) / (1f - pp)
                sum += buf[i]
            }
            val mean = sum / n
            for (i in 0 until n) buf[i] = (buf[i] - mean) * 2.2f * vel
            repeat(2) {                                           // round off the sharp corner (soft fingertip)
                var pv = buf[n - 1]
                for (i in 0 until n) {
                    val cu = buf[i]; val nx = buf[(i + 1) % n]
                    buf[i] = 0.25f * pv + 0.5f * cu + 0.25f * nx
                    pv = cu
                }
            }
            idx = 0; prev1 = 0f; prev2 = 0f; apX = 0f; apY = 0f; env = 0f; age = 0; active = true
        }

        fun next(): Float {
            val out = buf[idx]
            val lp = (a * (out + prev2) + (1f - 2f * a) * prev1) * decay
            prev2 = prev1; prev1 = out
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

    fun pluck(string: Int, freq: Double, vel: Float, delayMs: Float = 0f) {
        queue.add(Cmd(string, freq, vel, (delayMs * sr / 1000f).toInt()))
    }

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
            val body1 = Biquad(105.0, 7.0, sr)
            val body2 = Biquad(200.0, 6.0, sr)
            var lpState = 0f
            val pending = ArrayList<Cmd>()
            val out = FloatArray(256)
            while (running) {
                while (true) {
                    val c = queue.poll() ?: break
                    if (c.wait <= 0) voices[c.s].pluck(sr, c.freq, c.vel) else pending.add(c)
                }
                for (i in out.indices) {
                    if (pending.isNotEmpty()) {
                        for (k in pending.indices.reversed()) {
                            val c = pending[k]
                            if (--c.wait <= 0) { voices[c.s].pluck(sr, c.freq, c.vel); pending.removeAt(k) }
                        }
                    }
                    var s = 0f
                    for (v in voices) if (v.active) s += v.next()
                    val m = s + 0.45f * body1.process(s) + 0.25f * body2.process(s)
                    lpState += 0.55f * (m - lpState)              // gentle top roll-off (~5 kHz)
                    out[i] = tanh(lpState * 0.7f)
                }
                track.write(out, 0, out.size, AudioTrack.WRITE_BLOCKING)
            }
            track.stop(); track.release()
        }.also { it.priority = Thread.MAX_PRIORITY; it.start() }
    }

    @Synchronized fun stop() { running = false; thread?.join(500); thread = null }
}
