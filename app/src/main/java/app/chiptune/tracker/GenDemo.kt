package app.chiptune.tracker

import app.chiptune.tracker.GenSong.Companion as S

/** The Genesis demo song. It uses the app's own presets, so every sound in it can be opened and taken apart. */
object GenDemo {
    private const val NAMES = "C-C#D-D#E-F-F#G-G#A-A#B-"
    fun note(s: String) = NAMES.indexOf(s.take(2)) / 2 + (s[2] - '1') * 12 + 1

    private class Writer(val s: GenSong) {
        private val phrases = HashMap<String, Int>(); private val chains = HashMap<List<Int>, Int>()
        private var instruments = 0

        fun sound(preset: String, vararg set: Pair<Int, Int>): Int {
            val i = instruments++
            GenPreset.load(s, i, GenPreset.builtIn(preset)!!)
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
                if (n == "=") { s[a + 2] = GenCmd.id('K') }
                if (cmd != null) { s[a + 2] = GenCmd.id(cmd[0]); s[a + 3] = cmd.drop(1).toInt(16) }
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

    fun fill(s: GenSong) {
        s.clear()
        s.name = "NEON CAUSEWAY"
        s[S.TEMPO] = 126; s[S.LFO] = 4
        val w = Writer(s)
        val bass = w.sound("SLAP BASS"); val deep = w.sound("DEEP BASS")
        val keysL = w.sound("E-PIANO", S.I_PAN to 1, S.I_ENV to 0xC0); val keys = w.sound("E-PIANO", S.I_ENV to 0xB0); val keysR = w.sound("E-PIANO", S.I_PAN to 2, S.I_ENV to 0xC0)
        val brassL = w.sound("BRASS", S.I_PAN to 1, S.I_ENV to 0xA0); val brass = w.sound("BRASS", S.I_ENV to 0x90); val brassR = w.sound("BRASS", S.I_PAN to 2, S.I_ENV to 0xA0)
        val lead = w.sound("LEAD", S.I_ENV to 0xE0); val soft = w.sound("SOFT LEAD"); val bell = w.sound("BELL", S.I_ENV to 0xD0); val guitar = w.sound("GUITAR", S.I_ENV to 0xF0, S.I_PMS to 2)
        val kit = w.sound("DRUM KIT"); val pluck = w.sound("SQUARE PLUCK", S.I_ENV to 0xB1); val echo = w.sound("SQUARE ECHO"); val square = w.sound("SQUARE LEAD", S.I_ENV to 0xB4)
        val hat = w.sound("CLOSED HAT"); val open = w.sound("OPEN HAT"); val crash = w.sound("CRASH")

        // ---- drums: samples on FM6, hats on the noise channel
        fun drums(p: String) = w.phrase(kit, p.map { c -> if (c == '.') "." else S.noteName(33 + KIT.indexOf(c)) }.joinToString(" "))
        fun hats(p: String): Int {
            // One phrase holds three instruments, so the crash and the open hats go in afterwards.
            val key = p.map { when (it) { 'x' -> "A-5"; '-' -> "A-5/E41"; 'o' -> "A-5/U00"; '*' -> "A-4/U00"; else -> "." } }.joinToString(" ")
            val n = w.phrase(hat, key)
            p.forEachIndexed { i, c -> val a = S.PHRASE + (n * 16 + i) * 4; if (c == 'o' || c == '*') { s[a + 1] = if (c == 'o') open else crash; s[a + 2] = 0 } }
            return n
        }
        val beat = drums("k..k..k.s..k..k."); val beat2 = drums("k..k..k.s..k..sk"); val fill = drums("k..k..k.s.sslmhh")
        // The backbeat: a snare on the second and fourth beat
        val drive = drums("k...s..k.kk.s..."); val drive2 = drums("k...s..k.kk.s.ks"); val roll = drums("k...s..kssshhmll"); val clap = drums("....c.......c...")
        val hatA = hats("x-x-x-xox-x-x-xo"); val hatB = hats("x-xox-xox-xox-xo"); val hatC = hats("*.x-x-xox-x-x-xo")

        // ---- bass
        fun slap(r: String, o: String, f: String) = w.phrase(bass, "$r . . $r . . $o . . $r . $r $o . $f .")
        val b1 = slap("E-2", "E-3", "G-2"); val b2 = slap("A-2", "A-3", "G-2"); val b3 = slap("D-2", "D-3", "E-2"); val b4 = slap("C-2", "C-3", "D-2")
        fun walk(r: String, o: String) = w.phrase(bass, "$r . $r . $o . $r . $r . $r . $o . $r $o")
        val w1 = walk("C-2", "C-3"); val w2 = walk("D-2", "D-3"); val w3 = walk("B-1", "B-2"); val w4 = walk("E-2", "E-3")
        fun long(r: String) = w.phrase(deep, "$r . . . . . . . . . . . $r . . .")
        val d1 = long("C-2"); val d2 = long("D-2"); val d3 = long("B-1"); val d4 = long("E-2")

        // ---- chords, three voices from left to right
        fun stab(i: Int, n: String) = w.phrase(i, "$n . . = . . $n . . . = . . . $n =")
        fun held(i: Int, n: String) = w.phrase(i, "$n . . . . . . . . . . . . . = .")
        fun hits(i: Int, n: String) = w.phrase(i, "$n . . . . . = . $n . = $n . . . =")
        val changes = listOf(listOf("G-4", "B-4", "D-5"), listOf("G-4", "C#5", "F#5"), listOf("F#4", "A-4", "C#5"), listOf("E-4", "G-4", "B-4"))
        val chorus = listOf(listOf("E-4", "G-4", "B-4"), listOf("F#4", "A-4", "D-5"), listOf("F#4", "A-4", "D-5"), listOf("G-4", "B-4", "F#5"))

        // ---- melodies
        val tune = listOf(
            "B-5 . . D-6 . . E-6 . . . D-6 . B-5 . A-5 .", "C#6/L03 . . . ./J05 . B-5 . A-5 . . . E-5 . G-5 .",
            "F#5 . . A-5 . . D-6 . . . C#6 . A-5 . F#5 .", "G-5 . . . ./J05 . A-5 . B-5/L04 . . . ./J05 . = .")
        val tune2 = tune.take(2) + listOf("F#6/L03 . . E-6 . . D-6 . C#6 . . D-6 . . A-5 .", "B-5 . . . ./J05 . . . . . = . D-6 . E-6 .")
        val hook = listOf(
            "G-6/L02 . . . F#6 . E-6 . . . B-5 . . . E-6 .", "F#6/L02 . . . E-6 . D-6 . . . A-5 . . . D-6 .",
            "D-6 . . C#6 . . B-5 . . . F#5 . A-5 . B-5 .", "E-6/L04 . . . ./J06 . . . . . . . = . . .")
        val under = listOf(
            "B-5 . . . A-5 . G-5 . . . E-5 . . . G-5 .", "A-5 . . . G-5 . F#5 . . . D-5 . . . F#5 .",
            "F#5 . . E-5 . . D-5 . . . B-4 . D-5 . F#5 .", "G-5 . . . . . . . . . . . = . . .")
        /** The same tune three rows later, for an echo on a square. */
        fun echoed(bars: List<String>): List<String> {
            val all = bars.flatMap { it.split(' ') }.map { it.substringBefore('/').ifEmpty { "." } }
            return (List(3) { "." } + all).take(all.size).chunked(16).map { it.joinToString(" ") }
        }
        fun play(row: Int, ch: Int, ins: Int, bars: List<String>) = w.put(row, ch, *bars.map { w.phrase(ins, it) }.toIntArray())
        fun run(c: List<String>): String { val (x, y, z) = c.map { n -> n.take(2) + (n[2] + 1) }; return "$x . $y $z . $x $z . $y . $z $x . $y $z ." }

        for (row in 0..7) {
            val high = row == 3 || row == 4 || row == 7; val quiet = row == 5
            val c = if (high || quiet) chorus else changes
            when { quiet -> w.put(row, 0, d1, d2, d3, d4); high -> w.put(row, 0, w1, w2, w3, w4); else -> w.put(row, 0, b1, b2, b3, b4) }
            val voices = if (high) listOf(brassL, brass, brassR) else listOf(keysL, keys, keysR)
            // In the intro the chords are not there yet, but every channel has a chain so that they stay together.
            for (v in 0..2) w.put(row, 1 + v, *c.map { if (row == 0) w.phrase(voices[v], late(v, it[v])) else if (quiet) held(voices[v], it[v]) else if (high) hits(voices[v], it[v]) else stab(voices[v], it[v]) }.toIntArray())
            when (row) {
                0 -> play(row, 4, bell, listOf("E-6 . . . . . . . . . . . . . . .", ". . . . . . . . . . . . . . . .", "D-6 . . . . . . . . . . . . . . .", ". . . . . . . . B-5 . . . D-6 . . ."))
                1 -> play(row, 4, lead, tune); 2 -> play(row, 4, lead, tune2)
                3, 4 -> play(row, 4, if (row == 3) lead else guitar, hook)
                5 -> play(row, 4, soft, listOf("E-6/L02 . . . . . ./J06 . . . . . D-6 . B-5 .", "A-5/L03 . . . . . ./J06 . . . . . = . . .", "B-5/L02 . . . . . D-6 . . . C#6 . B-5 . . .", "G-5/L04 . . . . . ./J06 . . . . . . . = ."))
                6 -> play(row, 4, guitar, tune2); 7 -> play(row, 4, guitar, hook)
            }
            when { quiet -> w.put(row, 5, clap, clap, clap, fill); high -> w.put(row, 5, drive, drive2, drive, roll); row == 0 -> w.put(row, 5, drums("k..............."), beat, beat, fill); else -> w.put(row, 5, beat, beat2, beat, if (row == 2) roll else fill) }
            when (row) { 0 -> play(row, 6, echo, List(4) { ". . . . . . . . . . . . . . . ." }); 1 -> play(row, 6, echo, echoed(tune)); 2, 6 -> play(row, 6, echo, echoed(tune2)); 5 -> play(row, 6, echo, echoed(hook).map { it.replace("-6", "-5").replace("#6", "#5") }); else -> play(row, 6, echo, echoed(hook)) }
            play(row, 7, pluck, c.map { run(it) })
            if (high) play(row, 8, square, under) else play(row, 8, pluck, c.map { x -> run(x.map { n -> n.take(2) + (n[2] + 1) }).split(' ').let { l -> listOf(".") + l.take(15) }.joinToString(" ") })
            when { row == 0 -> w.put(row, 9, hats("*..............."), hats("x...x...x...x..."), hatA, hatA); quiet -> w.put(row, 9, hats("*...x...x...x..."), hats("x...x...x...x..."), hatA, hatA); high -> w.put(row, 9, hatC, hatB, hatB, hatB); else -> w.put(row, 9, hatC, hatA, hatA, hatA) }
        }
    }

    /** Letters for the samples of the drum kit: kick, snare, clap and three toms */
    private const val KIT = "k.s....clmh"
    /** The intro's chords: one note in the second half, each voice a little later. */
    private fun late(voice: Int, n: String) = List(16) { if (it == 8 + voice * 2) n else "." }.joinToString(" ")
}
