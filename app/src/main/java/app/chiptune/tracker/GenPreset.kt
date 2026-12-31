package app.chiptune.tracker

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import app.chiptune.tracker.GenSong.Companion as S

/** Presets for the Genesis: an instrument with its table, and the tables and grooves that its table starts. */
object GenPreset {
    private val MAGIC = "CHIPGEN1".toByteArray()
    private const val TABLE = 96
    private const val GROOVE = 16
    private val A = GenCmd.id('A')
    private val G = GenCmd.id('G')
    private val T = GenCmd.id('T')

    fun of(s: GenSong, instr: Int): ByteArray {
        val at = S.INSTR + instr * S.ISIZE
        val ins = s.instrBytes(instr)
        // Inside a preset, tables and grooves are numbered from 0 in the order they are found.
        val tables = ArrayList<Int>(); val grooves = ArrayList<Int>()
        fun number(list: ArrayList<Int>, v: Int): Int { if (v !in list) list += v; return list.indexOf(v) }
        s[at + S.I_TABLE].let { ins[S.I_TABLE] = if (it < ChainSong.TABLES) number(tables, it).toByte() else -1 }
        val packed = ArrayList<ByteArray>()
        while (packed.size < tables.size) {
            val a = S.TABLE + tables[packed.size] * TABLE
            packed += toBytes(IntArray(TABLE) { s[a + it] }.also { t -> links(t) { cmd, v -> number(if (cmd == A) tables else grooves, v) } })
        }
        val o = ByteArrayOutputStream(); o.write(MAGIC)
        DeflaterOutputStream(o).use { z ->
            z.write(ins); z.write(s.bytes(S.INSTR_NAME + instr * 8, 8))
            z.write(packed.size); packed.forEach { z.write(it) }
            z.write(grooves.size); grooves.forEach { z.write(s.bytes(S.GROOVE + it * GROOVE, GROOVE)) }
        }
        return o.toByteArray()
    }

    /** Renumbers the tables (A) and grooves (G) that a table starts. */
    private fun links(t: IntArray, f: (Int, Int) -> Int) {
        for (r in 0 until 16) for (c in intArrayOf(2, 4)) {
            val cmd = t[r * 6 + c]; val v = t[r * 6 + c + 1]
            if (cmd == A && v != ChainSong.STOP || cmd == G) t[r * 6 + c + 1] = f(cmd, v)
        }
    }

    // Inside a preset each number is a byte. There, 32 stops a table, and tempos past 255 start again at 0.
    private fun toBytes(t: IntArray) = ByteArray(TABLE) { i ->
        val cmd = if (i % 6 == 3 || i % 6 == 5) t[i - 1] else 0
        (if (cmd == A && t[i] == ChainSong.STOP) 32 else if (cmd == T) t[i].coerceAtMost(295) else t[i]).toByte()
    }
    private fun toNumbers(b: ByteArray) = IntArray(TABLE) { i ->
        val v = b[i].toInt() and 0xFF; val cmd = if (i % 6 == 3 || i % 6 == 5) b[i - 1].toInt() else 0
        if (cmd == A && v >= 32) ChainSong.STOP else if (cmd == T && v < 40) v + 256 else v
    }

    private class Parts(val ins: ByteArray, val name: ByteArray, val tables: List<IntArray>, val grooves: List<ByteArray>)

    /** The parts of a preset, or null when it is damaged. */
    private fun read(b: ByteArray): Parts? {
        if (b.size < MAGIC.size || !b.copyOf(MAGIC.size).contentEquals(MAGIC)) return null
        return try {
            InflaterInputStream(ByteArrayInputStream(b, MAGIC.size, b.size - MAGIC.size)).use { z ->
                fun take(n: Int) = ByteArray(n).also { var i = 0; while (i < n) { val r = z.read(it, i, n - i); if (r < 0) throw java.io.EOFException(); i += r } }
                fun count(): Int { val n = take(1)[0].toInt(); require(n in 0..32); return n }
                val ins = take(S.ISIZE); val name = take(8)
                val tables = List(count()) { toNumbers(take(TABLE)) }; val grooves = List(count()) { take(GROOVE) }
                // Nothing in the file may point outside it.
                S.cleanInstr(ins, 0)
                require(ins[S.I_TABLE] in -1 until tables.size)
                for (t in tables) {
                    for (r in 0 until 16) for (c in intArrayOf(2, 4)) require(t[r * 6 + c] in 0 until GenCmd.LETTERS.length)
                    links(t) { cmd, v -> require(v < (if (cmd == A) tables else grooves).size); v }
                }
                Parts(ins, name, tables, grooves)
            }
        } catch (e: java.io.IOException) { null } catch (e: IllegalArgumentException) { null }
    }

    /** The type of the instrument in a preset, or null when it is damaged. */
    fun typeOf(b: ByteArray): Int? = read(b)?.let { it.ins[S.I_TYPE].toInt() }

    /**
     * Fills instrument [i]. Its tables and grooves go to places that the song doesn't use. Says false for a damaged
     * preset, and throws [Preset.NoRoom] when the song is full; the caller then puts the song back.
     */
    fun load(s: GenSong, i: Int, b: ByteArray): Boolean {
        val p = read(b) ?: return false
        val grooves = p.grooves.map { g ->
            val at = (0 until ChainSong.GROOVES).firstOrNull { s.bytes(S.GROOVE + it * GROOVE, GROOVE).contentEquals(g) } ?: s.freeGroove()
            if (at < 0) throw Preset.NoRoom("GROOVE")
            s.put(S.GROOVE + at * GROOVE, g); at
        }
        // Tables can start each other, so all of them get their places before any is written.
        val spots = ArrayList<Int>()
        repeat(p.tables.size) { spots += s.freeTable(spots).also { if (it < 0) throw Preset.NoRoom("TABLE") } }
        p.tables.forEachIndexed { k, t ->
            links(t) { cmd, v -> (if (cmd == A) spots[v] else grooves[v]) }
            for (i in t.indices) s[S.TABLE + spots[k] * TABLE + i] = t[i]
        }
        val table = p.ins[S.I_TABLE].toInt().let { if (it >= 0) spots[it] else ChainSong.NONE }
        s.putInstr(i, p.ins)
        s[S.INSTR + i * S.ISIZE + S.I_TABLE] = table
        s.setInstrName(i, String(p.name.takeWhile { it > 0 }.toByteArray(), Charsets.US_ASCII))
        return true
    }

    // ---- the presets that come with the app ---------------------------------------------

    /** An instrument in the making. */
    private class Maker(type: Int) {
        val b = S.defaultInstr(type)
        val table = ArrayList<IntArray>()
        /** Algorithm and feedback */
        fun fm(alg: Int, fb: Int, pms: Int = 0, vararg ops: IntArray) = apply {
            b[S.I_ALG] = alg.toByte(); b[S.I_FB] = fb.toByte(); b[S.I_PMS] = pms.toByte()
            ops.forEachIndexed { n, o -> S.op(b, n, o[0], o[1], o[2], o[3], o[4], o[5], o[6], o[7], o.getOrElse(8) { 0 }) }
        }
        fun set(at: Int, v: Int) = apply { b[at] = v.toByte() }
        /** Table rows of volume, semitones, command and value. */
        fun rows(vararg r: IntArray) = apply { table += r }
        /** Moves the pitch a step each tick, then holds the last one. */
        fun drop(vararg semis: Int) = apply { semis.forEachIndexed { r, x -> table += if (r == semis.size - 1) intArrayOf(0, x, HOP, r) else intArrayOf(0, x, 0, 0) } }
    }
    private val HOP = GenCmd.id('H')
    private fun o(level: Int, mult: Int, tune: Int, attack: Int, decay: Int, hold: Int, fade: Int, release: Int, key: Int = 0) =
        intArrayOf(level, mult, tune, attack, decay, hold, fade, release, key)
    private fun fm(alg: Int, fb: Int, o1: IntArray, o2: IntArray, o3: IntArray, o4: IntArray, pms: Int = 0) = Maker(S.T_FM).fm(alg, fb, pms, o1, o2, o3, o4)

    private val BUILT: Map<String, Maker> by lazy { linkedMapOf(
        "BASS" to fm(4, 5, o(99, 1, 0, 31, 13, 7, 5, 9, 1), o(121, 1, 0, 31, 7, 13, 5, 9), o(88, 3, 0, 31, 19, 0, 0, 9), o(112, 1, 1, 31, 9, 12, 5, 9)),
        "SLAP BASS" to fm(0, 3, o(94, 8, 0, 31, 19, 1, 4, 9, 1), o(92, 1, 0, 31, 15, 4, 5, 9, 1), o(102, 1, 0, 31, 12, 8, 6, 9), o(122, 1, 0, 31, 6, 13, 5, 10)),
        "DEEP BASS" to fm(4, 3, o(90, 1, 0, 31, 9, 10, 3, 9), o(123, 0, 0, 31, 5, 14, 3, 9), o(82, 1, 1, 31, 12, 6, 3, 9), o(114, 1, 0, 31, 7, 13, 4, 9)),
        "LEAD" to fm(4, 6, o(98, 2, 0, 31, 5, 13, 0, 8), o(119, 1, 0, 28, 4, 14, 0, 8), o(95, 1, 2, 31, 6, 12, 0, 8), o(117, 1, -2, 28, 4, 14, 0, 8), 2),
        "SOFT LEAD" to fm(4, 2, o(84, 1, 0, 20, 6, 12, 0, 7), o(121, 1, 0, 24, 4, 14, 0, 7), o(76, 3, 1, 18, 8, 10, 0, 7), o(112, 1, -1, 22, 4, 14, 0, 7), 3),
        "BRASS" to fm(4, 6, o(100, 1, 0, 18, 7, 12, 0, 9), o(119, 1, 0, 22, 5, 14, 0, 9), o(98, 1, 2, 17, 8, 11, 0, 9), o(118, 1, -2, 21, 5, 14, 0, 9)),
        "STRINGS" to fm(4, 3, o(92, 1, 1, 14, 3, 13, 0, 6), o(116, 1, -2, 13, 2, 15, 0, 5), o(88, 2, -1, 13, 3, 13, 0, 6), o(114, 1, 3, 12, 2, 15, 0, 5), 2),
        "GUITAR" to fm(3, 7, o(103, 1, 0, 31, 3, 14, 1, 8), o(100, 3, 0, 31, 5, 13, 1, 8), o(101, 1, 1, 31, 6, 12, 1, 8), o(120, 1, 0, 31, 3, 14, 2, 8)),
        "E-PIANO" to fm(4, 2, o(84, 14, 0, 31, 14, 2, 4, 7, 1), o(116, 1, 1, 31, 8, 11, 5, 7, 1), o(92, 1, 0, 31, 9, 10, 5, 7, 1), o(121, 1, -1, 31, 7, 11, 5, 7, 1)),
        "CLAV" to fm(1, 5, o(98, 3, 0, 31, 12, 8, 6, 9, 1), o(94, 1, 0, 31, 13, 6, 6, 9, 1), o(97, 2, 0, 31, 11, 9, 6, 9, 1), o(120, 1, 0, 31, 9, 10, 7, 10, 1)),
        "ORGAN" to fm(7, 2, o(116, 0, 0, 31, 0, 15, 0, 11), o(114, 1, 0, 31, 0, 15, 0, 11), o(108, 3, 0, 31, 0, 15, 0, 11), o(104, 6, 0, 31, 12, 5, 0, 11), 1),
        "BELL" to fm(4, 1, o(95, 7, 0, 31, 7, 7, 3, 5), o(116, 2, 0, 31, 7, 9, 5, 5), o(90, 11, 1, 31, 9, 5, 4, 5), o(110, 3, -1, 31, 8, 8, 6, 5)),
        "MARIMBA" to fm(4, 0, o(88, 4, 0, 31, 18, 0, 0, 8, 1), o(122, 1, 0, 31, 12, 3, 10, 8, 1), o(80, 9, 0, 31, 21, 0, 0, 8, 1), o(108, 4, 0, 31, 17, 1, 12, 8, 1)),
        "PLUCK" to fm(4, 4, o(97, 1, 0, 31, 13, 6, 5, 8, 1), o(119, 1, 0, 31, 9, 9, 7, 8, 1), o(92, 2, 1, 31, 15, 4, 5, 8, 1), o(114, 1, -1, 31, 10, 8, 7, 8, 1)),
        "FLUTE" to fm(4, 1, o(68, 2, 0, 19, 8, 10, 0, 9), o(121, 1, 0, 20, 3, 14, 0, 9), o(90, 13, 1, 31, 20, 0, 0, 9), o(94, 1, 0, 21, 14, 4, 0, 9), 3),
        "FM KICK" to fm(4, 0, o(90, 1, 0, 31, 22, 0, 0, 15), o(127, 1, 0, 31, 16, 2, 14, 13), o(100, 5, 0, 31, 27, 0, 0, 15), o(112, 1, 0, 31, 24, 0, 0, 15)).set(S.I_TSP, 0).drop(36, 22, 14, 8, 4, 2, 0),
        "FM SNARE" to fm(4, 7, o(127, 15, 0, 31, 10, 10, 8, 13), o(119, 1, 0, 31, 17, 4, 15, 13), o(96, 2, 0, 31, 22, 0, 0, 15), o(121, 1, 0, 31, 20, 0, 0, 13)).set(S.I_TSP, 0).drop(12, 5, 0),
        "FM TOM" to fm(4, 3, o(94, 1, 0, 31, 20, 1, 0, 13), o(125, 1, 0, 31, 13, 4, 14, 12), o(88, 3, 0, 31, 25, 0, 0, 15), o(112, 1, 0, 31, 19, 0, 0, 13)).set(S.I_TSP, 0).drop(12, 8, 5, 3, 1, 0),
        "FM CYMBAL" to fm(4, 7, o(125, 13, 3, 31, 5, 12, 5, 9), o(112, 15, 0, 31, 11, 8, 8, 8), o(122, 11, -3, 31, 7, 12, 5, 9), o(108, 13, 0, 31, 13, 7, 9, 8)).set(S.I_TSP, 0),
        "SQUARE LEAD" to Maker(S.T_SQUARE).set(S.I_ENV, 0xE4).set(S.I_VIB, 0x52),
        "SQUARE PLUCK" to Maker(S.T_SQUARE).set(S.I_ENV, 0xE1),
        "SQUARE ECHO" to Maker(S.T_SQUARE).set(S.I_ENV, 0x94).set(S.I_FINE, 6),
        "ARPEGGIO" to Maker(S.T_SQUARE).set(S.I_ENV, 0xC3).rows(intArrayOf(0, 0, 0, 0), intArrayOf(0, 12, 0, 0), intArrayOf(0, 24, 0, 0), intArrayOf(0, 0, HOP, 0)),
        "CLOSED HAT" to Maker(S.T_NOISE).set(S.I_ENV, 0x81).set(S.I_RATE, 1).set(S.I_LEN, 4),
        "OPEN HAT" to Maker(S.T_NOISE).set(S.I_ENV, 0x92).set(S.I_RATE, 1),
        "NOISE SNARE" to Maker(S.T_NOISE).set(S.I_ENV, 0xF1).set(S.I_RATE, 1),
        "CRASH" to Maker(S.T_NOISE).set(S.I_ENV, 0xC5).set(S.I_RATE, 1),
        "METAL BASS" to Maker(S.T_NOISE).set(S.I_ENV, 0xE4).set(S.I_METAL, 1).set(S.I_TSP, 1),
        "DRUM KIT" to Maker(S.T_KIT),
    ) }
    val NAMES: List<String> by lazy { BUILT.keys.toList() }
    private val SHORT = mapOf("SLAP BASS" to "SLAP", "DEEP BASS" to "DEEP", "SOFT LEAD" to "SOFT", "STRINGS" to "STRNG", "GUITAR" to "GUITR", "E-PIANO" to "EPIAN",
        "MARIMBA" to "MARIM", "FM KICK" to "KICK", "FM SNARE" to "SNARE", "FM TOM" to "TOM", "FM CYMBAL" to "CYMBL", "SQUARE LEAD" to "SQLED", "SQUARE PLUCK" to "SQPLK",
        "SQUARE ECHO" to "ECHO", "ARPEGGIO" to "ARP", "CLOSED HAT" to "HAT", "OPEN HAT" to "OPEN", "NOISE SNARE" to "NSNAR", "METAL BASS" to "METAL", "DRUM KIT" to "KIT")

    fun builtIn(name: String): ByteArray? {
        val m = BUILT[name] ?: return null
        val s = GenSong()
        s.putInstr(0, m.b)
        s.setInstrName(0, SHORT[name] ?: name)
        if (m.table.isNotEmpty()) {
            s[S.INSTR + S.I_TABLE] = 0
            m.table.forEachIndexed { r, v -> val a = S.TABLE + r * 6; s[a] = v[0]; s[a + 1] = v[1] and 255; s[a + 2] = v[2]; s[a + 3] = v[3] }
        }
        return of(s, 0)
    }
}
