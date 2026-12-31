package app.chiptune.tracker

/** A Sega Genesis song: chains, phrases, instruments, tables and grooves as in [Song], for ten channels. */
class GenSong {
    val d = ByteArray(SIZE)

    init { clear() }

    operator fun get(a: Int) = d[a].toInt() and 0xFF
    operator fun set(a: Int, v: Int) { d[a] = v.toByte() }

    var name: String
        get() = readText(NAME, 16)
        set(v) = writeText(NAME, 16, v)

    val bpm get() = Song.bpmOf(this[TEMPO])

    fun instrName(i: Int) = readText(INSTR_NAME + i * 8, 5)
    fun setInstrName(i: Int, v: String) = writeText(INSTR_NAME + i * 8, 5, v)

    private fun readText(a: Int, n: Int): String {
        val sb = StringBuilder()
        for (i in 0 until n) { val c = this[a + i]; if (c == 0) break; sb.append(c.toChar()) }
        return sb.toString()
    }

    private fun writeText(a: Int, n: Int, v: String) {
        val s = v.uppercase().filter { it in ' '..'_' }
        for (i in 0 until n) this[a + i] = if (i < s.length) s[i].code else 0
    }

    fun clear() {
        d.fill(0)
        this[TEMPO] = 128
        this[MODEL] = 1
        name = "UNTITLED"
        d.fill(-1, SONG, SONG + ROWS * CHANNELS)
        for (i in 0 until CHAINS * 16) this[CHAIN + i * 2] = NONE
        for (p in ALL_PHRASES) for (r in 0..15) this[phrase(p, r) + 1] = NONE
        for (i in 0 until 64) resetInstr(i, 0)
        for (g in 0 until 32) { this[GROOVE + g * 16] = 6; this[GROOVE + g * 16 + 1] = 6 }
    }

    fun resetInstr(i: Int, type: Int) = System.arraycopy(defaultInstr(type), 0, d, INSTR + i * ISIZE, ISIZE)

    fun instrType(i: Int) = this[INSTR + (i and 63) * ISIZE + I_TYPE] and 3

    /** The phrase number in a step of a chain. [a] is the address of the step; the number's third digit is kept elsewhere. */
    fun step(a: Int) = this[a] or (this[CHAIN_HIGH + (a - CHAIN) / 2] shl 8)
    fun setStep(a: Int, p: Int) { this[a] = p and 255; this[CHAIN_HIGH + (a - CHAIN) / 2] = p shr 8 }

    // ---- finding free slots -------------------------------------------------------------

    fun chainEmpty(c: Int) = (0 until 16).all { this[CHAIN + (c * 16 + it) * 2] == NONE }
    fun phraseEmpty(p: Int) = (0 until 16).all {
        val a = phrase(p, it)
        this[a] == 0 && this[a + 1] == NONE && this[a + 2] == 0
    }

    fun freeChain(): Int {
        val used = BooleanArray(256)
        for (i in 0 until ROWS * CHANNELS) used[this[SONG + i]] = true
        return (0 until CHAINS).firstOrNull { !used[it] && chainEmpty(it) } ?: -1
    }

    fun freePhrase(): Int {
        val used = BooleanArray(PHRASES)
        for (i in 0 until CHAINS * 16) used[step(CHAIN + i * 2)] = true
        return ALL_PHRASES.firstOrNull { !used[it] && phraseEmpty(it) } ?: -1
    }

    fun freeInstr(except: Int = -1): Int {
        val used = BooleanArray(256)
        for (p in ALL_PHRASES) for (r in 0..15) used[this[phrase(p, r) + 1]] = true
        return (0 until 64).firstOrNull { it != except && !used[it] && instrUntouched(it) } ?: -1
    }

    /** Whether an instrument has no name and still has the settings that its type starts with. */
    fun instrUntouched(i: Int): Boolean {
        val def = defaultInstr(instrType(i))
        return instrName(i).isEmpty() && (0 until ISIZE).all { d[INSTR + i * ISIZE + it] == def[it] }
    }

    /** The numbers that a command has in phrases and tables. */
    private fun mentioned(letter: Char): Set<Int> {
        val c = GenCmd.id(letter); val out = HashSet<Int>()
        for (p in ALL_PHRASES) for (r in 0..15) { val a = phrase(p, r); if (this[a + 2] == c) out += this[a + 3] }
        for (i in 0 until 32 * 16) for (k in intArrayOf(2, 4)) if (this[TABLE + i * 6 + k] == c) out += this[TABLE + i * 6 + k + 1]
        return out
    }

    fun freeGroove(): Int {
        val used = mentioned('G').map { it and 31 }
        return (1 until 32).firstOrNull { g -> g !in used && (0 until 16).all { this[GROOVE + g * 16 + it] == if (it < 2) 6 else 0 } } ?: -1
    }

    fun freeTable(except: List<Int> = emptyList()): Int {
        val used = BooleanArray(256)
        for (t in mentioned('A') + except) used[t] = true
        for (i in 0 until 64) used[this[INSTR + i * ISIZE + I_TABLE]] = true
        return (0 until 32).firstOrNull { t -> !used[t] && (0 until 96).all { d[TABLE + t * 96 + it].toInt() == 0 } } ?: -1
    }

    // ---- file format --------------------------------------------------------------------

    fun toBytes() = Chip.write(Chip.GENESIS, d)

    /** Returns false, leaving the song untouched, when [b] is not a valid Genesis song file. */
    fun fromBytes(b: ByteArray): Boolean {
        // Songs from before there were more than 254 phrases end where the others begin.
        val buf = Chip.read(b, Chip.GENESIS, SIZE) ?: (Chip.read(b, Chip.GENESIS, CHAIN_HIGH) ?: return false).copyOf(SIZE).also {
            for (p in 256 until PHRASES) for (r in 0..15) it[phrase(p, r) + 1] = -1
        }
        sanitize(buf)
        System.arraycopy(buf, 0, d, 0, SIZE)
        return true
    }

    /** Clamps values from a file so that no reference can point outside the song. */
    private fun sanitize(b: ByteArray) {
        fun u(a: Int) = b[a].toInt() and 0xFF
        if (u(LFO) > 8) b[LFO] = 0
        if (u(MODEL) > 1) b[MODEL] = 1
        for (i in 0 until ROWS * CHANNELS) if (u(SONG + i) >= CHAINS) b[SONG + i] = -1
        for (i in 0 until CHAINS * 16) {
            if (u(CHAIN_HIGH + i) >= PHRASES / 256) b[CHAIN_HIGH + i] = 0
            if (u(CHAIN_HIGH + i) == 0 && u(CHAIN + i * 2) == 254) b[CHAIN + i * 2] = -1
        }
        for (p in ALL_PHRASES) for (r in 0..15) {
            val a = phrase(p, r)
            if (u(a) > NOTE_MAX) b[a] = 0
            if (u(a + 1) > 63) b[a + 1] = -1
            if (u(a + 2) >= GenCmd.LETTERS.length) b[a + 2] = 0
        }
        for (i in 0 until 64) cleanInstr(b, INSTR + i * ISIZE)
        for (i in 0 until 32 * 16) for (c in intArrayOf(2, 4))
            if (u(TABLE + i * 6 + c) >= GenCmd.LETTERS.length) b[TABLE + i * 6 + c] = 0
    }

    companion object {
        const val NONE = 0xFF
        const val NOTE_MAX = 108
        const val CHANNELS = 10
        const val ROWS = 256
        const val CHAINS = 254
        /** Phrase numbers go up to here. 0FE and 0FF are not used, as 0FF stands for an empty step. */
        const val PHRASES = 1024
        private const val FIRST_PHRASES = 254
        val ALL_PHRASES = (0 until FIRST_PHRASES) + (256 until PHRASES)
        /** Bytes in an instrument. */
        const val ISIZE = 64

        const val TEMPO = 0
        const val TRANSPOSE = 1
        /** 0 is off, 1 to 8 are the chip's eight speeds. There is one LFO for all channels. */
        const val LFO = 2
        /** 1 for the first Genesis model's soft output filter, 0 for the bare chips. */
        const val MODEL = 3
        const val NAME = 16
        const val SONG = 64
        const val CHAIN = SONG + ROWS * CHANNELS
        const val PHRASE = CHAIN + CHAINS * 16 * 2
        const val INSTR = PHRASE + FIRST_PHRASES * 16 * 4
        const val INSTR_NAME = INSTR + 64 * ISIZE
        const val TABLE = INSTR_NAME + 64 * 8
        const val GROOVE = TABLE + 32 * 16 * 6
        /** The third digit of the phrase numbers in chains, and after that the phrases that have one. */
        const val CHAIN_HIGH = GROOVE + 32 * 16
        private const val MORE_PHRASES = CHAIN_HIGH + CHAINS * 16
        const val SIZE = MORE_PHRASES + (PHRASES - 256) * 16 * 4

        /** The address of a row in a phrase: note, instrument, command and value. */
        fun phrase(p: Int, row: Int = 0) = (if (p < 256) PHRASE + p * 64 else MORE_PHRASES + (p - 256) * 64) + row * 4
        /** The phrase number [by] steps away, passing over the two that aren't used. */
        fun nextPhrase(p: Int, by: Int) = ((if (p < 256) p else p - 2) + by).coerceIn(0, ALL_PHRASES.size - 1).let { if (it < FIRST_PHRASES) it else it + 2 }

        const val T_FM = 0
        const val T_SQUARE = 1
        const val T_NOISE = 2
        const val T_KIT = 3

        const val I_TYPE = 0
        const val I_ENV = 1
        const val I_LEN = 2
        const val I_PAN = 3
        const val I_TABLE = 4
        const val I_TBLSPD = 5
        const val I_TSP = 6
        const val I_FINE = 7
        const val I_VIB = 8
        const val I_VIBTYPE = 9
        const val I_ALG = 10
        const val I_FB = 11
        const val I_PMS = 12
        const val I_AMS = 13
        const val I_METAL = 14
        const val I_RATE = 15
        const val I_SPEED = 16
        /** Four operators of [OSIZE] bytes each. */
        const val I_OP = 20

        const val OSIZE = 11
        const val O_LEVEL = 0
        const val O_MULT = 1
        const val O_DETUNE = 2 // 0 to 6 stand for -3 to +3
        const val O_ATTACK = 3
        const val O_DECAY = 4
        const val O_SUSTAIN = 5
        const val O_FADE = 6
        const val O_RELEASE = 7
        const val O_KEY = 8
        const val O_TREM = 9
        const val O_LOOP = 10
        /** The highest value of each operator setting. */
        val O_MAX = intArrayOf(127, 15, 6, 31, 31, 15, 31, 15, 3, 1, 8)

        /** The operators that are heard in each algorithm. The others only shape them. */
        val CARRIERS = arrayOf(booleanArrayOf(false, false, false, true), booleanArrayOf(false, false, false, true),
            booleanArrayOf(false, false, false, true), booleanArrayOf(false, false, false, true), booleanArrayOf(false, true, false, true),
            booleanArrayOf(false, true, true, true), booleanArrayOf(false, true, true, true), booleanArrayOf(true, true, true, true))

        /** The sixth FM channel can play drum samples in place of FM. */
        fun plays(ch: Int, type: Int) = when (ch) {
            in 0..4 -> type == T_FM
            5 -> type == T_FM || type == T_KIT
            in 6..8 -> type == T_SQUARE
            else -> type == T_NOISE
        }
        fun channelType(ch: Int) = if (ch < 6) T_FM else if (ch < 9) T_SQUARE else T_NOISE

        fun defaultInstr(type: Int): ByteArray {
            val b = ByteArray(ISIZE)
            b[I_TYPE] = type.toByte()
            b[I_ENV] = (if (type == T_FM || type == T_KIT) 0xF0 else if (type == T_SQUARE) 0xD3 else 0xC2).toByte()
            b[I_PAN] = 3
            b[I_TABLE] = -1
            b[I_TBLSPD] = 1
            b[I_TSP] = (if (type == T_FM || type == T_SQUARE) 1 else 0).toByte()
            b[I_SPEED] = 8
            if (type == T_FM) {
                b[I_ALG] = 4; b[I_FB] = 4
                op(b, 0, 96, 1, 0, 31, 8, 11, 2, 7); op(b, 1, 115, 1, 0, 31, 7, 13, 4, 7)
                op(b, 2, 92, 2, 1, 31, 10, 10, 2, 7); op(b, 3, 113, 1, -1, 31, 7, 13, 4, 7)
            }
            return b
        }

        /** Sets operator [n] of an instrument: level, multiple, detune from -3 to 3, then the envelope. */
        fun op(b: ByteArray, n: Int, level: Int, mult: Int, detune: Int, attack: Int, decay: Int, sustain: Int, fade: Int, release: Int, key: Int = 0, loop: Int = 0) {
            intArrayOf(level, mult, detune + 3, attack, decay, sustain, fade, release, key, 0, loop).forEachIndexed { i, v -> b[I_OP + n * OSIZE + i] = v.toByte() }
        }

        fun cleanInstr(b: ByteArray, a: Int) {
            fun cap(at: Int, max: Int) { if (b[a + at].toInt() and 0xFF > max) b[a + at] = max.toByte() }
            b[a] = (b[a].toInt() and 3).toByte()
            if (b[a + I_TABLE].toInt() and 0xFF > 31) b[a + I_TABLE] = -1
            cap(I_PAN, 3); cap(I_TSP, 1); cap(I_VIBTYPE, 2); cap(I_ALG, 7); cap(I_FB, 7); cap(I_PMS, 7); cap(I_AMS, 3)
            cap(I_METAL, 1); cap(I_RATE, 2); cap(I_SPEED, 15)
            for (o in 0..3) for (i in 0 until OSIZE) cap(I_OP + o * OSIZE + i, O_MAX[i])
        }

        private val NAMES = arrayOf("C-", "C#", "D-", "D#", "E-", "F-", "F#", "G-", "G#", "A-", "A#", "B-")
        /** A name means the same pitch as on the Game Boy, but the notes start two octaves lower. */
        fun noteName(n: Int) = if (n == 0) "---" else NAMES[(n - 1) % 12] + "123456789"[((n - 1) / 12).coerceAtMost(8)]
    }
}

/** Letters that the Game Boy tracker has too do the same here. The ones after Z are for this system's chips. */
object GenCmd {
    const val LETTERS = "-ABCDEFGHKLOPRTVWZIJNQUXY"
    val HELP = arrayOf(
        "", "TABLE XX  20=STOP", "MAYBE PLAY, X=CHANCE", "CHORD +X +Y SEMIS", "DELAY NOTE XX TICKS",
        "VOL X,1-7 DN,9-F UP", "FINETUNE", "GROOVE XX", "HOP ROW Y  FF=STOP",
        "KILL AFTER XX TICKS", "SLIDE TO NOTE, TIME", "OUTPUT 1=L 2=R 3=LR",
        "PITCH BEND 01+ FF-", "RETRIG VOL X RATE Y", "TEMPO (HEX BPM)",
        "VIBRATO SPEED,DEPTH", "FM ALGO / NOISE TYPE", "RANDOMIZE LAST CMD",
        "OP X LEVEL Y (F=TOP)", "LFO: X TREM, Y VIB", "LFO SPEED 1-8, 0=OFF", "OP X MULT Y", "BRIGHTNESS 01+ FF-",
        "FEEDBACK 0-7", "SAMPLE SPEED 0F=FAST",
    )
    fun id(c: Char) = LETTERS.indexOf(c)
}
