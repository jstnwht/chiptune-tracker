package app.chiptune.tracker

import java.io.DataInputStream
import java.io.DataOutputStream

/**
 * What all songs are made of: a long row of numbered cells, each holding a value from 0 to 65535. Every editable value on every
 * screen is one cell with a fixed address, which keeps undo, copy and paste, and saving simple, and lets the audio thread read
 * while the screen edits.
 *
 * There are far more cells than a song ever needs, so nothing runs out. Only the blocks that hold something take up memory, and
 * copies of a song share the blocks that are the same.
 */
abstract class Cells(val size: Int) {
    /** What a cell holds that nobody has written to. */
    protected abstract fun blank(a: Int): Int
    /** What a value from a file becomes, so that nothing can point outside the song. */
    protected abstract fun clean(a: Int, v: Int): Int

    private class Block(val owner: Any, val v: ShortArray)
    private class Shelf(val owner: Any, val b: Array<Block?>)
    /** A song as it was at one moment. */
    class Moment internal constructor(internal val shelves: Array<*>)

    private val count = (size + SHELF - 1) / SHELF
    @Volatile private var shelves = arrayOfNulls<Shelf>(count)
    // Blocks of another owner may be shared, and are copied before anything is written to them.
    private var owner = Any()

    operator fun get(a: Int): Int {
        val b = (shelves[a ushr 16] ?: return blank(a)).b[(a ushr 8) and 255] ?: return blank(a)
        return b.v[a and 255].toInt() and 0xFFFF
    }

    operator fun set(a: Int, v: Int) {
        if (get(a) == v) return
        var s = shelves[a ushr 16]
        if (s == null || s.owner !== owner) { s = Shelf(owner, s?.b?.clone() ?: arrayOfNulls(256)); shelves[a ushr 16] = s }
        val i = (a ushr 8) and 255
        var b = s.b[i]
        if (b == null || b.owner !== owner) {
            val from = a and 255.inv()
            b = Block(owner, b?.v?.clone() ?: ShortArray(256) { (if (from + it < size) blank(from + it) else 0).toShort() })
            b.v[a and 255] = v.toShort()
            s.b[i] = b
        } else b.v[a and 255] = v.toShort()
    }

    /** A value that can be below zero, kept in the lower eight bits. */
    fun signed(a: Int) = this[a].toByte().toInt()

    fun moment(): Moment { val m = Moment(shelves.clone()); owner = Any(); return m }

    @Suppress("UNCHECKED_CAST")
    fun back(m: Moment) { owner = Any(); shelves = (m.shelves as Array<Shelf?>).clone() }

    protected fun wipe() { owner = Any(); shelves = arrayOfNulls(count) }

    /** Whether nothing has changed since that moment. */
    @Suppress("UNCHECKED_CAST")
    fun same(m: Moment): Boolean {
        val old = m.shelves as Array<Shelf?>
        for (i in 0 until count) {
            val x = shelves[i]; val y = old[i]
            if (x === y) continue
            for (k in 0..255) {
                val p = x?.b?.get(k); val q = y?.b?.get(k)
                if (p === q) continue
                val at = (i shl 16) + (k shl 8)
                for (n in 0..255) if (at + n < size && (p?.v?.get(n) ?: blank(at + n).toShort()) != (q?.v?.get(n) ?: blank(at + n).toShort())) return false
            }
        }
        return true
    }

    /** Calls [f] for the first address of every block in a range that was ever written to. */
    private inline fun blocks(from: Int, to: Int, f: (Int, ShortArray) -> Unit) {
        for (i in (from ushr 16)..((to - 1) ushr 16)) {
            val s = shelves[i] ?: continue
            for (k in 0..255) { val b = s.b[k] ?: continue; val at = (i shl 16) + (k shl 8); if (at + 256 > from && at < to) f(at, b.v) }
        }
    }

    /** Calls [f] for the cells of a range that may hold something, in order. */
    fun each(from: Int, to: Int, f: (Int, Int) -> Unit) =
        blocks(from, to) { at, v -> for (n in 0..255) if (at + n in from until to) f(at + n, v[n].toInt() and 0xFFFF) }

    fun copy(from: Int, to: Int, n: Int) { if (to > from) for (i in n - 1 downTo 0) this[to + i] = this[from + i] else for (i in 0 until n) this[to + i] = this[from + i] }
    fun bytes(a: Int, n: Int) = ByteArray(n) { this[a + it].toByte() }
    fun put(a: Int, b: ByteArray) { for (i in b.indices) this[a + i] = b[i].toInt() and 0xFF }

    fun readText(a: Int, n: Int): String {
        val sb = StringBuilder()
        for (i in 0 until n) { val c = this[a + i]; if (c == 0) break; sb.append(c.toChar()) }
        return sb.toString()
    }

    fun writeText(a: Int, n: Int, v: String) {
        val s = v.uppercase().filter { it in ' '..'_' }
        for (i in 0 until n) this[a + i] = if (i < s.length) s[i].code else 0
    }

    // ---- files: the number of each block that holds something, then its cells ------------------

    fun pack(out: java.io.OutputStream) {
        val o = DataOutputStream(out)
        blocks(0, size) { at, v ->
            if ((0..255).any { at + it < size && v[it] != blank(at + it).toShort() }) { o.writeInt(at ushr 8); for (x in v) o.writeShort(x.toInt()) }
        }
        o.writeInt(-1); o.flush()
    }

    /** Reads a packed song. Throws an IOException when it is damaged, and then the song is only half there. */
    fun unpack(from: java.io.InputStream) {
        wipe()
        val i = DataInputStream(from); var last = -1; var n = 0
        val v = ShortArray(256)
        while (true) {
            val k = i.readInt()
            if (k == -1) return
            if (k <= last || k > (size - 1) ushr 8 || ++n > MOST_BLOCKS) throw java.io.IOException("not a song")
            last = k
            for (c in 0..255) v[c] = i.readShort()
            for (c in 0..255) { val a = (k shl 8) + c; if (a < size) this[a] = clean(a, v[c].toInt() and 0xFFFF) }
        }
    }

    companion object {
        private const val SHELF = 65536
        private const val MOST_BLOCKS = 60000
        /** An empty spot for a chain, phrase, instrument or table number. */
        const val NONE = 0xFFFF
        /** How many of each thing there can be. No song comes near it. */
        const val MANY = 10000
    }
}
