package com.example.nylon

import android.content.Context
import java.io.DataInputStream
import kotlin.math.abs

/**
 * Clean electric guitar recordings (CC0, FreePats "Electric Guitar FSBS", see assets/LICENSE-electric-samples.txt),
 * packed by tools/build_electric_pack.py.
 *
 * Unlike the nylon set, not every fret was recorded. Each recorded note knows its pitch and string, and every
 * (string, fret) is played by the nearest one, shifted to pitch.
 */
class ElectricBank {
    class Sample(val midi: Int, val string: Int, val layer: Int, val take: Int, @Volatile var pcm: ShortArray? = null)

    @Volatile private var samples: List<Sample> = emptyList()
    @Volatile var loaded = 0; private set
    @Volatile private var started = false

    /**
     * The decoded recording closest to [midi]. A recording from another string counts as slightly further away.
     * [layer] 0 = soft, 1 = hard; [take] picks between two recordings, so down- and up-strokes differ.
     */
    fun nearest(midi: Int, string: Int, layer: Int, take: Int): Sample? {
        var best: Sample? = null
        var bestCost = Float.MAX_VALUE
        for (s in samples) {
            if (s.pcm == null) continue
            val cost = abs(s.midi - midi) + 0.3f * abs(s.string - string) +
                (if (s.layer != layer) 0.8f else 0f) + (if (s.take != take) 0.1f else 0f)
            if (cost < bestCost) { best = s; bestCost = cost }
        }
        return best
    }

    @Synchronized
    fun load(ctx: Context) {
        if (started) return
        started = true
        Thread {
            try {
                val list = ArrayList<Sample>()
                val bytes = ArrayList<ByteArray>()
                DataInputStream(ctx.assets.open("electric.pack").buffered(1 shl 16)).use { inp ->
                    val magic = ByteArray(4); inp.readFully(magic)
                    if (String(magic) != "ELG1") return@Thread
                    repeat(inp.readUnsignedShort()) {
                        list.add(Sample(inp.readUnsignedByte(), inp.readUnsignedByte(), inp.readUnsignedByte(), inp.readUnsignedByte()))
                        val b = ByteArray(inp.readInt()); inp.readFully(b); bytes.add(b)
                    }
                }
                samples = list
                // the range of open chords first
                val pool = java.util.concurrent.Executors.newFixedThreadPool(DECODE_THREADS)
                for (i in list.indices.sortedBy { abs(list[it].midi - 52) }) pool.execute {
                    val pcm = decodeOgg(bytes[i])
                    if (pcm != null) {
                        list[i].pcm = pcm
                        synchronized(list) { loaded++ }
                    }
                }
                pool.shutdown()
            } catch (t: Throwable) {
                // no samples -> the synthesized string (through the amp) keeps working
            }
        }.start()
    }
}
