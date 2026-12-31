package app.chiptune.tracker

/** A Game Boy song. Besides chains and phrases for four channels it holds the synths and their waves. */
class Song : ChainSong(SIZE, 4, 16, I_TABLE, Cmd.LETTERS) {
    init { clear() }

    fun clear() {
        wipe()
        this[TEMPO] = 128
        this[MASTER] = 7
        name = "UNTITLED"
    }

    override fun plays(ch: Int, type: Int) = Song.plays(ch, type)

    override fun defaultInstr(type: Int): ByteArray {
        val b = ByteArray(16)
        b[I_TYPE] = type.toByte()
        b[I_ENV] = (if (type == T_WAVE || type == T_KIT) 3 else if (type == T_NOISE) 0xA2 else 0xA3).toByte()
        b[I_SHAPE] = (if (type == T_PULSE) 2 else 0).toByte()
        b[I_PAN] = 3
        b[I_TABLE] = -1
        b[I_TBLSPD] = 1
        b[I_TSP] = (if (type == T_PULSE || type == T_WAVE) 1 else 0).toByte()
        b[I_WPLAY] = 0
        b[I_WSPD] = 2
        b[I_WLEN] = 15
        return b
    }

    override fun blank(a: Int) = when {
        a < INSTR || a >= SONG -> super.blank(a)
        a >= WAVE -> if (a < WAVE + SYNTHS * 512) FIRST_WAVES[(a - WAVE) / 512 % 3][(a - WAVE) % 512].toInt() else 0
        a >= SYNTH -> Synth.first((a - SYNTH) / 16, (a - SYNTH) % 16)
        else -> FIRST_INSTR[(a - INSTR) % 16]
    }

    override fun clean(a: Int, v: Int) = when {
        a < INSTR || a >= SONG -> super.clean(a, v)
        a >= WAVE -> v and 15
        a >= SYNTH -> v and 255
        else -> when ((a - INSTR) % 16) { I_TYPE -> v and 3; I_TABLE -> if (v < TABLES) v else NONE; I_SHAPE -> v.coerceAtMost(SYNTHS - 1); else -> v and 255 }
    }

    // ---- file format --------------------------------------------------------------------

    fun toBytes() = Chip.write(Chip.GAME_BOY, this)

    /** Returns false, leaving the song untouched, when [b] is not a valid song file. */
    fun fromBytes(b: ByteArray): Boolean {
        val was = moment()
        if (Chip.read(b, Chip.GAME_BOY, this)) return true
        back(was)
        old(Chip.readOld(b, Chip.GAME_BOY, 35136) ?: return false)
        return true
    }

    /** Takes over a song from the time when everything was one byte, with 128 chains and 255 phrases. */
    private fun old(b: ByteArray) {
        fun u(a: Int) = b[a].toInt() and 0xFF
        clear()
        this[TEMPO] = u(0).let { if (it < 40) it + 256 else it }; this[TRANSPOSE] = u(1); this[MASTER] = u(2).coerceAtMost(7)
        for (i in 0..15) this[NAME + i] = u(16 + i) and 127
        val chains = 64 + 1024; val phrases = chains + 4096; val instrs = phrases + 16384; val names = instrs + 1024
        val tables = names + 512; val grooves = tables + 3072; val synths = grooves + 512; val waves = synths + 256
        for (i in 0 until 1024) this[SONG + i] = u(64 + i).let { if (it < 128) it else NONE }
        for (i in 0 until 128 * 16) { this[CHAIN + i * 2] = u(chains + i * 2).let { if (it < 255) it else NONE }; this[CHAIN + i * 2 + 1] = u(chains + i * 2 + 1) }
        for (p in 0 until 255) oldPhrase(p, b, phrases + p * 64)
        for (i in 0 until 64) {
            val x = b.copyOfRange(instrs + i * 16, instrs + i * 16 + 16)
            x[I_TYPE] = (x[I_TYPE].toInt() and 3).toByte()
            if (x[I_TABLE] !in 0..31) x[I_TABLE] = -1
            if (x[I_TYPE].toInt() == T_WAVE) x[I_SHAPE] = (x[I_SHAPE].toInt() and 15).toByte()
            putInstr(i, x)
        }
        oldTables(b, names, tables, grooves)
        for (i in 0 until 256) this[SYNTH + i] = u(synths + i)
        for (i in 0 until 256 * 32) this[WAVE + i] = u(waves + i) and 15
    }

    companion object {
        const val NONE = Cells.NONE
        const val NOTE_MAX = ChainSong.NOTE_MAX
        const val TEMPO = ChainSong.TEMPO
        const val TRANSPOSE = ChainSong.TRANSPOSE
        const val MASTER = 2
        const val NAME = ChainSong.NAME
        const val CHAIN = ChainSong.CHAIN
        const val PHRASE = ChainSong.PHRASE
        const val TABLE = ChainSong.TABLE
        const val GROOVE = ChainSong.GROOVE
        const val INSTR_NAME = ChainSong.INSTR_NAME
        const val INSTR = ChainSong.INSTR
        const val SYNTHS = 1000
        const val SYNTH = INSTR + INSTRS * 16
        const val WAVE = SYNTH + SYNTHS * 16
        const val SONG = ChainSong.SONG
        const val SIZE = SONG + MANY * 4

        private val FIRST_INSTR = intArrayOf(T_PULSE, 0xA3, 2, 0, 3, NONE, 1, 1, 0, 0, 0, 0, 2, 15, 0, 0)
        private val FIRST_WAVES by lazy { Array(3) { b -> Synth.make { Synth.first(b, it) } } }

        const val T_PULSE = 0
        const val T_WAVE = 1
        const val T_KIT = 2
        const val T_NOISE = 3

        const val I_TYPE = 0
        const val I_ENV = 1
        const val I_SHAPE = 2 // duty, synth bank or noise mode
        const val I_LEN = 3
        const val I_PAN = 4
        const val I_TABLE = 5
        const val I_TBLSPD = 6
        const val I_TSP = 7
        const val I_FINE = 8
        const val I_VIB = 9
        const val I_VIBTYPE = 10
        const val I_WPLAY = 11
        const val I_WSPD = 12
        const val I_WLEN = 13
        const val I_SWEEP = 14

        const val SY_SHAPE = 0
        const val SY_FILTER = 1
        const val SY_RES = 2
        const val SY_DIST = 3
        const val SY_START_VOL = 4
        const val SY_START_CUT = 5
        const val SY_START_WARP = 6
        const val SY_END_VOL = 7
        const val SY_END_CUT = 8
        const val SY_END_WARP = 9

        /** Each channel has its own kind of sound: square waves, waves (or drum samples), and noise. */
        fun plays(ch: Int, type: Int) = when (ch) {
            0, 1 -> type == T_PULSE
            2 -> type == T_WAVE || type == T_KIT
            else -> type == T_NOISE
        }
        val CHANNEL_TYPE = intArrayOf(T_PULSE, T_PULSE, T_WAVE, T_NOISE)

        private val NAMES = arrayOf("C-", "C#", "D-", "D#", "E-", "F-", "F#", "G-", "G#", "A-", "A#", "B-")
        fun noteName(n: Int) =
            if (n == 0) "---" else NAMES[(n - 1) % 12] + (((n - 1) / 12).coerceAtMost(8) + 3)
    }
}

object Cmd {
    /** Index 0 means "no command". */
    const val LETTERS = "-ABCDEFGHKLMOPRSTVWZ"
    val HELP = arrayOf(
        "", "TABLE, OR OFF", "MAYBE PLAY, X=CHANCE", "CHORD +X +Y SEMIS", "DELAY NOTE, IN TICKS",
        "ENVELOPE / WAVE VOL", "FINE / WAVE FRAME", "GROOVE", "HOP TO ROW, FF: END",
        "KILL AFTER TICKS", "SLIDE TO NOTE, TICKS", "MASTER VOL L,R 0-7", "OUTPUT 1=L 2=R 3=LR",
        "PITCH BEND", "RETRIG VOL X RATE Y", "SWEEP / NOISE SHAPE", "TEMPO, BPM",
        "VIBRATO SPEED,DEPTH", "DUTY / WAVE SPD,LEN", "RANDOMIZE LAST CMD",
    )
    fun id(c: Char) = LETTERS.indexOf(c)
}
