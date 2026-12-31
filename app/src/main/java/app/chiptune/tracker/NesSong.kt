package app.chiptune.tracker

/**
 * A song for the NES: a list of frames, each naming one pattern for every channel. Like [Song], it is one flat byte array.
 * It always has room for all eight channels, so turning the VRC6 chip off and on again loses nothing.
 */
class NesSong {
    val d = ByteArray(SIZE)

    init { clear() }

    operator fun get(a: Int) = d[a].toInt() and 0xFF
    operator fun set(a: Int, v: Int) { d[a] = v.toByte() }

    var name: String
        get() = readText(NAME, 16)
        set(v) = writeText(NAME, 16, v)
    fun instrName(i: Int) = readText(INSTR + i * INSTR_SIZE, 12)
    fun setInstrName(i: Int, v: String) = writeText(INSTR + i * INSTR_SIZE, 12, v)

    private fun readText(a: Int, n: Int): String {
        val sb = StringBuilder()
        for (i in 0 until n) { val c = this[a + i]; if (c == 0) break; sb.append(c.toChar()) }
        return sb.toString()
    }

    private fun writeText(a: Int, n: Int, v: String) {
        val s = v.uppercase().filter { it in ' '..'_' }
        for (i in 0 until n) this[a + i] = if (i < s.length) s[i].code else 0
    }

    val rows get() = this[ROWS]
    val frames get() = this[FRAMES]
    val vrc6 get() = this[VRC6] != 0
    /** The channels that this song uses: five of the NES itself and three of the VRC6 chip. */
    val channels get() = if (vrc6) 8 else 5

    fun order(frame: Int, ch: Int) = ORDER + frame * 8 + ch
    fun cell(ch: Int, pattern: Int, row: Int) = PATTERN + ((ch * PATTERNS + pattern) * MAX_ROWS + row) * CELL
    fun macro(instr: Int, m: Int) = INSTR + instr * INSTR_SIZE + 16 + m * MACRO_SIZE

    fun clear() {
        d.fill(0)
        name = "UNTITLED"
        this[TEMPO] = 150; this[SPEED] = 6; this[ROWS] = 64; this[FRAMES] = 1
        for (i in 0 until 8 * PATTERNS * MAX_ROWS) clearCell(PATTERN + i * CELL)
        for (i in 0 until INSTRUMENTS) resetInstr(i)
    }

    fun clearCell(a: Int) { for (k in 0 until CELL) this[a + k] = if (k == C_INSTR || k == C_VOL) NONE else 0 }

    fun resetInstr(i: Int) {
        d.fill(0, INSTR + i * INSTR_SIZE, INSTR + (i + 1) * INSTR_SIZE)
        for (m in 0 until MACROS) { this[macro(i, m) + M_LOOP] = NONE; this[macro(i, m) + M_REL] = NONE }
    }

    /** Fills one of an instrument's four sequences. */
    fun setMacro(i: Int, m: Int, values: List<Int>, loop: Int = NONE, release: Int = NONE, fixed: Boolean = false) {
        val a = macro(i, m)
        this[a + M_LEN] = values.size; this[a + M_LOOP] = loop; this[a + M_REL] = release; this[a + M_FIXED] = if (fixed) 1 else 0
        for (k in 0 until STEPS) this[a + M_VAL + k] = values.getOrElse(k) { 0 }
    }

    fun patternEmpty(ch: Int, p: Int) = (0 until MAX_ROWS).all { r ->
        val a = cell(ch, p, r)
        this[a] == 0 && this[a + C_INSTR] == NONE && this[a + C_VOL] == NONE && this[a + C_FX] == 0 && this[a + C_FX + 2] == 0
    }

    /** A pattern of a channel that no frame uses and that has nothing in it, or -1. */
    fun freePattern(ch: Int): Int {
        val used = (0 until frames).map { this[order(it, ch)] }.toSet()
        return (0 until PATTERNS).firstOrNull { it !in used && patternEmpty(ch, it) } ?: -1
    }

    fun instrEmpty(i: Int) = instrName(i).isEmpty() && (0 until MACROS).all { this[macro(i, it)] == 0 }

    fun toBytes() = Chip.write(Chip.NES, d)

    /** Returns false, leaving the song untouched, when [b] is not a valid song file. */
    fun fromBytes(b: ByteArray): Boolean {
        val buf = Chip.read(b, Chip.NES, SIZE) ?: return false
        System.arraycopy(buf, 0, d, 0, SIZE)
        sanitize()
        return true
    }

    /** Clamps values from a file so that no reference can point outside the song. */
    private fun sanitize() {
        this[TEMPO] = this[TEMPO].coerceAtLeast(32)
        this[SPEED] = this[SPEED].coerceIn(1, 31)
        this[ROWS] = rows.coerceIn(1, MAX_ROWS)
        this[FRAMES] = frames.coerceIn(1, MAX_FRAMES)
        for (i in 0 until MAX_FRAMES * 8) if (this[ORDER + i] >= PATTERNS) this[ORDER + i] = 0
        for (i in 0 until INSTRUMENTS) for (m in 0 until MACROS) sanitizeMacro(d, macro(i, m), m)
        for (i in 0 until 8 * PATTERNS * MAX_ROWS) {
            val a = PATTERN + i * CELL
            if (this[a] > RELEASE) this[a] = 0
            if (this[a + C_INSTR] >= INSTRUMENTS) this[a + C_INSTR] = NONE
            if (this[a + C_VOL] > 15) this[a + C_VOL] = NONE
            for (k in intArrayOf(C_FX, C_FX + 2)) if (this[a + k] >= Fx.LETTERS.length) this[a + k] = 0
        }
    }

    companion object {
        const val NONE = 0xFF

        // Notes run from C-0 to B-7. Two more numbers end a note.
        const val NOTES = 96
        const val CUT = 97
        const val RELEASE = 98

        const val MAX_ROWS = 64
        const val PATTERNS = 64
        const val MAX_FRAMES = 128
        const val INSTRUMENTS = 64

        /** Bytes of a pattern row: note, instrument, volume, and two commands with their values. */
        const val CELL = 7
        const val C_INSTR = 1
        const val C_VOL = 2
        const val C_FX = 3

        // The sequences of an instrument
        const val VOLUME = 0
        const val ARP = 1
        const val PITCH = 2
        const val DUTY = 3
        const val MACROS = 4
        const val STEPS = 32
        const val M_LEN = 0
        const val M_LOOP = 1
        const val M_REL = 2
        const val M_FIXED = 3
        const val M_VAL = 4
        const val MACRO_SIZE = M_VAL + STEPS
        const val INSTR_SIZE = 16 + MACROS * MACRO_SIZE

        const val TEMPO = 0
        const val SPEED = 1
        const val ROWS = 2
        const val FRAMES = 3
        const val VRC6 = 4
        const val NAME = 16
        const val ORDER = 64
        const val INSTR = ORDER + MAX_FRAMES * 8
        const val PATTERN = INSTR + INSTRUMENTS * INSTR_SIZE
        const val SIZE = PATTERN + 8 * PATTERNS * MAX_ROWS * CELL

        const val PU1 = 0
        const val PU2 = 1
        const val TRI = 2
        const val NOI = 3
        const val DMC = 4
        const val VP1 = 5
        const val VP2 = 6
        const val SAW = 7
        val CHANNELS = arrayOf("PU1", "PU2", "TRI", "NOI", "DMC", "VP1", "VP2", "SAW")

        private val NAMES = arrayOf("C-", "C#", "D-", "D#", "E-", "F-", "F#", "G-", "G#", "A-", "A#", "B-")

        /** What a note is called on a channel: noise has 16 pitches, and samples have names. */
        fun noteName(ch: Int, n: Int) = when {
            n == 0 -> "---"
            n == CUT -> "CUT"
            n == RELEASE -> "REL"
            ch == NOI -> "0123456789ABCDEF"[(n - 1) and 15] + "-#"
            ch == DMC -> Kit.NAMES[(n - 1) and 15]
            else -> NAMES[(n - 1) % 12] + (n - 1) / 12
        }

        /** The largest and smallest value of a sequence. */
        fun range(m: Int) = when (m) { VOLUME -> 0..15; DUTY -> 0..7; else -> -16..15 }

        fun sanitizeMacro(d: ByteArray, a: Int, m: Int) {
            fun u(k: Int) = d[a + k].toInt() and 0xFF
            val len = u(M_LEN).coerceAtMost(STEPS)
            d[a + M_LEN] = len.toByte()
            if (u(M_LOOP) >= len) d[a + M_LOOP] = -1
            if (u(M_REL) >= len) d[a + M_REL] = -1
            for (k in 0 until STEPS) d[a + M_VAL + k] = d[a + M_VAL + k].toInt().coerceIn(range(m)).toByte()
        }
    }
}

/**
 * The commands of the NES tracker. A pattern row holds the place of the letter in [LETTERS]. The first [SHARED] ones do what
 * they do in the Game Boy tracker, and the rest are the NES's own.
 */
object Fx {
    const val LETTERS = "-BCDEFHKLPRSTVWZ1237IJNY"
    const val SHARED = 15
    val HELP = arrayOf("COMMAND",
        "MAYBE PLAY, X=CHANCE", "CHORD +X +Y SEMIS", "DELAY NOTE XX TICKS", "ENVELOPE X, FADE Y", "FINE PITCH 01+ FF-",
        "HOP TO ROW  FF=STOP", "KILL AFTER XX TICKS", "SLIDE TO NOTE, TIME", "PITCH BEND 01+ FF-", "RETRIG VOL X RATE Y",
        "SWEEP, ONLY PU1 PU2", "TEMPO (HEX BPM)", "VIBRATO SPEED,DEPTH", "DUTY / NOISE TYPE", "RANDOMIZE LAST CMD",
        "UP Y NOTES, SPEED X", "DOWN Y NOTES, SPD X", "GLIDE TO ALL, 00=END", "TREMOLO, 00=END", "FADE +X -Y, 00=END",
        "JUMP TO FRAME XX", "TICKS IN EACH ROW", "SAMPLE SPEED, 0F TOP")
    fun id(c: Char) = LETTERS.indexOf(c)
}
