package app.chiptune.tracker

import java.util.Random

fun Cells.cells(from: Int, to: Int) = IntArray(to - from) { this[from + it] }

/** Writes anything anywhere, near the start of each kind of thing and also far away. */
fun Cells.noise(r: Random) {
    val from = when (this) {
        is NesSong -> intArrayOf(0, NesSong.ORDER, NesSong.PATTERN_NAME, NesSong.INSTR, NesSong.PATTERN, cell(3, 0, 0), cell(7, 0, 0))
        else -> intArrayOf(0, ChainSong.CHAIN, ChainSong.PHRASE, ChainSong.PHRASE_NAME, ChainSong.TABLE, ChainSong.GROOVE, ChainSong.INSTR_NAME, ChainSong.INSTR, Song.SYNTH, ChainSong.SONG)
    }
    repeat(20000) { k ->
        val a = from[r.nextInt(from.size)] + r.nextInt(if (k % 9 == 0) 60000 else 1500)
        // Mostly small numbers, so that things point at each other.
        this[a] = r.nextInt(if (k % 3 == 0) 65536 else 24)
    }
}
