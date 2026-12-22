package com.example.nylon

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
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
    private val OPEN_MIDI = intArrayOf(40, 45, 50, 55, 59, 64)
    // Output at the phone's own sample rate and in chunks of its own native size. Anything else (e.g. 44.1 kHz on a
    // 48 kHz phone) is resampled by Android, which takes it off the low-latency path and adds tens of milliseconds.
    private var sr = 48000
    private var burst = 192
    private val bank = SampleBank()
    private val electricBank = ElectricBank()
    /** true = electric guitar (its own recordings and effects), false = nylon */
    @Volatile var electric = false
    @Volatile var electricSettings = ElectricSettings()
    /** how loud the (level-matched) recordings are relative to the synth path */
    private val smpGain = 0.75f
    private val LAYER_TRIM = floatArrayOf(1.1f, 0.9f, 0.55f)     // evens out loudness between the recorded layers

    /** kind: 0 = normal pluck, 1 = muted hit (dead note / palm mute), 2 = slap hit on one string,
     *  3 = damp (stop the string ringing), 4 = body thump of a slap, 5 = slide the ringing note (vel = semitones),
     *  6 = the "clack" of the hand hitting the strings
     */
    private class Cmd(val s: Int, val freq: Double, val vel: Float, var wait: Int,
                      val smp: ShortArray? = null, val step: Double = 1.0, val gain: Float = 0f, val kind: Int = 0)

    /** plays one recorded sample with linear interpolation (handles tuning offsets / fine tune as a rate change) */
    private class SmpPlayer {
        var d: ShortArray? = null
        var pos = 0.0; var step = 1.0; var gain = 0f
        @Volatile var target = 1f              // pitch-bend rate set from the UI thread (1 = no bend)
        var rate = 1f                          // glides towards target so a bend never "zippers"
        var fade = 0; var fadeLen = 1          // >0 while being faded out (string re-plucked)
        var lpCoef = 1f; var lpState = 0f; var lp2 = 0f   // < 1 = dulls the sound (two poles, used for muted notes / slaps)
        var lpTarget = 1f; var lpSlew = 0f                 // the dulling closes gradually: highs die first, like a hand damping a string
        var env = 1f; var dec = 1f                          // < 1 = the note dies away exponentially (choked by the hand)
        fun start(data: ShortArray, st: Double, g: Float) { d = data; pos = 0.0; step = st; gain = g; fade = 0; rate = 1f; target = 1f; lpCoef = 1f; lpState = 0f; lp2 = 0f; env = 1f; dec = 1f; lpTarget = 1f; lpSlew = 0f }
        /** becomes a copy of [o] (the note being cut off), keeping its level, damping and dulling so nothing jumps */
        fun copyFrom(o: SmpPlayer) {
            d = o.d; pos = o.pos; step = o.step * o.rate
            gain = o.gain * (if (o.fade > 0) o.fade.toFloat() / o.fadeLen else 1f)
            rate = 1f; target = 1f
            env = o.env; dec = o.dec
            lpCoef = o.lpCoef; lpState = o.lpState; lp2 = o.lp2; lpTarget = o.lpTarget; lpSlew = o.lpSlew
        }
        fun next(): Float {
            val a = d ?: return 0f
            val i = pos.toInt()
            if (i >= a.size - 1) { d = null; return 0f }
            val fr = (pos - i).toFloat()
            var y = (a[i] * (1f - fr) + a[i + 1] * fr) * (gain / 32768f)
            if (i < 24) y *= i / 24f                              // tiny fade-in: a recording never starts with a click
            val left = a.size - 1 - i
            if (left < 512) y *= left / 512f                      // ...and never ends with one
            if (rate != target) rate += (target - rate) * 0.0015f
            pos += step * rate
            if (fade > 0) { y *= fade.toFloat() / fadeLen; if (--fade == 0) d = null }
            if (dec < 1f) { y *= env; env *= dec; if (env < 0.003f) d = null }
            if (lpSlew > 0f) lpCoef += (lpTarget - lpCoef) * lpSlew
            if (lpCoef < 1f) { lpState += lpCoef * (y - lpState); lp2 += lpCoef * (lpState - lp2); y = lp2 }
            return y
        }
    }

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
        val cur = SmpPlayer(); val old = SmpPlayer()
        fun playSample(data: ShortArray, step: Double, gain: Float) {
            // the previous note on this string is damped quickly (~10 ms) instead of cut, so no click
            if (cur.d != null) { old.copyFrom(cur); old.fadeLen = 441; old.fade = 441 }
            slideSemis = 0f                                   // a fresh pluck starts from its own pitch
            cur.start(data, step, gain)
            active = false                                   // silence any synthesized ring on this string
        }
        // "rubbing" noise burst used for muted strums and slaps (filtered noise, no pitch)
        var scr = 0; var scrLen = 1; var scrAmp = 0f; var scrLp = 0f; var scrCoef = 0.3f
        fun scratch(amp: Float, coef: Float, len: Int) {
            scr = len; scrLen = len; scrCoef = coef
            scrAmp = amp / sqrt(coef / (2f - coef))          // keeps the level the same whatever the filter
        }
        /** stop whatever is ringing on this string (quick fade, no click) */
        fun damp() {
            if (cur.d != null && cur.fade == 0) { cur.fadeLen = 1500; cur.fade = 1500 }
            active = false
        }
        fun nextSample(): Float {
            var y = cur.next() + old.next()
            if (scr > 0) {
                val e = scr.toFloat() / scrLen
                scrLp += scrCoef * ((Random.nextFloat() * 2f - 1f) - scrLp)
                y += scrLp * scrAmp * e * e
                scr--
            }
            return y
        }
        // pitch of the ringing note = its recording shifted by a bend (UI thread) and/or a slide (audio thread)
        @Volatile var bendSemis = 0f
        @Volatile var slideSemis = 0f
        fun bend(semis: Float) { bendSemis = semis; cur.target = 2f.pow((semis + slideSemis) / 12f) }
        /** the finger slid to another fret: the SAME note carries on at the new pitch (it glides, no new pluck) */
        fun slide(delta: Float) { slideSemis = delta; cur.target = 2f.pow((bendSemis + delta) / 12f) }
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
            var o = 0.8f * l1.next() + 0.2f * l2.next()
            if (click > 0) { o += (Random.nextFloat() * 2f - 1f) * clickAmp * click / clickLen; click-- }
            env = env * 0.9995f + abs(o) * 0.0005f
            if (++age > 4000 && env < 2e-5f) active = false
            return o
        }
    }

    private val voices = Array(6) { Voice() }
    private val queue = ConcurrentLinkedQueue<Cmd>()
    @Volatile private var running = false
    @Volatile private var underrunTotal = 0
    @Volatile private var bufFrames = 0
    @Volatile private var badWrites = 0
    /** one line about the audio engine, for finding glitches (shown at the bottom of the Tune sheet) */
    fun status(): String = "audio $sr Hz, chunk $burst, buffer $bufFrames frames, underruns $underrunTotal, write errors $badWrites, samples ready ${bank.loaded} nylon, ${electricBank.loaded} electric"
    private var thread: Thread? = null

    /** Start decoding the bundled nylon recordings in the background (safe to call more than once). */
    fun loadSamples(ctx: Context) {
        try {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
            am.getProperty(android.media.AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull()?.let { if (it in 22050..96000) sr = it }
            am.getProperty(android.media.AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)?.toIntOrNull()?.let { burst = it.coerceIn(64, 1024) }
        } catch (_: Throwable) {}
        bank.load(ctx)
        electricBank.load(ctx)
    }

    /** Bend a ringing string by [semis] semitones (0 = back to normal). Only affects recorded samples. */
    fun bend(string: Int, semis: Float) { voices[string].bend(semis) }

    /**
     * @param semis semitones above the standard-tuned open string (fret + tuning offset); picks the recording
     * @param cents fine-tune, applied as a playback-rate change
     * @param down  true = down-stroke (low -> high string), false = up-stroke. A down-stroke is a fuller, harder
     *              strike; an up-stroke is lighter and thinner. They use different recordings at the same strength.
     * Uses a real recording when one is ready, otherwise the synthesized string at [freq].
     */
    fun pluck(string: Int, freq: Double, vel: Float, delayMs: Float = 0f, semis: Int = 0, cents: Float = 0f,
              down: Boolean = true, mute: Boolean = false) {
        val wait = (delayMs * sr / 1000f).toInt()
        if (electric) {
            // two recorded strengths; the two takes stand in for down- and up-strokes
            val hard = !mute && vel >= (if (down) 0.45f else 0.6f)
            val g = (0.6f + 0.6f * vel) * (if (down) 1f else 0.9f) * (0.95f + 0.10f * Random.nextFloat())
            if (!addElectric(string, freq, vel, wait, semis, cents, if (hard) 1 else 0, if (down) 0 else 1, g, if (mute) 1 else 0))
                queue.add(Cmd(string, freq, vel, wait, kind = if (mute) 1 else 0))
            return
        }
        val k = semis.coerceIn(0, SampleBank.maxFret(string))
        // recorded layers: 0 = finger (dark/soft), 1 = medium pick, 2 = hard pick (bright)
        // down- and up-strokes are different recordings: a down-stroke is the bright, hard-picked take, an up-stroke the
        // softer medium take. Same rule on every string; never the muddy finger recording unless you play really softly.
        val want = if (mute) (if (freq > 250.0) 0 else 1)       // muted: light-pick recording; treble notes use the darker finger one
                   else if (down) { if (vel < 0.30f) 0 else if (vel < 0.50f) 1 else 2 }
                   else           { if (vel < 0.30f) 0 else 1 }
        var layer = want
        var data = bank.get(layer, string, k)
        if (data == null) {                                       // not decoded yet: nearest layer that is
            for (alt in intArrayOf(want - 1, want + 1, want - 2, want + 2)) {
                if (alt !in 0 until SampleBank.LAYERS) continue
                data = bank.get(alt, string, k); if (data != null) { layer = alt; break }
            }
        }
        if (data == null) { queue.add(Cmd(string, freq, vel, wait, kind = if (mute) 1 else 0)); return }
        // no two plucks are identical: tiny random level and pitch differences
        val vary = 0.95f + 0.10f * Random.nextFloat()
        val microCents = (Random.nextFloat() - 0.5f) * 3f
        val g = (0.7f + 0.5f * vel) * (if (down) 1f else 0.9f) * LAYER_TRIM[layer] * vary
        val shift = (semis - k) + (cents + microCents) / 100.0   // semitones away from the recorded pitch
        val step = 2.0.pow(shift / 12.0) * SampleBank.RATE / sr
        queue.add(Cmd(string, freq, vel, wait, data, step, g * smpGain, if (mute) 1 else 0))
    }

    /** queues the electric recording nearest to the wanted note; false if none is decoded yet */
    private fun addElectric(string: Int, freq: Double, vel: Float, wait: Int, semis: Int, cents: Float,
                            layer: Int, take: Int, gain: Float, kind: Int): Boolean {
        val midi = OPEN_MIDI[string] + semis
        val s = electricBank.nearest(midi, string, layer, take) ?: return false
        val data = s.pcm ?: return false
        val shift = (midi - s.midi) + (cents + (Random.nextFloat() - 0.5f) * 3f) / 100.0
        val step = 2.0.pow(shift / 12.0) * SampleBank.RATE / sr
        queue.add(Cmd(string, freq, vel, wait, data, step, gain * smpGain, kind))
        return true
    }

    /** slap: one string of the slap. Uses the real recording of the note being fretted (hardest layer),
     *  cut short and dulled like the flat of a hand hitting the strings. */
    fun slapNote(string: Int, freq: Double, semis: Int, cents: Float, vel: Float, delayMs: Float = 0f) {
        val wait = (delayMs * sr / 1000f).toInt()
        if (electric) {
            if (!addElectric(string, freq, vel, wait, semis, cents, 1, 0, 0.9f + 0.4f * vel, 2))
                queue.add(Cmd(string, freq, vel, wait, kind = 2))
            return
        }
        val k = semis.coerceIn(0, SampleBank.maxFret(string))
        var data: ShortArray? = null; var layer = 2
        for (alt in intArrayOf(2, 1, 0)) { data = bank.get(alt, string, k); if (data != null) { layer = alt; break } }
        if (data == null) { queue.add(Cmd(string, freq, vel, wait, kind = 2)); return }
        val step = 2.0.pow(((semis - k) + cents / 100.0) / 12.0) * SampleBank.RATE / sr
        queue.add(Cmd(string, freq, vel, wait, data, step, (0.9f + 0.4f * vel) * LAYER_TRIM[layer] * smpGain, 2))
    }

    /** the sharp "clack" of a flat hand hitting the strings (three quick bursts, like a clap), adds to a slap */
    fun clap(vel: Float) { queue.add(Cmd(0, 0.0, vel, 0, kind = 6)) }

    /** the low "thump" of the hand hitting the body, adds to a slap */
    fun thump(vel: Float) { queue.add(Cmd(0, 0.0, vel, 0, kind = 4)) }

    /** slide the note already ringing on [string] to [delta] semitones from where it was plucked (no new pluck) */
    fun slide(string: Int, delta: Float) { queue.add(Cmd(string, 0.0, delta, 0, kind = 5)) }

    /** stop one string ringing (its note is changing) */
    fun dampString(string: Int) { queue.add(Cmd(string, 0.0, 0f, 0, kind = 3)) }

    /** stop every string ringing (hand resting on the strings) */
    fun damp() { for (i in 0..5) queue.add(Cmd(i, 0.0, 0f, 0, kind = 3)) }

    // body thump of a slap (audio thread only)
    private var thumpAmp = 0f; private var thumpPhase = 0.0
    // the clack of a slap: band-passed noise in a few quick bursts (audio thread only)
    private var clapAge = -1; private var clapAmp = 0f; private var clapA = 0f; private var clapB = 0f
    /** one-pole low-pass coefficient with the cutoff set relative to the note: [mult] x pitch, kept within lo..hi Hz */
    private fun lowpassFor(f: Double, mult: Double, lo: Double, hi: Double): Float =
        (1.0 - exp(-2 * PI * (f * mult).coerceIn(lo, hi) / sr)).toFloat()

    private fun trigger(c: Cmd) {
        val v = voices[c.s]
        when (c.kind) {
            3 -> v.damp()
            5 -> if (v.cur.d != null) v.slide(c.vel)
            6 -> { clapAge = 0; clapAmp = 0.8f * c.vel }
            4 -> { thumpAmp = 0.5f * c.vel; thumpPhase = 0.0 }
            2 -> {
                // slap: the real note hit hard by a flat hand: very short, dull, plus the "smack" of the hand itself
                if (c.smp != null) {
                    v.playSample(c.smp, c.step, c.gain * 2.4f)
                    v.cur.dec = exp(-1.0 / (0.032 * sr)).toFloat()
                    v.cur.lpCoef = lowpassFor(c.freq, 9.0, 1500.0, 7000.0)
                } else v.damp()
                v.scratch(0.10f * c.vel, 0.75f, (0.02 * sr).toInt())
            }
            1 -> {
                // muted string: the real note, damped the way a hand does it: attack left alone, then the highs die
                // first and the note stops within ~40-60 ms. Treble notes are naturally brighter, so they start
                // duller, close faster and stop sooner (t = 0 for bass, 1 for the top of the neck).
                if (c.smp != null) {
                    val t = ((c.freq - 150.0) / 450.0).coerceIn(0.0, 1.0)
                    v.playSample(c.smp, c.step, c.gain * 1.2f)
                    v.cur.dec = exp(-1.0 / ((0.06 - 0.025 * t) * sr)).toFloat()
                    v.cur.lpCoef = lowpassFor(6000.0 - 3800.0 * t, 1.0, 0.0, 1e9)
                    v.cur.lpTarget = lowpassFor(c.freq, 4.0, 600.0, 1400.0)
                    v.cur.lpSlew = (0.0007 + 0.0006 * t).toFloat()
                } else v.damp()
            }
            else -> if (c.smp != null) v.playSample(c.smp, c.step, c.gain) else v.pluck(sr, c.freq, c.vel)
        }
    }

    @Synchronized fun start() {
        if (running) return
        running = true
        thread = Thread {
            try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO) } catch (_: Throwable) {}
            val minBuf = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
            val track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(sr)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(max(minBuf, 8192 * 4))      // big capacity; the part actually used starts small and grows if the phone ever runs dry
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .build()
            val capacity = track.bufferCapacityInFrames
            track.bufferSizeInFrames = min(capacity, max(minBuf / 4, 4 * burst))   // as small as the phone allows; grows by itself if it ever runs dry
            var lastUnderruns = 0
            val fx = ElectricFx(sr)
            var wasElectric = electric
            bufFrames = track.bufferSizeInFrames
            track.play()
            // classical-guitar body modes: air resonance, top plate, and a few higher plate modes
            val modes = arrayOf(
                Biquad(98.0, 9.0, sr), Biquad(195.0, 8.0, sr), Biquad(290.0, 8.0, sr), Biquad(410.0, 8.0, sr),
                Biquad(520.0, 8.0, sr), Biquad(700.0, 7.0, sr), Biquad(1050.0, 7.0, sr)
            )
            val gains = floatArrayOf(0.3f, 0.35f, 0.3f, 0.25f, 0.2f, 0.15f, 0.1f)
            var lpState = 0f
            val pending = ArrayList<Cmd>()
            val out = FloatArray(burst)                              // one native chunk at a time: a new note waits at most this long
            var lim = 1f                                           // output limiter gain
            while (running) {
                val isElectric = electric
                if (isElectric != wasElectric) {                    // swapping guitars: nothing carries over
                    wasElectric = isElectric
                    for (v in voices) { v.cur.d = null; v.old.d = null; v.active = false; v.scr = 0 }
                    pending.clear()
                    fx.clear()
                }
                fx.update(electricSettings)
                while (true) {
                    val c = queue.poll() ?: break
                    if (c.wait <= 0) trigger(c) else pending.add(c)
                }
                for (i in out.indices) {
                    var k = pending.size - 1                         // (plain loop: no objects created per sample, so no GC pauses)
                    while (k >= 0) {
                        val c = pending[k]
                        if (--c.wait <= 0) { trigger(c); pending.removeAt(k) }
                        k--
                    }
                    var s = 0f
                    var smp = 0f
                    for (v in voices) { if (v.active) s += v.next(); smp += v.nextSample() }
                    if (thumpAmp > 1e-4f) {
                        smp += sin(thumpPhase).toFloat() * thumpAmp
                        thumpPhase += 2 * PI * (80.0 + 70.0 * thumpAmp) / sr
                        thumpAmp *= 0.9990f
                    }
                    if (clapAge >= 0) {
                        val t = clapAge.toFloat() / sr
                        var e = 0f
                        for (k in 0..2) { val dt = t - k * 0.006f; if (dt >= 0f) e += (1f - 0.2f * k) * exp(-dt / 0.0045f) }
                        val n = Random.nextFloat() * 2f - 1f
                        clapA += 0.06f * (n - clapA)                // low-pass the noise a little...
                        val hp = n - clapA                          // ...and subtract it: a high-pass at roughly 450 Hz
                        clapB += 0.5f * (hp - clapB)                // roll off above ~4-5 kHz
                        smp += clapB * e * clapAmp
                        if (++clapAge > (0.1f * sr).toInt()) clapAge = -1
                    }
                    var m = s
                    for (j in modes.indices) m += gains[j] * modes[j].process(s)
                    lpState += 0.6f * (m - lpState)               // soft top roll-off (~6 kHz)
                    // limiter: a loud strum used to be squashed by tanh (heard as crackle/fuzz). Now the level is
                    // pulled down smoothly instead, and tanh only catches what's left.
                    // the electric has no resonating body: strings go straight into the pickup and effects
                    var x = if (isElectric) fx.process(s + smp) else (lpState * 0.6f + smp) * 0.85f
                    if (!x.isFinite()) x = 0f                      // never let one bad sample poison the output
                    val a = abs(x)
                    val need = if (a > 0.9f) 0.9f / a else 1f
                    lim = if (need < lim) lim + (need - lim) * 0.3f else lim + (1f - lim) * 0.0004f
                    out[i] = tanh(x * lim)
                }
                if (track.write(out, 0, out.size, AudioTrack.WRITE_BLOCKING) < out.size) badWrites++
                val under = track.underrunCount
                underrunTotal = under                    // ran dry? give it a little more buffer (only as much as needed)
                if (under > lastUnderruns) {
                    lastUnderruns = under
                    track.bufferSizeInFrames = min(capacity, track.bufferSizeInFrames + burst); bufFrames = track.bufferSizeInFrames
                }
            }
            track.stop(); track.release()
        }.also { it.priority = Thread.MAX_PRIORITY; it.start() }
    }

    @Synchronized fun stop() { running = false; thread?.join(500); thread = null }
}
