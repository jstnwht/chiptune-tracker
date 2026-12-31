package app.chiptune.tracker

import app.chiptune.tracker.Cells.Companion.NONE

/**
 * How numbers look and how the direction pad changes them. A number is a decimal one, unless it is really two small values, such
 * as the speed and the depth of a vibrato. Those keep one hexadecimal digit each, with a dot between them: 4.7. The same letter
 * looks the same on every system.
 */
object Values {
    enum class Look { PAIR, NUMBER, SIGNED, HOP }

    fun look(c: Char, nes: Boolean = false) = when (c) {
        'A', 'D', 'G', 'K', 'L', 'N', 'T', 'X', 'Y', '3' -> Look.NUMBER
        'J' -> if (nes) Look.NUMBER else Look.PAIR // a frame to jump to, but two depths of the Genesis's LFO
        'F', 'P', 'U' -> Look.SIGNED
        'H' -> Look.HOP
        else -> Look.PAIR
    }

    private fun digit(v: Int) = "0123456789ABCDEF"[v and 15]
    fun pair(v: Int) = "${digit(v shr 4)}.${digit(v)}"
    fun signed(v: Int) = v.toByte().toInt().let { if (it > 0) "+$it" else "$it" }
    /** Numbers of things have two digits or more. */
    fun number(v: Int) = if (v == NONE) "--" else if (v < 10) "0$v" else "$v"

    /** The value [v] of command [c]. */
    fun text(c: Char, v: Int, nes: Boolean = false) = when (look(c, nes)) {
        Look.PAIR -> pair(v)
        Look.SIGNED -> signed(v)
        Look.HOP -> if (v == 0xFF) "END" else if (nes || v < 16) number(v) else "${digit(v shr 4)}>${number(v and 15)}"
        Look.NUMBER -> if (v == NONE) "OFF" else number(v)
    }

    /** The value after moving [right] and [up] steps. Up and down change a pair's first digit, and others by ten. */
    fun step(c: Char, v: Int, right: Int, up: Int, nes: Boolean = false): Int = when (look(c, nes)) {
        Look.PAIR, Look.HOP -> (v + right + up * 16) and 255
        Look.SIGNED -> signedStep(v, right + up * 10)
        Look.NUMBER -> {
            val by = right + up * 10
            when (c) {
                // Below the first table is the end of all tables.
                'A' -> if (v == NONE) (if (by > 0) 0 else NONE) else if (v + by < 0) NONE else (v + by).coerceAtMost(ChainSong.TABLES - 1)
                'G' -> (v + by).coerceIn(0, ChainSong.GROOVES - 1)
                'T' -> if (nes) (v + by).coerceIn(32, 999) else (v + by).coerceIn(ChainSong.SLOWEST, ChainSong.FASTEST)
                'J' -> (v + by).coerceIn(0, Cells.MANY - 1)
                'X' -> (v + right + up).coerceIn(0, 7)
                'Y' -> (v + right + up).coerceIn(0, 15)
                'N' -> (v + right + up).coerceIn(if (nes) 1 else 0, if (nes) 31 else 8)
                else -> (v + by).coerceIn(0, 255)
            }
        }
    }

    fun signedStep(v: Int, by: Int) = (v.toByte() + by).coerceIn(-128, 127) and 255

    /** How far apart a text's letters stand so that it fits in [room] pixels. */
    fun spread(s: String, room: Int) = minOf(Pixels.CW, room / maxOf(1, s.length))
}
