package app.chiptune.tracker

/**
 * A song for the NES: a list of frames, each naming one pattern for every channel. Like [Song], it is a row of cells.
 * It always has room for all eight channels, so turning the VRC6 chip off and on again loses nothing.
 */
class NesSong : Cells(SIZE) {
    init { clear() }

    var name: String
        get() = readText(NAME, 16)
        set(v) = writeText(NAME, 16, v)
    fun instrName(i: Int) = readText(INSTR + i * INSTR_SIZE, 12)
    fun setInstrName(i: Int, v: String) = writeText(INSTR + i * INSTR_SIZE, 12, v)

    fun patternName(ch: Int, p: Int) = readText(PATTERN_NAME + (ch * MANY + p) * 8, 8)
    fun setPatternName(ch: Int, p: Int, v: String) = writeText(PATTERN_NAME + (ch * MANY + p) * 8, 8, v)
    /** The part of the song that starts at a frame, such as VERSE. */
    fun frameName(f: Int) = readText(FRAME_NAME + f * 8, 8)
    fun setFrameName(f: Int, v: String) = writeText(FRAME_NAME + f * 8, 8, v)
    fun partName(f: Int): String { for (i in f downTo 0) frameName(i).let { if (it.isNotEmpty()) return it }; return "" }

    val rows get() = this[ROWS]
    val frames get() = this[FRAMES]
    val vrc6 get() = this[VRC6] != 0
    /** The channels that this song uses: five of the NES itself and three of the VRC6 chip. */
    val channels get() = if (vrc6) 8 else 5

    fun order(frame: Int, ch: Int) = ORDER + frame * 8 + ch
    fun cell(ch: Int, pattern: Int, row: Int) = PATTERN + ((ch * PATTERNS + pattern) * MAX_ROWS + row) * CELL
    fun macro(instr: Int, m: Int) = INSTR + instr * INSTR_SIZE + 16 + m * MACRO_SIZE

    fun clear() {
        wipe()
        name = "UNTITLED"
        this[TEMPO] = 150; this[SPEED] = 6; this[ROWS] = 64; this[FRAMES] = 1
    }

    override fun blank(a: Int) = when {
        a >= PATTERN -> if ((a - PATTERN) % CELL == C_INSTR || (a - PATTERN) % CELL == C_VOL) NONE else 0
        a >= INSTR -> ((a - INSTR) % INSTR_SIZE).let { if (it >= 16 && ((it - 16) % MACRO_SIZE == M_LOOP || (it - 16) % MACRO_SIZE == M_REL)) NONE else 0 }
        else -> 0
    }

    /** An instrument as bytes, as presets keep it. There, 255 stands for no loop and no release. */
    fun instrBytes(i: Int) = bytes(INSTR + i * INSTR_SIZE, INSTR_SIZE)
    fun putInstr(i: Int, b: ByteArray) {
        for (m in 0 until MACROS) sanitizeMacro(b, 16 + m * MACRO_SIZE, m)
        put(INSTR + i * INSTR_SIZE, b)
        for (m in 0 until MACROS) for (k in intArrayOf(M_LOOP, M_REL)) if (this[macro(i, m) + k] == 255) this[macro(i, m) + k] = NONE
    }
    fun resetInstr(i: Int) { for (k in 0 until INSTR_SIZE) this[INSTR + i * INSTR_SIZE + k] = blank(INSTR + k) }

    /** Fills one of an instrument's four sequences. */
    fun setMacro(i: Int, m: Int, values: List<Int>, loop: Int = NONE, release: Int = NONE, fixed: Boolean = false) {
        val a = macro(i, m)
        this[a + M_LEN] = values.size; this[a + M_LOOP] = loop; this[a + M_REL] = release; this[a + M_FIXED] = if (fixed) 1 else 0
        for (k in 0 until STEPS) this[a + M_VAL + k] = values.getOrElse(k) { 0 } and 255
    }

    fun patternEmpty(ch: Int, p: Int) = (0 until MAX_ROWS).all { r ->
        val a = cell(ch, p, r)
        this[a] == 0 && this[a + C_INSTR] == NONE && this[a + C_VOL] == NONE && this[a + C_FX] == 0 && this[a + C_FX + 2] == 0
    }

    /** Copies a pattern to a free number after its own, and gives that number. */
    fun copyPattern(ch: Int, p: Int): Int {
        val to = freePattern(ch, p + 1); if (to < 0) return -1
        copy(cell(ch, p, 0), cell(ch, to, 0), MAX_ROWS * CELL); setPatternName(ch, to, patternName(ch, p))
        return to
    }

    /** A pattern of a channel that no frame uses and that has nothing in it, or -1. */
    fun freePattern(ch: Int, from: Int = 0): Int {
        val used = (0 until frames).map { this[order(it, ch)] }.toSet()
        for (i in 0 until PATTERNS) { val p = (from + i) % PATTERNS; if (p !in used && patternEmpty(ch, p)) return p }
        return -1
    }

    fun instrEmpty(i: Int) = instrName(i).isEmpty() && (0 until MACROS).all { this[macro(i, it)] == 0 }

    /** The patterns of a channel in the order they are first heard, each with how many frames play it. */
    fun parts(ch: Int): List<Part> {
        val out = LinkedHashMap<Int, Part>()
        for (f in 0 until frames) this[order(f, ch)].let { p -> out.getOrPut(p) { Part(p, ch, f, 0, NONE, 0) }.uses++ }
        return out.values.toList()
    }
    fun uses(ch: Int, p: Int) = (0 until frames).count { this[order(it, ch)] == p }

    /** Patterns of a channel that have something in them and that no frame plays. */
    fun spare(ch: Int): List<Part> = filled(ch).minus((0 until frames).map { this[order(it, ch)] }.toSet()).filter { !patternEmpty(ch, it) }.map { Part(it, ch, -1, 0, NONE, 0) }

    /** The patterns of a channel that anything was ever written to. */
    private fun filled(ch: Int): Set<Int> { val s = LinkedHashSet<Int>(); each(cell(ch, 0, 0), cell(ch + 1, 0, 0)) { a, _ -> s += (a - cell(ch, 0, 0)) / (MAX_ROWS * CELL) }; return s }

    /** Numbers each channel's patterns in the order the song plays them. Ones that it doesn't play come last. Nothing sounds different. */
    fun sortNumbers() {
        val n = MAX_ROWS * CELL
        for (c in 0..7) {
            val old = parts(c).map { it.number } + spare(c).map { it.number }
            // Everything is read before anything is written.
            val kept = old.map { p -> IntArray(n) { this[cell(c, p, 0) + it] } }; val names = old.map { patternName(c, it) }
            for (p in old) { for (i in 0 until n) this[cell(c, p, 0) + i] = blank(PATTERN + i); setPatternName(c, p, "") }
            kept.forEachIndexed { p, v -> for (i in 0 until n) this[cell(c, p, 0) + i] = v[i]; setPatternName(c, p, names[p]) }
            for (f in 0 until frames) this[order(f, c)] = old.indexOf(this[order(f, c)])
        }
    }

    fun toBytes() = Chip.write(Chip.NES, this)

    /** Returns false, leaving the song untouched, when [b] is not a valid song file. */
    fun fromBytes(b: ByteArray): Boolean {
        val was = moment()
        if (Chip.read(b, Chip.NES, this)) { fix(); return true }
        back(was)
        old(Chip.readOld(b, Chip.NES, OLD_PATTERN + 8 * 64 * 64 * CELL) ?: return false)
        fix()
        return true
    }

    /** Takes over a song from the time when everything was one byte, with 64 patterns for each channel. */
    private fun old(b: ByteArray) {
        fun u(a: Int) = b[a].toInt() and 0xFF
        clear()
        for (i in intArrayOf(TEMPO, SPEED, ROWS, FRAMES, VRC6)) this[i] = u(i)
        for (i in 0..15) this[NAME + i] = u(16 + i) and 127
        for (i in 0 until 128 * 8) this[ORDER + i] = u(64 + i).let { if (it < 64) it else 0 }
        for (i in 0 until 64) putInstr(i, b.copyOfRange(64 + 1024 + i * INSTR_SIZE, 64 + 1024 + (i + 1) * INSTR_SIZE))
        for (c in 0..7) for (p in 0 until 64) for (r in 0 until 64) {
            val from = OLD_PATTERN + ((c * 64 + p) * 64 + r) * CELL; val a = cell(c, p, r)
            for (k in 0 until CELL) this[a + k] = clean(a + k, u(from + k).let { if (it == 255 && (k == C_INSTR || k == C_VOL)) NONE else it })
        }
    }

    private fun fix() {
        this[TEMPO] = this[TEMPO].coerceIn(32, 999)
        this[SPEED] = this[SPEED].coerceIn(1, 31)
        this[ROWS] = rows.coerceIn(1, MAX_ROWS)
        this[FRAMES] = frames.coerceIn(1, MAX_FRAMES)
        for (i in 0 until INSTRUMENTS) for (m in 0 until MACROS) if (this[macro(i, m)] != 0) {
            val a = macro(i, m); val len = this[a].coerceAtMost(STEPS); this[a] = len
            for (k in intArrayOf(M_LOOP, M_REL)) if (this[a + k] >= len) this[a + k] = NONE
        }
    }

    override fun clean(a: Int, v: Int) = when {
        a >= PATTERN -> when ((a - PATTERN) % CELL) {
            0 -> if (v > RELEASE) 0 else v
            C_INSTR -> if (v < INSTRUMENTS) v else NONE
            C_VOL -> if (v < 16) v else NONE
            C_FX, C_FX + 2 -> if (v < Fx.LETTERS.length) v else 0
            else -> when (Fx.LETTERS[this[a - 1]]) { 'T' -> v.coerceAtMost(999); 'J' -> v.coerceAtMost(MAX_FRAMES - 1); else -> v and 255 }
        }
        a >= INSTR -> ((a - INSTR) % INSTR_SIZE).let { i ->
            if (i < 16) v and 127
            else when ((i - 16) % MACRO_SIZE) {
                M_LEN -> v.coerceAtMost(STEPS); M_LOOP, M_REL -> if (v < STEPS) v else NONE; M_FIXED -> v and 255
                else -> v.toByte().toInt().coerceIn(range((i - 16) / MACRO_SIZE)) and 255
            }
        }
        a >= PATTERN_NAME -> v and 127
        a >= ORDER -> if (v < PATTERNS) v else 0
        a >= NAME -> v and 127
        else -> v
    }

    companion object {
        const val NONE = Cells.NONE
        const val MANY = Cells.MANY

        // Notes run from C-0 to B-7. Two more numbers end a note.
        const val NOTES = 96
        const val CUT = 97
        const val RELEASE = 98

        const val MAX_ROWS = 256
        /** How many patterns each channel can have. */
        const val PATTERNS = MANY
        const val MAX_FRAMES = MANY
        const val INSTRUMENTS = 1000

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
        const val FRAME_NAME = 256
        const val ORDER = FRAME_NAME + MANY * 8
        const val PATTERN_NAME = ORDER + MANY * 8
        const val INSTR = PATTERN_NAME + 8 * MANY * 8
        const val PATTERN = INSTR + INSTRUMENTS * INSTR_SIZE
        const val SIZE = PATTERN + 8 * PATTERNS * MAX_ROWS * CELL
        private const val OLD_PATTERN = 64 + 1024 + 64 * INSTR_SIZE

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
            ch == NOI -> "%2d#".format((n - 1) and 15)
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
        "MAYBE PLAY, X=CHANCE", "CHORD +X +Y SEMIS", "DELAY NOTE, IN TICKS", "ENVELOPE X, FADE Y", "FINE PITCH, + OR -",
        "HOP TO ROW, OR END", "KILL AFTER TICKS", "SLIDE TO NOTE, TICKS", "PITCH BEND", "RETRIG VOL X RATE Y",
        "SWEEP, ONLY PU1 PU2", "TEMPO", "VIBRATO SPEED,DEPTH", "DUTY / NOISE TYPE", "RANDOMIZE LAST CMD",
        "UP Y NOTES, SPEED X", "DOWN Y NOTES, SPD X", "GLIDE TO ALL, 0=END", "TREMOLO, 00=END", "FADE +X -Y, 00=END",
        "JUMP TO FRAME", "TICKS IN EACH ROW", "SAMPLE SPEED TO 15")
    fun id(c: Char) = LETTERS.indexOf(c)
}
