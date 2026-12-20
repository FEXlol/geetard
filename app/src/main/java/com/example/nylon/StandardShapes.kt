package com.example.nylon

/**
 * The standard, textbook fingering for every chord (standard tuning, strings low E -> high e, x = muted).
 * Every entry was checked by a script: all notes belong to the chord, the root is the lowest note, the
 * defining tones are present, and it needs at most 4 fingers.
 *
 * Used whenever the guitar is in standard tuning *relative to itself* (so also when the whole guitar is tuned
 * down, because chord buttons name shapes). Other tunings fall back to [ChordFinder.find].
 */
object StandardShapes {
    /** pitch class of each open string in standard tuning: E A D G B E */
    val OPEN = intArrayOf(4, 9, 2, 7, 11, 4)

    // one row per quality, in the same order as ChordFinder.QUALITIES; 12 shapes per row, roots C C# D D# E F F# G G# A A# B
    private val TABLE: List<Pair<String, String>> = listOf(
        "maj" to "x32010 x46664 xx0232 xx1343 022100 133211 244322 320003 466544 x02220 x13331 x24442",
        "m" to "x35543 x46654 xx0231 xx1342 022000 133111 244222 355333 466444 x02210 x13321 x24432",
        "7" to "x32310 x46464 xx0212 xx1323 020100 131211 242322 320001 464544 x02020 x13131 x21202",
        "maj7" to "x32000 x46564 xx0222 xx1333 021100 xx3210 xx4321 320002 xx6543 x02120 x13231 x24342",
        "m7" to "x35343 x46454 xx0211 xx1322 022030 131111 242222 353333 464444 x02010 x13121 x20202",
        "sus2" to "x30013 x46644 xx0230 xx1341 024400 xx3011 xx4122 300033 xx6344 x02200 x13311 x24422",
        "sus4" to "x33011 x46674 xx0233 xx1344 002200 113311 244422 330013 466644 x02230 x13341 x24452",
        "dim" to "x3454x x4565x xx0131 xx1242 0120xx 1231xx 2342xx 3453xx 4564xx x0121x x1232x x2343x",
        "aug" to "x32110 x43221 xx0332 xx1003 032110 10322x 21033x 321003 432110 x03221 x10332 x21003",
        "add9" to "x32030 x41121 x52232 xx1041 022102 xx3213 xx4324 300003 xx6546 x02420 x10311 x24642",
        "6" to "x32210 x46666 xx0202 xx1013 022120 xx3231 xx4342 320000 431111 x02222 x10031 x21102",
        "5" to "x355xx x466xx xx023x xx134x 022xxx 133xxx 244xxx 355xxx 466xxx x022xx x133xx x244xx"
    )

    private val shapes: Array<Array<IntArray>> = Array(TABLE.size) { q ->
        TABLE[q].second.split(" ").map { s -> IntArray(6) { if (s[it] == 'x') -1 else s[it] - '0' } }.toTypedArray()
    }

    /** the shape for [root] (0 = C ... 11 = B) and quality index, or null if out of range */
    fun get(root: Int, quality: Int): IntArray? = shapes.getOrNull(quality)?.getOrNull(root)
}
