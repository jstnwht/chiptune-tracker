package app.chiptune.tracker

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream

/**
 * Presets hold values that are all on the screens. One kind is a synth: its settings and its 16 waves. The other is an
 * instrument with its synth, its table, and the tables and grooves that its table starts.
 */
object Preset {
    class NoRoom(what: String) : Exception("NO FREE $what")

    private val MAGIC = "CHIPINS1".toByteArray()
    private val SYNTH_MAGIC = "CHIPSYN1".toByteArray()
    private const val TABLE = 96
    private const val GROOVE = 16
    private const val SYNTH = 16 + 512
    private val A = Cmd.id('A')
    private val G = Cmd.id('G')

    /** The presets that come with the app. */
    fun builtIns(kind: String) = LIST.filter { it.startsWith("$kind ") }.map { it.substringAfter(' ') }
    fun builtIn(kind: String, name: String) = if ("$kind $name" in LIST) resource("$kind/$name") else null
    private val LIST: List<String> by lazy { resource("list")?.decodeToString()?.lines()?.filter { it.isNotBlank() } ?: emptyList() }
    private fun resource(name: String) = Preset::class.java.getResourceAsStream("/presets/$name")?.use { it.readBytes() }

    fun ofSynth(s: Song, bank: Int): ByteArray {
        val o = ByteArrayOutputStream(); o.write(SYNTH_MAGIC)
        DeflaterOutputStream(o).use { it.write(synthOf(s, bank)) }
        return o.toByteArray()
    }

    /** Fills a synth. Says false, changing nothing, when the preset is damaged. */
    fun loadSynth(s: Song, bank: Int, b: ByteArray): Boolean {
        val x = unzip(b, SYNTH_MAGIC) { it(SYNTH) } ?: return false
        putSynth(s, bank, x)
        return true
    }

    private fun putSynth(s: Song, bank: Int, x: ByteArray) {
        System.arraycopy(x, 0, s.d, Song.SYNTH + bank * 16, 16)
        for (i in 0 until 512) s[Song.WAVE + bank * 512 + i] = x[16 + i].toInt() and 15
    }

    /** Reads a packed file through a function that takes the next n bytes. Null when it is damaged. */
    private fun <T> unzip(b: ByteArray, magic: ByteArray, f: ((Int) -> ByteArray) -> T): T? {
        if (b.size < magic.size || !b.copyOf(magic.size).contentEquals(magic)) return null
        return try {
            InflaterInputStream(ByteArrayInputStream(b, magic.size, b.size - magic.size)).use { z ->
                f { n -> ByteArray(n).also { var i = 0; while (i < n) { val r = z.read(it, i, n - i); if (r < 0) throw java.io.EOFException(); i += r } } }
            }
        } catch (e: java.io.IOException) { null } catch (e: IllegalArgumentException) { null }
    }

    fun ofInstr(s: Song, instr: Int): ByteArray {
        val ins = s.d.copyOfRange(Song.INSTR + instr * 16, Song.INSTR + instr * 16 + 16)
        val wave = s.instrType(instr) == Song.T_WAVE
        val bank = s[Song.INSTR + instr * 16 + Song.I_SHAPE] and 15
        // Inside a preset, tables and grooves are numbered from 0 in the order they are found.
        val tables = ArrayList<Int>(); val grooves = ArrayList<Int>()
        fun number(list: ArrayList<Int>, v: Int): Byte { if (v !in list) list += v; return list.indexOf(v).toByte() }
        if (wave) ins[Song.I_SHAPE] = 0
        s[Song.INSTR + instr * 16 + Song.I_TABLE].let { ins[Song.I_TABLE] = if (it < 32) number(tables, it) else -1 }
        val packed = ArrayList<ByteArray>()
        while (packed.size < tables.size) {
            val a = Song.TABLE + tables[packed.size] * TABLE
            packed += s.d.copyOfRange(a, a + TABLE).also { t -> links(t) { cmd, v -> number(if (cmd == A) tables else grooves, v) } }
        }
        val o = ByteArrayOutputStream(); o.write(MAGIC)
        DeflaterOutputStream(o).use { z ->
            z.write(ins); z.write(s.d, Song.INSTR_NAME + instr * 8, 8)
            z.write(if (wave) 1 else 0)
            if (wave) { z.write(s.d, Song.SYNTH + bank * 16, 16); z.write(s.d, Song.WAVE + bank * 512, 512) }
            z.write(packed.size); packed.forEach { z.write(it) }
            z.write(grooves.size); grooves.forEach { z.write(s.d, Song.GROOVE + it * GROOVE, GROOVE) }
        }
        return o.toByteArray()
    }

    /** Renumbers the tables (A) and grooves (G) that a table starts. */
    private fun links(t: ByteArray, f: (Int, Int) -> Byte) {
        for (r in 0 until 16) for (c in intArrayOf(2, 4)) {
            val cmd = t[r * 6 + c].toInt(); val v = t[r * 6 + c + 1].toInt() and 0xFF
            if (cmd == A && v < 32) t[r * 6 + c + 1] = f(A, v)
            if (cmd == G) t[r * 6 + c + 1] = f(G, v and 31)
        }
    }

    /** The type of the instrument in a preset, or null when it is damaged. */
    fun typeOf(b: ByteArray): Int? = read(b)?.let { it.ins[Song.I_TYPE].toInt() }

    private class Parts(val ins: ByteArray, val name: ByteArray, val synth: ByteArray?, val tables: List<ByteArray>, val grooves: List<ByteArray>)

    private fun read(b: ByteArray): Parts? = unzip(b, MAGIC) { take ->
        fun count(max: Int): Int { val n = take(1)[0].toInt(); require(n in 0..max); return n }
        val ins = take(16); val name = take(8)
        val synth = if (count(1) == 1) take(SYNTH) else null
        val tables = List(count(32)) { take(TABLE) }; val grooves = List(count(32)) { take(GROOVE) }
        // Nothing in the file may point outside it.
        ins[Song.I_TYPE] = (ins[Song.I_TYPE].toInt() and 3).toByte()
        require((ins[Song.I_TYPE].toInt() == Song.T_WAVE) == (synth != null))
        require(ins[Song.I_TABLE] in -1 until tables.size)
        for (t in tables) {
            for (r in 0 until 16) for (c in intArrayOf(2, 4)) require(t[r * 6 + c] in 0 until Cmd.LETTERS.length)
            links(t) { cmd, v -> require(v < (if (cmd == A) tables else grooves).size); v.toByte() }
        }
        Parts(ins, name, synth, tables, grooves)
    }

    /**
     * Fills instrument [i]. Its synth, tables and grooves go to places that the song doesn't use, or are shared where
     * the same ones are there already. Says false for a damaged preset, and throws [NoRoom] when the song is full; the
     * caller then puts the song back.
     */
    fun loadInstr(s: Song, i: Int, b: ByteArray): Boolean {
        val p = read(b) ?: return false
        if (p.synth != null) {
            val own = s[Song.INSTR + i * 16 + Song.I_SHAPE] and 15
            val bank = (0..15).firstOrNull { p.synth.contentEquals(synthOf(s, it)) } ?: freeSynth(s)
                ?: own.takeIf { s.instrType(i) == Song.T_WAVE && users(s, own) == listOf(i) } ?: throw NoRoom("SYNTH")
            putSynth(s, bank, p.synth)
            p.ins[Song.I_SHAPE] = bank.toByte()
        }
        val grooves = p.grooves.map { g ->
            val at = (0..31).firstOrNull { grooveOf(s, it).contentEquals(g) } ?: s.freeGroove()
            if (at < 0) throw NoRoom("GROOVE")
            System.arraycopy(g, 0, s.d, Song.GROOVE + at * GROOVE, GROOVE); at
        }
        // Tables can start each other, so all of them get their places before any is written.
        val spots = ArrayList<Int>()
        repeat(p.tables.size) { spots += s.freeTable(spots).also { if (it < 0) throw NoRoom("TABLE") } }
        p.tables.forEachIndexed { k, t ->
            links(t) { cmd, v -> (if (cmd == A) spots[v] else grooves[v]).toByte() }
            System.arraycopy(t, 0, s.d, Song.TABLE + spots[k] * TABLE, TABLE)
        }
        p.ins[Song.I_TABLE].toInt().let { if (it >= 0) p.ins[Song.I_TABLE] = spots[it].toByte() }
        System.arraycopy(p.ins, 0, s.d, Song.INSTR + i * 16, 16)
        s.setInstrName(i, String(p.name.takeWhile { it > 0 }.toByteArray(), Charsets.US_ASCII))
        return true
    }

    private fun grooveOf(s: Song, g: Int) = s.d.copyOfRange(Song.GROOVE + g * GROOVE, Song.GROOVE + g * GROOVE + GROOVE)

    private fun synthOf(s: Song, bank: Int) =
        s.d.copyOfRange(Song.SYNTH + bank * 16, Song.SYNTH + bank * 16 + 16) + s.d.copyOfRange(Song.WAVE + bank * 512, Song.WAVE + bank * 512 + 512)

    private fun users(s: Song, bank: Int) = (0..63).filter { s.instrType(it) == Song.T_WAVE && s[Song.INSTR + it * 16 + Song.I_SHAPE] and 15 == bank }

    /** A synth that no instrument uses and nobody has changed. */
    private fun freeSynth(s: Song): Int? {
        val blank = Song()
        return (0..15).firstOrNull { synthOf(s, it).contentEquals(synthOf(blank, it)) && users(s, it).isEmpty() }
    }
}
