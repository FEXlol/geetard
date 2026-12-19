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
import kotlin.math.sqrt
import kotlin.math.tanh
import kotlin.random.Random

/**
 * Plucked nylon-string model (Karplus-Strong, tuned against a Python prototype: all notes within 1 cent):
 *  - each string = two slightly detuned loops (natural shimmer / beating)
 *  - loop damping is solved per note so upper harmonics always die out at a guitar-like rate
 *    (this is what makes the bass warm instead of "stringy")
 *  - pluck = soft finger shape + a little noise with a pluck-position comb, plus a tiny nail click
 *  - output goes through guitar-body resonances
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

    private class Loop {
        val buf = FloatArray(4096)
        val tmp = FloatArray(4096)
        var n = 2; var idx = 0
        var lpPrev = 0f; var apX = 0f; var apY = 0f
        var c = 0f; var g = 0f; var decay = 0.99f

        fun pluck(sr: Int, f: Double, vel: Float) {
            // one-pole loop filter strength chosen so harmonic #10 fades at ~12 dB-ish per second regardless of pitch
            val k = f * f * f * (2 * PI / sr).pow(2)
            val x = 0.24 / k
            val gg = if (x < 1e-4) 0.0 else ((2 * x + 1) - sqrt(4 * x + 1)) / (2 * x)
            g = gg.coerceIn(0.0, 0.6).toFloat()                   // cap: above this the bass loses everything but its fundamental (mushy/"loose")
            val d = sr / f - g / (1.0 - g)                        // compensate the filter's low-frequency delay
            var nn = floor(d).toInt()
            var frac = d - nn
            if (frac < 0.5) { nn -= 1; frac += 1.0 }
            n = nn.coerceIn(2, buf.size)
            c = ((1.0 - frac) / (1.0 + frac)).toFloat()
            val halfLife = 1.1 + 0.9 * ((400.0 - f) / 320.0).coerceIn(0.0, 1.0)   // bass rings ~2 s max (was ~3 s)
            decay = 0.5.pow(1.0 / (f * halfLife)).coerceAtMost(0.99995).toFloat()

            // excitation: triangular finger shape (plucked ~16% along the string), softened
            val pp = 0.16f
            for (i in 0 until n) {
                val xx = i.toFloat() / n
                buf[i] = if (xx < pp) xx / pp else (1f - xx) / (1f - pp)
            }
            var pv = buf[n - 1]
            for (i in 0 until n) { val cu = buf[i]; buf[i] = 0.25f * pv + 0.5f * cu + 0.25f * buf[(i + 1) % n]; pv = cu }
            // plus soft noise with a pluck-position comb: the "grain" of the attack
            var lp = 0f
            for (i in 0 until n) { lp += 0.45f * ((Random.nextFloat() * 2f - 1f) - lp); tmp[i] = lp }
            val kk = max(1, (pp * n).toInt())
            val nAmp = 0.25f + 0.55f * vel
            var sum = 0f
            for (i in 0 until n) { buf[i] += nAmp * (tmp[i] - tmp[(i + kk) % n]); sum += buf[i] }
            val mean = sum / n
            var peak = 1e-6f
            for (i in 0 until n) { buf[i] -= mean; peak = max(peak, abs(buf[i])) }
            val scale = vel * 0.9f / peak
            for (i in 0 until n) buf[i] *= scale
            idx = 0; lpPrev = 0f; apX = 0f; apY = 0f
        }

        fun next(): Float {
            val out = buf[idx]
            val lp = (1f - g) * out + g * lpPrev
            lpPrev = lp
            val z = lp * decay
            val y = c * z + apX - c * apY
            apX = z; apY = y
            buf[idx] = y
            if (++idx >= n) idx = 0
            return out
        }
    }

    private class Voice {
        val l1 = Loop(); val l2 = Loop()
        var active = false
        var env = 0f; var age = 0
        var click = 0; var clickLen = 1; var clickAmp = 0f

        fun pluck(sr: Int, f: Double, vel: Float) {
            l1.pluck(sr, f * 1.0010, vel)
            l2.pluck(sr, f * 0.9990, vel)
            env = 0f; age = 0; active = true
            clickLen = (0.004 * sr).toInt(); click = clickLen; clickAmp = 0.10f * vel
        }

        fun next(): Float {
            var o = 0.65f * l1.next() + 0.35f * l2.next()
            if (click > 0) { o += (Random.nextFloat() * 2f - 1f) * clickAmp * click / clickLen; click-- }
            env = env * 0.9995f + abs(o) * 0.0005f
            if (++age > 4000 && env < 2e-5f) active = false
            return o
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
            // classical-guitar body modes: air resonance, top plate, and a few higher plate modes
            val modes = arrayOf(
                Biquad(98.0, 9.0, sr), Biquad(195.0, 8.0, sr), Biquad(290.0, 8.0, sr), Biquad(410.0, 8.0, sr),
                Biquad(520.0, 8.0, sr), Biquad(700.0, 7.0, sr), Biquad(1050.0, 7.0, sr)
            )
            val gains = floatArrayOf(0.3f, 0.35f, 0.3f, 0.25f, 0.2f, 0.15f, 0.1f)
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
                    var m = s
                    for (j in modes.indices) m += gains[j] * modes[j].process(s)
                    lpState += 0.6f * (m - lpState)               // soft top roll-off (~6 kHz)
                    out[i] = tanh(lpState * 0.6f)
                }
                track.write(out, 0, out.size, AudioTrack.WRITE_BLOCKING)
            }
            track.stop(); track.release()
        }.also { it.priority = Thread.MAX_PRIORITY; it.start() }
    }

    @Synchronized fun stop() { running = false; thread?.join(500); thread = null }
}
