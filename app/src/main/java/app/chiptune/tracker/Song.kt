package app.chiptune.tracker

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream

/**
 * A whole song in one flat byte array. Every editable value on every screen is one byte at a
 * known address, which keeps undo, copy/paste and saving trivial, and lets the audio thread
 * read while the UI thread edits.
 */
class Song {
    val d = ByteArray(SIZE)

    init { clear() }

    operator fun get(a: Int) = d[a].toInt() and 0xFF
    operator fun set(a: Int, v: Int) { d[a] = v.toByte() }

    var name: String
        get() = readText(NAME, 16)
        set(v) = writeText(NAME, 16, v)

    /** Tempo bytes below 40 stand for 256 to 295 BPM. */
    val bpm get() = bpmOf(this[TEMPO])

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
        this[MASTER] = 7
        name = "UNTITLED"
        d.fill(-1, SONG, SONG + 256 * 4)
        for (i in 0 until 128 * 16) this[CHAIN + i * 2] = NONE
        for (i in 0 until 256 * 16) this[PHRASE + i * 4 + 1] = NONE
        for (i in 0 until 64) resetInstr(i, 0)
        for (g in 0 until 32) { this[GROOVE + g * 16] = 6; this[GROOVE + g * 16 + 1] = 6 }
        for (b in 0 until 16) {
            val a = SYNTH + b * 16
            this[a + SY_SHAPE] = b % 3
            this[a + SY_START_VOL] = 0x10; this[a + SY_END_VOL] = 0x10
            this[a + SY_START_CUT] = 0xFF; this[a + SY_END_CUT] = 0x20
            Synth.generate(this, b)
        }
    }

    fun defaultInstr(type: Int): ByteArray {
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

    fun resetInstr(i: Int, type: Int) =
        System.arraycopy(defaultInstr(type), 0, d, INSTR + i * 16, 16)

    fun instrType(i: Int) = this[INSTR + (i and 63) * 16 + I_TYPE] and 3

    // ---- finding free slots -------------------------------------------------------------

    fun chainEmpty(c: Int) = (0 until 16).all { this[CHAIN + (c * 16 + it) * 2] == NONE }
    fun phraseEmpty(p: Int) = (0 until 16).all {
        val a = PHRASE + (p * 16 + it) * 4
        this[a] == 0 && this[a + 1] == NONE && this[a + 2] == 0
    }

    fun freeChain(): Int {
        val used = BooleanArray(256)
        for (i in 0 until 1024) used[this[SONG + i]] = true
        return (0 until 128).firstOrNull { !used[it] && chainEmpty(it) } ?: -1
    }

    fun freePhrase(): Int {
        val used = BooleanArray(256)
        for (i in 0 until 128 * 16) used[this[CHAIN + i * 2]] = true
        return (0 until 255).firstOrNull { !used[it] && phraseEmpty(it) } ?: -1
    }

    fun freeInstr(except: Int = -1): Int {
        val used = BooleanArray(256)
        for (i in 0 until 256 * 16) used[this[PHRASE + i * 4 + 1]] = true
        return (0 until 64).firstOrNull { it != except && !used[it] && instrUntouched(it) } ?: -1
    }

    /** Whether an instrument has no name and still has the settings that its type starts with. */
    fun instrUntouched(i: Int): Boolean {
        val def = defaultInstr(instrType(i))
        return instrName(i).isEmpty() && (0 until 16).all { d[INSTR + i * 16 + it] == def[it] }
    }

    /** The numbers that a command has in phrases and tables. */
    private fun mentioned(letter: Char): Set<Int> {
        val c = Cmd.id(letter); val out = HashSet<Int>()
        for (i in 0 until 256 * 16) if (this[PHRASE + i * 4 + 2] == c) out += this[PHRASE + i * 4 + 3]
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
        for (i in 0 until 64) used[this[INSTR + i * 16 + I_TABLE]] = true
        return (0 until 32).firstOrNull { t ->
            !used[t] && (0 until 96).all { d[TABLE + t * 96 + it].toInt() == 0 }
        } ?: -1
    }

    // ---- file format --------------------------------------------------------------------

    fun toBytes(): ByteArray {
        val o = ByteArrayOutputStream()
        o.write(MAGIC)
        DeflaterOutputStream(o).use { it.write(d) }
        return o.toByteArray()
    }

    /** Returns false, leaving the song untouched, when [b] is not a valid song file. */
    fun fromBytes(b: ByteArray): Boolean {
        if (b.size < MAGIC.size || !b.copyOf(MAGIC.size).contentEquals(MAGIC)) return false
        val buf = ByteArray(SIZE)
        try {
            InflaterInputStream(ByteArrayInputStream(b, MAGIC.size, b.size - MAGIC.size)).use {
                var n = 0
                while (n < SIZE) { val r = it.read(buf, n, SIZE - n); if (r < 0) return false; n += r }
            }
        } catch (e: java.io.IOException) { return false }
        sanitize(buf)
        System.arraycopy(buf, 0, d, 0, SIZE)
        return true
    }

    /** Clamps values from a file so that no reference can point outside the song. */
    private fun sanitize(b: ByteArray) {
        fun u(a: Int) = b[a].toInt() and 0xFF
        if (u(MASTER) > 7) b[MASTER] = 7
        for (i in 0 until 1024) if (u(SONG + i) > 127) b[SONG + i] = -1
        for (i in 0 until 256 * 16) {
            val a = PHRASE + i * 4
            if (u(a) > NOTE_MAX) b[a] = 0
            if (u(a + 1) > 63) b[a + 1] = -1
            if (u(a + 2) >= Cmd.LETTERS.length) b[a + 2] = 0
        }
        for (i in 0 until 64) {
            val a = INSTR + i * 16
            b[a + I_TYPE] = (u(a + I_TYPE) and 3).toByte()
            if (u(a + I_TABLE) > 31) b[a + I_TABLE] = -1
        }
        for (i in 0 until 32 * 16) for (c in intArrayOf(2, 4))
            if (u(TABLE + i * 6 + c) >= Cmd.LETTERS.length) b[TABLE + i * 6 + c] = 0
        for (i in 0 until 256 * 32) b[WAVE + i] = (u(WAVE + i) and 15).toByte()
    }

    companion object {
        private val MAGIC = "CHIPTRK1".toByteArray()
        const val NONE = 0xFF
        const val NOTE_MAX = 108

        const val TEMPO = 0
        const val TRANSPOSE = 1
        const val MASTER = 2
        const val NAME = 16
        const val SONG = 64
        const val CHAIN = SONG + 256 * 4
        const val PHRASE = CHAIN + 128 * 16 * 2
        const val INSTR = PHRASE + 256 * 16 * 4
        const val INSTR_NAME = INSTR + 64 * 16
        const val TABLE = INSTR_NAME + 64 * 8
        const val GROOVE = TABLE + 32 * 16 * 6
        const val SYNTH = GROOVE + 32 * 16
        const val WAVE = SYNTH + 16 * 16
        const val SIZE = WAVE + 256 * 32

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

        fun bpmOf(v: Int) = if (v < 40) v + 256 else v

        private val NAMES = arrayOf("C-", "C#", "D-", "D#", "E-", "F-", "F#", "G-", "G#", "A-", "A#", "B-")
        fun noteName(n: Int) =
            if (n == 0) "---" else NAMES[(n - 1) % 12] + "3456789AB"[((n - 1) / 12).coerceAtMost(8)]
    }
}

object Cmd {
    /** Index 0 means "no command". */
    const val LETTERS = "-ABCDEFGHKLMOPRSTVWZ"
    val HELP = arrayOf(
        "", "TABLE XX  20=STOP", "MAYBE PLAY, X=CHANCE", "CHORD +X +Y SEMIS", "DELAY NOTE XX TICKS",
        "ENVELOPE / WAVE VOL", "FINE / WAVE FRAME", "GROOVE XX", "HOP ROW Y  FF=STOP",
        "KILL AFTER XX TICKS", "SLIDE TO NOTE, TIME", "MASTER VOL L,R 0-7", "OUTPUT 1=L 2=R 3=LR",
        "PITCH BEND 01+ FF-", "RETRIG VOL X RATE Y", "SWEEP / NOISE SHAPE", "TEMPO (HEX BPM)",
        "VIBRATO SPEED,DEPTH", "DUTY / WAVE SPD,LEN", "RANDOMIZE LAST CMD",
    )
    fun id(c: Char) = LETTERS.indexOf(c)
}
