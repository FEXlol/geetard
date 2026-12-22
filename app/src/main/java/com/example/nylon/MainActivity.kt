package com.example.nylon

import android.content.Context
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.foundation.ScrollState
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.core.view.ViewCompat
import kotlinx.coroutines.delay
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

const val NUT_FRETS = 4f    // how many frets fit on screen when the neck is at the nut (fewer = bigger frets near the nut)
const val NYLON_FRETS = 19    // frets on the nylon neck
const val ELECTRIC_FRETS = 22 // frets on the electric neck
fun fretCount(electric: Boolean) = if (electric) ELECTRIC_FRETS else NYLON_FRETS
const val MAX_BEND_ROWS = 0.8f   // furthest a bent string can be pulled, in string-spacings (stays clear of the next string)

/** Real fret spacing: each fret is 2^(-1/12) of the remaining string length closer than the last (an exponential
 *  series, so the gaps shrink steadily up the neck). Distance of fret [f] from the nut, as a fraction of the scale length. */
fun fretPos(f: Float): Float = 1f - 2f.pow(-f / 12f)
/** the opposite: which (fractional) fret sits at distance [d] from the nut */
fun fretAt(d: Float): Float = -12f * ln(1f - d.coerceAtMost(0.99f)) / ln(2f)
/** the length of neck on screen is always the same: as long as the first [NUT_FRETS] frets. Near the nut that is
 *  a few big frets, higher up the same length holds more, smaller ones (like a real guitar). */
val WINDOW = fretPos(NUT_FRETS)
/** how far the neck can scroll (in fret units) so the last fret ends at the right edge */
fun maxScroll(frets: Int) = fretAt(fretPos(frets.toFloat()) - WINDOW)
const val MAX_SLOTS = 24    // chord buttons at the top
const val MIN_SLOT_DP = 66  // narrowest a chord button gets squeezed to (fits "A#maj7" at full text size)
val NOTES = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")

val DEFAULT_SLOTS = listOf(4 to 1, 9 to 1, 11 to 2, 0 to 0, 7 to 0, 2 to 0)   // Em Am B7 C G D

fun loadSlots(ctx: Context): List<Pair<Int, Int>> {
    val str = ctx.getSharedPreferences("nylon", Context.MODE_PRIVATE).getString("slots", null) ?: return DEFAULT_SLOTS
    if (str.isBlank()) return emptyList()                       // the user removed every chord
    return try {
        str.split(",").map { val (a, b) = it.split(":"); a.toInt().coerceIn(0, 11) to b.toInt().coerceIn(0, ChordFinder.QUALITIES.size - 1) }
    } catch (e: Exception) { DEFAULT_SLOTS }
}

fun loadOffsets(ctx: Context): List<Int> {
    val str = ctx.getSharedPreferences("nylon", Context.MODE_PRIVATE).getString("tuning", null) ?: return List(6) { 0 }
    return try {
        val l = str.split(",").map { it.toInt().coerceIn(-12, 12) }
        if (l.size == 6) l else List(6) { 0 }
    } catch (e: Exception) { List(6) { 0 } }
}

fun loadCents(ctx: Context): Float = ctx.getSharedPreferences("nylon", Context.MODE_PRIVATE).getFloat("cents", 0f).coerceIn(-50f, 50f)

fun loadElectric(ctx: Context): Boolean = ctx.getSharedPreferences("nylon", Context.MODE_PRIVATE).getBoolean("electric", false)

fun loadAmp(ctx: Context): ElectricSettings {
    val p = ctx.getSharedPreferences("nylon", Context.MODE_PRIVATE)
    val d = ElectricSettings()
    return ElectricSettings(
        p.getInt("pickup", d.pickup).coerceIn(0, PICKUPS.lastIndex),
        p.getFloat("volume", d.volume), p.getFloat("tone", d.tone),
        p.getFloat("drive", d.drive), p.getFloat("distortion", d.distortion),
        p.getFloat("reverb", d.reverb), p.getFloat("delay", d.delay), p.getFloat("delayMs", d.delayMs),
        p.getFloat("bass", d.bass), p.getFloat("mid", d.mid), p.getFloat("treble", d.treble))
}

/** Saved electric presets: "name|pickup,volume,tone,drive,distortion,reverb,delay,delayMs,bass,mid,treble", separated by ";". */
fun loadUserPresets(ctx: Context): List<Pair<String, ElectricSettings>> {
    val str = ctx.getSharedPreferences("nylon", Context.MODE_PRIVATE).getString("userPresets", null) ?: return emptyList()
    return str.split(";").mapNotNull {
        try {
            val (name, v) = it.split("|"); val f = v.split(",")
            name to ElectricSettings(f[0].toInt().coerceIn(0, PICKUPS.lastIndex), f[1].toFloat(), f[2].toFloat(), f[3].toFloat(),
                f[4].toFloat(), f[5].toFloat(), f[6].toFloat(), f[7].toFloat(), f[8].toFloat(), f[9].toFloat(), f[10].toFloat())
        } catch (e: Exception) { null }
    }
}

fun encodeUserPresets(list: List<Pair<String, ElectricSettings>>): String = list.joinToString(";") { (n, a) ->
    "$n|${a.pickup},${a.volume},${a.tone},${a.drive},${a.distortion},${a.reverb},${a.delay},${a.delayMs},${a.bass},${a.mid},${a.treble}"
}

class GuitarState(private val synth: GuitarSynth, initialSlots: List<Pair<Int, Int>>,
                  initialOffsets: List<Int> = List(6) { 0 }, initialCents: Float = 0f) {
    val base = intArrayOf(40, 45, 50, 55, 59, 64)            // E2 A2 D3 G3 B3 E4 (index 0 = low E)
    val offsets = mutableStateListOf<Int>().apply { addAll(initialOffsets) }   // per-string tuning, semitones (saved)
    var cents by mutableFloatStateOf(initialCents)
    var soundOnTouch by mutableStateOf(false)
    var capo by mutableIntStateOf(0)                          // capo fret (0 = none): every string's "open" note is at this fret
    var haptics: Haptics? = null                              // set by the activity
    var barreMode by mutableStateOf(false)                    // barre button: a vertical drag makes a barre (one at a time); sideways then vertical bends
    var muteSlapOnEdge by mutableStateOf(false)               // Mute and Slap live beside the camera cutout instead of under the strings
    var muteOn by mutableStateOf(false)                       // mute button (held): strums/plucks come out as dead, rubbing sounds
    private val lastDown = BooleanArray(6)                    // direction of each string's last stroke, so repeats alternate down/up
    private val pluckFret = IntArray(6) { -1 }                // fret each string was last plucked at (slides are measured from here)
    private val pluckNanos = LongArray(6)
    var autoFret by mutableStateOf(true)                      // chord shape is fretted for you
    var touched by mutableStateOf<Map<Int, Int>>(emptyMap())  // string -> fret held by your fingers
    var barres by mutableStateOf<List<IntArray>>(emptyList()) // your barres: [fret, topRow, bottomRow]
    var bendDy by mutableStateOf<Map<Int, Float>>(emptyMap()) // string -> how far (px) your finger pulled it sideways
    val slots = mutableStateListOf<Pair<Int, Int>>().apply { addAll(initialSlots) }   // (root, quality) chord slots
    var sel by mutableIntStateOf(-1)                          // selected slot (-1 = free play)
    val rootPc: Int get() = slots.getOrNull(sel)?.first ?: -1
    val quality: Int get() = slots.getOrNull(sel)?.second ?: 0
    var scroll by mutableFloatStateOf(0f)
    var tick by mutableLongStateOf(0L)
    val stamps = LongArray(6); val amps = FloatArray(6); var lastAny = 0L

    /** Chord buttons name the SHAPE: with the whole guitar tuned down a half step, "Em" is still the normal
     *  Em fingering (it just sounds a half step lower).
     *  The offset most strings share = the key the guitar is tuned to (D# tuning -> -1). Drop D etc. -> 0.
     *  When there's no clear majority (DADGAD, Open G) real note names are used. */
    private fun tuningShift(): Int {
        val counts = offsets.groupingBy { it }.eachCount()
        val top = counts.values.max()
        val tied = counts.filter { it.value == top }.keys
        return if (tied.size == 1) tied.first() else if (0 in tied) 0 else tied.minBy { abs(it) }
    }

    /** pitch class of each open string as the chord finder should see it (shapes follow the tuning) */
    fun openPcs(): IntArray { val sh = tuningShift(); return IntArray(6) { Math.floorMod(base[it] + offsets[it] - sh, 12) } }

    /** fret per string for the selected chord: -1 muted, 0 open (remembered, so picking a chord is instant) */
    val chord: IntArray? by derivedStateOf {
        if (rootPc < 0) null else ChordFinder.findCached(openPcs(), rootPc, quality)
    }

    /** where the selected chord has a real barre: [fret, topRow, bottomRow] */
    val chordBarre: IntArray? by derivedStateOf {
        val c = chord
        var mn = Int.MAX_VALUE
        if (c != null) for (f in c) if (f > 0 && f < mn) mn = f
        if (c == null || mn == Int.MAX_VALUE) null
        else {
            var lo = -1; var hi = -1; var cnt = 0
            for (s in 0..5) if (c[s] == mn) { cnt++; if (lo < 0) lo = s; hi = s }
            if (cnt >= 2 && hi - lo >= 3 && (lo..hi).all { c[it] >= mn }) intArrayOf(mn, 5 - hi, 5 - lo) else null   // a real barre covers 4+ strings (D = three separate fingers)
        }
    }

    /** the chord on show already uses a barre, so your fingers can't make another */
    val chordHasBarre: Boolean get() = autoFret && chordBarre != null

    /** the barre that acts like a capo for the chord (the widest one; ties -> lowest fret) */
    val activeBarre: IntArray? get() = barres.maxWithOrNull(compareBy<IntArray>({ it[2] - it[1] }, { -it[0] }))

    /** how many frets your barre moves the chord up (0 = no barre / no chord / would run off the neck) */
    val barreShift: Int by derivedStateOf {
        val c = chord
        val want = max(capo, activeBarre?.get(0) ?: 0)        // the capo, or a barre above it, carries the chord up the neck
        if (c == null || want == 0) 0
        else { var mx = 0; for (f in c) mx = max(mx, f); min(want, fretCount(electric) - mx).coerceAtLeast(0) }
    }

    /** the chord shape as it is actually fretted: moved up the neck together with your barre */
    val shownChord: IntArray? by derivedStateOf {
        val c = chord; val sh = barreShift
        if (c == null || sh == 0) c else IntArray(6) { if (c[it] < 0) -1 else c[it] + sh }
    }

    val shownChordBarre: IntArray? by derivedStateOf {
        val cb = chordBarre; val sh = barreShift
        if (cb == null || sh == 0) cb else intArrayOf(cb[0] + sh, cb[1], cb[2])
    }

    /** true when the chord (not your finger) decides this string: untouched, or only held down by the barre the chord moved with */
    fun chordOwns(s: Int): Boolean {
        val t = touched[s] ?: return true
        if (t <= capo) return true                            // a finger behind the capo does nothing
        val b = activeBarre ?: return false
        return barreShift > 0 && t == b[0] && (5 - s) in b[1]..b[2]
    }

    /** neck position that shows a chord shape */
    fun scrollFor(c: IntArray, shift: Int = 0): Float? {
        var mx = 0; var mn = Int.MAX_VALUE
        for (f in c) { if (f < 0) continue; val g = f + shift; if (g > 0) { mx = max(mx, g); mn = min(mn, g) } }
        if (mx == 0) return null
        val target = if (mx <= NUT_FRETS.toInt()) 0f else (mn - 1).toFloat()
        return target.coerceIn(0f, maxScroll(fretCount(electric)))
    }

    /** pick a chord slot (-1 = none); the neck jumps straight to its shape */
    fun select(i: Int) {
        sel = i                                       // (old notes ring on and are replaced as the new chord is struck, like a real guitar)
        val sl = slots.getOrNull(i) ?: return
        ChordFinder.findCached(openPcs(), sl.first, sl.second)?.let { c -> scrollFor(c, capo)?.let { scroll = it } }
    }

    /** like [select], but if the chord has never been worked out the search runs in the background first, so a tap
     *  can never freeze the screen (and with it your strumming) while it thinks */
    fun requestSelect(i: Int, scope: CoroutineScope) {
        val sl = slots.getOrNull(i)
        if (sl == null || ChordFinder.isCached(openPcs(), sl.first, sl.second)) { select(i); return }
        val open = openPcs()
        scope.launch { withContext(Dispatchers.Default) { ChordFinder.findCached(open, sl.first, sl.second) }; select(i) }
    }

    /** work the chord finder for every slot ahead of time (call off the main thread with a snapshot) */
    fun prewarm(open: IntArray, list: List<Pair<Int, Int>>) { for ((r, q) in list) ChordFinder.findCached(open, r, q) }

    var electric by mutableStateOf(synth.electric)
        private set
    val userPresets = mutableStateListOf<Pair<String, ElectricSettings>>()    // saved by you, kept between launches
    var amp by mutableStateOf(synth.electricSettings)
        private set
    fun chooseElectric(on: Boolean) {
        electric = on; synth.electric = on
        // the nylon neck is shorter: pull the capo and the view back onto it
        capo = capo.coerceAtMost(fretCount(on))
        scroll = scroll.coerceAtMost(maxScroll(fretCount(on)))
    }
    fun changeAmp(a: ElectricSettings) { amp = a; synth.electricSettings = a }

    fun chordName(): String =
        if (rootPc < 0) (if (electric) "Electric" else "Nylon") else NOTES[rootPc] + (if (quality == 0) "" else ChordFinder.QUALITIES[quality].first)

    /** your fingers win; otherwise the chord shape (if auto-fret); otherwise open. -1 = muted */
    fun effective(s: Int): Int {
        val c = if (autoFret && chordOwns(s)) shownChord else null
        val raw = c?.get(s) ?: touched[s] ?: 0
        return if (raw < 0) raw else max(raw, capo)            // nothing can sound lower than the capo
    }

    fun midi(s: Int, fret: Int) = base[s] + offsets[s] + fret
    fun name(s: Int, fret: Int = 0) = NOTES[Math.floorMod(midi(s, fret), 12)]
    private fun freq(s: Int, fret: Int) = 440.0 * 2.0.pow((midi(s, fret) - 69 + cents / 100.0) / 12.0)

    /** [down] = null: alternate with this string's previous stroke (down, up, down, ...). A strum passes its own direction. */
    fun playAt(s: Int, fretIn: Int, vel: Float, delayMs: Float = 0f, down: Boolean? = null, ignoreCapo: Boolean = false) {
        val fret = if (ignoreCapo) fretIn else max(fretIn, capo)
        val d = down ?: !lastDown[s]
        lastDown[s] = d
        // semis = which recorded note this is relative to a standard-tuned open string (fret + tuning offset)
        synth.pluck(s, freq(s, fret), vel, delayMs, offsets[s] + fret, cents, d, muteOn)
        val now = System.nanoTime() + (delayMs * 1e6f).toLong()
        pluckFret[s] = fret; pluckNanos[s] = now
        stamps[s] = now; amps[s] = if (muteOn) vel * 0.25f else vel; lastAny = now
    }
    /** a finger slid to [fretIn] on string [s]: the note that is ringing carries on at the new pitch (no new pluck).
     *  Only when there is nothing left to carry (dead, too far away to sound natural, muted) is a new note played. */
    fun slideTo(s: Int, fretIn: Int, vel: Float = 0.6f) {
        val fret = max(fretIn, capo)
        val base = pluckFret[s]
        val age = (System.nanoTime() - pluckNanos[s]) / 1e9
        if (muteOn || base < 0 || age > 2.5 || abs(fret - base) > 7) { playAt(s, fret, vel, 0f, true); return }
        synth.slide(s, (fret - base).toFloat())
        lastAny = System.nanoTime()
    }
    /** slap the strings: the notes that are actually fretted right now (chord or your fingers), low string to high */
    fun slap(vel: Float = 0.9f) {
        var j = 0
        for (s in 0..5) {
            val f = effective(s)
            if (f < 0) continue                                   // muted in the chord shape
            synth.slapNote(s, freq(s, f), offsets[s] + f, cents, vel, j * 1.2f)
            val now = System.nanoTime() + (j * 1.2e6f).toLong()
            stamps[s] = now; amps[s] = vel * 0.4f; lastAny = now
            j++
        }
        synth.thump(vel)
        synth.clap(vel)
    }
    fun audioStatus(): String = synth.status()
    /** mute is a hold: strums/plucks are dead for as long as the button is held down */
    fun pressMute() { if (!muteOn) { setMute(true); haptics?.muteToggle(true) } }
    fun releaseMute() { if (muteOn) { setMute(false); haptics?.muteToggle(false) } }
    fun hitSlap() { slap(); haptics?.slap() }
    fun setMute(on: Boolean) { muteOn = on; if (on) synth.damp() }
    fun pluck(s: Int, vel: Float, delayMs: Float = 0f, down: Boolean? = null) {
        val f = effective(s)
        if (f < 0) return
        playAt(s, f, vel, delayMs, down)
    }
    /** bend the string you're holding: [dy] = finger offset in px (drawn), [semis] = pitch change */
    fun setBend(s: Int, dy: Float, semis: Float) {
        bendDy = bendDy + (s to dy)
        synth.bend(s, semis)
    }
    fun endBend(s: Int) {
        bendDy = bendDy - s
        synth.bend(s, 0f)
    }
}

class MainActivity : ComponentActivity() {
    private val synth = GuitarSynth()
    private lateinit var haptics: Haptics
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        haptics = Haptics(applicationContext)
        synth.electric = loadElectric(applicationContext)
        synth.electricSettings = loadAmp(applicationContext)
        synth.loadSamples(applicationContext)     // real guitar recordings, decoded in the background
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        setContent { NylonTheme { GuitarApp(remember { GuitarState(synth, loadSlots(applicationContext), loadOffsets(applicationContext), loadCents(applicationContext)).also { it.haptics = haptics; it.userPresets.addAll(loadUserPresets(applicationContext)) } }) } }
    }
    override fun onStart() { super.onStart(); synth.start() }
    override fun onStop() { super.onStop(); synth.stop() }
}

@Composable
fun NylonTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val ctx = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

/**
 * Colours for the fretboard and bridge. The board is dark in both light and dark mode (the strings are pale), so it
 * takes its roles from the dark scheme.
 */
@Composable
private fun boardScheme(): ColorScheme {
    val ctx = LocalContext.current
    val current = MaterialTheme.colorScheme
    return remember(ctx, current.primary) { if (Build.VERSION.SDK_INT >= 31) dynamicDarkColorScheme(ctx) else darkColorScheme() }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GuitarApp(state: GuitarState) {
    var showTuning by remember { mutableStateOf(false) }
    var editing by remember { mutableIntStateOf(-1) }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme

    LaunchedEffect(Unit) {            // drives the string-vibration animation only while something rings
        while (true) androidx.compose.runtime.withFrameNanos {
            if (System.nanoTime() - state.lastAny < 3_000_000_000L) state.tick = System.nanoTime()
        }
    }
    LaunchedEffect(state.slots.toList()) {
        ctx.getSharedPreferences("nylon", Context.MODE_PRIVATE).edit()
            .putString("slots", state.slots.joinToString(",") { "${it.first}:${it.second}" }).apply()
    }
    LaunchedEffect(state.offsets.toList(), state.cents) {       // tuning survives a restart
        ctx.getSharedPreferences("nylon", Context.MODE_PRIVATE).edit()
            .putString("tuning", state.offsets.joinToString(",")).putFloat("cents", state.cents).apply()
    }
    LaunchedEffect(state.electric, state.amp) {
        val a = state.amp
        ctx.getSharedPreferences("nylon", Context.MODE_PRIVATE).edit()
            .putBoolean("electric", state.electric).putInt("pickup", a.pickup)
            .putFloat("volume", a.volume).putFloat("tone", a.tone)
            .putFloat("drive", a.drive).putFloat("distortion", a.distortion)
            .putFloat("reverb", a.reverb).putFloat("delay", a.delay).putFloat("delayMs", a.delayMs)
            .putFloat("bass", a.bass).putFloat("mid", a.mid).putFloat("treble", a.treble).apply()
    }
    LaunchedEffect(state.userPresets.toList()) {
        ctx.getSharedPreferences("nylon", Context.MODE_PRIVATE).edit().putString("userPresets", encodeUserPresets(state.userPresets.toList())).apply()
    }
    // work out every chord shape ahead of time so tapping a chord never has to think
    LaunchedEffect(state.slots.toList(), state.offsets.toList()) {
        val open = state.openPcs()
        val sel = state.slots.getOrNull(state.sel)
        val list = (if (sel != null) listOf(sel) else emptyList()) + state.slots.toList()   // the chord you are on first
        withContext(Dispatchers.Default) { state.prewarm(open, list) }   // (the audio thread has far higher priority, so this can't make it crackle)
    }
    // when the tuning changes the shape changes: keep the neck where the new shape lives (moving the capo never moves the neck)
    LaunchedEffect(state.chord?.toList()) {
        val c = state.chord ?: return@LaunchedEffect
        state.scrollFor(c, state.capo)?.let { state.scroll = it }
    }

    Surface(Modifier.fillMaxSize(), color = cs.surface) {
        EdgeButtons(state)
        Column(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout)
                .padding(horizontal = 18.dp, vertical = 10.dp)           // keeps the buttons clear of rounded screen corners
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // tapping the instrument name swaps guitars; while a chord name is showing it does nothing
                // Material motion: the new guitar's name springs in while the old one slides out and fades
                AnimatedContent(
                    targetState = state.chordName(),
                    modifier = Modifier.width(88.dp).clip(RoundedCornerShape(16.dp))
                        .clickable(enabled = state.rootPc < 0, onClickLabel = "Switch guitar") {
                            state.chooseElectric(!state.electric); state.haptics?.toggle(state.electric)
                        }
                        .padding(vertical = 6.dp),
                    transitionSpec = {
                        val names = listOf("Nylon", "Electric")
                        if (initialState in names && targetState in names) {
                            val dir = if (targetState == "Electric") 1 else -1      // up to Electric, back down to Nylon
                            val move = spring<IntOffset>(dampingRatio = 0.7f, stiffness = Spring.StiffnessMediumLow)
                            (slideInVertically(move) { it * dir } + fadeIn(tween(180, delayMillis = 60))) togetherWith
                                (slideOutVertically(move) { -it * dir } + fadeOut(tween(90)))
                        } else EnterTransition.None togetherWith ExitTransition.None   // chord names change instantly
                    },
                    label = "instrument"
                ) { name ->
                    Text(name, Modifier.fillMaxWidth(), maxLines = 1, softWrap = false,
                        style = MaterialTheme.typography.titleLarge, color = cs.primary)
                }
                BoxWithConstraints(Modifier.weight(1f)) {
                  // All chord buttons share one width: full size up to 6, then they squeeze together to fit, but never
                  // narrower than MIN_SLOT_DP (so they stay rectangular and the text never has to shrink); past that
                  // the row scrolls. Everything is worked out in whole pixels, so the + can never be clipped.
                  val n = state.slots.size
                  val gapDp = if (n > 8) 4.dp else 8.dp
                  val gapPx = with(LocalDensity.current) { gapDp.roundToPx() }
                  val plusPx = with(LocalDensity.current) { 44.dp.roundToPx() }
                  val minPx = with(LocalDensity.current) { MIN_SLOT_DP.dp.roundToPx() }
                  val sixPx = (constraints.maxWidth - gapPx * 5) / 6
                  val showPlus = n < MAX_SLOTS
                  val availPx = constraints.maxWidth - (if (showPlus) plusPx + gapPx else 0)
                  val fitPx = if (n == 0) sixPx else (availPx - gapPx * (n - 1)) / n
                  val slotPx = fitPx.coerceIn(minOf(minPx, sixPx), sixPx)
                  val slotW = with(LocalDensity.current) { slotPx.toDp() }
                  val chordScroll = rememberScrollState()
                  Row(Modifier.scrollEdgeShadow(chordScroll, cs.surface).horizontalScroll(chordScroll), verticalAlignment = Alignment.CenterVertically,
                      horizontalArrangement = Arrangement.spacedBy(gapDp)) {
                    state.slots.forEachIndexed { i, (r, q) ->
                        val on = state.sel == i
                        val cornerRadius = expressiveButtonCornerRadius(on)
                        Box(
                            Modifier.width(slotW).height(44.dp)
                                .clip(RoundedCornerShape(cornerRadius))
                                .background(if (on) cs.primary else cs.secondaryContainer)
                                .combinedClickable(
                                    onClick = { state.requestSelect(if (on) -1 else i, scope); if (on) state.haptics?.chordOff() else state.haptics?.chordSelect() },
                                    onLongClick = { state.requestSelect(i, scope); editing = i; state.haptics?.longPress() }),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(NOTES[r] + (if (q == 0) "" else ChordFinder.QUALITIES[q].first),
                                style = MaterialTheme.typography.titleMedium, maxLines = 1, softWrap = false,
                                color = if (on) cs.onPrimary else cs.onSecondaryContainer)
                        }
                    }
                    if (state.slots.size < MAX_SLOTS) {
                        Box(
                            Modifier.size(44.dp).clip(RoundedCornerShape(22.dp))
                                .background(cs.secondaryContainer)
                                .clickable { state.slots.add(0 to 0); state.requestSelect(state.slots.size - 1, scope); editing = state.slots.size - 1; state.haptics?.click() },
                            contentAlignment = Alignment.Center
                        ) { Text("+", style = MaterialTheme.typography.titleLarge, color = cs.onSecondaryContainer) }
                    }
                  }
                }
                SoundToggle(state.soundOnTouch) { state.soundOnTouch = it; state.haptics?.toggle(it) }
                Button(onClick = { showTuning = true; state.haptics?.click(0.45f) }) { Text("Tune") }
            }
            Row(Modifier.weight(1f).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // ---- Left: fretboard (3/4) ----
                Column(Modifier.weight(3f).fillMaxHeight()) {
                    Row(Modifier.weight(1f).clip(RoundedCornerShape(28.dp))) {
                        Column(Modifier.width(44.dp).fillMaxHeight().background(cs.surfaceContainerHighest)) {
                            val ch = state.shownChord
                            for (r in 0..5) {
                                val s = 5 - r
                                val muted = state.autoFret && ch != null && ch[s] < 0 && state.chordOwns(s)
                                Box(Modifier.weight(1f).fillMaxWidth().clickable { state.playAt(s, 0, 0.8f) },
                                    contentAlignment = Alignment.Center) {
                                    Text(if (muted) "×" else state.name(s, state.capo), style = MaterialTheme.typography.labelLarge,
                                        color = if (muted) cs.error else cs.onSurface)
                                }
                            }
                        }
                        Fretboard(state, Modifier.weight(1f).fillMaxHeight())
                    }
                    FretRail(fretCount(state.electric), state.scroll, { state.scroll = it }, state.capo, state.haptics, Modifier.fillMaxWidth().height(36.dp).padding(top = 6.dp))
                }
                // ---- Right: strings (1/4) ----
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    // one rounded panel, so the string background carries on behind the electric's controls
                    Column(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(28.dp))
                        .background(boardScheme().surfaceContainerHigh)) {
                        if (state.electric) ElectricControls(state, Modifier.fillMaxWidth().height(42.dp).padding(start = 6.dp, end = 6.dp, top = 4.dp, bottom = 2.dp))
                        StringsPanel(state, Modifier.weight(1f).fillMaxWidth())
                    }
                    Spacer(Modifier.height(6.dp))
                    ControlStrip(state, Modifier.fillMaxWidth().height(36.dp))
                }
            }
        }
    }
    if (showTuning) TuningSheet(state) { showTuning = false }
    if (editing in state.slots.indices) {
        val (r, q) = state.slots[editing]
        ChordEditDialog(r, q, { nr, nq ->
            val idx = editing; val open = state.openPcs()
            state.slots[idx] = nr to nq
            // work the new shape out in the background so the screen never freezes, then switch to it
            scope.launch { withContext(Dispatchers.Default) { ChordFinder.findCached(open, nr, nq) }; state.select(idx) }
        },
            onRemove = {
                val i = editing
                state.slots.removeAt(i)
                state.sel = if (state.sel == i) -1 else if (state.sel > i) state.sel - 1 else state.sel
                editing = -1
            }) { editing = -1 }
    }
}

/**
 * Mute above and Slap below the camera cutout, in the empty strip beside it on the left edge.
 * If there is no cutout on the left (or no room), they stay in the strip under the strings instead.
 */
@Composable
fun EdgeButtons(state: GuitarState) {
    val view = LocalView.current
    val density = LocalDensity.current
    val leftPx = WindowInsets.displayCutout.getLeft(density, androidx.compose.ui.unit.LayoutDirection.Ltr)
    var notch by remember { mutableStateOf<android.graphics.Rect?>(null) }
    var slapPressed by remember { mutableStateOf(false) }
    LaunchedEffect(view, leftPx) {
        var tries = 0
        while (tries < 25) {
            val r = ViewCompat.getRootWindowInsets(view)?.displayCutout?.boundingRects
                ?.firstOrNull { it.left == 0 }
            if (r != null && !r.isEmpty) { notch = r; return@LaunchedEffect }
            tries++; delay(120)
        }
        notch = null
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val n = notch
        val leftDp = with(density) { leftPx.toDp() }
        val hDp = maxHeight
        if (n == null || leftDp < 14.dp) { SideEffect { state.muteSlapOnEdge = false }; return@BoxWithConstraints }
        val w = leftDp + 10.dp                                       // a little over the cutout strip so it is easy to hit
        val gap = 8.dp
        val corner = 28.dp                                           // the screen's rounded corners
        val nTop = with(density) { n.top.toDp() }; val nBot = with(density) { n.bottom.toDp() }
        val topRoom = nTop - gap - corner
        val botRoom = hDp - corner - (nBot + gap)
        val bh = min(120.dp.value, min(topRoom.value, botRoom.value)).dp
        if (bh < 56.dp) { SideEffect { state.muteSlapOnEdge = false }; return@BoxWithConstraints }
        SideEffect { state.muteSlapOnEdge = true }
        StripButton("Mute", state.muteOn, Modifier.offset(4.dp, nTop - gap - bh).size(w, bh),
            Modifier.muteHold(state))
        StripButton("Slap", false, Modifier.offset(4.dp, nBot + gap).size(w, bh),
            Modifier.pointerInput(Unit) {
                detectTapGestures(onPress = {
                    slapPressed = true
                    try {
                        state.hitSlap()
                        awaitRelease()
                    } finally {
                        slapPressed = false
                    }
                })
            }, pressed = slapPressed)
    }
}

/** A fade on whichever edge has more content hidden behind it, so a scrolling row or column does not look cut off.
 *  [color] must be the background it sits on, so the content seems to melt into it.
 *  Put it BEFORE horizontalScroll / verticalScroll in the modifier chain. */
private fun Modifier.scrollEdgeShadow(state: ScrollState, color: Color, vertical: Boolean = false, depth: Dp = 24.dp): Modifier =
    this.drawWithContent {
        drawContent()
        val d = depth.toPx()
        val shade = color.copy(alpha = 0.95f)
        val clear = color.copy(alpha = 0f)
        val more = state.value < state.maxValue
        val less = state.value > 0
        if (vertical) {
            if (less) drawRect(Brush.verticalGradient(listOf(shade, clear), 0f, d), size = Size(size.width, d))
            if (more) drawRect(Brush.verticalGradient(listOf(clear, shade), size.height - d, size.height),
                topLeft = Offset(0f, size.height - d), size = Size(size.width, d))
        } else {
            if (less) drawRect(Brush.horizontalGradient(listOf(shade, clear), 0f, d), size = Size(d, size.height))
            if (more) drawRect(Brush.horizontalGradient(listOf(clear, shade), size.width - d, size.width),
                topLeft = Offset(size.width - d, 0f), size = Size(d, size.height))
        }
    }

/** Hold-to-mute gesture: mute is on while a finger is down on the button, off the moment it lifts (or the touch is cancelled). */
private fun Modifier.muteHold(state: GuitarState): Modifier = this.pointerInput(Unit) {
    detectTapGestures(onPress = {
        state.pressMute()
        try {
            awaitRelease()
        } finally {
            state.releaseMute()
        }
    })
}

@Composable
private fun expressiveButtonCornerRadius(selected: Boolean): Dp {
    val cornerRadius by animateDpAsState(
        targetValue = if (selected) 14.dp else 22.dp,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "buttonCornerRadius"
    )
    return cornerRadius
}

@Composable
private fun StripButton(
    text: String,
    on: Boolean,
    modifier: Modifier,
    gesture: Modifier,
    pressed: Boolean = false
) {
    val cs = MaterialTheme.colorScheme
    val selected = on || pressed
    val cornerRadius = expressiveButtonCornerRadius(selected)
    Box(modifier.clip(RoundedCornerShape(cornerRadius))
        .background(if (selected) cs.primary else cs.secondaryContainer).then(gesture)
        .semantics { contentDescription = text },              // screen readers still hear the name
        contentAlignment = Alignment.Center) {
        ButtonIcon(text, if (selected) cs.onPrimary else cs.onSecondaryContainer)
    }
}

/** Icons for the Barre, Mute, Slap and Capo buttons, drawn on a 24 x 24 grid. */
@Composable
private fun ButtonIcon(name: String, color: Color) {
    Canvas(Modifier.size(24.dp)) {
        val u = size.width / 24f
        fun line(x0: Float, y0: Float, x1: Float, y1: Float, w: Float = 2f) =
            drawLine(color, Offset(x0 * u, y0 * u), Offset(x1 * u, y1 * u), w * u, StrokeCap.Round)
        when (name) {
            "Barre" -> {                                 // one finger laid across the strings, which run between two frets at their ends
                for (y in floatArrayOf(6f, 12f, 18f)) line(4f, y, 20f, y, 1.6f)
                for (x in floatArrayOf(4f, 20f)) line(x, 3f, x, 21f, 2.6f)           // frets (thicker than strings, thinner than the finger)
                line(12f, 4f, 12f, 20f, 6f)
            }
            "Mute" -> {                                  // a vibrating string, struck through
                val wave = Path().apply {
                    moveTo(3 * u, 12 * u)
                    quadraticTo(7.5f * u, 3 * u, 12 * u, 12 * u)
                    quadraticTo(16.5f * u, 21 * u, 21 * u, 12 * u)
                }
                drawPath(wave, color, style = Stroke(2 * u, cap = StrokeCap.Round))
                line(5f, 20f, 19f, 4f)
            }
            "Slap" -> {                                  // an open hand with impact marks
                line(9f, 7f, 9f, 14f, 2.4f); line(12f, 5.5f, 12f, 14f, 2.4f)
                line(15f, 6f, 15f, 14f, 2.4f); line(18f, 8f, 18f, 15f, 2.4f)
                drawRoundRect(color, Offset(7.8f * u, 12 * u), Size(11.4f * u, 9 * u), CornerRadius(4.5f * u))
                line(5.5f, 13f, 9f, 17f, 2.4f)
                line(2.5f, 8f, 5f, 9f, 1.6f); line(4f, 4f, 6f, 6f, 1.6f); line(8f, 2f, 9f, 3.5f, 1.6f)
            }
            "Capo" -> {                                  // a quick-release capo, side on. Traced (bezier curves, not hand-placed points) from the reference silhouette; 351 x 383 source px fitted onto the 24 grid
                val k = 0.0515f
                fun fx(x: Float) = (12f + (x - 254.5f) * k) * u
                fun fy(y: Float) = (12f + (y - 231.5f) * k) * u
                val capo = Path().apply {
                    fillType = PathFillType.EvenOdd             // the pivot hole is cut out of the frame
                    moveTo(fx(82.8f), fy(422.5f))
                    cubicTo(fx(81.3f), fy(421.7f), fx(79.9f), fy(420.1f), fx(79.5f), fy(419.1f))
                    cubicTo(fx(79.2f), fy(418.0f), fx(79.6f), fy(401.0f), fx(80.4f), fy(381.3f))
                    cubicTo(fx(81.3f), fy(361.6f), fx(84.2f), fy(291.5f), fx(86.9f), fy(225.5f))
                    cubicTo(fx(92.7f), fy(85.9f), fx(92.4f), fy(91.1f), fx(95.0f), fy(82.8f))
                    cubicTo(fx(101.9f), fy(60.3f), fx(123.6f), fy(42.7f), fx(147.3f), fy(40.5f))
                    cubicTo(fx(151.3f), fy(40.1f), fx(200.1f), fy(43.6f), fx(286.0f), fy(50.4f))
                    cubicTo(fx(358.9f), fy(56.2f), fx(420.4f), fy(61.2f), fx(422.7f), fy(61.5f))
                    cubicTo(fx(425.6f), fy(61.9f), fx(427.6f), fy(62.9f), fx(429.0f), fy(64.7f))
                    cubicTo(fx(430.8f), fy(67.1f), fx(431.0f), fy(68.7f), fx(431.0f), fy(86.1f))
                    cubicTo(fx(431.0f), fy(97.7f), fx(430.6f), fy(105.8f), fx(429.9f), fy(107.3f))
                    cubicTo(fx(428.1f), fy(111.2f), fx(424.9f), fy(112.0f), fx(410.5f), fy(112.0f))
                    lineTo(fx(397.0f), fy(112.0f)); lineTo(fx(397.0f), fy(119.5f))
                    cubicTo(fx(397.0f), fy(129.0f), fx(395.3f), fy(133.4f), fx(391.0f), fy(134.9f))
                    cubicTo(fx(388.7f), fy(135.7f), fx(369.6f), fy(135.9f), fx(325.3f), fy(135.7f))
                    lineTo(fx(262.8f), fy(135.5f)); lineTo(fx(260.4f), fy(132.7f))
                    cubicTo(fx(258.3f), fy(130.2f), fx(258.0f), fy(129.0f), fx(258.0f), fy(120.9f))
                    lineTo(fx(258.0f), fy(112.0f)); lineTo(fx(237.5f), fy(112.0f))
                    cubicTo(fx(226.2f), fy(112.0f), fx(217.0f), fy(112.3f), fx(217.0f), fy(112.6f))
                    cubicTo(fx(217.0f), fy(112.9f), fx(219.8f), fy(117.8f), fx(223.2f), fy(123.4f))
                    cubicTo(fx(226.6f), fy(128.9f), fx(236.3f), fy(145.0f), fx(244.8f), fy(159.0f))
                    cubicTo(fx(253.3f), fy(173.0f), fx(260.3f), fy(184.6f), fx(260.5f), fy(184.8f))
                    cubicTo(fx(260.6f), fy(184.9f), fx(287.0f), fy(178.5f), fx(319.3f), fy(170.5f))
                    cubicTo(fx(364.0f), fy(159.4f), fx(378.4f), fy(156.2f), fx(380.2f), fy(156.9f))
                    cubicTo(fx(385.0f), fy(158.7f), fx(385.5f), fy(160.4f), fx(385.8f), fy(175.7f))
                    cubicTo(fx(386.2f), fy(191.1f), fx(385.4f), fy(195.2f), fx(381.7f), fy(197.2f))
                    cubicTo(fx(380.5f), fy(197.8f), fx(359.1f), fy(205.4f), fx(334.1f), fy(214.1f))
                    cubicTo(fx(309.1f), fy(222.9f), fx(288.6f), fy(230.1f), fx(288.4f), fy(230.3f))
                    cubicTo(fx(288.2f), fy(230.4f), fx(289.4f), fy(232.6f), fx(290.9f), fy(235.0f))
                    cubicTo(fx(292.5f), fy(237.5f), fx(297.6f), fy(245.8f), fx(302.2f), fy(253.5f))
                    cubicTo(fx(306.9f), fy(261.2f), fx(321.6f), fy(285.5f), fx(335.0f), fy(307.5f))
                    cubicTo(fx(348.3f), fy(329.5f), fx(363.3f), fy(354.1f), fx(368.1f), fy(362.1f))
                    cubicTo(fx(377.4f), fy(377.5f), fx(378.7f), fy(381.3f), fx(375.2f), fy(384.8f))
                    cubicTo(fx(371.7f), fy(388.3f), fx(356.4f), fy(399.8f), fx(354.4f), fy(400.4f))
                    cubicTo(fx(349.6f), fy(401.9f), fx(347.5f), fy(399.5f), fx(322.4f), fy(364.8f))
                    cubicTo(fx(308.8f), fy(345.9f), fx(291.3f), fy(321.7f), fx(283.5f), fy(311.0f))
                    cubicTo(fx(271.0f), fy(293.7f), fx(224.3f), fy(229.3f), fx(215.3f), fy(216.8f))
                    lineTo(fx(211.8f), fy(212.0f)); lineTo(fx(205.5f), fy(212.0f))
                    lineTo(fx(199.2f), fy(212.0f)); lineTo(fx(198.8f), fy(224.1f))
                    cubicTo(fx(198.4f), fy(235.3f), fx(198.2f), fy(236.4f), fx(196.1f), fy(238.1f))
                    cubicTo(fx(193.0f), fy(240.6f), fx(187.5f), fy(240.5f), fx(185.0f), fy(238.0f))
                    cubicTo(fx(183.1f), fy(236.1f), fx(183.0f), fy(234.7f), fx(183.0f), fy(218.2f))
                    cubicTo(fx(183.0f), fy(196.9f), fx(183.1f), fy(196.8f), fx(193.5f), fy(196.0f))
                    lineTo(fx(199.9f), fy(195.5f)); lineTo(fx(184.9f), fy(174.8f))
                    cubicTo(fx(172.4f), fy(157.4f), fx(169.5f), fy(154.0f), fx(167.4f), fy(154.0f))
                    cubicTo(fx(165.8f), fy(154.0f), fx(164.7f), fy(154.7f), fx(164.1f), fy(156.2f))
                    cubicTo(fx(162.7f), fy(160.3f), fx(152.8f), fy(222.1f), fx(153.4f), fy(223.5f))
                    cubicTo(fx(153.7f), fy(224.4f), fx(155.3f), fy(225.0f), fx(157.5f), fy(225.0f))
                    lineTo(fx(161.0f), fy(225.0f)); lineTo(fx(161.0f), fy(213.2f))
                    cubicTo(fx(161.0f), fy(200.1f), fx(161.9f), fy(197.6f), fx(166.9f), fy(196.5f))
                    cubicTo(fx(170.2f), fy(195.8f), fx(175.4f), fy(198.0f), fx(176.4f), fy(200.5f))
                    cubicTo(fx(176.7f), fy(201.4f), fx(177.0f), fy(209.5f), fx(177.0f), fy(218.5f))
                    cubicTo(fx(177.0f), fy(234.3f), fx(176.9f), fy(235.0f), fx(174.6f), fy(237.6f))
                    cubicTo(fx(172.4f), fy(240.3f), fx(171.7f), fy(240.4f), fx(160.9f), fy(241.0f))
                    lineTo(fx(149.6f), fy(241.5f)); lineTo(fx(136.8f), fy(317.5f))
                    cubicTo(fx(118.2f), fy(428.5f), fx(120.0f), fy(419.1f), fx(117.4f), fy(421.7f))
                    cubicTo(fx(115.2f), fy(423.9f), fx(114.4f), fy(424.0f), fx(100.3f), fy(424.0f))
                    cubicTo(fx(89.3f), fy(423.9f), fx(84.8f), fy(423.5f), fx(82.8f), fy(422.5f))
                    close()
                    moveTo(fx(158.2f), fy(109.4f))
                    cubicTo(fx(164.1f), fy(106.4f), fx(167.6f), fy(98.5f), fx(166.0f), fy(91.6f))
                    cubicTo(fx(164.1f), fy(83.1f), fx(157.9f), fy(78.7f), fx(148.7f), fy(79.3f))
                    cubicTo(fx(139.4f), fy(79.9f), fx(133.8f), fy(85.7f), fx(133.7f), fy(94.9f))
                    cubicTo(fx(133.5f), fy(107.6f), fx(146.5f), fy(115.2f), fx(158.2f), fy(109.4f))
                    close()
                }
                drawPath(capo, color)
            }
        }
    }
}

/** Under the strings: Barre (toggle), Mute (hold: dead/rubbing sounds while held), Slap (tap to slap the strings). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ControlStrip(state: GuitarState, modifier: Modifier) {
    var slapPressed by remember { mutableStateOf(false) }
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        StripButton("Barre", state.barreMode, Modifier.weight(1f).fillMaxHeight(),
            Modifier.clickable(role = Role.Switch) { state.barreMode = !state.barreMode; state.haptics?.toggle(state.barreMode) })
        if (!state.muteSlapOnEdge) {
            StripButton("Mute", state.muteOn, Modifier.weight(1f).fillMaxHeight(),
                Modifier.muteHold(state))
            StripButton("Slap", false, Modifier.weight(1f).fillMaxHeight(),
                Modifier.pointerInput(Unit) {
                    detectTapGestures(onPress = {
                        slapPressed = true
                        try {
                            state.hitSlap()
                            awaitRelease()
                        } finally {
                            slapPressed = false
                        }
                    })
                }, pressed = slapPressed)
        }
        // tap = put the capo on (at the first fret you can see) or take it off; drag the bar on the neck to move it
        StripButton("Capo", state.capo > 0, Modifier.weight(1f).fillMaxHeight(),
            Modifier.clickable {
                val placing = state.capo == 0
                state.capo = if (placing) max(1, floor(state.scroll).toInt() + 1) else 0
                if (placing) state.haptics?.capoOn() else state.haptics?.capoOff()
            })
    }
}

/** Speaker button: on = fretting a string makes it sound. */
@Composable
fun SoundToggle(on: Boolean, onChange: (Boolean) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val bg = if (on) cs.primary else cs.secondaryContainer
    val fg = if (on) cs.onPrimary else cs.onSecondaryContainer
    Box(
        Modifier.size(width = 52.dp, height = 40.dp).clip(RoundedCornerShape(20.dp)).background(bg)
            .clickable(role = Role.Switch, onClickLabel = "Sound when touching frets") { onChange(!on) },
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.size(24.dp)) {
            val u = size.width / 24f
            val sp = Path().apply {                      // speaker body
                moveTo(3 * u, 9 * u); lineTo(7 * u, 9 * u); lineTo(12 * u, 4.5f * u)
                lineTo(12 * u, 19.5f * u); lineTo(7 * u, 15 * u); lineTo(3 * u, 15 * u); close()
            }
            drawPath(sp, fg)
            if (on) {
                for (r in floatArrayOf(4f, 7.5f)) {      // sound waves
                    drawArc(fg, -50f, 100f, false, Offset((12 - r + 0.5f) * u, (12 - r) * u),
                        Size(2 * r * u, 2 * r * u), style = Stroke(1.8f * u, cap = StrokeCap.Round))
                }
            } else {
                drawLine(fg, Offset(15 * u, 9 * u), Offset(21 * u, 15 * u), 2 * u, StrokeCap.Round)   // muted ×
                drawLine(fg, Offset(21 * u, 9 * u), Offset(15 * u, 15 * u), 2 * u, StrokeCap.Round)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChordEditDialog(root: Int, quality: Int, onPick: (Int, Int) -> Unit, onRemove: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.fillMaxWidth(0.9f),
        properties = DialogProperties(usePlatformDefaultWidth = false),
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
        dismissButton = { TextButton(onClick = onRemove) { Text("Remove chord", color = MaterialTheme.colorScheme.error) } },
        text = {
            val dialogScroll = rememberScrollState()
            Column(Modifier.scrollEdgeShadow(dialogScroll, MaterialTheme.colorScheme.surfaceContainerHigh, vertical = true).verticalScroll(dialogScroll), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Root", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    NOTES.forEachIndexed { i, n -> FilterChip(selected = root == i, onClick = { onPick(i, quality) }, label = { Text(n) }) }
                }
                Text("Type", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ChordFinder.QUALITIES.forEachIndexed { i, qq ->
                        FilterChip(selected = quality == i, onClick = { onPick(root, i) }, label = { Text(qq.first) })
                    }
                }
            }
        }
    )
}

private val thick = floatArrayOf(4.5f, 3.8f, 3.1f, 2.2f, 1.8f, 1.4f)
private val wound = Color(0xFFD4A85A)
private val clear = Color(0xFFEFEAD8)

private fun DrawScope.finger(tm: TextMeasurer, text: String, cx: Float, cy: Float, r: Float,
                             fill: Color, textColor: Color, ring: Boolean) {
    if (cx < -r * 2 || cx > size.width + r * 2) return
    if (ring) {
        drawCircle(fill, r, Offset(cx, cy), style = Stroke(3.dp.toPx()))
    } else {
        drawCircle(fill, r, Offset(cx, cy))
        val t = tm.measure(text, TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Bold))
        drawText(t, textColor, Offset(cx - t.size.width / 2f, cy - t.size.height / 2f))
    }
}

/** one finger on the fretboard */
private class Touch(val row0: Int, var fret: Int, val downX: Float, val downY: Float) {
    var bendStep = 0; var atLimit = false; var bendFrac = 0f   // for the bend haptics
    var row1 = row0            // the other end of a barre
    var bendFromY: Float? = null   // Barre on: set once you've swiped sideways; the bend is measured up/down from here
    var mode = 0               // 0 = just pressed, 1 = barre, 2 = bend
}

private fun DrawScope.noteText(tm: TextMeasurer, text: String, cx: Float, cy: Float, color: Color) {
    val t = tm.measure(text, TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Bold))
    drawText(t, color, Offset(cx - t.size.width / 2f, cy - t.size.height / 2f))
}

@Composable
fun Fretboard(state: GuitarState, modifier: Modifier) {
    val cs = boardScheme()
    val tm = rememberTextMeasurer()
    val scrollNow by rememberUpdatedState(state.scroll)

    Canvas(modifier.pointerInput(Unit) {
        awaitPointerEventScope {
            val touches = HashMap<PointerId, Touch>()
            val capoPtrs = HashSet<PointerId>()                  // fingers that are dragging the capo
            while (true) {
                val ev = awaitPointerEvent()
                val w = size.width.toFloat(); val h = size.height.toFloat()
                val rowH = h / 6f
                val d0 = fretPos(scrollNow)
                fun fretAtX(x: Float) = fretAt(d0 + x / w * WINDOW)             // which (fractional) fret is under x
                fun xOfFret(k: Float) = (fretPos(k) - d0) / WINDOW * w            // x of the fret wire k (0 = nut)
                fun cellAt(x: Float) = (floor(fretAtX(x)).toInt() + 1).coerceIn(1, fretCount(state.electric))
                val slop = 8.dp.toPx()                            // barre drag threshold
                val bendSlop = 100.dp.toPx()                      // a bend needs a very big, deliberate drag
                val armSlop = 24.dp.toPx()                        // Barre on: this far sideways readies a bend ...
                val armedSlop = 16.dp.toPx()                      // ... and then this far up/down starts it
                fun rowAt(y: Float) = (y / h * 6).toInt().coerceIn(0, 5)
                for (c in ev.changes) {
                    if (c.pressed) {
                        val t = touches[c.id]
                        if (c.id in capoPtrs) {
                            // dragging the capo: it follows your finger fret by fret; drag it off the nut to take it off
                            val nc = if (fretAtX(c.position.x) < 0.15f) 0 else cellAt(c.position.x).coerceIn(1, fretCount(state.electric))
                            if (nc != state.capo) { if (nc == 0) state.haptics?.capoOff() else state.haptics?.capoStep() }
                            state.capo = nc
                        } else if (t == null && state.capo > 0 &&
                            abs(c.position.x - (xOfFret(state.capo - 1f) + xOfFret(state.capo.toFloat())) / 2f) <=
                            min(rowH * 0.4f, (xOfFret(state.capo.toFloat()) - xOfFret(state.capo - 1f)) * 0.32f) * 1.4f) {
                            capoPtrs.add(c.id)                    // touched the capo bar: grab it
                            state.haptics?.capoGrab()
                        } else if (t == null) {
                            // the note under the finger is fixed from now until it lifts
                            val row = rowAt(c.position.y)
                            val fret = cellAt(c.position.x)
                            touches[c.id] = Touch(row, fret, c.position.x, c.position.y)
                            state.haptics?.fretPress(5 - row, state.soundOnTouch)
                            if (state.soundOnTouch) state.playAt(5 - row, fret, 0.7f)
                        } else {
                            val dy = c.position.y - t.downY
                            val dx = c.position.x - t.downX
                            val slide = state.soundOnTouch                       // sound on press: sliding along the neck plays each fret you cross
                            if (slide && t.mode != 2) {
                                val nf = cellAt(c.position.x)
                                if (nf != t.fret) {
                                    t.fret = nf
                                    state.haptics?.fretCross(5 - t.row0)
                                    for (r in min(t.row0, t.row1)..max(t.row0, t.row1)) state.slideTo(5 - r, nf)
                                }
                            }
                            // only one barre at a time: while the chord or another finger has one, this finger is an ordinary finger
                            val barreHeld = state.chordHasBarre || touches.values.any { it !== t && it.row0 != it.row1 }
                            if (t.mode == 1 && barreHeld && t.row0 == t.row1) t.mode = 0
                            var pull = if (slide) abs(dy) else hypot(dx, dy)     // while sliding, only an up/down pull bends
                            if (t.mode == 0 && t.bendFromY == null && state.barreMode && !barreHeld) {
                                // the first direction decides: up/down = barre, left/right = get ready to bend
                                if (abs(dy) > slop && abs(dy) >= abs(dx)) { t.mode = 1; state.haptics?.barreForm() }
                                else if (abs(dx) > armSlop && abs(dx) > abs(dy)) t.bendFromY = c.position.y
                            }
                            val fromY = t.bendFromY
                            if (fromY != null) pull = abs(c.position.y - fromY)
                            val startAt = if (fromY != null) armedSlop else bendSlop
                            // bend: after a sideways swipe, or by a big drag when Barre is off or a barre is already held
                            if (t.mode == 0 && (fromY != null || !state.barreMode || barreHeld) && pull > startAt) {
                                t.mode = 2; state.haptics?.bendGrab(5 - t.row0)
                            }
                            if (t.mode == 1) {
                                val row = rowAt(c.position.y)
                                if (row != t.row1) {
                                    val lo0 = min(t.row0, t.row1); val hi0 = max(t.row0, t.row1)
                                    t.row1 = row
                                    val reached = if (row > hi0) row - hi0 else if (row < lo0) lo0 - row else 0
                                    if (reached > 0) state.haptics?.stringReach(reached)      // a tick for every string the finger moves onto
                                    if (state.soundOnTouch) {          // sound the strings the barre just reached
                                        var j = 0
                                        if (row > hi0) for (r in hi0 + 1..row) state.playAt(5 - r, t.fret, 0.7f, j++ * 9f)
                                        else if (row < lo0) for (r in lo0 - 1 downTo row) state.playAt(5 - r, t.fret, 0.7f, j++ * 9f)
                                    }
                                }
                            } else if (t.mode == 2) {
                                // bend grows from nothing the further you drag, up to the limit
                                val amt = (pull - startAt).coerceIn(0f, rowH * MAX_BEND_ROWS)
                                val shown = if (c.position.y >= (fromY ?: t.downY)) amt else -amt
                                val frac = amt / (rowH * MAX_BEND_ROWS)
                                state.setBend(5 - t.row0, shown, frac * 2f)
                                // tension ticks every eighth of the way (up and down), one firm stop at the limit
                                val stepNow = (frac * 8f).toInt()
                                if (frac >= 0.999f) { if (!t.atLimit) { t.atLimit = true; state.haptics?.bendLimit() } }
                                else { t.atLimit = false; if (stepNow != t.bendStep) state.haptics?.bendTension(frac) }
                                t.bendStep = stepNow; t.bendFrac = frac
                            }
                        }
                    } else {
                        if (capoPtrs.remove(c.id) && state.capo > 0) state.haptics?.capoDrop()
                        val t = touches.remove(c.id)
                        if (t != null && t.mode == 2) { state.endBend(5 - t.row0); state.haptics?.bendRelease(t.bendFrac) }
                        else if (t != null) state.haptics?.fretRelease()
                    }
                    c.consume()
                }
                val m = HashMap<Int, Int>()
                val bars = ArrayList<IntArray>()
                for (t in touches.values) {
                    val lo = min(t.row0, t.row1); val hi = max(t.row0, t.row1)
                    for (r in lo..hi) { val st = 5 - r; m[st] = max(m[st] ?: 0, t.fret) }
                    if (hi > lo) bars.add(intArrayOf(t.fret, lo, hi))
                }
                state.touched = m
                state.barres = bars
            }
        }
    }) {
        val scroll = state.scroll
        val rowH = size.height / 6
        val d0 = fretPos(scroll)
        fun fx(k: Float) = (fretPos(k) - d0) / WINDOW * size.width           // x of fret wire k (0 = nut)
        fun cxOf(f: Int) = (fx(f - 1f) + fx(f.toFloat())) / 2f               // middle of fret f
        fun rrOf(f: Int) = min(rowH * 0.4f, (fx(f.toFloat()) - fx(f - 1f)) * 0.32f)   // finger size follows the fret size
        drawRect(cs.surfaceContainerHigh)
        for (k in intArrayOf(3, 5, 7, 9, 12, 15, 17, 19, 21)) {
            val cx = cxOf(k)
            if (k > fretCount(state.electric) || cx < -60f || cx > size.width + 60f) continue
            val r = min(rowH * 0.16f, (fx(k.toFloat()) - fx(k - 1f)) * 0.14f)
            if (k == 12) {
                drawCircle(Color(0x55FFFFFF), r, Offset(cx, rowH * 2)); drawCircle(Color(0x55FFFFFF), r, Offset(cx, rowH * 4))
            } else drawCircle(Color(0x55FFFFFF), r, Offset(cx, rowH * 3))
        }
        val lastK = ceil(fretAt(min(d0 + WINDOW, 0.99f))).toInt()
        for (k in floor(scroll).toInt()..lastK) {
            val x = fx(k.toFloat())
            if (k == 0) drawRect(Color(0xFFF2EBD3), Offset(x - 8.dp.toPx(), 0f), Size(8.dp.toPx(), size.height))
            else if (k <= fretCount(state.electric)) drawLine(Color(0xFFB8BCC2), Offset(x, 0f), Offset(x, size.height), 3.dp.toPx())
        }
        for (r in 0..5) {
            val s = 5 - r; val y = (r + 0.5f) * rowH
            val col = if (s < 3) wound else clear
            val dy = state.bendDy[s]
            val f = state.touched[s]
            if (dy == null || f == null) drawLine(col, Offset(0f, y), Offset(size.width, y), thick[s].dp.toPx())
            else {   // a bent string is a V: the stretch from the nut slopes straight into your finger, then back out to the bridge
                val p = Path().apply {
                    moveTo(0f, y)
                    lineTo(cxOf(f), y + dy); lineTo(size.width, y)
                }
                drawPath(p, col, style = Stroke(thick[s].dp.toPx(), join = androidx.compose.ui.graphics.StrokeJoin.Round))
            }
        }
        fun capsule(f: Int, topRow: Int, botRow: Int, color: Color) {
            val rr = rrOf(f); val cx = cxOf(f)
            if (cx < -rr * 2 || cx > size.width + rr * 2) return
            val top = (topRow + 0.5f) * rowH - rr; val bottom = (botRow + 0.5f) * rowH + rr
            drawRoundRect(color, Offset(cx - rr, top), Size(2 * rr, bottom - top), CornerRadius(rr))
        }
        // capo: a bar across all six strings; the "open" notes sound (and are labelled) at the capo
        if (state.capo > 0) {
            capsule(state.capo, 0, 5, cs.secondary)
            val ccx = cxOf(state.capo); val crr = rrOf(state.capo)
            if (ccx > -crr * 2 && ccx < size.width + crr * 2)
                for (st in 0..5) if (state.touched[st] == null && state.effective(st) == state.capo)
                    noteText(tm, state.name(st, state.capo), ccx, (5 - st + 0.5f) * rowH, cs.onSecondary)
        }
        // chord shape: solid when auto-fret is on, hollow guide rings when off
        val ch = state.shownChord
        val cb = state.shownChordBarre
        val drawChordBarre = ch != null && cb != null && state.autoFret && state.barres.isEmpty() &&
            (cb[1]..cb[2]).all { state.chordOwns(5 - it) }
        if (drawChordBarre && cb != null) capsule(cb[0], cb[1], cb[2], cs.tertiary)
        if (ch != null) for (s in 0..5) {
            val f = ch[s]
            if (f < 1 || !state.chordOwns(s)) continue
            if (state.capo > 0 && f == state.capo) continue                 // open strings sit under the capo, labelled there
            val cx = cxOf(f); val rr = rrOf(f); val cy = (5 - s + 0.5f) * rowH
            if (drawChordBarre && cb != null && f == cb[0] && (5 - s) in cb[1]..cb[2]) {
                if (cx > -rr * 2 && cx < size.width + rr * 2) noteText(tm, state.name(s, f), cx, cy, cs.onTertiary)   // inside the barre
            } else finger(tm, state.name(s, f), cx, cy, rr, cs.tertiary, cs.onTertiary, ring = !state.autoFret)
        }
        // your own fingers: a barre is one long finger that stretches over the strings it covers
        for (b in state.barres) capsule(b[0], b[1], b[2], cs.primary)
        for ((s, f) in state.touched) {
            val cx = cxOf(f); val rr = rrOf(f)
            val cy = (5 - s + 0.5f) * rowH + (state.bendDy[s] ?: 0f)
            if (state.barres.any { it[0] == f && (5 - s) in it[1]..it[2] }) {
                if (cx > -rr * 2 && cx < size.width + rr * 2 && state.effective(s) == f) noteText(tm, state.name(s, f), cx, cy, cs.onPrimary)
            } else finger(tm, state.name(s, f), cx, cy, rr, cs.primary, cs.onPrimary, false)
        }
    }
}

@Composable
fun FretRail(frets: Int, scroll: Float, onScroll: (Float) -> Unit, capo: Int, haptics: Haptics?, modifier: Modifier) {
    val cs = MaterialTheme.colorScheme
    val tm = rememberTextMeasurer()
    val cur by rememberUpdatedState(scroll)
    val maxS = maxScroll(frets)
    Canvas(
        modifier
            .pointerInput(frets) {
                detectTapGestures { o -> haptics?.railTap(); onScroll(fretAt(fretPos(o.x / size.width * frets) - WINDOW / 2f).coerceIn(0f, maxS)) }
            }
            .pointerInput(frets) {
                detectHorizontalDragGestures { _, dx ->
                    val next = (cur + dx / size.width * frets).coerceIn(0f, maxS)
                    if (floor(next).toInt() != floor(cur).toInt()) haptics?.railStep()      // a faint tick for each fret that passes
                    onScroll(next)
                }
            }
    ) {
        val h = size.height
        drawRoundRect(cs.surfaceContainerHighest, Offset.Zero, size, CornerRadius(h / 2))
        val tx = scroll / frets * size.width
        val tw = fretAt(fretPos(scroll) + WINDOW) / frets * size.width - tx      // the rail is an even map; the box covers the length of neck on screen
        drawRoundRect(cs.primary.copy(alpha = 0.3f), Offset(tx, 0f), Size(tw, h), CornerRadius(h / 2))
        drawRoundRect(cs.primary, Offset(tx, 0f), Size(tw, h), CornerRadius(h / 2), Stroke(2.dp.toPx()))
        for (k in 1..frets) {
            val t = tm.measure("$k", TextStyle(fontSize = 10.sp))
            val x = (k - 0.5f) / frets * size.width
            if (k == capo) {                                   // where the capo is, on the map
                val cw = size.width / frets * 0.8f
                drawRoundRect(cs.secondary, Offset(x - cw / 2f, h * 0.08f), Size(cw, h * 0.84f), CornerRadius(cw / 2f))
            }
            drawText(t, if (k == capo) cs.onSecondary else cs.onSurfaceVariant, Offset(x - t.size.width / 2f, h * 0.40f - t.size.height / 2f))
            // fret markers, like the inlays on a real neck (double dot at 12)
            val dot = cs.onSurfaceVariant.copy(alpha = 0.75f)
            val dr = 2.2.dp.toPx(); val dyy = h * 0.80f
            when (k) {
                3, 5, 7, 9, 15, 17, 19, 21 -> drawCircle(dot, dr, Offset(x, dyy))
                12 -> { drawCircle(dot, dr, Offset(x - 4.dp.toPx(), dyy)); drawCircle(dot, dr, Offset(x + 4.dp.toPx(), dyy)) }
            }
        }
    }
}

@Composable
fun StringsPanel(state: GuitarState, modifier: Modifier) {
    val cs = boardScheme()
    Canvas(modifier.pointerInput(Unit) {
        awaitPointerEventScope {
            val lastRow = HashMap<PointerId, Int>()
            while (true) {
                val ev = awaitPointerEvent()
                val h = size.height.toFloat()
                val hp = state.haptics
                for (c in ev.changes) {
                    if (c.pressed) {
                        val row = (c.position.y / h * 6).toInt().coerceIn(0, 5)
                        val prev = lastRow[c.id]
                        if (prev == null) { state.pluck(5 - row, 0.7f); hp?.stringTap(5 - row, 0.7f) }
                        else if (prev != row) {
                            val dt = (c.uptimeMillis - c.previousUptimeMillis).coerceAtLeast(1L)
                            val speed = abs(c.position.y - c.previousPosition.y) / dt
                            val vel = (0.45f + speed * 0.25f).coerceIn(0.4f, 1f)
                            val step = if (row > prev) 1 else -1
                            // low string -> high string is a down-stroke; the other way is an up-stroke.
                            // They hit differently (see GuitarSynth.pluck) and the first strings hit ring a bit louder.
                            val down = row < prev
                            val gap = if (down) 10f else 7f
                            var r = prev + step
                            var j = 0
                            val crossed = ArrayList<Int>()
                            while (true) { state.pluck(5 - r, vel * (1f - 0.04f * j), j * gap, down); crossed.add(5 - r); j++; if (r == row) break; r += step }
                            hp?.strum(crossed.toIntArray(), vel, down, gap)
                        }
                        lastRow[c.id] = row
                    } else if (lastRow.remove(c.id) != null) hp?.stringRelease()
                    c.consume()
                }
            }
        }
    }) {
        val now = state.tick
        val rowH = size.height / 6
        drawRect(cs.surfaceContainerHigh)
        if (state.electric) drawPickups(state.amp.pickup, cs, rowH)
        else {
            drawCircle(cs.surfaceContainerLowest, size.height * 0.36f, Offset(size.width * 0.3f, size.height / 2))
            drawCircle(cs.outlineVariant, size.height * 0.36f, Offset(size.width * 0.3f, size.height / 2), style = Stroke(6.dp.toPx()))
        }
        val x0 = 0f; val x1 = size.width * 0.89f
        drawRoundRect(cs.outlineVariant, Offset(size.width * 0.86f, rowH * 0.2f), Size(size.width * 0.08f, size.height - rowH * 0.4f), CornerRadius(8.dp.toPx()))
        for (r in 0..5) {
            val s = 5 - r; val y = (r + 0.5f) * rowH
            val t = (now - state.stamps[s]) / 1e9f
            val amp = if (t in 0f..3f) state.amps[s] * exp(-t * 3.2f) * cos(t * 2f * PI.toFloat() * 14f) * rowH * 0.3f else 0f
            val p = Path().apply {
                moveTo(x0, y)
                for (i in 1..24) { val x = x0 + (x1 - x0) * i / 24f; lineTo(x, y + amp * sin(PI.toFloat() * i / 24f)) }
            }
            drawPath(p, if (s < 3) wound else clear, style = Stroke(thick[s].dp.toPx(), cap = StrokeCap.Round))
        }
    }
}

/** Three single-coil pickups under the strings (neck, middle, bridge); the ones switched on are outlined. */
private fun DrawScope.drawPickups(position: Int, cs: ColorScheme, rowH: Float) {
    // which of neck / middle / bridge each selector position uses
    val on = when (position) { 0 -> 4; 1 -> 6; 2 -> 2; 3 -> 3; else -> 1 }
    val w = size.width * 0.14f
    for (i in 0..2) {
        val left = size.width * (0.12f + 0.23f * i)
        val top = Offset(left, rowH * 0.15f)
        val box = Size(w, size.height - rowH * 0.3f)
        val corner = CornerRadius(w / 2)
        val active = on and (1 shl i) != 0
        drawRoundRect(cs.surfaceContainerLowest, top, box, corner)
        drawRoundRect(if (active) cs.primary else cs.outlineVariant, top, box, corner, style = Stroke(3.dp.toPx()))
        for (r in 0..5) drawCircle(cs.outline, 3.dp.toPx(), Offset(left + w / 2, (r + 0.5f) * rowH))     // pole pieces
    }
}

private const val HOLD_MS = 300L   // how long a finger must rest on an electric control before it works

/**
 * The pickup selector and volume / tone knobs above the strings. Hold briefly to unlock; then drag the blade to pick a
 * pickup; drag a knob sideways or up/down to turn it. The same settings are in the Tune sheet.
 */
@Composable
fun ElectricControls(state: GuitarState, modifier: Modifier) {
    val cs = boardScheme()   // same dark colours as the strings panel it sits on
    val tm = rememberTextMeasurer()
    val amp = state.amp
    var held by remember { mutableIntStateOf(0) }    // which control is unlocked (0 = none)
    Canvas(modifier
        .semantics { contentDescription = "Pickup ${PICKUPS[amp.pickup]}, volume ${(amp.volume * 10).toInt()}, tone ${(amp.tone * 10).toInt()}" }
        .pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val w = size.width.toFloat()
                // 1 = selector, 2 = volume, 3 = tone
                val target = if (down.position.x < w * 0.46f) 1 else if (down.position.x < w * 0.68f) 2 else 3
                // the finger has to rest here first, so a stray touch or swipe while strumming changes nothing
                val gaveUp = withTimeoutOrNull(HOLD_MS) {
                    while (true) {
                        val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        if (!c.pressed || (c.position - down.position).getDistance() > viewConfiguration.touchSlop) break
                    }
                }
                if (gaveUp != null) {                  // let go or moved too soon: the faintest tick says "not unlocked"
                    state.haptics?.tick(0.15f)
                    return@awaitEachGesture
                }
                held = target
                state.haptics?.longPress()

                fun pickAt(x: Float) {
                    val x0 = w * 0.06f; val x1 = w * 0.42f
                    val p = 4 - ((x - x0) / (x1 - x0) * 4f).roundToInt().coerceIn(0, 4)
                    val a = state.amp
                    if (p != a.pickup) { state.changeAmp(a.copy(pickup = p)); state.haptics?.tick(0.45f) }
                }
                if (target == 1) pickAt(down.position.x)
                try {
                    while (true) {
                        val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        if (!c.pressed) break
                        if (target == 1) pickAt(c.position.x)
                        else {
                            val a = state.amp
                            val d = (c.position.x - c.previousPosition.x) - (c.position.y - c.previousPosition.y)
                            val old = if (target == 2) a.volume else a.tone
                            val v = (old + d / 110.dp.toPx()).coerceIn(0f, 1f)
                            if (floor(v * 10f) != floor(old * 10f)) state.haptics?.tick(0.3f)
                            state.changeAmp(if (target == 2) a.copy(volume = v) else a.copy(tone = v))
                        }
                        c.consume()
                    }
                } finally { held = 0 }
            }
        }) {
        val cy = size.height / 2
        val label = TextStyle(fontSize = 10.sp, fontWeight = FontWeight.Bold)
        // a soft ring shows which control is now unlocked
        if (held == 1) drawRoundRect(cs.primary.copy(alpha = 0.2f), Offset(size.width * 0.02f, cy - 15.dp.toPx()), Size(size.width * 0.44f, 30.dp.toPx()), CornerRadius(15.dp.toPx()))
        else if (held != 0) drawCircle(cs.primary.copy(alpha = 0.3f), min(size.height * 0.45f, 14.dp.toPx()) + 4.dp.toPx(), Offset(size.width * (if (held == 2) 0.55f else 0.80f), cy))
        // 5-way blade switch: neck on the left, bridge on the right, like the pickups above
        val x0 = size.width * 0.06f; val x1 = size.width * 0.42f
        drawLine(cs.outlineVariant, Offset(x0, cy), Offset(x1, cy), 5.dp.toPx(), StrokeCap.Round)
        for (i in 0..4) drawCircle(cs.outline, 2.dp.toPx(), Offset(x0 + (x1 - x0) * i / 4f, cy))
        val lever = x0 + (x1 - x0) * (4 - amp.pickup) / 4f
        drawLine(cs.primary, Offset(lever, cy - 11.dp.toPx()), Offset(lever, cy + 11.dp.toPx()), 7.dp.toPx(), StrokeCap.Round)
        fun knob(x: Float, value: Float, name: String) {
            val r = min(size.height * 0.45f, 14.dp.toPx())
            drawCircle(cs.secondaryContainer, r, Offset(x, cy))
            val a = (135f + 270f * value) * PI.toFloat() / 180f
            drawLine(cs.onSecondaryContainer, Offset(x, cy), Offset(x + r * cos(a), cy + r * sin(a)), 2.5.dp.toPx(), StrokeCap.Round)
            val t = tm.measure(name, label)
            drawText(t, cs.onSurfaceVariant, Offset(x + r + 3.dp.toPx(), cy - t.size.height / 2f))
        }
        knob(size.width * 0.55f, amp.volume, "V")
        knob(size.width * 0.80f, amp.tone, "T")
    }
}

/** A titled block of related settings. */
@Composable
private fun SettingsCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            content()
        }
    }
}

/** name, slider and value on one line */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SliderRow(name: String, value: Float, range: ClosedFloatingPointRange<Float> = 0f..1f,
                      shown: String = "${(value * 100).toInt()}%", set: (Float) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(name, Modifier.width(88.dp), style = MaterialTheme.typography.bodyMedium, maxLines = 1)
        // the default empty-track colour is nearly the card's own colour, so the unfilled part vanished at low values
        Slider(value = value, onValueChange = set, valueRange = range, modifier = Modifier.weight(1f),
            // own track: keeps the gap round the handle, but the short end piece shrinks smoothly instead of vanishing
            track = { slider ->
                val f = ((slider.value - slider.valueRange.start) / (slider.valueRange.endInclusive - slider.valueRange.start)).coerceIn(0f, 1f)
                val on = MaterialTheme.colorScheme.primary; val off = MaterialTheme.colorScheme.outlineVariant
                Canvas(Modifier.fillMaxWidth().height(16.dp)) {
                    val x = f * size.width; val gap = 8.dp.toPx(); val outer = 8.dp.toPx(); val inner = CornerRadius(2.dp.toPx())
                    val pill = Path().apply { addRoundRect(RoundRect(0f, 0f, size.width, size.height, CornerRadius(outer))) }
                    clipPath(pill) {     // rounds the outer ends, however short a piece gets
                        if (x - gap > 0f) drawRoundRect(on, Offset(-outer, 0f), Size(x - gap + outer, size.height), inner)
                        if (x + gap < size.width) drawRoundRect(off, Offset(x + gap, 0f), Size(size.width - x - gap + outer, size.height), inner)
                    }
                }
            })
        Text(shown, Modifier.width(60.dp), style = MaterialTheme.typography.labelLarge, maxLines = 1,
            textAlign = androidx.compose.ui.text.style.TextAlign.End)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ElectricSection(state: GuitarState) {
    val a = state.amp
    fun db(v: Float) = "%+.0f dB".format((v - 0.5f) * 20)
    var naming by remember { mutableStateOf(false) }
    Text("Electric guitar", style = MaterialTheme.typography.titleMedium)
    SettingsCard("Presets") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (p in ELECTRIC_PRESETS)
                FilterChip(selected = p.isOn(a), onClick = { state.changeAmp(p.apply(a)); state.haptics?.tick(0.45f) }, label = { Text(p.name) })
            for (p in state.userPresets.toList())                 // yours: tap to load, x to delete
                InputChip(selected = p.second == a, onClick = { state.changeAmp(p.second); state.haptics?.tick(0.45f) },
                    label = { Text(p.first) },
                    trailingIcon = { Text("×", Modifier.clickable { state.userPresets.remove(p); state.haptics?.tick(0.45f) }.padding(horizontal = 6.dp),
                        style = MaterialTheme.typography.titleMedium) })
            if (state.userPresets.size < 12)
                AssistChip(onClick = { naming = true }, label = { Text("+ Save current") },
                    colors = AssistChipDefaults.assistChipColors(labelColor = MaterialTheme.colorScheme.onSurfaceVariant))   // same as the other chips
        }
        Text("The built-in presets set gain, EQ and effects only. Saved ones keep every electric setting, pickup, volume and tone included.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (naming) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { naming = false },
            title = { Text("Save preset") },
            text = { OutlinedTextField(value = name, onValueChange = { name = it.take(14) }, singleLine = true, label = { Text("Name") }) },
            confirmButton = {
                TextButton(onClick = {
                    val n = name.replace("|", "").replace(";", "").trim().ifEmpty { "Custom ${state.userPresets.size + 1}" }
                    val at = state.userPresets.indexOfFirst { it.first == n }
                    if (at >= 0) state.userPresets[at] = n to a else state.userPresets.add(n to a)      // same name = overwrite
                    state.haptics?.click(0.45f); naming = false
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { naming = false }) { Text("Cancel") } }
        )
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SettingsCard("Guitar") {
                // one line, neck on the left and bridge on the right, like the pickups on the guitar (scrolls if it doesn't fit)
                val pickupScroll = rememberScrollState()
                Row(Modifier.scrollEdgeShadow(pickupScroll, MaterialTheme.colorScheme.surfaceContainerHigh).horizontalScroll(pickupScroll), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (i in PICKUPS.indices.reversed())
                        FilterChip(selected = a.pickup == i, onClick = { state.changeAmp(a.copy(pickup = i)); state.haptics?.tick(0.45f) },
                            label = { Text(PICKUPS[i]) })
                }
                SliderRow("Volume", a.volume) { state.changeAmp(a.copy(volume = it)) }
                SliderRow("Tone", a.tone) { state.changeAmp(a.copy(tone = it)) }
            }
            SettingsCard("Amp EQ") {
                SliderRow("Bass", a.bass, shown = db(a.bass)) { state.changeAmp(a.copy(bass = it)) }
                SliderRow("Mid", a.mid, shown = db(a.mid)) { state.changeAmp(a.copy(mid = it)) }
                SliderRow("Treble", a.treble, shown = db(a.treble)) { state.changeAmp(a.copy(treble = it)) }
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SettingsCard("Gain") {
                SliderRow("Drive", a.drive) { state.changeAmp(a.copy(drive = it)) }
                SliderRow("Distortion", a.distortion) { state.changeAmp(a.copy(distortion = it)) }
            }
            SettingsCard("Space") {
                SliderRow("Reverb", a.reverb) { state.changeAmp(a.copy(reverb = it)) }
                SliderRow("Delay", a.delay) { state.changeAmp(a.copy(delay = it)) }
                SliderRow("Delay time", a.delayMs, 60f..900f, "${a.delayMs.toInt()} ms") { state.changeAmp(a.copy(delayMs = it)) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TuningSheet(state: GuitarState, onDismiss: () -> Unit) {
    fun setAll(vararg o: Int) { for (i in 0..5) state.offsets[i] = o[i] }
    val panel = MaterialTheme.colorScheme.surfaceContainerLow
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
      Surface(Modifier.fillMaxWidth(0.94f).fillMaxHeight(0.92f), shape = RoundedCornerShape(28.dp), color = panel) {
        Column(Modifier.fillMaxSize()) {
          Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 12.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Settings", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
            TextButton(onClick = onDismiss) { Text("Done") }
          }
          val sheetScroll = rememberScrollState()
          Column(Modifier.weight(1f).scrollEdgeShadow(sheetScroll, panel, vertical = true).padding(horizontal = 24.dp).verticalScroll(sheetScroll),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (state.electric) ElectricSection(state)

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SettingsCard("Playing") {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Auto-fret chosen chord")
                                Text("Off = just shows hollow guide rings and you place your own fingers",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Switch(checked = state.autoFret, onCheckedChange = { state.autoFret = it; state.haptics?.toggle(it) })
                        }
                    }
                    SettingsCard("Tuning") {
                        Text("Tune whole guitar to (low string note)", style = MaterialTheme.typography.labelLarge)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            for (n in NOTES.indices) {
                                val off = Math.floorMod(n - 4 + 6, 12) - 6        // semitones relative to E; E = standard
                                FilterChip(selected = state.offsets.all { it == off }, onClick = { setAll(off, off, off, off, off, off); state.haptics?.tick(0.45f) },
                                    label = { Text(NOTES[n]) })
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Text("Presets", style = MaterialTheme.typography.labelLarge)
                        val presets = listOf(                                    // name to per-string offsets in semitones from standard (low string first)
                            "Drop D" to intArrayOf(-2, 0, 0, 0, 0, 0),             // D A D G B E
                            "Drop Db" to intArrayOf(-3, -1, -1, -1, -1, -1),       // Db Ab Db Gb Bb Eb
                            "Drop C" to intArrayOf(-4, -2, -2, -2, -2, -2),        // C G C F A D
                            "DADGAD" to intArrayOf(-2, 0, 0, 0, -2, -2),           // D A D G A D
                            "Open G" to intArrayOf(-2, -2, 0, 0, 0, -2),           // D G D G B D
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            for ((name, o) in presets) {
                                FilledTonalButton(onClick = { setAll(*o); state.haptics?.tick(0.45f) }) { Text(name) }
                            }
                        }
                        SliderRow("Fine tune", state.cents, -50f..50f, "%+.0f cents".format(state.cents)) { v ->
                            if (floor(v / 5f) != floor(state.cents / 5f)) state.haptics?.tick(0.3f)
                            state.cents = v
                        }
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SettingsCard("Strings") {
                        for (s in 5 downTo 0) {                                   // string 1 (high E) first, like the fretboard
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("String ${6 - s}", Modifier.weight(1f), maxLines = 1)
                                FilledTonalIconButton(modifier = Modifier.size(40.dp), onClick = { state.offsets[s] = state.offsets[s] - 1; state.haptics?.tick(0.45f) }) { Text("−") }
                                Text(state.name(s), Modifier.width(36.dp), style = MaterialTheme.typography.titleLarge, maxLines = 1,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                                FilledTonalIconButton(modifier = Modifier.size(40.dp), onClick = { state.offsets[s] = state.offsets[s] + 1; state.haptics?.tick(0.45f) }) { Text("+") }
                                FilledIconButton(modifier = Modifier.size(40.dp), onClick = { state.playAt(s, 0, 0.8f, ignoreCapo = true); state.haptics?.stringTap(s, 0.8f) }) {
                                    val c = LocalContentColor.current              // a drawn triangle: the text glyph sits off-centre
                                    Canvas(Modifier.size(16.dp)) {
                                        val w = size.width; val h = size.height
                                        drawPath(Path().apply { moveTo(w * 0.27f, h * 0.12f); lineTo(w * 0.27f, h * 0.88f); lineTo(w * 0.87f, h * 0.5f); close() }, c)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Text(state.audioStatus(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(24.dp))
          }
        }
      }
    }
}
