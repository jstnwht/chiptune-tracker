package app.chiptune.tracker

import app.chiptune.tracker.SidSong.Companion as S

/** The Commodore 64 demo song. It uses the app's own presets, so every sound in it can be opened and taken apart. */
object SidDemo {
    private const val NAMES = "C-C#D-D#E-F-F#G-G#A-A#B-"
    fun note(s: String) = NAMES.indexOf(s.take(2)) / 2 + (s[2] - '1') * 12 + 1

    private class Writer(val s: SidSong) {
        private val phrases = HashMap<String, Int>(); private val chains = HashMap<List<Int>, Int>()
        private var instruments = 0

        fun sound(preset: String, vararg set: Pair<Int, Int>): Int {
            val i = instruments++
            SidPreset.load(s, i, SidPreset.builtIn(preset)!!)
            for ((at, v) in set) s[S.INSTR + i * S.ISIZE + at] = v
            return i
        }

        /** Sixteen rows: a note, "." for nothing or "=" for a stop, and maybe a command after a slash. */
        fun phrase(ins: Int, rows: String) = phrases.getOrPut("$ins $rows") {
            val p = phrases.size
            val r = rows.split(' ').filter { it.isNotEmpty() }
            check(r.size == 16) { "${r.size} rows in $rows" }
            r.forEachIndexed { i, x ->
                val a = S.PHRASE + (p * 16 + i) * 4
                val (n, cmd) = x.split('/').let { it[0] to it.getOrNull(1) }
                if (n != "." && n != "=") { s[a] = note(n); s[a + 1] = ins }
                if (n == "=") { s[a + 2] = SidCmd.id('K') }
                if (cmd != null) { s[a + 2] = SidCmd.id(cmd[0]); s[a + 3] = cmd.drop(1).toInt(16) }
            }
            p
        }

        fun chain(vararg p: Int) = chains.getOrPut(p.toList()) {
            val c = chains.size
            p.forEachIndexed { i, x -> s[S.CHAIN + (c * 16 + i) * 2] = x }
            c
        }
        fun put(row: Int, ch: Int, vararg p: Int) { s[S.SONG + row * S.CHANNELS + ch] = chain(*p) }
    }

    fun fill(s: SidSong) {
        s.clear()
        s.name = "TAPE LOADER"
        s[S.TEMPO] = 124
        val w = Writer(s)
        val bass = w.sound("BASS"); val acid = w.sound("ACID BASS"); val wobble = w.sound("WOBBLE BASS")
        val minor = w.sound("MINOR ARP", S.I_SUSTAIN to 5); val major = w.sound("MAJOR ARP", S.I_SUSTAIN to 5); val hat = w.sound("CLOSED HAT")
        val lead = w.sound("LEAD"); val saw = w.sound("SAW LEAD"); val sync = w.sound("SYNC LEAD"); val flute = w.sound("FLUTE"); val bell = w.sound("BELL")
        val strings = w.sound("STRINGS", S.I_SUSTAIN to 9); val kit = w.sound("DRUM KIT", S.I_VOLUME to 11)

        fun drums(p: String) = w.phrase(kit, p.map { c -> if (c == '.') "." else S.noteName(33 + KIT.indexOf(c)) }.joinToString(" "))
        val beat = drums("k...s.k.k...s..."); val beat2 = drums("k...s.k.k...s.ks"); val fill = drums("k...s.k.k.s.lmhh"); val soft = drums("k.......k......."); val rest = drums("................")

        fun octaves(i: Int, r: String, o: String) = w.phrase(i, "$r . $o . $r . $o $r . $r $o . $r . $o .")
        fun drive(r: String, o: String, last: String) = w.phrase(bass, "$r . $r $r $o . $r . $r $r . $r $o . $last .")
        fun held(r: String) = w.phrase(wobble, "$r . . . . . . . . . . . $r . . .")
        val verse = listOf("A-2" to "A-3", "F-2" to "F-3", "C-3" to "C-4", "G-2" to "G-3")
        val chorus = listOf("F-2" to "F-3", "G-2" to "G-3", "A-2" to "A-3", "E-2" to "E-3")

        /** A chord as quick turns on one voice, with hats in the gaps. */
        fun arp(i: Int, n: String, hats: Boolean = true): Int {
            val p = w.phrase(i, "$n . ${if (hats) "C-5" else "."} . $n . ${if (hats) "C-5" else "."} $n . $n ${if (hats) "C-5" else "."} . $n . ${if (hats) "C-5" else "."} .")
            if (hats) for (r in intArrayOf(2, 6, 10, 14)) s[S.phrase(p, r) + 1] = hat
            return p
        }
        fun chords(hats: Boolean) = intArrayOf(arp(minor, "A-4", hats), arp(major, "F-4", hats), arp(major, "C-5", hats), arp(major, "G-4", hats))
        fun lifted() = intArrayOf(arp(major, "F-4"), arp(major, "G-4"), arp(minor, "A-4"), arp(major, "E-4"))

        val tune = listOf("E-5 . . . C-5 . D-5 . E-5 . . G-5 . . E-5 .", "A-5/L02 . . . G-5 . F-5 . E-5 . . . C-5 . . .",
            "G-5 . . . E-5 . F-5 . G-5 . . C-6 . . B-5 .", "D-6/L03 . . . B-5 . A-5 . G-5 . . . D-5 . E-5 .")
        val hook = listOf("C-6 . . A-5 . . F-5 . . . C-6 . . . B-5 .", "B-5 . . G-5 . . D-5 . . . B-5 . . . A-5 .",
            "A-5 . . E-5 . . C-5 . E-5 . A-5 . B-5 . C-6 .", "B-5/L02 . . . G#5 . . . E-5 . G#5 . B-5 . D-6 .")
        val ending = hook.take(3) + "E-6/L03 . . . D-6 . B-5 . G#5 . . . E-5 . . ."
        fun play(row: Int, i: Int, bars: List<String>) = w.put(row, 2, *bars.map { w.phrase(i, it) }.toIntArray())

        for (row in 0..7) {
            val high = row == 3 || row == 4 || row == 7; val quiet = row == 5
            val roots = if (high) chorus else verse
            w.put(row, 0, *roots.mapIndexed { i, (r, o) -> if (quiet) held(r) else if (high) drive(r, o, if (i == 3) "G#2" else o) else octaves(if (row == 6) acid else bass, r, o) }.toIntArray())
            w.put(row, 1, *if (high) lifted() else chords(!quiet && row > 0))
            when (row) {
                0 -> play(row, strings, listOf("E-5 . . . . . . . . . . . . . . .", "C-5 . . . . . . . . . . . . . . .", "G-5 . . . . . . . . . . . . . . .", "D-5 . . . . . . . . . . . B-5 . . ."))
                1 -> play(row, flute, tune); 2 -> play(row, lead, tune); 3 -> play(row, saw, hook); 4 -> play(row, saw, ending)
                5 -> play(row, bell, listOf("E-6 . . C-6 . . A-5 . . . E-6 . . . . .", "C-6 . . A-5 . . F-5 . . . C-6 . . . . .", "G-6 . . E-6 . . C-6 . . . G-6 . . . . .", "D-6 . . B-5 . . G-5 . . . B-5 . D-6 . G-6 ."))
                6 -> play(row, sync, tune); 7 -> play(row, saw, ending)
            }
            when (row) { 0 -> w.put(row, 3, rest, rest, soft, fill); 5 -> w.put(row, 3, soft, soft, soft, fill); else -> w.put(row, 3, beat, beat2, beat, if (row % 2 == 0) fill else beat2) }
        }
    }

    /** Letters for the samples of the drum kit: kick, snare, clap and three toms */
    private const val KIT = "k.s....clmh"
}
