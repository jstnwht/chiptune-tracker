package app.chiptune.tracker

/** A Commodore 64 song: chains, phrases, tables and grooves as in [Song], for the SID chip's three voices and a channel of samples. */
class SidSong : ChainSong(SIZE, CHANNELS, ISIZE, I_TABLE, SidCmd.LETTERS) {
    init { clear() }

    fun clear() {
        wipe()
        this[TEMPO] = 128
        this[VOLUME] = 15
        name = "UNTITLED"
    }

    override fun plays(ch: Int, type: Int) = SidSong.plays(ch, type)
    override fun defaultInstr(type: Int) = SidSong.defaultInstr(type)

    override fun blank(a: Int) = if (a in INSTR until INSTR + INSTRS * ISIZE) FIRST_INSTR[(a - INSTR) % ISIZE] else if (a in INSTR until SONG) 0 else super.blank(a)

    override fun clean(a: Int, v: Int) = when (a) {
        MODEL -> v.coerceAtMost(1)
        VOLUME -> v.coerceAtMost(15)
        in INSTR until SONG -> ((a - INSTR) % ISIZE).let { if (it == I_TABLE) (if (v < TABLES) v else NONE) else if (it == I_TYPE) v and 1 else v.coerceAtMost(MOST[it]) }
        else -> super.clean(a, v)
    }

    fun toBytes() = Chip.write(Chip.C64, this)

    /** Returns false, leaving the song untouched, when [b] is not a valid C64 song file. */
    fun fromBytes(b: ByteArray): Boolean {
        val was = moment()
        if (Chip.read(b, Chip.C64, this)) return true
        back(was)
        return false
    }

    companion object {
        const val NONE = Cells.NONE
        const val NOTE_MAX = ChainSong.NOTE_MAX
        const val CHANNELS = 4
        /** The channel for samples, which come out of the chip's volume control. */
        const val DIGI = 3
        /** Cells in an instrument. */
        const val ISIZE = 40

        const val TEMPO = ChainSong.TEMPO
        const val TRANSPOSE = ChainSong.TRANSPOSE
        /** 0 for the 6581, 1 for the 8580. */
        const val MODEL = 2
        const val VOLUME = 3
        const val NAME = ChainSong.NAME
        const val CHAIN = ChainSong.CHAIN
        const val PHRASE = ChainSong.PHRASE
        const val TABLE = ChainSong.TABLE
        const val GROOVE = ChainSong.GROOVE
        const val INSTR_NAME = ChainSong.INSTR_NAME
        const val INSTR = ChainSong.INSTR
        const val SONG = ChainSong.SONG
        const val SIZE = SONG + MANY * CHANNELS

        /** The address of a row in a phrase: note, instrument, command and value. */
        fun phrase(p: Int, row: Int = 0) = PHRASE + (p * 16 + row) * 4

        const val T_VOICE = 0
        const val T_KIT = 1

        const val I_TYPE = 0
        /** The chip's own bits: 1 triangle, 2 saw, 4 pulse, or any of them together, and 8 for noise. */
        const val I_WAVE = 1
        const val I_ATTACK = 2
        const val I_DECAY = 3
        const val I_SUSTAIN = 4
        const val I_RELEASE = 5
        const val I_WIDTH = 6
        const val I_PWM = 7 // how fast the width goes to and fro
        const val I_PWDEPTH = 8
        const val I_RING = 9
        const val I_SYNC = 10
        const val I_HARD = 11
        const val I_LEN = 12
        const val I_TABLE = 13
        const val I_TBLSPD = 14
        const val I_TSP = 15
        const val I_FINE = 16
        const val I_VIB = 17
        const val I_VIBTYPE = 18
        const val I_FILTER = 19
        const val I_FTYPE = 20
        const val I_CUTOFF = 21
        const val I_RESO = 22
        const val I_FEND = 23
        const val I_FTIME = 24
        const val I_FLOOP = 25
        const val I_VOLUME = 26
        const val I_SPEED = 27

        fun plays(ch: Int, type: Int) = (ch == DIGI) == (type == T_KIT)
        fun channelType(ch: Int) = if (ch == DIGI) T_KIT else T_VOICE

        fun defaultInstr(type: Int): ByteArray {
            val b = ByteArray(ISIZE)
            b[I_TYPE] = type.toByte()
            b[I_WAVE] = 4; b[I_WIDTH] = 128.toByte()
            b[I_DECAY] = 9; b[I_SUSTAIN] = 9; b[I_RELEASE] = 6
            b[I_HARD] = 1
            b[I_TABLE] = -1; b[I_TBLSPD] = 1
            b[I_TSP] = if (type == T_VOICE) 1 else 0
            b[I_FTYPE] = 1; b[I_CUTOFF] = 100; b[I_RESO] = 8; b[I_FEND] = 100
            b[I_VOLUME] = 15; b[I_SPEED] = 8
            return b
        }

        /** The highest value of each setting. */
        private val MOST = IntArray(ISIZE) { i ->
            when (i) {
                I_TYPE, I_RING, I_SYNC, I_HARD, I_TSP, I_FILTER, I_FLOOP -> 1; I_VIBTYPE -> 2; I_FTYPE -> 7; I_WAVE -> 8
                I_ATTACK, I_DECAY, I_SUSTAIN, I_RELEASE, I_PWM, I_RESO, I_VOLUME, I_SPEED -> 15
                else -> 255
            }
        }

        fun cleanInstr(b: ByteArray) {
            b[I_TYPE] = (b[I_TYPE].toInt() and 1).toByte()
            if (b[I_TABLE] !in 0..31) b[I_TABLE] = -1
            for (i in 0 until ISIZE) if (i != I_TABLE && b[i].toInt() and 0xFF > MOST[i]) b[i] = MOST[i].toByte()
        }
        private val FIRST_INSTR = defaultInstr(T_VOICE).map { it.toInt() and 0xFF }.toIntArray().also { it[I_TABLE] = NONE }

        fun noteName(n: Int) = GenSong.noteName(n)
    }
}

/** Letters that the Game Boy tracker has too do the same here, as far as this chip can. The ones after Z are for this chip. */
object SidCmd {
    const val LETTERS = "-ABCDEFGHKLMPRSTVWZIJNQUXY"
    val HELP = arrayOf(
        "", "TABLE, OR OFF", "MAYBE PLAY, X=CHANCE", "CHORD +X +Y SEMIS", "DELAY NOTE, IN TICKS",
        "SUSTAIN X, RELEASE Y", "FINETUNE", "GROOVE", "HOP TO ROW, FF: END",
        "KILL AFTER TICKS", "SLIDE TO NOTE, TICKS", "MASTER VOLUME Y",
        "PITCH BEND", "RETRIG VOL X RATE Y", "WIDTH SWEEP TIME X,+-", "TEMPO, BPM",
        "VIBRATO SPEED,DEPTH", "Y WAVE, X 1SYNC 2RNG", "RANDOMIZE LAST CMD",
        "ATTACK X, DECAY Y", "FILTER X, VOICES Y", "CUTOFF, FF=OPEN", "PULSE WIDTH, 80=HALF", "CUTOFF, + OR -",
        "RESONANCE 0-F", "SAMPLE SPEED 0-F",
    )
    fun id(c: Char) = LETTERS.indexOf(c)
}
