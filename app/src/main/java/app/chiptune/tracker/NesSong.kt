package app.chiptune.tracker

/**
 * A song for the NES: chains, phrases and song rows as on the other systems. A row of a phrase also has a volume and a second
 * command, and an instrument is made of four sequences. It always has room for all eight channels, so turning the VRC6 chip off
 * and on again loses nothing.
 */
class NesSong : ChainSong(SIZE, 8, INSTR_SIZE, 0, Fx.LETTERS) {
    init { clear() }

    override fun instrName(i: Int) = readText(INSTR + i * INSTR_SIZE, 12)
    override fun setInstrName(i: Int, v: String) = writeText(INSTR + i * INSTR_SIZE, 12, v)

    val vrc6 get() = this[VRC6] != 0
    /** How many channels sound and show: five of the NES itself and three of the VRC6 chip. */
    val active get() = if (vrc6) 8 else 5

    fun macro(instr: Int, m: Int) = INSTR + instr * INSTR_SIZE + 16 + m * MACRO_SIZE

    fun clear() {
        wipe()
        name = "UNTITLED"
        this[TEMPO] = 150; this[SPEED] = 6
    }

    override fun blank(a: Int) = when {
        a !in INSTR until SONG -> super.blank(a)
        a >= MORE -> if ((a - MORE) % 3 == 0) NONE else 0
        else -> blankInstr((a - INSTR) % INSTR_SIZE)
    }

    override val phrasePlaces get() = listOf(PHRASE to 64, MORE to 48)
    override fun phraseEmpty(p: Int) = super.phraseEmpty(p) && (0..15).all { this[more(p, it)] == NONE && this[more(p, it) + 1] == 0 }

    // Any channel can play any instrument.
    override fun plays(ch: Int, type: Int) = true
    override fun instrType(i: Int) = 0
    override fun defaultInstr(type: Int) = ByteArray(INSTR_SIZE) { blankInstr(it).toByte() }
    /** An instrument as bytes, as presets keep it. There, 255 stands for no loop and no release. */
    override fun instrBytes(i: Int) = bytes(INSTR + i * INSTR_SIZE, INSTR_SIZE)
    override fun putInstr(i: Int, b: ByteArray) {
        for (m in 0 until MACROS) sanitizeMacro(b, 16 + m * MACRO_SIZE, m)
        put(INSTR + i * INSTR_SIZE, b)
        for (m in 0 until MACROS) for (k in intArrayOf(M_LOOP, M_REL)) if (this[macro(i, m) + k] == 255) this[macro(i, m) + k] = NONE
    }
    fun resetInstr(i: Int) = resetInstr(i, 0)

    /** Fills one of an instrument's four sequences. */
    fun setMacro(i: Int, m: Int, values: List<Int>, loop: Int = NONE, release: Int = NONE, fixed: Boolean = false) {
        val a = macro(i, m)
        this[a + M_LEN] = values.size; this[a + M_LOOP] = loop; this[a + M_REL] = release; this[a + M_FIXED] = if (fixed) 1 else 0
        for (k in 0 until STEPS) this[a + M_VAL + k] = values.getOrElse(k) { 0 } and 255
    }

    // ---- files -----------------------------------------------------------------------------

    fun toBytes() = Chip.write(Chip.NES, this)

    /** Returns false, leaving the song untouched, when [b] is not a valid song file. */
    fun fromBytes(b: ByteArray): Boolean {
        val was = moment()
        if (Chip.read(b, Chip.NES, this)) { fix(); return true }
        back(was)
        val old = FrameSong()
        if (!old.fromBytes(b)) return false
        take(old)
        return true
    }

    private fun fix() {
        this[TEMPO] = this[TEMPO].coerceIn(32, 999)
        this[SPEED] = this[SPEED].coerceIn(1, 31)
        for (i in 0 until INSTRUMENTS) for (m in 0 until MACROS) if (this[macro(i, m)] != 0) {
            val a = macro(i, m); val len = this[a].coerceAtMost(STEPS); this[a] = len
            for (k in intArrayOf(M_LOOP, M_REL)) if (this[a + k] >= len) this[a + k] = NONE
        }
    }

    /** What a frame plays: its rows from [from] to [to], and whether the song stops after them. */
    private class Span(val from: Int, val to: Int, val stops: Boolean)

    /** Finds out which rows of each frame are heard. H and J end a frame early, and H can start the next one later. */
    private fun spans(f: FrameSong): List<Span> {
        val out = arrayOfNulls<Span>(f.frames); val channels = if (f[FrameSong.VRC6] != 0) 8 else 5
        for (first in 0 until f.frames) {
            var at = first; var from = 0
            while (out[at] == null) {
                from = from.coerceAtMost(f.rows - 1)
                var to = f.rows - 1; var next = at + 1; var start = 0; var stops = false
                for (r in from until f.rows) {
                    var ends = false
                    for (c in 0 until channels) for (k in 0..1) {
                        val a = f.cell(c, f[f.order(at, c)], r) + FrameSong.C_FX + k * 2
                        when (Fx.LETTERS[f[a]]) {
                            'H' -> { ends = true; if (f[a + 1] == 0xFF) stops = true else { next = at + 1; start = f[a + 1] } }
                            'J' -> { ends = true; next = f[a + 1]; start = 0 }
                        }
                    }
                    if (ends) { to = r; break }
                }
                out[at] = Span(from, to, stops)
                if (stops) break
                at = if (next < f.frames) next else 0; from = start
            }
        }
        return out.map { it!! }
    }

    /**
     * Takes over a song made of frames. Each frame becomes a row of the song, and each of its patterns a chain of phrases, so the
     * song sounds the same. Pieces that a channel repeats become one phrase.
     */
    fun take(f: FrameSong) {
        clear()
        this[TEMPO] = f[FrameSong.TEMPO]; this[SPEED] = f[FrameSong.SPEED]; this[VRC6] = f[FrameSong.VRC6]
        for (i in 0..15) this[NAME + i] = f[FrameSong.NAME + i]
        f.each(FrameSong.INSTR, FrameSong.PATTERN) { a, v -> (INSTR + a - FrameSong.INSTR).let { this[it] = clean(it, v) } }
        val spans = spans(f); var phrases = 0; var chains = 0
        for (c in 0..7) {
            val pieces = HashMap<List<Int>, Int>(); val made = HashMap<List<Int>, Int>()
            fun empty(p: Int) = (f.cell(c, p, 0) until f.cell(c, p + 1, 0)).all { f[it] == f.blank(it) }
            fun chain(p: Int, s: Span): Int {
                val steps = ArrayList<Int>()
                for (at in s.from..(if (s.stops) s.to + 1 else s.to) step 16) {
                    if (steps.size == 16) break
                    val rows = ArrayList<Int>()
                    for (r in at..at + 15) {
                        val a = f.cell(c, p, r)
                        // A frame that ends early had its H on its last row. Here it stands on the row after.
                        if (r > s.to) rows += if (r == s.to + 1) listOf(0, NONE, NONE, Fx.id('H'), if (s.stops) 0xFF else 0, 0, 0) else listOf(0, NONE, NONE, 0, 0, 0, 0)
                        else { for (k in 0..2) rows += f[a + k]; for (k in 0..1) { val h = f[a + 3 + k * 2] == Fx.id('H'); rows += if (h) 0 else f[a + 3 + k * 2]; rows += if (h) 0 else f[a + 4 + k * 2] } }
                    }
                    steps += pieces.getOrPut(rows) {
                        for (r in 0..15) {
                            val a = phrase(phrases, r); val m = more(phrases, r); val v = rows.subList(r * 7, r * 7 + 7)
                            this[a] = v[0]; this[a + 1] = v[1]; this[m] = v[2]; this[a + 2] = v[3]; this[a + 3] = v[4]; this[m + 1] = v[5]; this[m + 2] = v[6]
                        }
                        phrases++
                    }
                }
                if (phraseName(steps[0]).isEmpty()) setPhraseName(steps[0], f.patternName(c, p))
                return made.getOrPut(steps) { steps.forEachIndexed { k, n -> this[CHAIN + (chains * 16 + k) * 2] = n }; chains++ }
            }
            val order = (0 until f.frames).map { f[f.order(it, c)] }
            val silent = order.toSet().all { empty(it) }
            for ((r, p) in order.withIndex()) if (!silent && phrases < MANY - 16) this[SONG + r * 8 + c] = chain(p, spans[r])
            // Patterns that no frame played are kept too.
            for (p in f.patterns(c)) if (p !in order && !empty(p) && phrases < MANY - 16) chain(p, Span(0, f.rows - 1, false))
        }
        for (r in 0 until f.frames) setRowName(r, f.frameName(r))
        fix()
        sortNumbers()
    }

    override fun cleanValue(a: Int, v: Int) = cleanFx(this[a - 1], v)

    override fun clean(a: Int, v: Int) = when {
        a in MORE until SONG -> when ((a - MORE) % 3) { 0 -> if (v < 16) v else NONE; 1 -> if (v < Fx.LETTERS.length) v else 0; else -> cleanValue(a, v) }
        a in INSTR until MORE -> ((a - INSTR) % INSTR_SIZE).let { i ->
            if (i < 16) v and 127
            else when ((i - 16) % MACRO_SIZE) {
                M_LEN -> v.coerceAtMost(STEPS); M_LOOP, M_REL -> if (v < STEPS) v else NONE; M_FIXED -> v and 255
                else -> v.toByte().toInt().coerceIn(range((i - 16) / MACRO_SIZE)) and 255
            }
        }
        a in PHRASE until PHRASE_NAME && (a - PHRASE) % 4 == 0 -> if (v > RELEASE) 0 else v
        a == TEMPO -> v.coerceIn(32, 999)
        else -> super.clean(a, v)
    }

    companion object {
        const val NONE = Cells.NONE

        // Notes run from C-0 to B-7. Two more numbers end a note.
        const val NOTES = 96
        const val CUT = 97
        const val RELEASE = 98

        const val INSTRUMENTS = ChainSong.INSTRS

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

        const val TEMPO = ChainSong.TEMPO
        const val TRANSPOSE = ChainSong.TRANSPOSE
        const val SPEED = 2
        const val VRC6 = 4
        const val NAME = ChainSong.NAME
        const val CHAIN = ChainSong.CHAIN
        /** A row of a phrase has its note, its instrument, and its first command with its value here. */
        const val PHRASE = ChainSong.PHRASE
        const val INSTR = ChainSong.INSTR
        /** The volume of a phrase row, and its second command with its value. */
        const val MORE = INSTR + INSTRUMENTS * INSTR_SIZE
        const val SONG = ChainSong.SONG
        const val SIZE = SONG + ChainSong.MANY * 8

        fun phrase(p: Int, r: Int = 0) = PHRASE + (p * 16 + r) * 4
        fun more(p: Int, r: Int = 0) = MORE + (p * 16 + r) * 3

        /** What a new instrument has at each of its places: sequences without a loop and a release. */
        fun blankInstr(i: Int) = if (i >= 16 && ((i - 16) % MACRO_SIZE == M_LOOP || (i - 16) % MACRO_SIZE == M_REL)) NONE else 0

        /** Only the values of two commands are more than a byte. */
        fun cleanFx(cmd: Int, v: Int) = when (Fx.LETTERS[cmd]) { 'T' -> v.coerceAtMost(999); 'J' -> v.coerceAtMost(ChainSong.MANY - 1); else -> v and 255 }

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
 * The commands of the NES tracker. A phrase row holds the place of the letter in [LETTERS]. The first [SHARED] ones do what
 * they do in the Game Boy tracker, and the rest are the NES's own.
 */
object Fx {
    const val LETTERS = "-BCDEFHKLPRSTVWZ1237IJNY"
    const val SHARED = 15
    val HELP = arrayOf("COMMAND",
        "MAYBE PLAY, X=CHANCE", "CHORD +X +Y SEMIS", "DELAY NOTE, IN TICKS", "ENVELOPE X, FADE Y", "FINE PITCH, + OR -",
        "HOP TO ROW, FF: END", "KILL AFTER TICKS", "SLIDE TO NOTE, TICKS", "PITCH BEND", "RETRIG VOL X RATE Y",
        "SWEEP, ONLY PU1 PU2", "TEMPO", "VIBRATO SPEED,DEPTH", "DUTY / NOISE TYPE", "RANDOMIZE LAST CMD",
        "UP Y NOTES, SPEED X", "DOWN Y NOTES, SPD X", "GLIDE TO ALL, 0=END", "TREMOLO, 00=END", "FADE +X -Y, 00=END",
        "JUMP TO SONG ROW", "TICKS IN EACH ROW", "SAMPLE SPEED 0-F")
    fun id(c: Char) = LETTERS.indexOf(c)
}
