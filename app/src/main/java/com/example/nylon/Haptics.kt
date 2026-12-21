package com.example.nylon

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import kotlin.math.max
import kotlin.math.min

/**
 * Haptics for the guitar, designed with Android's haptics guidance:
 *
 *  - CLEAR haptics (crisp, one short effect per discrete event: a press, a release, a toggle, a click into place).
 *    Never buzzy: everything is built from the short primitives CLICK / TICK / LOW_TICK (+ THUD / QUICK_FALL for weight).
 *  - RICH haptics (sliding textures: strumming across strings, sliding over frets, dragging the capo, bending).
 *    A texture is a run of crisp, SUBTLE ticks. If each tick is too strong the felt energy builds up, so textures stay
 *    low in scale and the strongest effects are reserved for rare, important moments (slap, hitting the bend limit).
 *  - Press and release are a pair: the release is always lighter than the press.
 *  - Heavier (wound) strings get a little body (LOW_TICK); plain strings are lighter and sharper (TICK).
 *  - Primitives are checked for support (a composition with one unsupported primitive plays nothing), so unsupported
 *    ones are swapped for the closest supported one, and as a last resort a predefined effect is used.
 *  - The user's "touch feedback" setting is respected, and effects use the touch usage so the system's own
 *    intensity setting applies too.
 */
class Haptics(private val ctx: Context) {
    private class Step(val prim: Int, val scale: Float, val delay: Int = 0)

    private val vib: Vibrator? = try {
        if (Build.VERSION.SDK_INT >= 31) (ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
        else @Suppress("DEPRECATION") ctx.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
    } catch (_: Throwable) { null }
    private val has = vib?.hasVibrator() == true

    // which primitives this phone's motor can play (index = primitive id)
    private val ok = BooleanArray(10)
    init {
        if (has && Build.VERSION.SDK_INT >= 30) {
            val ids = intArrayOf(CLICK, THUD, QUICK_FALL, TICK, LOW_TICK)
            try { val r = vib!!.arePrimitivesSupported(*ids); for (i in ids.indices) ok[ids[i]] = r[i] } catch (_: Throwable) {}
        }
    }

    // ---- the user's "touch feedback" switch, re-read now and then ----
    private var lastCheck = 0L
    private var allowed = true
    private fun enabled(): Boolean {
        if (!has) return false
        val now = SystemClock.uptimeMillis()
        if (now - lastCheck > 1500) {
            lastCheck = now
            allowed = try { Settings.System.getInt(ctx.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1) != 0 } catch (_: Throwable) { true }
        }
        return allowed
    }

    // ---- a stronger effect is not cut short by a weaker one that arrives while it is still playing ----
    private var busyUntil = 0L
    private var busyPrio = 0

    /** closest primitive that this motor supports (or -1) */
    private fun pick(p: Int): Int = when {
        ok[p] -> p
        p == THUD && ok[CLICK] -> CLICK
        p == QUICK_FALL && ok[LOW_TICK] -> LOW_TICK
        p == LOW_TICK && ok[TICK] -> TICK
        p == TICK && ok[LOW_TICK] -> LOW_TICK
        p == CLICK && ok[TICK] -> TICK
        else -> -1
    }

    /** prio: 0 = texture tick, 1 = event, 2 = strong moment.  fallback: 0 = tick, 1 = click, 2 = heavy click */
    private fun play(prio: Int, fallback: Int, vararg steps: Step) {
        val v = vib ?: return
        if (!enabled()) return
        val now = SystemClock.uptimeMillis()
        if (now < busyUntil && prio < busyPrio) return
        var dur = 0
        for (s in steps) dur += s.delay + 12
        val effect: VibrationEffect = try {
            if (Build.VERSION.SDK_INT >= 30 && steps.all { pick(it.prim) >= 0 }) {
                val c = VibrationEffect.startComposition()
                for (s in steps) c.addPrimitive(pick(s.prim), s.scale.coerceIn(0f, 1f), s.delay)
                c.compose()
            } else if (Build.VERSION.SDK_INT >= 29) {
                VibrationEffect.createPredefined(when (fallback) { 0 -> VibrationEffect.EFFECT_TICK; 1 -> VibrationEffect.EFFECT_CLICK; else -> VibrationEffect.EFFECT_HEAVY_CLICK })
            } else {
                VibrationEffect.createOneShot(when (fallback) { 0 -> 8L; 1 -> 14L; else -> 24L }, when (fallback) { 0 -> 90; 1 -> 160; else -> 255 })
            }
        } catch (_: Throwable) { return }
        busyUntil = now + dur; busyPrio = prio
        try {
            if (Build.VERSION.SDK_INT >= 33) v.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH))
            else v.vibrate(effect)
        } catch (_: Throwable) {}
    }

    private fun wound(string: Int) = string <= 2          // E A D: heavier, more body

    // ================= strings (the strum area) =================

    /** a single tap on a string: a crisp pluck, with a little body on the wound strings */
    fun stringTap(string: Int, vel: Float) {
        if (wound(string)) play(1, 1, Step(LOW_TICK, 0.45f + 0.4f * vel), Step(TICK, 0.25f + 0.15f * vel, 4))
        else play(1, 0, Step(TICK, 0.4f + 0.4f * vel))
    }

    /** the finger leaves the strings: lighter than the touch it pairs with */
    fun stringRelease() = play(0, 0, Step(TICK, 0.22f))

    /**
     * Strumming across strings = a sliding texture: one subtle tick per string crossed, spaced like the strum itself.
     * Wound strings tick with body, plain strings sharp and light; the first string is the accent and the strum fades a
     * little; an up-stroke is a touch lighter than a down-stroke (the same difference you hear).
     */
    fun strum(strings: IntArray, vel: Float, down: Boolean, gapMs: Float) {
        if (strings.isEmpty()) return
        val dir = if (down) 1f else 0.82f
        val steps = ArrayList<Step>(strings.size)
        for ((i, s) in strings.withIndex()) {
            val sc = (0.30f + 0.32f * vel) * (1f - 0.07f * i) * dir
            steps.add(Step(if (wound(s)) LOW_TICK else TICK, sc, if (i == 0) 0 else max(0, gapMs.toInt() - 6)))
        }
        play(0, 0, *steps.toTypedArray())
    }

    // ================= frets and fingers (the neck) =================

    /** a finger lands on a string: soft press into the fret wire; if sound-on-press is on the note sounds, so it is a clear click */
    fun fretPress(string: Int, sounding: Boolean) {
        if (sounding) play(1, 1, Step(CLICK, if (wound(string)) 0.55f else 0.45f), Step(LOW_TICK, 0.3f, 8))
        else play(1, 0, Step(LOW_TICK, 0.55f), Step(TICK, 0.3f, 7))
    }

    /** the finger lifts: always lighter than the press */
    fun fretRelease() = play(0, 0, Step(TICK, 0.28f))

    /** sliding along the neck: a subtle bump for every fret wire crossed (heavier strings feel it a little more) */
    fun fretCross(string: Int) = play(0, 0, Step(LOW_TICK, if (wound(string)) 0.36f else 0.3f))

    /** a barre reaching another string (or any finger moving to the next string while held): crisp tick per string */
    fun stringReach(count: Int) {
        val n = min(max(count, 1), 5)
        play(0, 0, *Array(n) { Step(TICK, 0.42f - 0.04f * it, if (it == 0) 0 else 4) })
    }

    /** the moment a drag turns into a barre */
    fun barreForm() = play(1, 1, Step(CLICK, 0.5f), Step(LOW_TICK, 0.35f, 8))

    // ================= bending =================

    /** the string is grabbed for a bend */
    fun bendGrab(string: Int) = play(1, 1, Step(LOW_TICK, 0.5f), Step(TICK, 0.25f, 6))

    /** tension builds as you pull: ticks that get firmer (and sharper near the limit); [frac] = 0..1 of the way to the limit */
    fun bendTension(frac: Float) {
        val f = frac.coerceIn(0f, 1f)
        if (f > 0.75f) play(0, 0, Step(LOW_TICK, 0.2f + 0.5f * f), Step(TICK, 0.25f + 0.25f * f, 3))
        else play(0, 0, Step(LOW_TICK, 0.18f + 0.5f * f))
    }

    /** you hit the end of the bend: a firm stop */
    fun bendLimit() = play(2, 2, Step(CLICK, 0.65f), Step(THUD, 0.5f, 10))

    /** you let go: the string snaps back (a quick fall, stronger the further it was pulled) */
    fun bendRelease(frac: Float) = play(1, 1, Step(QUICK_FALL, 0.3f + 0.5f * frac.coerceIn(0f, 1f)), Step(TICK, 0.35f, 4))

    // ================= slap, mute, capo, barre =================

    /** slap: a sharp clack, the thump of the hand on the body, then the strings' short body ring */
    fun slap() = play(2, 2, Step(CLICK, 1f), Step(THUD, 0.85f, 6), Step(LOW_TICK, 0.55f, 10))

    /** mute switch: on = a dull double "damp" (soft, no sharp edge); off = a light tick */
    fun muteToggle(on: Boolean) {
        if (on) play(1, 1, Step(THUD, 0.38f), Step(LOW_TICK, 0.4f, 8)) else play(1, 0, Step(TICK, 0.45f))
    }

    /** a normal on/off switch: on = click then a smaller tick (snapping up); off = single light tick */
    fun toggle(on: Boolean) {
        if (on) play(1, 1, Step(CLICK, 0.6f), Step(TICK, 0.35f, 8)) else play(1, 0, Step(TICK, 0.45f))
    }

    /** capo clamped on: a firm snap and the weight of the clamp */
    fun capoOn() = play(2, 2, Step(CLICK, 0.8f), Step(THUD, 0.55f, 10))
    /** capo taken off */
    fun capoOff() = play(1, 0, Step(TICK, 0.6f), Step(LOW_TICK, 0.4f, 8))
    /** you pick the capo up */
    fun capoGrab() = play(1, 1, Step(CLICK, 0.5f))
    /** dragging the capo: a detent as it passes each fret */
    fun capoStep() = play(0, 0, Step(TICK, 0.5f))
    /** you set the capo down */
    fun capoDrop() = play(1, 1, Step(THUD, 0.45f))

    // ================= chord presets, rail, settings =================

    /** picking a chord: one clear click */
    fun chordSelect() = play(1, 1, Step(CLICK, 0.7f))
    /** un-picking a chord */
    fun chordOff() = play(1, 0, Step(TICK, 0.4f))
    /** long press (chord editor opens) */
    fun longPress() = play(2, 2, Step(CLICK, 0.7f), Step(THUD, 0.5f, 8))

    /** dragging the fret map: a faint tick per fret */
    fun railStep() = play(0, 0, Step(LOW_TICK, 0.22f))
    fun railTap() = play(1, 0, Step(TICK, 0.4f))

    /** small controls in settings */
    fun tick(scale: Float = 0.4f) = play(0, 0, Step(TICK, scale))
    fun click(scale: Float = 0.5f) = play(1, 1, Step(CLICK, scale))

    companion object {
        // VibrationEffect.Composition primitive ids
        const val CLICK = 1
        const val THUD = 2
        const val QUICK_FALL = 6
        const val TICK = 7
        const val LOW_TICK = 8
    }
}
