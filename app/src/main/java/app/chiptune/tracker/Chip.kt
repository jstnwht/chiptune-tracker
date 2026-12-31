package app.chiptune.tracker

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream

/**
 * The `.chip` file, which all systems share: eight letters, one byte for the system, then the song's bytes, deflated.
 * Files from before there was a second system have other letters and no such byte. They are Game Boy songs.
 */
object Chip {
    const val GAME_BOY = 1
    const val NES = 2
    const val GENESIS = 3
    private val MAGIC = "CHIPTRK2".toByteArray()
    private val OLD = "CHIPTRK1".toByteArray()

    fun write(system: Int, song: ByteArray): ByteArray {
        val o = ByteArrayOutputStream()
        o.write(MAGIC); o.write(system)
        DeflaterOutputStream(o).use { it.write(song) }
        return o.toByteArray()
    }

    private fun starts(b: ByteArray, m: ByteArray) = b.size > m.size && m.indices.all { b[it] == m[it] }

    /** The system that a file is for, or 0 when it isn't a song file. */
    fun systemOf(b: ByteArray) = if (starts(b, MAGIC)) b[MAGIC.size].toInt() else if (starts(b, OLD)) GAME_BOY else 0

    /** The song's bytes, or nothing unless the file is a whole song of [size] bytes for that system. */
    fun read(b: ByteArray, system: Int, size: Int): ByteArray? {
        if (systemOf(b) != system) return null
        val from = if (starts(b, OLD)) OLD.size else MAGIC.size + 1
        val buf = ByteArray(size)
        try {
            InflaterInputStream(ByteArrayInputStream(b, from, b.size - from)).use {
                var n = 0
                while (n < size) { val r = it.read(buf, n, size - n); if (r < 0) return null; n += r }
            }
        } catch (e: java.io.IOException) { return null }
        return buf
    }

    /** The same song in today's format, or nothing when the file needs no change or is damaged. */
    fun upgrade(b: ByteArray): ByteArray? = if (!starts(b, OLD)) null else read(b, GAME_BOY, Song.SIZE)?.let { write(GAME_BOY, it) }
}
