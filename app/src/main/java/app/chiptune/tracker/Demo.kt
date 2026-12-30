package app.chiptune.tracker

/** The song that is there on first launch, as something to press play on and take apart. */
object Demo {
    private const val NAMES = "C-C#D-D#E-F-F#G-G#A-A#B-"

    /** "A-5" to a note number; octaves start at 3. */
    fun note(s: String) = NAMES.indexOf(s.take(2)) / 2 + (s[2] - '3') * 12 + 1

    fun fill(s: Song) {
        s.clear()
        s.name = "FIRST LIGHT"
        s[Song.TEMPO] = 140

        fun ins(i: Int, type: Int, name: String, vararg p: Pair<Int, Int>) {
            s.resetInstr(i, type); s.setInstrName(i, name)
            for ((k, v) in p) s[Song.INSTR + i * 16 + k] = v
        }
        ins(0, Song.T_PULSE, "LEAD", Song.I_ENV to 0xB6, Song.I_SHAPE to 1, Song.I_VIB to 0x52, Song.I_TABLE to 0)
        ins(1, Song.T_PULSE, "ARP", Song.I_ENV to 0x72, Song.I_SHAPE to 2, Song.I_PAN to 1)
        ins(2, Song.T_WAVE, "BASS", Song.I_SHAPE to 0, Song.I_WLEN to 9, Song.I_WSPD to 2)
        ins(3, Song.T_KIT, "DRUMS")
        ins(4, Song.T_NOISE, "HAT", Song.I_ENV to 0x61, Song.I_PAN to 2)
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

        // Drums: 10 plain, 11 with a fill. Kit note 1 is BD1, 3 SD1, 5 CHH, 6 OHH.
        for (p in 16..17) for (r in 0..15) when {
            r % 8 == 4 -> row(p, r, 3, 3)
            r == 0 || r == 10 || r == 7 -> row(p, r, 1, 3)
            r == 14 -> row(p, r, 6, 3)
            r % 2 == 0 -> row(p, r, 5, 3)
            else -> row(p, r, 100, 4)
        }
        row(17, 12, 3, 3); row(17, 13, 3, 3); row(17, 14, 11, 3); row(17, 15, 9, 3)
        // Intro drums: hats only.
        for (r in 0..15 step 2) row(18, r, 100, 4)

        fun chain(c: Int, vararg p: Int) = p.forEachIndexed { r, x -> s[Song.CHAIN + (c * 16 + r) * 2] = x }
        chain(0, 0, 1, 2, 3); chain(1, 4, 5, 6, 7); chain(2, 8, 9, 10, 11); chain(3, 12, 13, 14, 15)
        chain(4, 16, 16, 16, 17); chain(5, 18, 18, 18, 17)

        fun line(r: Int, vararg c: Int) = c.forEachIndexed { i, x -> s[Song.SONG + r * 4 + i] = x }
        // Chain 07 is four silent bars, so that a resting channel stays in step.
        chain(7, 0x21, 0x21, 0x21, 0x21)
        line(0, 0, 2, 7, 5); line(1, 0, 2, 3, 4); line(2, 1, 2, 3, 4); line(3, 7, 2, 3, 4)
    }
}
