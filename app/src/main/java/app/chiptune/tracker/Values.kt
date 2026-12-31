package app.chiptune.tracker

import app.chiptune.tracker.Cells.Companion.NONE

/** How numbers look, which is hexadecimal everywhere but in the tempo, and how the direction pad changes the value of a command. */
object Values {
    private fun digit(v: Int) = "0123456789ABCDEF"[v and 15]
    /** Two digits, or more for numbers past FF. */
    fun number(v: Int): String = if (v == NONE) "--" else if (v > 255) Integer.toHexString(v).uppercase() else "${digit(v shr 4)}${digit(v)}"
    /** One digit, for settings that need no more. */
    fun small(v: Int) = if (v < 16) "${digit(v)}" else number(v)

    /** The value [v] of a command. Only a table has no number to show, when it stops one. */
    fun text(v: Int) = if (v == NONE) "OFF" else number(v)

    /** What the bottom line says about a command, given its [help]. */
    fun help(c: Char, v: Int, help: String) = if (c == 'T') "TEMPO, $v BPM" else help

    /** The value of command [c] after moving [right] and [up] steps. Up and down change the second digit from the right. */
    fun step(c: Char, v: Int, right: Int, up: Int, nes: Boolean = false, most: Int = 255): Int {
        val by = right + up * 16
        return when (c) {
            // Below the first table is the end of all tables.
            'A' -> if (v == NONE) (if (by > 0) 0 else NONE) else if (v + by < 0) NONE else (v + by).coerceAtMost(ChainSong.TABLES - 1)
            'G' -> (v + by).coerceIn(0, ChainSong.GROOVES - 1)
            'T' -> if (nes) (v + by).coerceIn(32, 999) else (v + by).coerceIn(ChainSong.SLOWEST, ChainSong.FASTEST)
            'J' -> if (nes) (v + by).coerceIn(0, Cells.MANY - 1) else (v + by) and 255
            else -> if (most < 255) (v + right + up).coerceIn(0, most) else (v + by) and 255
        }
    }

    /** How far apart a text's letters stand so that it fits in [room] pixels. */
    fun spread(s: String, room: Int) = minOf(Pixels.CW, room / maxOf(1, s.length))
}
