package app.chiptune.tracker

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import app.chiptune.tracker.SidSong.Companion as S

/** Presets for the Commodore 64: an instrument with its table, and the tables and grooves that its table starts. */
object SidPreset {
    private val MAGIC = "CHIPC641".toByteArray()
    private const val TABLE = 96
    private const val GROOVE = 16
    private val A = SidCmd.id('A')
    private val G = SidCmd.id('G')
    private val T = SidCmd.id('T')

    fun of(s: SidSong, instr: Int): ByteArray {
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
                S.cleanInstr(ins)
                require(ins[S.I_TABLE] in -1 until tables.size)
                for (t in tables) {
                    for (r in 0 until 16) for (c in intArrayOf(2, 4)) require(t[r * 6 + c] in 0 until SidCmd.LETTERS.length)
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
    fun load(s: SidSong, i: Int, b: ByteArray): Boolean {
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
        fun set(at: Int, v: Int) = apply { b[at] = v.toByte() }
        fun width(w: Int, move: Int = 0, by: Int = 0) = set(S.I_WIDTH, w).set(S.I_PWM, move).set(S.I_PWDEPTH, by)
        /** A filter that goes from one cutoff to another in some ticks. */
        fun filter(type: Int, from: Int, to: Int, ticks: Int, reso: Int, back: Boolean = false) = set(S.I_FILTER, 1).set(S.I_FTYPE, type).set(S.I_CUTOFF, from)
            .set(S.I_FEND, to).set(S.I_FTIME, ticks).set(S.I_RESO, reso).set(S.I_FLOOP, if (back) 1 else 0)
        /** Table rows: how many semitones up, and a wave to change to or 0. The last one stays. */
        fun steps(vararg r: Pair<Int, Int>) = apply {
            r.forEachIndexed { i, (up, w) -> table += intArrayOf(0, up, if (w == 0) 0 else WAVE, w, if (i == r.size - 1) HOP else 0, if (i == r.size - 1) i else 0) }
        }
        /** Goes through the notes of a chord, over and over. */
        fun chord(vararg up: Int) = apply { up.forEach { table += intArrayOf(0, it, 0, 0, 0, 0) }; table += intArrayOf(0, 0, HOP, 0, 0, 0) }
        fun drum() = set(S.I_TSP, 0)
    }
    private val HOP = SidCmd.id('H')
    private val WAVE = SidCmd.id('W')
    private const val TRI = 1; private const val SAW = 2; private const val PULSE = 4; private const val NOISE = 8

    private fun voice(wave: Int, attack: Int, decay: Int, sustain: Int, release: Int) =
        Maker(S.T_VOICE).set(S.I_WAVE, wave).set(S.I_ATTACK, attack).set(S.I_DECAY, decay).set(S.I_SUSTAIN, sustain).set(S.I_RELEASE, release)

    private val BUILT: Map<String, Maker> by lazy { linkedMapOf(
        "BASS" to voice(PULSE, 0, 9, 6, 4).width(0x60, 1, 0x40).filter(1, 0x88, 0x40, 10, 8),
        "SAW BASS" to voice(SAW, 0, 9, 7, 4).filter(1, 0x90, 0x38, 12, 11),
        "ACID BASS" to voice(SAW, 0, 9, 8, 3).filter(1, 0xA0, 0x28, 8, 15),
        "WOBBLE BASS" to voice(PULSE, 0, 9, 13, 5).width(0x50, 2, 0x50).filter(1, 0x38, 0x98, 12, 12, true),
        "SOFT BASS" to voice(TRI, 0, 10, 9, 5),
        "LEAD" to voice(PULSE, 0, 9, 10, 6).width(0x70, 2, 0x70).set(S.I_VIB, 0x52),
        "SAW LEAD" to voice(SAW, 0, 9, 9, 7).set(S.I_VIB, 0x52),
        "THIN LEAD" to voice(PULSE, 0, 9, 9, 6).width(0x1C, 1, 0x18).set(S.I_VIB, 0x52),
        "SYNC LEAD" to voice(SAW, 0, 9, 10, 6).set(S.I_SYNC, 1).set(S.I_VIB, 0x72),
        "FLUTE" to voice(TRI, 4, 8, 11, 7).set(S.I_VIB, 0x42),
        "BRASS" to voice(SAW, 3, 8, 11, 6).filter(1, 0x48, 0xA0, 8, 5),
        "STRINGS" to voice(PULSE, 9, 9, 12, 10).width(0x80, 1, 0xA0),
        "ORGAN" to voice(PULSE, 0, 4, 12, 4).width(0x80).chord(0, 12),
        "PLUCK" to voice(PULSE, 0, 7, 0, 7).width(0x40, 3, 0x40),
        "FILTER PLUCK" to voice(SAW, 0, 8, 0, 8).filter(1, 0xC0, 0x40, 9, 12),
        "BELL" to voice(TRI, 0, 10, 0, 10).set(S.I_RING, 1),
        "ROBOT" to voice(TRI, 0, 8, 10, 5).set(S.I_RING, 1).set(S.I_VIB, 0xF1),
        "GLASS" to voice(PULSE or TRI, 0, 10, 2, 10).width(0x80, 2, 0x60),
        "MAJOR ARP" to voice(PULSE, 0, 9, 7, 5).width(0x60, 3, 0x60).chord(0, 4, 7),
        "MINOR ARP" to voice(PULSE, 0, 9, 7, 5).width(0x60, 3, 0x60).chord(0, 3, 7),
        "KICK" to voice(NOISE, 0, 8, 0, 6).steps(40 to NOISE, 24 to PULSE, 14 to TRI, 7 to 0, 2 to 0, 0 to 0).drum(),
        "SNARE" to voice(NOISE, 0, 8, 0, 7).steps(38 to NOISE, 7 to PULSE, 3 to 0, 36 to NOISE, 34 to 0, 32 to 0).drum(),
        "TOM" to voice(NOISE, 0, 9, 0, 8).steps(36 to NOISE, 12 to TRI, 8 to 0, 5 to 0, 3 to 0, 1 to 0, 0 to 0).drum(),
        "CLOSED HAT" to voice(NOISE, 0, 3, 0, 3).steps(48 to 0).drum(),
        "OPEN HAT" to voice(NOISE, 0, 8, 0, 7).steps(48 to 0).drum(),
        "CRASH" to voice(NOISE, 0, 10, 0, 10).steps(40 to 0).drum(),
        "ZAP" to voice(PULSE, 0, 7, 0, 5).steps(48 to 0, 40 to 0, 32 to 0, 24 to 0, 16 to 0, 8 to 0, 0 to 0).drum(),
        "WIND" to voice(NOISE, 12, 11, 8, 11).filter(2, 0x40, 0xA0, 90, 13, true),
        "DRUM KIT" to Maker(S.T_KIT),
    ) }
    val NAMES: List<String> by lazy { BUILT.keys.toList() }
    private val SHORT = mapOf("SAW BASS" to "SAWBS", "ACID BASS" to "ACID", "WOBBLE BASS" to "WOBBL", "SOFT BASS" to "SOFT", "SAW LEAD" to "SAW", "THIN LEAD" to "THIN", "SYNC LEAD" to "SYNC",
        "STRINGS" to "STRNG", "FILTER PLUCK" to "FPLCK", "MAJOR ARP" to "MAJOR", "MINOR ARP" to "MINOR", "CLOSED HAT" to "HAT", "OPEN HAT" to "OPEN", "DRUM KIT" to "KIT")

    fun builtIn(name: String): ByteArray? {
        val m = BUILT[name] ?: return null
        val s = SidSong()
        s.putInstr(0, m.b)
        s.setInstrName(0, SHORT[name] ?: name)
        if (m.table.isNotEmpty()) {
            s[S.INSTR + S.I_TABLE] = 0
            m.table.forEachIndexed { r, v -> val a = S.TABLE + r * 6; s[a] = v[0]; s[a + 1] = v[1] and 255; for (k in 2..5) s[a + k] = v[k] }
        }
        return of(s, 0)
    }
}
