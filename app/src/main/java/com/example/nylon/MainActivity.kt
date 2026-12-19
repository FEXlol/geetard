package com.example.nylon

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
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

const val VISIBLE = 6f      // frets visible at once
const val TOTAL = 22        // frets on the neck
val NOTES = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")

class GuitarState(private val synth: GuitarSynth) {
    val base = intArrayOf(40, 45, 50, 55, 59, 64)            // E2 A2 D3 G3 B3 E4 (index 0 = low E)
    val offsets = mutableStateListOf(0, 0, 0, 0, 0, 0)        // per-string tuning, semitones
    var cents by mutableFloatStateOf(0f)
    var soundOnTouch by mutableStateOf(false)
    var fretted by mutableStateOf<Map<Int, Int>>(emptyMap())  // string -> fret held down
    var tick by mutableLongStateOf(0L)
    val stamps = LongArray(6); val amps = FloatArray(6); var lastAny = 0L

    fun midi(s: Int, fret: Int) = base[s] + offsets[s] + fret
    fun name(s: Int, fret: Int = 0) = NOTES[Math.floorMod(midi(s, fret), 12)]
    private fun freq(s: Int, fret: Int) = 440.0 * 2.0.pow((midi(s, fret) - 69 + cents / 100.0) / 12.0)

    fun playAt(s: Int, fret: Int, vel: Float) {
        synth.pluck(s, freq(s, fret), vel)
        val now = System.nanoTime(); stamps[s] = now; amps[s] = vel; lastAny = now
    }
    fun pluck(s: Int, vel: Float) = playAt(s, fretted[s] ?: 0, vel)
}

class MainActivity : ComponentActivity() {
    private val synth = GuitarSynth()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        setContent { NylonTheme { GuitarApp(remember { GuitarState(synth) }) } }
    }
    override fun onStart() { super.onStart(); synth.start() }
    override fun onStop() { super.onStop(); synth.stop() }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun NylonTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val ctx = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialExpressiveTheme(colorScheme = scheme, motionScheme = MotionScheme.expressive(), content = content)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun GuitarApp(state: GuitarState) {
    var showTuning by remember { mutableStateOf(false) }
    var scroll by remember { mutableFloatStateOf(0f) }
    val cs = MaterialTheme.colorScheme

    LaunchedEffect(Unit) {            // drives the string-vibration animation only while something rings
        while (true) androidx.compose.runtime.withFrameNanos {
            if (System.nanoTime() - state.lastAny < 3_000_000_000L) state.tick = System.nanoTime()
        }
    }

    Surface(Modifier.fillMaxSize(), color = cs.surface) {
        Column(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout)
                .padding(horizontal = 12.dp, vertical = 6.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Nylon", style = MaterialTheme.typography.titleLarge, color = cs.primary)
                Text((0..5).joinToString("  ") { state.name(it) },
                    style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
                Spacer(Modifier.weight(1f))
                ToggleButton(checked = state.soundOnTouch, onCheckedChange = { state.soundOnTouch = it }) {
                    Text("Sound on touch")
                }
                Button(onClick = { showTuning = true }) { Text("Tune") }
            }
            Row(Modifier.weight(1f).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // ---- Left: fretboard (3/4) ----
                Column(Modifier.weight(3f).fillMaxHeight()) {
                    Row(Modifier.weight(1f).clip(RoundedCornerShape(28.dp))) {
                        Column(Modifier.width(44.dp).fillMaxHeight().background(cs.surfaceContainerHighest)) {
                            for (r in 0..5) {
                                val s = 5 - r
                                Box(Modifier.weight(1f).fillMaxWidth().clickable { state.playAt(s, 0, 0.8f) },
package com.example.nylon

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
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

const val VISIBLE = 6f      // frets visible at once
const val TOTAL = 22        // frets on the neck
val NOTES = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")

class GuitarState(private val synth: GuitarSynth) {
    val base = intArrayOf(40, 45, 50, 55, 59, 64)            // E2 A2 D3 G3 B3 E4 (index 0 = low E)
    val offsets = mutableStateListOf(0, 0, 0, 0, 0, 0)        // per-string tuning, semitones
    var cents by mutableFloatStateOf(0f)
    var soundOnTouch by mutableStateOf(false)
    var fretted by mutableStateOf<Map<Int, Int>>(emptyMap())  // string -> fret held down
    var tick by mutableLongStateOf(0L)
    val stamps = LongArray(6); val amps = FloatArray(6); var lastAny = 0L

    fun midi(s: Int, fret: Int) = base[s] + offsets[s] + fret
    fun name(s: Int, fret: Int = 0) = NOTES[Math.floorMod(midi(s, fret), 12)]
    private fun freq(s: Int, fret: Int) = 440.0 * 2.0.pow((midi(s, fret) - 69 + cents / 100.0) / 12.0)

    fun playAt(s: Int, fret: Int, vel: Float) {
        synth.pluck(s, freq(s, fret), vel)
        val now = System.nanoTime(); stamps[s] = now; amps[s] = vel; lastAny = now
    }
    fun pluck(s: Int, vel: Float) = playAt(s, fretted[s] ?: 0, vel)
}

class MainActivity : ComponentActivity() {
    private val synth = GuitarSynth()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        setContent { NylonTheme { GuitarApp(remember { GuitarState(synth) }) } }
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

@Composable
fun GuitarApp(state: GuitarState) {
    var showTuning by remember { mutableStateOf(false) }
    var scroll by remember { mutableFloatStateOf(0f) }
    val cs = MaterialTheme.colorScheme

    LaunchedEffect(Unit) {            // drives the string-vibration animation only while something rings
        while (true) androidx.compose.runtime.withFrameNanos {
            if (System.nanoTime() - state.lastAny < 3_000_000_000L) state.tick = System.nanoTime()
        }
    }

    Surface(Modifier.fillMaxSize(), color = cs.surface) {
        Column(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout)
                .padding(horizontal = 12.dp, vertical = 6.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Nylon", style = MaterialTheme.typography.titleLarge, color = cs.primary)
                Text((0..5).joinToString("  ") { state.name(it) },
                    style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
                Spacer(Modifier.weight(1f))
                FilterChip(selected = state.soundOnTouch, onClick = { state.soundOnTouch = !state.soundOnTouch },
                    label = { Text("Sound on touch") })
                Button(onClick = { showTuning = true }) { Text("Tune") }
            }
            Row(Modifier.weight(1f).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // ---- Left: fretboard (3/4) ----
                Column(Modifier.weight(3f).fillMaxHeight()) {
                    Row(Modifier.weight(1f).clip(RoundedCornerShape(28.dp))) {
                        Column(Modifier.width(44.dp).fillMaxHeight().background(cs.surfaceContainerHighest)) {
                            for (r in 0..5) {
                                val s = 5 - r
                                Box(Modifier.weight(1f).fillMaxWidth().clickable { state.playAt(s, 0, 0.8f) },
                                    contentAlignment = Alignment.Center) {
                                    Text(state.name(s), style = MaterialTheme.typography.labelLarge, color = cs.onSurface)
                                }
                            }
                        }
                        Fretboard(state, scroll, Modifier.weight(1f).fillMaxHeight())
                    }
                    FretRail(scroll, { scroll = it }, Modifier.fillMaxWidth().height(36.dp).padding(top = 6.dp))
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
}

private val thick = floatArrayOf(4.5f, 3.8f, 3.1f, 2.2f, 1.8f, 1.4f)
private val wound = Color(0xFFD4A85A)
private val clear = Color(0xFFEFEAD8)

@Composable
fun Fretboard(state: GuitarState, scroll: Float, modifier: Modifier) {
    val cs = MaterialTheme.colorScheme
    val tm = rememberTextMeasurer()
    val scrollNow by rememberUpdatedState(scroll)

    Canvas(modifier.pointerInput(Unit) {
        awaitPointerEventScope {
            val touches = HashMap<PointerId, IntArray>()
            while (true) {
                val ev = awaitPointerEvent()
                val w = size.width.toFloat(); val h = size.height.toFloat()
                val fw = w / VISIBLE
                for (c in ev.changes) {
                    if (c.pressed) {
                        val s = 5 - (c.position.y / h * 6).toInt().coerceIn(0, 5)
                        val fret = ((c.position.x / fw + scrollNow).toInt() + 1).coerceIn(1, TOTAL)
                        val old = touches[c.id]
                        if (old == null || old[0] != s || old[1] != fret) {
                            touches[c.id] = intArrayOf(s, fret)
                            if (state.soundOnTouch) state.playAt(s, fret, 0.7f)
                        }
                    } else touches.remove(c.id)
                    c.consume()
                }
                val m = HashMap<Int, Int>()
                for (t in touches.values) m[t[0]] = max(m[t[0]] ?: 0, t[1])
                state.fretted = m
            }
        }
    }) {
        val fw = size.width / VISIBLE
        val rowH = size.height / 6
        drawRect(Color(0xFF2E1D14))
        // inlay dots
        for (k in intArrayOf(3, 5, 7, 9, 12, 15, 17, 19, 21)) {
            val cx = (k - 0.5f - scroll) * fw
            if (cx < -fw || cx > size.width + fw) continue
            val r = rowH * 0.16f
            if (k == 12) {
                drawCircle(Color(0x55FFFFFF), r, Offset(cx, rowH * 2)); drawCircle(Color(0x55FFFFFF), r, Offset(cx, rowH * 4))
            } else drawCircle(Color(0x55FFFFFF), r, Offset(cx, rowH * 3))
        }
        // frets & nut
        for (k in floor(scroll).toInt()..ceil(scroll + VISIBLE).toInt()) {
            val x = (k - scroll) * fw
            if (k == 0) drawRect(Color(0xFFF2EBD3), Offset(x - 8.dp.toPx(), 0f), Size(8.dp.toPx(), size.height))
            else if (k <= TOTAL) drawLine(Color(0xFFB8BCC2), Offset(x, 0f), Offset(x, size.height), 3.dp.toPx())
        }
        // strings
        for (r in 0..5) {
            val s = 5 - r; val y = (r + 0.5f) * rowH
            drawLine(if (s < 3) wound else clear, Offset(0f, y), Offset(size.width, y), thick[s].dp.toPx())
        }
        // fingers
        for ((s, f) in state.fretted) {
            val cx = (f - 0.5f - scroll) * fw
            if (cx < -fw || cx > size.width + fw) continue
            val cy = (5 - s + 0.5f) * rowH
            drawCircle(cs.primary, min(rowH * 0.4f, fw * 0.32f), Offset(cx, cy))
            val t = tm.measure(state.name(s, f), TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Bold))
            drawText(t, cs.onPrimary, Offset(cx - t.size.width / 2f, cy - t.size.height / 2f))
        }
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
                            while (true) { state.pluck(5 - r, vel); if (r == row) break; r += step }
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
            Text("Tuning", style = MaterialTheme.typography.headlineSmall)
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

                                    contentAlignment = Alignment.Center) {
                                    Text(state.name(s), style = MaterialTheme.typography.labelLarge, color = cs.onSurface)
                                }
                            }
                        }
                        Fretboard(state, scroll, Modifier.weight(1f).fillMaxHeight())
                    }
                    FretRail(scroll, { scroll = it }, Modifier.fillMaxWidth().height(36.dp).padding(top = 6.dp))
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
}

private val thick = floatArrayOf(4.5f, 3.8f, 3.1f, 2.2f, 1.8f, 1.4f)
private val wound = Color(0xFFD4A85A)
private val clear = Color(0xFFEFEAD8)

@Composable
fun Fretboard(state: GuitarState, scroll: Float, modifier: Modifier) {
    val cs = MaterialTheme.colorScheme
    val tm = rememberTextMeasurer()
    val scrollNow by rememberUpdatedState(scroll)

    Canvas(modifier.pointerInput(Unit) {
        awaitPointerEventScope {
            val touches = HashMap<PointerId, IntArray>()
            while (true) {
                val ev = awaitPointerEvent()
                val w = size.width.toFloat(); val h = size.height.toFloat()
                val fw = w / VISIBLE
                for (c in ev.changes) {
                    if (c.pressed) {
                        val s = 5 - (c.position.y / h * 6).toInt().coerceIn(0, 5)
                        val fret = ((c.position.x / fw + scrollNow).toInt() + 1).coerceIn(1, TOTAL)
                        val old = touches[c.id]
                        if (old == null || old[0] != s || old[1] != fret) {
                            touches[c.id] = intArrayOf(s, fret)
                            if (state.soundOnTouch) state.playAt(s, fret, 0.7f)
                        }
                    } else touches.remove(c.id)
                    c.consume()
                }
                val m = HashMap<Int, Int>()
                for (t in touches.values) m[t[0]] = max(m[t[0]] ?: 0, t[1])
                state.fretted = m
            }
        }
    }) {
        val fw = size.width / VISIBLE
        val rowH = size.height / 6
        drawRect(Color(0xFF2E1D14))
        // inlay dots
        for (k in intArrayOf(3, 5, 7, 9, 12, 15, 17, 19, 21)) {
            val cx = (k - 0.5f - scroll) * fw
            if (cx < -fw || cx > size.width + fw) continue
            val r = rowH * 0.16f
            if (k == 12) {
                drawCircle(Color(0x55FFFFFF), r, Offset(cx, rowH * 2)); drawCircle(Color(0x55FFFFFF), r, Offset(cx, rowH * 4))
            } else drawCircle(Color(0x55FFFFFF), r, Offset(cx, rowH * 3))
        }
        // frets & nut
        for (k in floor(scroll).toInt()..ceil(scroll + VISIBLE).toInt()) {
            val x = (k - scroll) * fw
            if (k == 0) drawRect(Color(0xFFF2EBD3), Offset(x - 8.dp.toPx(), 0f), Size(8.dp.toPx(), size.height))
            else if (k <= TOTAL) drawLine(Color(0xFFB8BCC2), Offset(x, 0f), Offset(x, size.height), 3.dp.toPx())
        }
        // strings
        for (r in 0..5) {
            val s = 5 - r; val y = (r + 0.5f) * rowH
            drawLine(if (s < 3) wound else clear, Offset(0f, y), Offset(size.width, y), thick[s].dp.toPx())
        }
        // fingers
        for ((s, f) in state.fretted) {
            val cx = (f - 0.5f - scroll) * fw
            if (cx < -fw || cx > size.width + fw) continue
            val cy = (5 - s + 0.5f) * rowH
            drawCircle(cs.primary, min(rowH * 0.4f, fw * 0.32f), Offset(cx, cy))
            val t = tm.measure(state.name(s, f), TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Bold))
            drawText(t, cs.onPrimary, Offset(cx - t.size.width / 2f, cy - t.size.height / 2f))
        }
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
