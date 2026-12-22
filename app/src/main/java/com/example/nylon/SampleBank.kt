package com.example.nylon

import android.content.Context
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.DataInputStream
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Real nylon-guitar recordings (CC0, "Meta nylon guitar", see assets/LICENSE-nylon-samples.txt).
 * One recording per string and fret (0..18/19), three layers: 0 = finger (soft), 1 = medium pick, 2 = hard pick.
 * All samples are mono, 32 kHz, trimmed to the pluck and pitch-corrected to A=440.
 *
 * assets/nylon.pack is produced by tools/build_pack.py. Samples are decoded on background threads
 * after launch; until a sample is ready the synth falls back to the Karplus-Strong string.
 */
class SampleBank {
    companion object {
        const val RATE = 32000
        const val LAYERS = 3
        const val STRINGS = 6
        const val FRETS = 20
        fun maxFret(string: Int) = if (string == 0 || string == 5) 19 else 18
    }

    private val data = Array(LAYERS) { Array(STRINGS) { arrayOfNulls<ShortArray>(FRETS) } }
    @Volatile var loaded = 0; private set
    @Volatile private var started = false

    fun get(layer: Int, string: Int, fret: Int): ShortArray? = data[layer][string][fret]

    @Synchronized
    fun load(ctx: Context) {
        if (started) return
        started = true
        Thread {
            try {
                val entries = ArrayList<Entry>()
                DataInputStream(ctx.assets.open("nylon.pack").buffered(1 shl 16)).use { inp ->
                    val magic = ByteArray(4); inp.readFully(magic)
                    if (String(magic) != "NYL1") return@Thread
                    val n = inp.readUnsignedShort()
                    repeat(n) {
                        val s = inp.readUnsignedByte(); val f = inp.readUnsignedByte(); val l = inp.readUnsignedByte()
                        val len = inp.readInt()
                        val b = ByteArray(len); inp.readFully(b)
                        entries.add(Entry(s, f, l, b))
                    }
                }
                // open position and the first frets are used most, so decode those first
                entries.sortWith(compareBy({ it.fret }, { it.layer }, { it.string }))
                val pool = Executors.newFixedThreadPool(DECODE_THREADS) { r ->   // several at once; the audio thread still has far higher priority
                    Thread {
                        try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DEFAULT) } catch (_: Throwable) {}
                        r.run()
                    }
                }
                for (e in entries) pool.execute {
                    val pcm = decodeOgg(e.bytes)
                    if (pcm != null && e.string < STRINGS && e.fret < FRETS && e.layer < LAYERS) {
                        data[e.layer][e.string][e.fret] = pcm
                        synchronized(data) { loaded++ }
                    }
                }
                pool.shutdown()
                pool.awaitTermination(2, TimeUnit.MINUTES)
            } catch (t: Throwable) {
                // no samples -> the synthesized string keeps working
            }
        }.also { it.priority = Thread.NORM_PRIORITY - 1; it.start() }
    }

    private class Entry(val string: Int, val fret: Int, val layer: Int, val bytes: ByteArray)
}

/** how many clips are decoded at once: more on phones with more cores */
internal val DECODE_THREADS = (Runtime.getRuntime().availableProcessors() - 2).coerceIn(2, 4)

/** Decodes one mono Ogg Vorbis clip to 16-bit PCM (shared by the nylon and electric banks). */
internal fun decodeOgg(bytes: ByteArray): ShortArray? {
    val ex = MediaExtractor()
    var codec: MediaCodec? = null
    try {
        ex.setDataSource(object : MediaDataSource() {
            override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
                if (position >= bytes.size) return -1
                val n = minOf(size, bytes.size - position.toInt())
                System.arraycopy(bytes, position.toInt(), buffer, offset, n)
                return n
            }
            override fun getSize(): Long = bytes.size.toLong()
            override fun close() {}
        })
        ex.selectTrack(0)
        val fmt = ex.getTrackFormat(0)
        codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(fmt, null, null, 0)
        codec.start()
        val info = MediaCodec.BufferInfo()
        var out = ShortArray(SampleBank.RATE * 4)
        var n = 0
        var inDone = false
        var outDone = false
        var spins = 0
        while (!outDone && spins < 2000) {
            if (!inDone) {
                val i = codec.dequeueInputBuffer(10_000)
                if (i >= 0) {
                    val buf = codec.getInputBuffer(i)!!
                    val sz = ex.readSampleData(buf, 0)
                    if (sz < 0) {
                        codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inDone = true
                    } else {
                        codec.queueInputBuffer(i, 0, sz, ex.sampleTime, 0)
                        ex.advance()
                    }
                }
            }
            val o = codec.dequeueOutputBuffer(info, 10_000)
            if (o >= 0) {
                val ob = codec.getOutputBuffer(o)!!
                ob.position(info.offset)
                ob.limit(info.offset + info.size)
                val sb = ob.order(ByteOrder.nativeOrder()).asShortBuffer()
                val cnt = sb.remaining()
                if (n + cnt > out.size) out = out.copyOf(maxOf(out.size * 2, n + cnt))
                sb.get(out, n, cnt)
                n += cnt
                codec.releaseOutputBuffer(o, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outDone = true
                spins = 0
            } else spins++
        }
        return if (n > SampleBank.RATE / 4) out.copyOf(n) else null
    } catch (t: Throwable) {
        return null
    } finally {
        try { codec?.stop() } catch (_: Throwable) {}
        try { codec?.release() } catch (_: Throwable) {}
        try { ex.release() } catch (_: Throwable) {}
    }
}
