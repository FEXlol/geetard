package com.example.nylon

import java.util.concurrent.ConcurrentHashMap

/** Finds an easy-to-play fingering for any chord in any tuning. */
object ChordFinder {
    val QUALITIES: List<Pair<String, IntArray>> = listOf(
        "maj" to intArrayOf(0, 4, 7), "m" to intArrayOf(0, 3, 7), "7" to intArrayOf(0, 4, 7, 10),
        "maj7" to intArrayOf(0, 4, 7, 11), "m7" to intArrayOf(0, 3, 7, 10), "sus2" to intArrayOf(0, 2, 7),
        "sus4" to intArrayOf(0, 5, 7), "dim" to intArrayOf(0, 3, 6), "aug" to intArrayOf(0, 4, 8),
        "add9" to intArrayOf(0, 2, 4, 7), "6" to intArrayOf(0, 4, 7, 9), "5" to intArrayOf(0, 7)
    )

    private val NONE = IntArray(0)
    private val cache = ConcurrentHashMap<Long, IntArray>()

    /** Same as [find] but remembered: picking a chord is instant after the first time (or after [prewarm]).
     *  The returned array is shared, so don't modify it. */
    /** true if this chord has already been worked out (so asking for it again is instant) */
    fun isCached(open: IntArray, root: Int, quality: Int): Boolean {
        var key = root * 100L + quality
        for (o in open) key = key * 12 + o
        return cache.containsKey(key)
    }

    fun findCached(open: IntArray, root: Int, quality: Int): IntArray? {
        var key = root * 100L + quality
        for (o in open) key = key * 12 + o
        val hit = cache[key]
        if (hit != null) return if (hit === NONE) null else hit
        // standard tuning: the textbook shape; anything else: search for one
        val r = (if (open.contentEquals(StandardShapes.OPEN)) StandardShapes.get(root, quality) else null)
            ?: find(open, root, QUALITIES[quality].second)
        cache[key] = r ?: NONE
        return r
    }

    /** open = pitch class (0-11) of each open string. Returns fret per string: -1 muted, 0 open. */
    fun find(open: IntArray, root: Int, ivs: IntArray): IntArray? {
        var tones = 0
        var req = 0
        for (iv in ivs) {
            val bit = 1 shl ((root + iv) % 12)
            tones = tones or bit
            if (!(ivs.size >= 4 && iv == 7)) req = req or bit     // the fifth is optional in 4-note chords
        }
        val minPlayed = if (ivs.size <= 2) 3 else 4
        var best: IntArray? = null
        var bestScore = -1e9
        val cur = IntArray(6)
        val opts = Array(6) { IntArray(6) }
        val nOpts = IntArray(6)
        // Same enumeration order as trying every combination, but shapes that could never be valid
        // (a muted string in the middle of played ones) are skipped as soon as they appear: far faster.
        // st: 0 = still on leading muted strings, 1 = playing, 2 = trailing muted strings
        fun dfs(s: Int, st: Int, strict: Boolean) {
            if (s == 6) {
                if (st == 0) return
                val sc = score(cur, open, root, strict, req, minPlayed)
                if (sc > bestScore) {
                    bestScore = sc
                    var first = 0; while (cur[first] < 0) first++
                    var last = 5; while (cur[last] < 0) last--
                    best = IntArray(6) { if (it in first..last) cur[it] else -1 }
                }
                return
            }
            for (k in 0 until nOpts[s]) {
                val f = opts[s][k]
                val ns = if (f < 0) (if (st == 0) 0 else 2) else (if (st == 2) continue else 1)
                cur[s] = f
                dfs(s + 1, ns, strict)
            }
        }
        for (strict in booleanArrayOf(true, false)) {
            for (w in 0..10) {
                val lo = if (w == 0) 0 else w
                val hi = if (w == 0) 4 else w + 3
                for (s in 0..5) {
                    var n = 0
                    opts[s][n++] = -1
                    for (f in lo..hi) if ((tones shr ((open[s] + f) % 12)) and 1 == 1) opts[s][n++] = f
                    nOpts[s] = n
                }
                dfs(0, 0, strict)
            }
            if (best != null) break
        }
        return best
    }

    /** how good (easy, complete, low on the neck) a shape is; -1e18 = not a valid shape */
    private fun score(cur: IntArray, open: IntArray, root: Int, strict: Boolean, req: Int, minPlayed: Int): Double {
        val bad = -1e18
        var first = -1; var last = -1
        for (s in 0..5) if (cur[s] >= 0) { if (first < 0) first = s; last = s }
        if (first < 0) return bad
        for (s in first..last) if (cur[s] < 0) return bad
        val played = last - first + 1
        if (played < minPlayed) return bad
        if (strict && (open[first] + cur[first]) % 12 != root) return bad
        var pcs = 0
        for (s in first..last) pcs = pcs or (1 shl ((open[s] + cur[s]) % 12))
        if (pcs and req != req) return bad
        // fingers: every fretted string, except a barre (several strings at the lowest fret) counts once
        var fretted = 0; var mn = Int.MAX_VALUE
        for (s in first..last) if (cur[s] > 0) { fretted++; if (cur[s] < mn) mn = cur[s] }
        var fingers = fretted
        var usesOpen = false
        for (s in first..last) if (cur[s] == 0) usesOpen = true
        if (fretted > 0) {
            var atMin = 0; var lo = -1; var hi = -1
            for (s in first..last) if (cur[s] == mn) { atMin++; if (lo < 0) lo = s; hi = s }
            if (atMin >= 2) {
                var clear = true
                for (s in lo..hi) if (cur[s] < mn) clear = false
                if (clear) { var above = 0; for (s in first..last) if (cur[s] > mn) above++; fingers = 1 + above }
            }
        }
        if (fingers > 4) return bad
        // Position is judged by where the fingers actually are (not by the search window), and the
        // open-position bonus only applies to shapes that really use an open string.
        val pos = if (fretted == 0) 0 else mn - 1
        return played * 2.0 - fingers * 1.2 - pos * 1.0 + (if (usesOpen) 1.0 else 0.0)
    }
}
