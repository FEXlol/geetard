package com.example.nylon

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

val PICKUPS = listOf("Bridge", "Bridge + Mid", "Middle", "Mid + Neck", "Neck")

/** Everything on the electric that the Tune sheet can change. Knobs are 0..1. */
data class ElectricSettings(
    val pickup: Int = 0,
    val volume: Float = 0.8f,
    val tone: Float = 0.8f,
    val drive: Float = 0f,
    val distortion: Float = 0f,
    val reverb: Float = 0.15f,
    val delay: Float = 0f,
    val delayMs: Float = 350f,
    val bass: Float = 0.5f,                    // amp EQ: 0.5 = flat, +-10 dB either way
    val mid: Float = 0.5f,
    val treble: Float = 0.5f,
)

/** A preset is an amp setup. It leaves the guitar's own controls (pickup, volume, tone) where you put them. */
class ElectricPreset(val name: String, val apply: (ElectricSettings) -> ElectricSettings) {
    /** true while every setting it controls is still exactly as the preset left it */
    fun isOn(s: ElectricSettings) = apply(s) == s
}

val ELECTRIC_PRESETS = listOf(
    ElectricPreset("Clean") { it.copy(drive = 0f, distortion = 0f, reverb = 0.15f, delay = 0f, bass = 0.5f, mid = 0.5f, treble = 0.55f) },
    ElectricPreset("Crunch") { it.copy(drive = 0.6f, distortion = 0f, reverb = 0.12f, delay = 0f, bass = 0.55f, mid = 0.6f, treble = 0.55f) },
    ElectricPreset("Lead") { it.copy(drive = 0.5f, distortion = 0.35f, reverb = 0.2f, delay = 0.3f, delayMs = 380f, bass = 0.5f, mid = 0.65f, treble = 0.5f) },
    ElectricPreset("Ambient") { it.copy(drive = 0f, distortion = 0f, reverb = 0.6f, delay = 0.5f, delayMs = 450f, bass = 0.5f, mid = 0.45f, treble = 0.6f) },
)

/** The electric's signal path: pickup -> tone -> volume -> drive -> distortion -> speaker -> delay -> reverb. */
class ElectricFx(private val sr: Int) {
    /** RBJ biquad: 0 = low shelf, 1 = high shelf, 2 = peak, 3 = low-pass */
    private inner class Eq {
        private var b0 = 1f; private var b1 = 0f; private var b2 = 0f; private var a1 = 0f; private var a2 = 0f
        private var z1 = 0f; private var z2 = 0f
        fun set(type: Int, f: Double, db: Double = 0.0, q: Double = 0.707) {
            val a = 10.0.pow(db / 40); val w = 2 * PI * f / sr; val c = cos(w)
            val al = sin(w) / (2 * q); val r = 2 * sqrt(a) * al
            val k = when (type) {
                0 -> doubleArrayOf(a * (a + 1 - (a - 1) * c + r), 2 * a * (a - 1 - (a + 1) * c), a * (a + 1 - (a - 1) * c - r),
                    a + 1 + (a - 1) * c + r, -2 * (a - 1 + (a + 1) * c), a + 1 + (a - 1) * c - r)
                1 -> doubleArrayOf(a * (a + 1 + (a - 1) * c + r), -2 * a * (a - 1 + (a + 1) * c), a * (a + 1 + (a - 1) * c - r),
                    a + 1 - (a - 1) * c + r, 2 * (a - 1 - (a + 1) * c), a + 1 - (a - 1) * c - r)
                2 -> doubleArrayOf(1 + al * a, -2 * c, 1 - al * a, 1 + al / a, -2 * c, 1 - al / a)
                else -> doubleArrayOf((1 - c) / 2, 1 - c, (1 - c) / 2, 1 + al, -2 * c, 1 - al)
            }
            b0 = (k[0] / k[3]).toFloat(); b1 = (k[1] / k[3]).toFloat(); b2 = (k[2] / k[3]).toFloat()
            a1 = (k[4] / k[3]).toFloat(); a2 = (k[5] / k[3]).toFloat()
        }
        fun run(x: Float): Float {
            val y = b0 * x + z1
            z1 = b1 * x - a1 * y + z2
            z2 = b2 * x - a2 * y
            return y
        }
        fun clear() { z1 = 0f; z2 = 0f }
    }

    /** feedback comb with a damped loop; four in parallel plus two all-passes make the reverb */
    private inner class Comb(ms: Double, val feedback: Float) {
        private val buf = FloatArray((ms * sr / 1000).toInt()); private var i = 0; private var lp = 0f
        fun run(x: Float): Float {
            val y = buf[i]
            lp += 0.6f * (y - lp)
            buf[i] = x + lp * feedback
            if (++i == buf.size) i = 0
            return y
        }
        fun clear() { buf.fill(0f); lp = 0f }
    }

    private inner class AllPass(ms: Double) {
        private val buf = FloatArray((ms * sr / 1000).toInt()); private var i = 0
        fun run(x: Float): Float {
            val d = buf[i]
            buf[i] = x + d * 0.5f
            if (++i == buf.size) i = 0
            return d - x
        }
        fun clear() = buf.fill(0f)
    }

    private val bassEq = Eq(); private val midEq = Eq(); private val trebEq = Eq()   // the amp's EQ
    private val low = Eq(); private val mid = Eq(); private val high = Eq()
    private val cab1 = Eq(); private val cab2 = Eq()
    private val pre = Eq(); private val inter = Eq()        // amp front end and the filter between its two gain stages
    private var prevU = 0f; private var prevSrc = 0f
    private val combs = arrayOf(Comb(29.7, 0.80f), Comb(37.1, 0.79f), Comb(41.1, 0.78f), Comb(43.7, 0.77f))
    private val passes = arrayOf(AllPass(5.0), AllPass(1.7))
    private val echo = FloatArray(sr)                       // one second of delay line
    private var echoPos = 0; private var echoLp = 0f; private var echoLen = sr * 0.35f
    private var toneLp = 0f; private var toneK = 1f; private var hpX = 0f; private var hpY = 0f
    private val hpK = exp(-2 * PI * 90 / sr).toFloat()      // keeps the bass tight going into the clipping
    private var current: ElectricSettings? = null
    private var acX = 0f; private var acY = 0f               // the bare strings, heard with the volume right down
    private var acEnv = 0f; private var acPeak = 0f          // its level now, and how loud the last strum was
    private val acEnvK = exp(-1.0 / (0.03 * sr)).toFloat()
    private val acPeakK = exp(-1.0 / (4.0 * sr)).toFloat()
    private val acK = exp(-2 * PI * 1500 / sr).toFloat()     // little bass: a solid body hardly projects any

    init {
        cab1.set(3, 4800.0, q = 0.8); cab2.set(3, 6000.0, q = 0.6)
        pre.set(3, 4500.0); inter.set(3, 3000.0)
    }

    /** call once per chunk; filters are only recalculated when a setting changed */
    fun update(s: ElectricSettings) {
        if (s === current) return
        current = s
        // The recordings are from a bridge pickup; the other positions are voiced from it with EQ.
        // low shelf dB, mid frequency, mid dB, high shelf dB
        val v = when (s.pickup) {
            0 -> doubleArrayOf(0.0, 1000.0, 0.0, 0.0)
            1 -> doubleArrayOf(1.0, 900.0, -6.0, -1.0)      // the in-between "quack": scooped mids
            2 -> doubleArrayOf(3.0, 700.0, 1.5, -6.0)
            3 -> doubleArrayOf(4.0, 800.0, -5.0, -7.0)
            else -> doubleArrayOf(6.0, 500.0, 2.0, -11.0)   // neck: round and dark
        }
        low.set(0, 250.0, v[0]); mid.set(2, v[1], v[2], 0.9); high.set(1, 2200.0, v[3])
        bassEq.set(0, 120.0, (s.bass - 0.5) * 20)
        midEq.set(2, 700.0, (s.mid - 0.5) * 20, 0.7)
        trebEq.set(1, 3500.0, (s.treble - 0.5) * 20)
        val cutoff = 500.0 * 24.0.pow(s.tone.toDouble())    // 500 Hz .. 12 kHz
        toneK = (1 - exp(-2 * PI * cutoff / sr)).toFloat()
    }

    private fun od(v: Float, g: Float) = (tanh(g * v + 0.15f) - 0.1489f) * 0.33f / tanh(g * 0.3f)
    private fun hard(z: Float) = z / (1f + abs(z) * abs(z) * abs(z)).pow(1f / 3f)

    fun process(input: Float): Float {
        val s = current ?: return input
        var x = high.run(mid.run(low.run(input)))
        toneLp += toneK * (x - toneLp)
        x = toneLp * s.volume * s.volume * 0.8f             // clean level leaves headroom: a six-string strum must not reach the limiter
        // volume sits before the gain: rolling it back cleans up the sound
        x = trebEq.run(midEq.run(bassEq.run(x)))             // amp EQ, ahead of the gain stages like a real amp's tone stack
        val hot = x * 1.75f                                 // the gain stages see the same level as before

        hpY = hpK * (hpY + hot - hpX); hpX = hot
        // Like a real amp: highs are rolled off BEFORE any clipping (otherwise the clipper makes harmonics above
        // the sample rate that fold back as harsh digital fizz), and each nonlinear stage is run at 2x rate.
        val u = pre.run(hpY)
        val uMid = (u + prevU) * 0.5f; prevU = u
        var wet = x
        if (s.drive > 0f) {
            // OVERDRIVE: gentle tube-style saturation, at most ~8x gain, slightly lopsided. The clean signal is
            // blended back in, so picking dynamics and the attack survive; turn the volume down and it cleans up.
            val g = 1f + 7f * s.drive * s.drive
            val y = (od(uMid, g) + od(u, g)) * 0.5f
            wet += (y - wet) * minOf(1f, s.drive * 3f) * (1f - 0.35f * s.drive)
        }
        if (s.distortion > 0f) {
            // DISTORTION: two gain stages with a filter between them, then a hard clip. Flat, compressed and
            // sustained, with no dynamics left; 100% is a heavy rock tone rather than a fuzz wall.
            val src = if (s.drive > 0f) wet else u
            val srcMid = (src + prevSrc) * 0.5f; prevSrc = src
            val g1 = 1f + 2f * s.distortion * s.distortion
            val g2 = 1f + 7f * s.distortion * s.distortion
            val stage1 = inter.run((tanh(g1 * srcMid) + tanh(g1 * src)) * 0.5f)
            val y = hard(g2 * stage1 * 3f) * 0.2f
            wet += (y - wet) * minOf(1f, s.distortion * 4f)
        }
        val dirt = minOf(1f, maxOf(s.drive, s.distortion) * 4f)
        val cab = cab2.run(cab1.run(wet))                   // a speaker cabinet takes the fizz off
        x = wet + (cab - wet) * dirt

        // delay (the time glides, so moving the slider doesn't click)
        echoLen += (s.delayMs.coerceIn(60f, 900f) * sr / 1000f - echoLen) * 0.0005f
        var r = echoPos - echoLen
        if (r < 0f) r += echo.size
        val i = r.toInt() % echo.size; val fr = r - r.toInt()
        val d = echo[i] * (1f - fr) + echo[(i + 1) % echo.size] * fr
        echoLp += 0.5f * (d - echoLp)
        echo[echoPos] = (if (s.delay > 0f) x else 0f) + echoLp * 0.38f
        if (++echoPos == echo.size) echoPos = 0
        x += d * s.delay * 0.8f

        var rv = 0f
        for (c in combs) rv += c.run(x * 0.25f)
        for (a in passes) rv = a.run(rv)
        x += rv * s.reverb * 0.7f

        // "unplugged": a faint, thin string sound with no effects on it. It stays at full strength until the amped
        // guitar is clearly louder, so turning Volume up never makes the total quieter
        acY = acK * (acY + input - acX); acX = input
        // shorter tail: the further a note has faded from its strum, the more it is turned down
        acEnv = maxOf(abs(acY), acEnv * acEnvK)
        acPeak = maxOf(acEnv, acPeak * acPeakK)
        val tail = if (acPeak > 1e-6f) acEnv / acPeak else 0f
        x += acY * tail * 0.45f * ((0.6f - s.volume) / 0.3f).coerceIn(0f, 1f)
        return if (abs(x) < 1e-9f) 0f else x
    }

    fun clear() {
        bassEq.clear(); midEq.clear(); trebEq.clear(); low.clear(); mid.clear(); high.clear(); pre.clear(); inter.clear(); prevU = 0f; prevSrc = 0f; cab1.clear(); cab2.clear()
        for (c in combs) c.clear()
        for (a in passes) a.clear()
        echo.fill(0f); echoLp = 0f; toneLp = 0f; hpX = 0f; hpY = 0f; acX = 0f; acY = 0f; acEnv = 0f; acPeak = 0f
    }
}
