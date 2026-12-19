package com.example.nylon

/** Finds an easy-to-play fingering for any chord in any tuning. */
object ChordFinder {
    val QUALITIES: List<Pair<String, IntArray>> = listOf(
        "maj" to intArrayOf(0, 4, 7), "m" to intArrayOf(0, 3, 7), "7" to intArrayOf(0, 4, 7, 10),
        "maj7" to intArrayOf(0, 4, 7, 11), "m7" to intArrayOf(0, 3, 7, 10), "sus2" to intArrayOf(0, 2, 7),
        "sus4" to intArrayOf(0, 5, 7), "dim" to intArrayOf(0, 3, 6), "aug" to intArrayOf(0, 4, 8),
        "add9" to intArrayOf(0, 2, 4, 7), "6" to intArrayOf(0, 4, 7, 9), "5" to intArrayOf(0, 7)
    )

    /** open = pitch class (0-11) of each open string. Returns fret per string: -1 muted, 0 open. */
    fun find(open: IntArray, root: Int, ivs: IntArray): IntArray? {
        val tones = ivs.map { (root + it) % 12 }.toSet()
        val req = (if (ivs.size >= 4) ivs.filter { it != 7 } else ivs.toList()).map { (root + it) % 12 }.toSet()
        val minPlayed = if (ivs.size <= 2) 3 else 4
        var best: IntArray? = null
        var bestScore = -1e9
        val cur = IntArray(6)
        for (strict in booleanArrayOf(true, false)) {
            for (w in 0..10) {
                val opts = Array(6) { s ->
                    val l = ArrayList<Int>()
                    l.add(-1)
                    val frets = if (w == 0) 0..4 else w..(w + 3)
                    for (f in frets) if ((open[s] + f) % 12 in tones) l.add(f)
                    l
                }
                fun eval() {
                    var first = -1; var last = -1
                    for (s in 0..5) if (cur[s] >= 0) { if (first < 0) first = s; last = s }
                    if (first < 0) return
                    var played = 0
                    for (s in first..last) { if (cur[s] < 0) return; played++ }
                    if (played < minPlayed) return
                    if (strict && (open[first] + cur[first]) % 12 != root) return
                    val pcs = HashSet<Int>()
                    for (s in first..last) pcs.add((open[s] + cur[s]) % 12)
                    if (!pcs.containsAll(req)) return
                    val fr = (first..last).map { cur[it] }.filter { it > 0 }
                    var fingers = fr.size
                    if (fr.isNotEmpty()) {
                        val mn = fr.min()
                        val atMin = (first..last).filter { cur[it] == mn }
                        if (atMin.size >= 2) {
                            val lo = atMin.first(); val hi = atMin.last()
                            if ((lo..hi).none { cur[it] < mn }) fingers = 1 + fr.count { it > mn }
                        }
                    }
                    if (fingers > 4) return
                    // Position is judged by where the fingers actually are (not by the search window), and the
                    // open-position bonus only applies to shapes that really use an open string. Otherwise a
                    // fret-2 barre like x24242 was beating the real B7 (x21202).
                    val pos = if (fr.isEmpty()) 0 else fr.min() - 1
                    val usesOpen = (first..last).any { cur[it] == 0 }
                    val score = played * 2.0 - fingers * 1.2 - pos * 1.0 + (if (usesOpen) 1.0 else 0.0)
                    if (score > bestScore) {
                        bestScore = score
                        best = IntArray(6) { if (it in first..last) cur[it] else -1 }
                    }
                }
                fun rec(s: Int) {
                    if (s == 6) { eval(); return }
                    for (f in opts[s]) { cur[s] = f; rec(s + 1) }
                }
                rec(0)
            }
            if (best != null) break
        }
        return best
    }
}
