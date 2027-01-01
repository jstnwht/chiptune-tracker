package app.chiptune.tracker

/** The instruments that come with the NES tracker. */
object NesSounds {
    /** [ch] is the channel that it is meant for, where it is played when it is loaded. */
    class Sound(val name: String, val ch: Int, val vol: List<Int>, val arp: List<Int> = emptyList(), val pitch: List<Int> = emptyList(),
        val duty: List<Int> = emptyList(), val volLoop: Int = NesSong.NONE, val volRel: Int = NesSong.NONE,
        val arpLoop: Int = NesSong.NONE, val pitchLoop: Int = NesSong.NONE, val dutyLoop: Int = NesSong.NONE, val fixed: Boolean = false)

    private fun fade(from: Int, vararg ticks: Int) = ticks.flatMapIndexed { i, n -> List(n) { (from - i).coerceAtLeast(0) } }

    val ALL = listOf(
        Sound("LEAD", 0, listOf(12, 14, 15, 14, 13, 12, 12, 8, 6, 4, 2, 1, 0), duty = listOf(1, 1, 2), volLoop = 6, volRel = 7,
            pitch = List(16) { 0 } + listOf(1, 1, 1, -1, -1, -1, -1, -1, -1, 1, 1, 1), pitchLoop = 16),
        Sound("SOFT LEAD", 0, listOf(4, 7, 9, 11, 12, 11, 10, 10, 7, 5, 4, 3, 2, 1, 0), duty = listOf(2), volLoop = 7, volRel = 8,
            pitch = List(20) { 0 } + listOf(1, 1, -1, -1, -1, -1, 1, 1), pitchLoop = 20),
        Sound("PLUCK", 0, fade(15, 1, 1, 1, 2, 2, 2, 2, 2, 3, 3, 3, 3, 3, 2, 1, 1), duty = listOf(2, 1, 1, 1, 0)),
        Sound("ECHO", 0, listOf(5, 5, 4, 4, 4, 3, 3, 3, 3, 2, 2, 2, 2, 2, 1, 1, 1, 1, 1, 0), duty = listOf(1)),
        Sound("ORGAN", 0, listOf(11, 10, 10, 5, 2, 0), duty = listOf(2), volLoop = 2, volRel = 3),
        Sound("MAJOR CHORD", 0, fade(12, 3, 3, 3, 4, 4, 4, 5, 6), arp = listOf(0, 4, 7), arpLoop = 0, duty = listOf(1), volLoop = 31),
        Sound("MINOR CHORD", 0, fade(12, 3, 3, 3, 4, 4, 4, 5, 6), arp = listOf(0, 3, 7), arpLoop = 0, duty = listOf(1), volLoop = 31),
        Sound("PULSE BASS", 0, listOf(15, 14, 13, 12, 11, 10, 9, 9, 5, 2, 0), duty = listOf(2, 1, 1, 0), volLoop = 7, volRel = 8),
        Sound("COIN", 0, fade(12, 6, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 1), arp = listOf(0, 0, 0, 0, 5), duty = listOf(2)),
        Sound("JUMP", 0, fade(11, 4, 2, 2, 2, 2, 2, 2, 2, 1, 1, 1, 1), pitch = listOf(0, 6, 8, 10, 10, 10, 10, 10, 8, 8, 8, 8), duty = listOf(2)),
        Sound("BASS", 2, listOf(15, 15, 0), volLoop = 1, volRel = 2),
        Sound("SHORT BASS", 2, listOf(15, 15, 15, 15, 15, 15, 0)),
        Sound("TRI KICK", 2, listOf(15, 15, 15, 15, 15, 0), arp = listOf(0, -7, -12, -16, -16)),
        Sound("TRI TOM", 2, listOf(15, 15, 15, 15, 15, 15, 15, 15, 0), arp = listOf(0, -2, -4, -5, -7, -8, -10, -12)),
        Sound("HAT", 3, listOf(7, 3, 1, 0), arp = listOf(14), fixed = true),
        Sound("OPEN HAT", 3, listOf(8, 6, 5, 5, 4, 4, 3, 3, 2, 2, 2, 1, 1, 1, 0), arp = listOf(13), fixed = true),
        Sound("SNARE", 3, listOf(13, 11, 9, 8, 6, 5, 4, 3, 2, 2, 1, 1, 0), arp = listOf(7, 10, 9), fixed = true),
        Sound("KICK", 3, listOf(14, 12, 9, 5, 2, 0), arp = listOf(9, 3, 1, 0), fixed = true),
        Sound("CRASH", 3, fade(12, 2, 2, 3, 3, 3, 3, 3, 3, 3, 2, 2, 2, 1), arp = listOf(11, 12), fixed = true),
        Sound("VRC6 LEAD", 5, listOf(11, 14, 15, 14, 13, 12, 12, 8, 5, 3, 1, 0), duty = listOf(3), volLoop = 6, volRel = 7,
            pitch = List(16) { 0 } + listOf(1, 1, 1, -1, -1, -1, -1, -1, -1, 1, 1, 1), pitchLoop = 16),
        Sound("VRC6 PAD", 5, listOf(3, 5, 7, 8, 9, 10, 10, 8, 6, 4, 3, 2, 1, 0), duty = listOf(4, 4, 4, 4, 5, 5, 5, 5, 6, 6, 6, 6, 7, 7, 7, 7, 6, 6, 6, 6, 5, 5, 5, 5),
            volLoop = 6, volRel = 7, dutyLoop = 0),
        Sound("SAW STRINGS", 7, listOf(4, 7, 9, 11, 12, 12, 9, 7, 5, 3, 2, 1, 0), volLoop = 5, volRel = 6),
        Sound("SAW BASS", 7, listOf(15, 14, 13, 12, 11, 10, 10, 6, 3, 0), duty = listOf(1), volLoop = 6, volRel = 7),
        Sound("METAL", 3, fade(10, 1, 1, 2, 2, 2, 2, 2, 2, 2, 1, 1), duty = listOf(1)),
    )

    fun load(s: NesSong, i: Int, name: String) {
        val x = ALL.first { it.name == name }
        s.resetInstr(i); s.setInstrName(i, x.name)
        val vol = x.vol.take(NesSong.STEPS)
        s.setMacro(i, NesSong.VOLUME, vol, if (x.volLoop < vol.size) x.volLoop else NesSong.NONE, x.volRel)
        s.setMacro(i, NesSong.ARP, x.arp, x.arpLoop, fixed = x.fixed)
        s.setMacro(i, NesSong.PITCH, x.pitch, x.pitchLoop)
        s.setMacro(i, NesSong.DUTY, x.duty, x.dutyLoop)
    }

    /** What a new song starts with, so that the first note on every channel sounds. */
    fun starters(s: NesSong) = listOf("LEAD", "PLUCK", "BASS", "HAT", "SNARE", "KICK").forEachIndexed { i, n -> load(s, i, n) }
}

/** "Lantern Run", the song that the NES tracker opens with. It has parts for the VRC6 too, which play once that is turned on. */
object NesDemo {
    private const val NAMES = "C-C#D-D#E-F-F#G-G#A-A#B-"

    /** "A#4" or "A4" to a note number. */
    fun note(s: String) = NAMES.indexOf(if (s.length == 2) s.take(1) + "-" else s.take(2)) / 2 + (s.last() - '0') * 12 + 1

    private const val LEAD = 0; private const val ECHO = 1; private const val BASS = 2
    private const val HAT = 3; private const val OPEN = 4; private const val PLUCK = 5; private const val CRASH = 6
    private const val PAD = 7; private const val SAW = 8

    // Eighth notes, four bars to a line. "." goes on, "=" lets go, "~" glides there.
    private val TUNE = arrayOf(
        "D4 . . F4 . E4 D4 .  F4 . . D4 . F4 ~G4 .  E4 . . G4 . F4 E4 .  C4 . E4 . ~A4 . G4 E4",
        "D4 . . F4 . E4 D4 .  F4 . G4 . A4 . ~A#4 .  C5 . . A#4 . A4 G4 .  A4 . . . ~F4 . D4 =",
        "A#4 . . ~A4 . G4 D4 .  G4 . . E4 . G4 ~C5 .  A4 . . ~G4 . F4 C4 .  F4 . D4 . F4 . ~A#4 .",
        "A#4 . . ~A4 . G4 A#4 .  A4 . . ~G4 . E4 C#4 .  D4 . F4 . ~A4 . F4 .  D4 . . . . . = .",
    )
    // Root, third and fifth of each bar
    private val CHORDS = arrayOf(
        "D1 F3 A3,A#1 F3 A#3,C2 E3 G3,A1 E3 A3", "D1 F3 A3,A#1 F3 A#3,C2 E3 G3,D1 F3 A3",
        "G1 D3 A#3,C2 E3 G3,F1 F3 A3,A#1 D3 F3", "G1 D3 A#3,A1 C#3 G3,D1 F3 A3,D1 F3 A3",
    )

    private fun chains(ch: Int, p: Int) = ch * 5 + p
    private fun phrases(ch: Int, p: Int) = chains(ch, p) * 4

    fun fill(s: NesSong) {
        s.clear()
        s.name = "LANTERN RUN"
        listOf("LEAD", "ECHO", "BASS", "HAT", "OPEN HAT", "PLUCK", "CRASH", "VRC6 PAD", "SAW STRINGS").forEachIndexed { i, n -> NesSounds.load(s, i, n) }
        fun put(ch: Int, p: Int, r: Int, n: Int, i: Int = NesSong.NONE, v: Int = NesSong.NONE, fx: Char = '-', x: Int = 0) {
            if (r > 63) return
            val at = phrases(ch, p) + r / 16; val a = NesSong.phrase(at, r % 16)
            if (n != 0) { s[a] = n; s[a + 1] = i }
            if (v != NesSong.NONE) s[NesSong.more(at, r % 16)] = v
            if (fx != '-') { s[a + 2] = Fx.id(fx); s[a + 3] = x }
        }
        // Parts 0 to 3 are the four lines above, and part 4 is the opening. Each is a chain of four phrases on every channel.
        for (p in 0..4) {
            val chords = CHORDS[p % 4].split(",").map { c -> c.split(" ").map { note(it) } }
            if (p < 4) TUNE[p].split(Regex(" +")).forEachIndexed { k, t ->
                val r = k * 2
                when {
                    t == "." -> {}
                    t == "=" -> put(NesSong.PU1, p, r, NesSong.RELEASE)
                    t[0] == '~' -> put(NesSong.PU1, p, r, note(t.drop(1)), fx = '3', x = 0x0A)
                    else -> put(NesSong.PU1, p, r, note(t), LEAD, 13, '3', 0)
                }
                // The first two lines get an echo, three rows later.
                if (p < 2 && t[0] in 'A'..'G') put(NesSong.PU2, p, r + 3, note(t), ECHO, 11)
            }
            for (bar in 0..3) {
                val (root, third, fifth) = chords[bar]; val r = bar * 16
                if (p >= 2) for (k in 0..15) if (p < 4 || k % 2 == 0 || bar > 1) // broken chords
                    put(NesSong.PU2, p, r + k, intArrayOf(root + 24, third + 12, fifth + 12, third + 12)[(if (p == 4) k / 2 else k) % 4], PLUCK, if (k % 4 == 0) 9 else 6)
                if (p < 4 || bar > 1) for ((k, up) in listOf(0 to 0, 3 to 0, 6 to 12, 8 to 0, 11 to 12, 14 to 0)) {
                    put(NesSong.TRI, p, r + k, root + 12 + up, BASS)
                    put(NesSong.TRI, p, r + k + 2, NesSong.RELEASE)
                }
                if (p < 4) for (k in 0..15 step 2) put(NesSong.NOI, p, r + k, 1, if (k == 14) OPEN else HAT, if (k % 4 == 0) 15 else 9)
                else if (bar > 1) for (k in 0..15 step 4) put(NesSong.NOI, p, r + k, 1, HAT, 10)
                val beat = if (p == 4) (if (bar == 3) "k...k...s.s.ssss" else "................")
                    else if (bar == 3 && p % 2 == 1) "k..kk...s.k.s.ss" else "k..k..k.s..k...." .let { if (bar % 2 == 0) it else "k..k....s..k..s." }
                beat.forEachIndexed { k, c -> if (c != '.') put(NesSong.DMC, p, r + k, if (c == 'k') 1 else 3) }
                // For the VRC6: a chord on its pulses, and strings below that slide from chord to chord
                put(NesSong.VP1, p, r, third, PAD, 8); put(NesSong.VP2, p, r, fifth, PAD, 8)
                if (bar == 0) { put(NesSong.SAW, p, 0, root + 24, SAW, 7); put(NesSong.SAW, p, 1, 0, fx = '3', x = 0x18) }
                else put(NesSong.SAW, p, r, root + 24)
            }
        }
        put(NesSong.NOI, 0, 0, 1, CRASH, 15); put(NesSong.NOI, 2, 0, 1, CRASH, 15)
        val plan = intArrayOf(4, 0, 1, 2, 3, 0, 1, 2, 3)
        for (c in 0..7) for (p in 0..4) for (k in 0..3) s[NesSong.CHAIN + (chains(c, p) * 16 + k) * 2] = phrases(c, p) + k
        plan.forEachIndexed { r, p -> for (c in 0..7) s[NesSong.SONG + r * 8 + c] = chains(c, p) }
        s.sortNumbers()
    }
}
