package app.chiptune.tracker

/** A Sega Genesis song: chains, phrases, tables and grooves as in [Song], for ten channels, and FM instruments. */
class GenSong : ChainSong(SIZE, CHANNELS, ISIZE, I_TABLE, GenCmd.LETTERS) {
    init { clear() }

    fun clear() {
        wipe()
        this[TEMPO] = 128
        this[MODEL] = 1
        name = "UNTITLED"
    }

    override fun plays(ch: Int, type: Int) = GenSong.plays(ch, type)
    override fun defaultInstr(type: Int) = GenSong.defaultInstr(type)

    override fun blank(a: Int) = if (a in INSTR until INSTR + INSTRS * ISIZE) FIRST_INSTR[(a - INSTR) % ISIZE] else if (a in INSTR until SONG) 0 else super.blank(a)

    override fun clean(a: Int, v: Int) = when (a) {
        LFO -> if (v > 8) 0 else v
        MODEL -> v.coerceAtMost(1)
        in INSTR until SONG -> ((a - INSTR) % ISIZE).let { if (it == I_TABLE) (if (v < TABLES) v else NONE) else if (it == I_TYPE) v and 3 else v.coerceAtMost(MOST[it]) }
        else -> super.clean(a, v)
    }

    // ---- file format --------------------------------------------------------------------

    fun toBytes() = Chip.write(Chip.GENESIS, this)

    /** Returns false, leaving the song untouched, when [b] is not a valid Genesis song file. */
    fun fromBytes(b: ByteArray): Boolean {
        val was = moment()
        if (Chip.read(b, Chip.GENESIS, this)) return true
        back(was)
        old(Chip.readOld(b, Chip.GENESIS, OLD_SIZE) ?: Chip.readOld(b, Chip.GENESIS, OLD_HIGH) ?: return false)
        return true
    }

    /** Takes over a song from the time when everything was one byte. First there were 254 phrases, and then 1022. */
    private fun old(b: ByteArray) {
        fun u(a: Int) = b[a].toInt() and 0xFF
        clear()
        this[TEMPO] = u(0).let { if (it < 40) it + 256 else it }; this[TRANSPOSE] = u(1)
        this[LFO] = u(2).let { if (it > 8) 0 else it }; this[MODEL] = u(3).coerceAtMost(1)
        for (i in 0..15) this[NAME + i] = u(16 + i) and 127
        val chains = 64 + 2560; val phrases = chains + 254 * 32; val instrs = phrases + 254 * 64; val names = instrs + 4096
        for (i in 0 until 2560) this[SONG + i] = u(64 + i).let { if (it < 254) it else NONE }
        val more = b.size > OLD_HIGH
        for (i in 0 until 254 * 16) {
            val p = u(chains + i * 2) + if (more) u(OLD_HIGH + i) * 256 else 0
            this[CHAIN + i * 2] = if (p < 1024 && p != 254 && p != 255) p else NONE; this[CHAIN + i * 2 + 1] = u(chains + i * 2 + 1)
        }
        for (p in 0 until 254) oldPhrase(p, b, phrases + p * 64)
        if (more) for (p in 256 until 1024) oldPhrase(p, b, OLD_HIGH + 254 * 16 + (p - 256) * 64)
        for (i in 0 until 64) putInstr(i, b.copyOfRange(instrs + i * ISIZE, instrs + (i + 1) * ISIZE).also { cleanInstr(it, 0) })
        oldTables(b, names, names + 512, names + 512 + 3072)
    }

    companion object {
        const val NONE = Cells.NONE
        const val NOTE_MAX = ChainSong.NOTE_MAX
        const val CHANNELS = 10
        /** Cells in an instrument. */
        const val ISIZE = 64

        const val TEMPO = ChainSong.TEMPO
        const val TRANSPOSE = ChainSong.TRANSPOSE
        /** 0 is off, 1 to 8 are the chip's eight speeds. There is one LFO for all channels. */
        const val LFO = 2
        /** 1 for the first Genesis model's soft output filter, 0 for the bare chips. */
        const val MODEL = 3
        const val NAME = ChainSong.NAME
        const val CHAIN = ChainSong.CHAIN
        const val PHRASE = ChainSong.PHRASE
        const val TABLE = ChainSong.TABLE
        const val GROOVE = ChainSong.GROOVE
        const val INSTR_NAME = ChainSong.INSTR_NAME
        const val INSTR = ChainSong.INSTR
        const val SONG = ChainSong.SONG
        const val SIZE = SONG + MANY * CHANNELS
        private const val OLD_HIGH = 64 + 2560 + 254 * 32 + 254 * 64 + 4096 + 512 + 3072 + 512
        private const val OLD_SIZE = OLD_HIGH + 254 * 16 + 768 * 64

        /** The address of a row in a phrase: note, instrument, command and value. */
        fun phrase(p: Int, row: Int = 0) = PHRASE + (p * 16 + row) * 4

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

        /** The highest value of each setting. */
        private val MOST = IntArray(ISIZE) { i ->
            when (i) {
                I_TYPE, I_PAN, I_AMS -> 3; I_TSP, I_METAL -> 1; I_VIBTYPE, I_RATE -> 2; I_ALG, I_FB, I_PMS -> 7; I_SPEED -> 15
                in I_OP until I_OP + 4 * OSIZE -> O_MAX[(i - I_OP) % OSIZE]
                else -> 255
            }
        }

        fun cleanInstr(b: ByteArray, a: Int) {
            b[a] = (b[a].toInt() and 3).toByte()
            if (b[a + I_TABLE] !in 0..31) b[a + I_TABLE] = -1
            for (i in 0 until ISIZE) if (i != I_TABLE && b[a + i].toInt() and 0xFF > MOST[i]) b[a + i] = MOST[i].toByte()
        }
        private val FIRST_INSTR = defaultInstr(T_FM).map { it.toInt() and 0xFF }.toIntArray().also { it[I_TABLE] = NONE }

        private val NAMES = arrayOf("C-", "C#", "D-", "D#", "E-", "F-", "F#", "G-", "G#", "A-", "A#", "B-")
        /** A name means the same pitch as on the Game Boy, but the notes start two octaves lower. */
        fun noteName(n: Int) = if (n == 0) "---" else NAMES[(n - 1) % 12] + (((n - 1) / 12).coerceAtMost(8) + 1)
    }
}

/** Letters that the Game Boy tracker has too do the same here. The ones after Z are for this system's chips. */
object GenCmd {
    const val LETTERS = "-ABCDEFGHKLOPRTVWZIJNQUXY"
    val HELP = arrayOf(
        "", "TABLE, OR OFF", "MAYBE PLAY, X=CHANCE", "CHORD +X +Y SEMIS", "DELAY NOTE, IN TICKS",
        "VOL X,1-7 DN,9-F UP", "FINETUNE", "GROOVE", "HOP TO ROW, OR END",
        "KILL AFTER TICKS", "SLIDE TO NOTE, TICKS", "OUTPUT 1=L 2=R 3=LR",
        "PITCH BEND", "RETRIG VOL X RATE Y", "TEMPO, BPM",
        "VIBRATO SPEED,DEPTH", "FM ALGO / NOISE TYPE", "RANDOMIZE LAST CMD",
        "OP X LEVEL Y (F=TOP)", "LFO: X TREM, Y VIB", "LFO SPEED 1-8, 0=OFF", "OP X MULT Y", "BRIGHTNESS, + OR -",
        "FEEDBACK 0-7", "SAMPLE SPEED TO 15",
    )
    fun id(c: Char) = LETTERS.indexOf(c)
}
