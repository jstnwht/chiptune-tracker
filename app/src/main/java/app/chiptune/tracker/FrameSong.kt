package app.chiptune.tracker

/**
 * An NES song as files had it before the NES worked with chains and phrases: a list of frames, each naming one pattern for every
 * channel, where all patterns have the same number of rows. Only for opening those files. [NesSong] turns it into what it is now.
 */
class FrameSong : Cells(SIZE) {
    val rows get() = this[ROWS]
    val frames get() = this[FRAMES]

    fun order(frame: Int, ch: Int) = ORDER + frame * 8 + ch
    fun cell(ch: Int, pattern: Int, row: Int) = PATTERN + ((ch * MANY + pattern) * MAX_ROWS + row) * CELL
    fun patternName(ch: Int, p: Int) = readText(PATTERN_NAME + (ch * MANY + p) * 8, 8)
    fun frameName(f: Int) = readText(FRAME_NAME + f * 8, 8)

    fun clear() {
        wipe()
        this[TEMPO] = 150; this[SPEED] = 6; this[ROWS] = 64; this[FRAMES] = 1
    }

    public override fun blank(a: Int) = when {
        a >= PATTERN -> if ((a - PATTERN) % CELL == C_INSTR || (a - PATTERN) % CELL == C_VOL) NONE else 0
        a >= INSTR -> NesSong.blankInstr((a - INSTR) % NesSong.INSTR_SIZE)
        else -> 0
    }

    /** The patterns of a channel that anything was ever written to. */
    fun patterns(ch: Int): Set<Int> { val s = sortedSetOf<Int>(); each(cell(ch, 0, 0), cell(ch + 1, 0, 0)) { a, _ -> s += (a - cell(ch, 0, 0)) / (MAX_ROWS * CELL) }; return s }

    /** Returns false when [b] is not such a song file. */
    fun fromBytes(b: ByteArray): Boolean {
        if (!Chip.read(b, Chip.NES_FRAMES, this)) old(Chip.readOld(b, Chip.NES_FRAMES, OLD_PATTERN + 8 * 64 * 64 * CELL) ?: return false)
        this[TEMPO] = this[TEMPO].coerceIn(32, 999)
        this[SPEED] = this[SPEED].coerceIn(1, 31)
        this[ROWS] = rows.coerceIn(1, MAX_ROWS)
        this[FRAMES] = frames.coerceIn(1, MANY)
        return true
    }

    /** Takes over a song from the time when everything was one byte, with 64 patterns for each channel. */
    private fun old(b: ByteArray) {
        fun u(a: Int) = b[a].toInt() and 0xFF
        clear()
        for (i in intArrayOf(TEMPO, SPEED, ROWS, FRAMES, VRC6)) this[i] = u(i)
        for (i in 0..15) this[NAME + i] = u(16 + i) and 127
        for (i in 0 until 128 * 8) this[ORDER + i] = u(64 + i).let { if (it < 64) it else 0 }
        for (i in 0 until 64 * NesSong.INSTR_SIZE) u(64 + 1024 + i).let { v ->
            // 255 stood for no loop and no release.
            this[INSTR + i] = if (v == 255 && NesSong.blankInstr(i % NesSong.INSTR_SIZE) == NONE) NONE else v
        }
        for (c in 0..7) for (p in 0 until 64) for (r in 0 until 64) {
            val from = OLD_PATTERN + ((c * 64 + p) * 64 + r) * CELL; val a = cell(c, p, r)
            for (k in 0 until CELL) this[a + k] = clean(a + k, u(from + k).let { if (it == 255 && (k == C_INSTR || k == C_VOL)) NONE else it })
        }
    }

    override fun clean(a: Int, v: Int) = when {
        a >= PATTERN -> when ((a - PATTERN) % CELL) {
            0 -> if (v > NesSong.RELEASE) 0 else v
            C_INSTR -> if (v < NesSong.INSTRUMENTS) v else NONE
            C_VOL -> if (v < 16) v else NONE
            C_FX, C_FX + 2 -> if (v < Fx.LETTERS.length) v else 0
            else -> NesSong.cleanFx(this[a - 1], v)
        }
        a >= INSTR -> v
        a >= PATTERN_NAME -> v and 127
        a >= ORDER -> if (v < MANY) v else 0
        a >= NAME -> v and 127
        else -> v
    }

    companion object {
        const val NONE = Cells.NONE
        const val MANY = Cells.MANY
        const val MAX_ROWS = 256

        /** A pattern row: note, instrument, volume, and two commands with their values. */
        const val CELL = 7
        const val C_INSTR = 1
        const val C_VOL = 2
        const val C_FX = 3

        const val TEMPO = 0
        const val SPEED = 1
        const val ROWS = 2
        const val FRAMES = 3
        const val VRC6 = 4
        const val NAME = 16
        const val FRAME_NAME = 256
        const val ORDER = FRAME_NAME + MANY * 8
        const val PATTERN_NAME = ORDER + MANY * 8
        const val INSTR = PATTERN_NAME + 8 * MANY * 8
        const val PATTERN = INSTR + NesSong.INSTRUMENTS * NesSong.INSTR_SIZE
        const val SIZE = PATTERN + 8 * MANY * MAX_ROWS * CELL
        private const val OLD_PATTERN = 64 + 1024 + 64 * NesSong.INSTR_SIZE
    }
}
