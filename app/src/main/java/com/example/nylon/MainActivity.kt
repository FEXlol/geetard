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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

const val VISIBLE = 5f      // frets visible at once (bigger touch targets)
const val TOTAL = 22        // frets on the neck
const val MAX_SLOTS = 24    // chord buttons at the top (6 are shown at once, the rest scroll)
val NOTES = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")

val DEFAULT_SLOTS = listOf(4 to 1, 9 to 1, 11 to 2, 0 to 0, 7 to 0, 2 to 0)   // Em Am B7 C G D

fun loadSlots(ctx: Context): List<Pair<Int, Int>> {
    val str = ctx.getSharedPreferences("nylon", Context.MODE_PRIVATE).getString("slots", null) ?: return DEFAULT_SLOTS
    if (str.isBlank()) return emptyList()                       // the user removed every chord
    return try {
        str.split(",").map { val (a, b) = it.split(":"); a.toInt().coerceIn(0, 11) to b.toInt().coerceIn(0, ChordFinder.QUALITIES.size - 1) }
    } catch (e: Exception) { DEFAULT_SLOTS }
}

class GuitarState(private val synth: GuitarSynth, initialSlots: List<Pair<Int, Int>>) {
    val base = intArrayOf(40, 45, 50, 55, 59, 64)            // E2 A2 D3 G3 B3 E4 (index 0 = low E)
    val offsets = mutableStateListOf(0, 0, 0, 0, 0, 0)        // per-string tuning, semitones
    var cents by mutableFloatStateOf(0f)
    var soundOnTouch by mutableStateOf(false)
    var autoFret by mutableStateOf(true)                      // chord shape is fretted for you
    var touched by mutableStateOf<Map<Int, Int>>(emptyMap())  // string -> fret held by your fingers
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

    /** fret per string for the selected chord: -1 muted, 0 open */
    val chord: IntArray? by derivedStateOf {
        if (rootPc < 0) null
        else {
            val sh = tuningShift()
            ChordFinder.find(IntArray(6) { Math.floorMod(base[it] + offsets[it] - sh, 12) }, rootPc, ChordFinder.QUALITIES[quality].second)
        }
    }

    fun chordName(): String =
        if (rootPc < 0) "Nylon" else NOTES[rootPc] + (if (quality == 0) "" else ChordFinder.QUALITIES[quality].first)

    /** your fingers win; otherwise the chord shape (if auto-fret); otherwise open. -1 = muted */
    fun effective(s: Int): Int = touched[s] ?: (if (autoFret) chord?.get(s) else null) ?: 0

    fun midi(s: Int, fret: Int) = base[s] + offsets[s] + fret
    fun name(s: Int, fret: Int = 0) = NOTES[Math.floorMod(midi(s, fret), 12)]
    private fun freq(s: Int, fret: Int) = 440.0 * 2.0.pow((midi(s, fret) - 69 + cents / 100.0) / 12.0)

    fun playAt(s: Int, fret: Int, vel: Float, delayMs: Float = 0f) {
        // semis = which recorded note this is relative to a standard-tuned open string (fret + tuning offset)
        synth.pluck(s, freq(s, fret), vel, delayMs, offsets[s] + fret, cents)
        val now = System.nanoTime() + (delayMs * 1e6f).toLong()
        stamps[s] = now; amps[s] = vel; lastAny = now
    }
    fun pluck(s: Int, vel: Float, delayMs: Float = 0f) {
        val f = effective(s)
        if (f < 0) return
        playAt(s, f, vel, delayMs)
    }
}

class MainActivity : ComponentActivity() {
    private val synth = GuitarSynth()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        synth.loadSamples(applicationContext)     // real nylon recordings, decoded in the background
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        setContent { NylonTheme { GuitarApp(remember { GuitarState(synth, loadSlots(applicationContext)) }) } }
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GuitarApp(state: GuitarState) {
    var showTuning by remember { mutableStateOf(false) }
    var editing by remember { mutableIntStateOf(-1) }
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
    // when a chord is picked, slide the neck to where its shape lives
    LaunchedEffect(state.chord?.toList()) {
        val c = state.chord ?: return@LaunchedEffect
        val fretted = c.filter { it > 0 }
        if (fretted.isEmpty()) return@LaunchedEffect
        val target = if (fretted.max() <= VISIBLE.toInt()) 0f else (fretted.min() - 1).toFloat()
        state.scroll = target.coerceIn(0f, TOTAL - VISIBLE)
    }

    Surface(Modifier.fillMaxSize(), color = cs.surface) {
        Column(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout)
                .padding(horizontal = 12.dp, vertical = 6.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(state.chordName(), Modifier.width(64.dp), style = MaterialTheme.typography.titleLarge, color = cs.primary)
                BoxWithConstraints(Modifier.weight(1f)) {
                  val slotW = (maxWidth - 8.dp * 5) / 6            // 6 fit on screen; more scroll sideways
                  Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically,
                      horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.slots.forEachIndexed { i, (r, q) ->
                        val on = state.sel == i
                        Box(
                            Modifier.width(slotW).height(44.dp)
                                .clip(RoundedCornerShape(if (on) 14.dp else 22.dp))
                                .background(if (on) cs.primary else cs.secondaryContainer)
                                .combinedClickable(
                                    onClick = { state.sel = if (on) -1 else i },
                                    onLongClick = { state.sel = i; editing = i }),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(NOTES[r] + (if (q == 0) "" else ChordFinder.QUALITIES[q].first),
                                style = MaterialTheme.typography.titleMedium,
                                color = if (on) cs.onPrimary else cs.onSecondaryContainer)
                        }
                    }
                    if (state.slots.size < MAX_SLOTS) {
                        Box(
                            Modifier.height(44.dp).widthIn(min = 44.dp).clip(RoundedCornerShape(22.dp))
                                .background(cs.secondaryContainer)
                                .clickable { state.slots.add(0 to 0); state.sel = state.slots.size - 1; editing = state.sel },
                            contentAlignment = Alignment.Center
                        ) { Text("+", style = MaterialTheme.typography.titleLarge, color = cs.onSecondaryContainer) }
                    }
                  }
                }
                SoundToggle(state.soundOnTouch) { state.soundOnTouch = it }
                Button(onClick = { showTuning = true }) { Text("Tune") }
            }
            Row(Modifier.weight(1f).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // ---- Left: fretboard (3/4) ----
                Column(Modifier.weight(3f).fillMaxHeight()) {
                    Row(Modifier.weight(1f).clip(RoundedCornerShape(28.dp))) {
                        Column(Modifier.width(44.dp).fillMaxHeight().background(cs.surfaceContainerHighest)) {
                            val ch = state.chord
                            for (r in 0..5) {
                                val s = 5 - r
                                val muted = state.autoFret && ch != null && ch[s] < 0 && state.touched[s] == null
                                Box(Modifier.weight(1f).fillMaxWidth().clickable { state.playAt(s, 0, 0.8f) },
                                    contentAlignment = Alignment.Center) {
                                    Text(if (muted) "×" else state.name(s), style = MaterialTheme.typography.labelLarge,
                                        color = if (muted) cs.error else cs.onSurface)
                                }
                            }
                        }
                        Fretboard(state, Modifier.weight(1f).fillMaxHeight())
                    }
                    FretRail(state.scroll, { state.scroll = it }, Modifier.fillMaxWidth().height(36.dp).padding(top = 6.dp))
                }
                // ---- Right: strings (1/4) ----
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    StringsPanel(state, Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(28.dp)))
                    Spacer(Modifier.height(36.dp))
                }
            }
        }
    }
    if (showTuning) TuningSheet(state) { showTuning = false }
    if (editing in state.slots.indices) {
        val (r, q) = state.slots[editing]
        ChordEditDialog(r, q, { nr, nq -> state.slots[editing] = nr to nq; state.sel = editing },
            onRemove = {
                val i = editing
                state.slots.removeAt(i)
                state.sel = if (state.sel == i) -1 else if (state.sel > i) state.sel - 1 else state.sel
                editing = -1
            }) { editing = -1 }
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
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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

@Composable
fun Fretboard(state: GuitarState, modifier: Modifier) {
    val cs = MaterialTheme.colorScheme
    val tm = rememberTextMeasurer()
    val scrollNow by rememberUpdatedState(state.scroll)

    Canvas(modifier.pointerInput(Unit) {
        awaitPointerEventScope {
            // per finger: [startRow, currentRow, fret]. Dragging a finger down/up across strings = barre.
            val touches = HashMap<PointerId, IntArray>()
            while (true) {
                val ev = awaitPointerEvent()
                val w = size.width.toFloat(); val h = size.height.toFloat()
                val fw = w / VISIBLE
                for (c in ev.changes) {
                    if (c.pressed) {
                        val row = (c.position.y / h * 6).toInt().coerceIn(0, 5)
                        val fret = ((c.position.x / fw + scrollNow).toInt() + 1).coerceIn(1, TOTAL)
                        val old = touches[c.id]
                        if (old == null) {
                            touches[c.id] = intArrayOf(row, row, fret)
                            if (state.soundOnTouch) state.playAt(5 - row, fret, 0.7f)
                        } else if (old[1] != row || old[2] != fret) {
                            old[1] = row; old[2] = fret
                            if (state.soundOnTouch) state.playAt(5 - row, fret, 0.7f)
                        }
                    } else touches.remove(c.id)
                    c.consume()
                }
                val m = HashMap<Int, Int>()
                for (t in touches.values) {
                    for (r in min(t[0], t[1])..max(t[0], t[1])) {
                        val s = 5 - r
                        m[s] = max(m[s] ?: 0, t[2])
                    }
                }
                state.touched = m
            }
        }
    }) {
        val scroll = state.scroll
        val fw = size.width / VISIBLE
        val rowH = size.height / 6
        drawRect(Color(0xFF2E1D14))
        for (k in intArrayOf(3, 5, 7, 9, 12, 15, 17, 19, 21)) {
            val cx = (k - 0.5f - scroll) * fw
            if (cx < -fw || cx > size.width + fw) continue
            val r = rowH * 0.16f
            if (k == 12) {
                drawCircle(Color(0x55FFFFFF), r, Offset(cx, rowH * 2)); drawCircle(Color(0x55FFFFFF), r, Offset(cx, rowH * 4))
            } else drawCircle(Color(0x55FFFFFF), r, Offset(cx, rowH * 3))
        }
        for (k in floor(scroll).toInt()..ceil(scroll + VISIBLE).toInt()) {
            val x = (k - scroll) * fw
            if (k == 0) drawRect(Color(0xFFF2EBD3), Offset(x - 8.dp.toPx(), 0f), Size(8.dp.toPx(), size.height))
            else if (k <= TOTAL) drawLine(Color(0xFFB8BCC2), Offset(x, 0f), Offset(x, size.height), 3.dp.toPx())
        }
        for (r in 0..5) {
            val s = 5 - r; val y = (r + 0.5f) * rowH
            drawLine(if (s < 3) wound else clear, Offset(0f, y), Offset(size.width, y), thick[s].dp.toPx())
        }
        val rr = min(rowH * 0.4f, fw * 0.32f)
        // chord shape: solid when auto-fret is on, hollow guide rings when off
        val ch = state.chord
        if (ch != null) for (s in 0..5) {
            val f = ch[s]
            if (f >= 1 && state.touched[s] == null)
                finger(tm, state.name(s, f), (f - 0.5f - scroll) * fw, (5 - s + 0.5f) * rowH, rr,
                    cs.tertiary, cs.onTertiary, ring = !state.autoFret)
        }
        // your own fingers
        for ((s, f) in state.touched)
            finger(tm, state.name(s, f), (f - 0.5f - scroll) * fw, (5 - s + 0.5f) * rowH, rr, cs.primary, cs.onPrimary, false)
    }
}

@Composable
fun FretRail(scroll: Float, onScroll: (Float) -> Unit, modifier: Modifier) {
    val cs = MaterialTheme.colorScheme
    val tm = rememberTextMeasurer()
    val cur by rememberUpdatedState(scroll)
    val maxS = TOTAL - VISIBLE
    Canvas(
        modifier
            .pointerInput(Unit) {
                detectTapGestures { o -> onScroll((o.x / size.width * TOTAL - VISIBLE / 2).coerceIn(0f, maxS)) }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures { _, dx -> onScroll((cur + dx / size.width * TOTAL).coerceIn(0f, maxS)) }
            }
    ) {
        val h = size.height
        drawRoundRect(cs.surfaceContainerHighest, Offset.Zero, size, CornerRadius(h / 2))
        val tw = size.width * VISIBLE / TOTAL
        val tx = scroll / TOTAL * size.width
        drawRoundRect(cs.primary.copy(alpha = 0.3f), Offset(tx, 0f), Size(tw, h), CornerRadius(h / 2))
        drawRoundRect(cs.primary, Offset(tx, 0f), Size(tw, h), CornerRadius(h / 2), Stroke(2.dp.toPx()))
        for (k in 1..TOTAL) {
            val t = tm.measure("$k", TextStyle(fontSize = 10.sp))
            val x = (k - 0.5f) / TOTAL * size.width
            drawText(t, cs.onSurfaceVariant, Offset(x - t.size.width / 2f, (h - t.size.height) / 2f))
        }
    }
}

@Composable
fun StringsPanel(state: GuitarState, modifier: Modifier) {
    val cs = MaterialTheme.colorScheme
    Canvas(modifier.pointerInput(Unit) {
        awaitPointerEventScope {
            val lastRow = HashMap<PointerId, Int>()
            while (true) {
                val ev = awaitPointerEvent()
                val h = size.height.toFloat()
                for (c in ev.changes) {
                    if (c.pressed) {
                        val row = (c.position.y / h * 6).toInt().coerceIn(0, 5)
                        val prev = lastRow[c.id]
                        if (prev == null) state.pluck(5 - row, 0.7f)
                        else if (prev != row) {
                            val dt = (c.uptimeMillis - c.previousUptimeMillis).coerceAtLeast(1L)
                            val speed = abs(c.position.y - c.previousPosition.y) / dt
                            val vel = (0.45f + speed * 0.25f).coerceIn(0.4f, 1f)
                            val step = if (row > prev) 1 else -1
                            var r = prev + step
                            var j = 0
                            while (true) { state.pluck(5 - r, vel, j * 9f); j++; if (r == row) break; r += step }
                        }
                        lastRow[c.id] = row
                    } else lastRow.remove(c.id)
                    c.consume()
                }
            }
        }
    }) {
        val now = state.tick
        val rowH = size.height / 6
        drawRect(cs.surfaceContainerHigh)
        drawCircle(cs.surfaceContainerLowest, size.height * 0.36f, Offset(size.width * 0.3f, size.height / 2))
        drawCircle(cs.outlineVariant, size.height * 0.36f, Offset(size.width * 0.3f, size.height / 2), style = Stroke(6.dp.toPx()))
        val x0 = 0f; val x1 = size.width * 0.89f
        drawRoundRect(Color(0xFF2E1D14), Offset(size.width * 0.86f, rowH * 0.2f), Size(size.width * 0.08f, size.height - rowH * 0.4f), CornerRadius(8.dp.toPx()))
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

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TuningSheet(state: GuitarState, onDismiss: () -> Unit) {
    fun setAll(vararg o: Int) { for (i in 0..5) state.offsets[i] = o[i] }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.padding(horizontal = 24.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Settings", style = MaterialTheme.typography.headlineSmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Auto-fret chosen chord")
                    Text("Off = just shows hollow guide rings and you place your own fingers",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = state.autoFret, onCheckedChange = { state.autoFret = it })
            }
            Text("Chords: tap a slot at the top to switch chords, long-press a slot to change or remove it, tap + to add one. Touch a string with a finger to override the chord on that string; drag one finger down across several strings to barre.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

            Text("Tuning", style = MaterialTheme.typography.titleMedium)
            Text("Tune whole guitar to (low string note)", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (n in NOTES.indices) {
                    val off = Math.floorMod(n - 4 + 6, 12) - 6        // semitones relative to E; E = standard
                    FilterChip(selected = state.offsets.all { it == off }, onClick = { setAll(off, off, off, off, off, off) },
                        label = { Text(NOTES[n]) })
                }
            }
            Text("Presets", style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = { setAll(0, 0, 0, 0, 0, 0) }) { Text("Standard") }
                FilledTonalButton(onClick = { setAll(-2, 0, 0, 0, 0, 0) }) { Text("Drop D") }
                FilledTonalButton(onClick = { setAll(-2, 0, 0, 0, -2, -2) }) { Text("DADGAD") }
                FilledTonalButton(onClick = { setAll(-2, -2, 0, 0, 0, -2) }) { Text("Open G") }
            }
            Text("Strings", style = MaterialTheme.typography.labelLarge)
            for (s in 0..5) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("String ${6 - s}", Modifier.width(72.dp))
                    FilledTonalIconButton(onClick = { state.offsets[s] = state.offsets[s] - 1 }) { Text("−") }
                    Text(state.name(s), Modifier.width(40.dp), style = MaterialTheme.typography.titleLarge)
                    FilledTonalIconButton(onClick = { state.offsets[s] = state.offsets[s] + 1 }) { Text("+") }
                    FilledIconButton(onClick = { state.playAt(s, 0, 0.8f) }) { Text("▶") }
                }
            }
            Text("Fine tune: ${"%+.0f".format(state.cents)} cents", style = MaterialTheme.typography.labelLarge)
            Slider(value = state.cents, onValueChange = { state.cents = it }, valueRange = -50f..50f)
            Spacer(Modifier.height(24.dp))
        }
    }
}
