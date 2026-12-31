package app.chiptune.tracker

/** The song that is there on first launch, as something to press play on and take apart. */
object Demo {
    private const val NAMES = "C-C#D-D#E-F-F#G-G#A-A#B-"

    /** "A-5" to a note number; octaves start at 3. */
    fun note(s: String) = NAMES.indexOf(s.take(2)) / 2 + (s[2] - '3') * 12 + 1

    /** Noise drums in instruments 10 to 16 and tables 1C to 1E, for [hit]. */
    fun drums(s: Song) {
        fun ins(i: Int, name: String, env: Int, short: Int = 0, table: Int = Song.NONE) {
            s.resetInstr(i, Song.T_NOISE); s.setInstrName(i, name)
            s[Song.INSTR + i * 16 + Song.I_ENV] = env; s[Song.INSTR + i * 16 + Song.I_SHAPE] = short
            s[Song.INSTR + i * 16 + Song.I_TABLE] = table
        }
        /** Moves the pitch a step each tick, then holds the last one. */
        fun drop(t: Int, vararg semis: Int) = semis.forEachIndexed { r, x ->
            val a = Song.TABLE + (t * 16 + r) * 6
            s[a + 1] = x and 255
            if (r == semis.size - 1) { s[a + 2] = Cmd.id('H'); s[a + 3] = r }
        }
        ins(16, "KICK", 0xF1, table = 28); drop(28, 36, 22, 12, 6, 0, 0)
        ins(17, "SNARE", 0xD1, table = 29); drop(29, -18, -8, 0, 0)
        ins(18, "HAT", 0x51); s[Song.INSTR + 18 * 16 + Song.I_LEN] = 3
        ins(19, "OPEN", 0x72)
        ins(20, "CRASH", 0xB4)
        ins(21, "TOM", 0xD1, short = 1, table = 30); drop(30, 9, 7, 5, 3, 1, 0, 0)
        ins(22, "CLAP", 0xC1)
    }

    /** k kick, s snare, g quiet snare, S clap, h closed and o open hat, c crash, 1 to 3 toms */
    fun hit(s: Song, phrase: Int, row: Int, c: Char) {
        val (note, ins) = when (c) {
            'k' -> 18 to 16; 's' -> 80 to 17; 'g' -> 84 to 17; 'S' -> 88 to 22; 'h' -> 104 to 18; 'o' -> 102 to 19
            'c' -> 94 to 20; '1' -> 46 to 21; '2' -> 50 to 21; '3' -> 54 to 21
            else -> return
        }
        val a = Song.PHRASE + (phrase * 16 + row) * 4
        s[a] = note; s[a + 1] = ins
        when (c) {
            'g' -> { s[a + 2] = Cmd.id('E'); s[a + 3] = 0x51 }
            'S' -> { s[a + 2] = Cmd.id('R'); s[a + 3] = 0xF2 }
        }
    }

    fun fill(s: Song) {
        s.clear()
        s.name = "FIRST LIGHT"
        s[Song.TEMPO] = 140

        fun ins(i: Int, type: Int, name: String, vararg p: Pair<Int, Int>) {
            s.resetInstr(i, type); s.setInstrName(i, name)
            for ((k, v) in p) s[Song.INSTR + i * 16 + k] = v
        }
        ins(0, Song.T_PULSE, "LEAD", Song.I_ENV to 0xB6, Song.I_SHAPE to 1, Song.I_VIB to 0x52, Song.I_TABLE to 0)
        ins(1, Song.T_PULSE, "ARP", Song.I_ENV to 0x92, Song.I_SHAPE to 2)
        ins(2, Song.T_WAVE, "BASS", Song.I_SHAPE to 0, Song.I_WLEN to 9, Song.I_WSPD to 2)
        ins(3, Song.T_KIT, "KIT")
        drums(s)
        // The lead opens with a brighter, thinner tone for one tick.
        s[Song.TABLE + 2] = Cmd.id('W'); s[Song.TABLE + 3] = 0
        s[Song.TABLE + 6 + 2] = Cmd.id('W'); s[Song.TABLE + 6 + 3] = 1
        s[Song.TABLE + 12 + 2] = Cmd.id('H'); s[Song.TABLE + 12 + 3] = 2

        fun row(p: Int, r: Int, n: Int, i: Int, c: Char = '-', v: Int = 0) {
            val a = Song.PHRASE + (p * 16 + r) * 4
            s[a] = n; s[a + 1] = i; s[a + 2] = Cmd.id(c); s[a + 3] = v
        }
        fun tune(p: Int, i: Int, text: String) = text.trim().split(Regex("\\s+")).forEachIndexed { r, n ->
            if (n != ".") row(p, r, note(n), i)
        }

        // Lead: phrases 00-07
        tune(0, 0, "E-6 . . . C-6 . D-6 . E-6 . . . A-5 . . .")
        tune(1, 0, "F-6 . . E-6 . . C-6 . A-5 . . . C-6 . D-6 .")
        tune(2, 0, "E-6 . . . G-6 . . E-6 . . C-6 . . . D-6 .")
        tune(3, 0, "D-6 . . . B-5 . . D-6 . . G-5 . . . B-5 .")
        tune(4, 0, "A-6 . E-6 . C-6 . E-6 . A-6 . . B-6 C-7 . B-6 .")
        tune(5, 0, "A-6 . . F-6 . . C-6 . F-6 . A-6 . G-6 . F-6 .")
        tune(6, 0, "G-6 . . E-6 . . C-6 . E-6 . G-6 . C-7 . G-6 .")
        tune(7, 0, "B-6 . . G-6 . . D-6 . G-6 . A-6 . B-6 . . .")
        // Slide into the peak of the second half.
        Song.PHRASE.let { s[it + (4 * 16 + 12) * 4 + 2] = Cmd.id('L'); s[it + (4 * 16 + 12) * 4 + 3] = 4 }

        // Arpeggio: 08-0B, bass: 0C-0F
        val roots = listOf("A" to 0x37, "F" to 0x47, "C" to 0x47, "G" to 0x47)
        roots.forEachIndexed { b, (k, chord) ->
            val low = note(if (k == "C") "C-5" else "$k-4")
            for (r in listOf(0, 3, 6, 8, 11, 14)) row(8 + b, r, low + 12, 1, 'C', chord)
            for (r in listOf(0, 2, 6, 8, 10, 14)) row(12 + b, r, low + (if (r == 6 || r == 14) 12 else 0), 2)
            row(12 + b, 12, low + 7, 2, 'K', 5)
        }

        // Drums: 10 plain, 11 with a fill, 12 hats only. 13 plays drum samples on the wave channel.
        fun beat(p: Int, t: String) = t.forEachIndexed { r, c -> hit(s, p, r, c) }
        beat(16, "khhhshhkhhkhshoh"); beat(17, "khhhshhkhhkhss31"); beat(18, "h.h.h.h.h.h.h.h.")
        for ((r, n) in listOf(0 to 1, 4 to 3, 7 to 1, 10 to 1, 12 to 3)) row(19, r, n, 3)

        fun chain(c: Int, vararg p: Int) = p.forEachIndexed { r, x -> s[Song.CHAIN + (c * 16 + r) * 2] = x }
        chain(0, 0, 1, 2, 3); chain(1, 4, 5, 6, 7); chain(2, 8, 9, 10, 11); chain(3, 12, 13, 14, 15)
        chain(4, 16, 16, 16, 17); chain(5, 18, 18, 18, 17); chain(6, 19, 19, 19, 19)

        fun line(r: Int, vararg c: Int) = c.forEachIndexed { i, x -> s[Song.SONG + r * 4 + i] = x }
        // Chain 07 is four silent bars, so that a resting channel stays in step.
        chain(7, 0x21, 0x21, 0x21, 0x21)
        line(0, 0, 2, 6, 5); line(1, 0, 2, 3, 4); line(2, 1, 2, 3, 4); line(3, 7, 2, 3, 4)
    }
}
