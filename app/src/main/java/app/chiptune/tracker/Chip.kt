package app.chiptune.tracker

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream

/**
 * The `.chip` file, which all systems share: eight letters, one byte for the system, then the song's cells, deflated. There are
 * two older kinds, which still open. In both, a song was a fixed number of bytes; the first had no byte for the system, as all
 * songs were for the Game Boy.
 */
object Chip {
    const val GAME_BOY = 1
    /** An NES song in frames and patterns, as it was before the NES had chains and phrases too. */
    const val NES_FRAMES = 2
    const val GENESIS = 3
    const val C64 = 4
    const val NES = 5
    private val MAGIC = "CHIPTRK3".toByteArray()
    private val BYTES = "CHIPTRK2".toByteArray()
    private val OLD = "CHIPTRK1".toByteArray()

    fun write(system: Int, song: Cells): ByteArray {
        val o = ByteArrayOutputStream()
        o.write(MAGIC); o.write(system)
        DeflaterOutputStream(o).use { song.pack(it) }
        return o.toByteArray()
    }

    private fun starts(b: ByteArray, m: ByteArray) = b.size > m.size && m.indices.all { b[it] == m[it] }

    /** The system that a file is for, or 0 when it isn't a song file. */
    fun systemOf(b: ByteArray) = kindOf(b).let { if (it == NES_FRAMES) NES else it }

    private fun kindOf(b: ByteArray) = if (starts(b, MAGIC) || starts(b, BYTES)) b[MAGIC.size].toInt() else if (starts(b, OLD)) GAME_BOY else 0

    private fun open(b: ByteArray, from: Int) = InflaterInputStream(ByteArrayInputStream(b, from, b.size - from))

    /** Fills a song from a file. Says false, with the song in any state, unless the file is a whole song for that system. */
    fun read(b: ByteArray, system: Int, into: Cells): Boolean {
        if (kindOf(b) != system || !starts(b, MAGIC)) return false
        return try { open(b, MAGIC.size + 1).use { into.unpack(it) }; true } catch (e: java.io.IOException) { false }
    }

    /** The bytes of a song from an older file, or nothing unless there are at least [size] of them. */
    fun readOld(b: ByteArray, system: Int, size: Int): ByteArray? {
        if (kindOf(b) != system || starts(b, MAGIC)) return null
        val buf = ByteArray(size)
        try {
            open(b, if (starts(b, OLD)) OLD.size else BYTES.size + 1).use {
                var n = 0
                while (n < size) { val r = it.read(buf, n, size - n); if (r < 0) return null; n += r }
            }
        } catch (e: java.io.IOException) { return null }
        return buf
    }
}
