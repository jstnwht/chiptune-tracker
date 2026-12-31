package app.chiptune.tracker

import org.junit.Assert.*
import org.junit.Test
import java.util.Random
import kotlin.math.*
import app.chiptune.tracker.GenSong.Companion as S

class GenTest {
    private val song = GenSong()
    private val engine = GenEngine(song, 48000, 1)
    private val host = FakeHost()
    private var now = 0L
    private val t = GenTracker(song, engine, host).also { it.clock = { now } }

    private fun quick(vararg b: Btn) { b.forEach { t.press(it) }; b.reversed().forEach { t.release(it) } }
    private fun tap(vararg b: Btn) { now += 1000; quick(*b) }
    private fun play(seconds: Double, side: Int = 0): DoubleArray {
        val n = (seconds * 48000).toInt(); val b = ShortArray(n * 2)
        engine.render(b, n)
        return DoubleArray(n) { b[it * 2 + side] / 32768.0 }
    }
    private fun rms(x: DoubleArray) = sqrt(x.sumOf { it * it } / x.size)
    private fun power(x: DoubleArray, f: Double): Double {
        var re = 0.0; var im = 0.0
        for (i in x.indices) { val w = .5 - .5 * cos(2 * PI * i / x.size); re += w * x[i] * cos(2 * PI * f * i / 48000); im += w * x[i] * sin(2 * PI * f * i / 48000) }
        return re * re + im * im
    }
    /** The strongest pitch between two frequencies, in Hz. */
    private fun pitch(x: DoubleArray, lo: Double, hi: Double) = generateSequence(lo) { it * 1.002 }.takeWhile { it < hi }.maxByOrNull { power(x, it) }!!

    private fun put(p: Int, r: Int, note: String = "", ins: Int = 0, cmd: String = "") {
        val a = S.PHRASE + (p * 16 + r) * 4
        if (note != "") { song[a] = GenDemo.note(note); song[a + 1] = ins }
        if (cmd != "") { song[a + 2] = GenCmd.id(cmd[0]); song[a + 3] = cmd.drop(1).toInt(16) }
    }
    /** One operator, a plain sine that holds. */
    private fun sine(i: Int = 0) { val b = S.defaultInstr(S.T_FM); b[S.I_ALG] = 7; b[S.I_FB] = 0; for (o in 0..3) S.op(b, o, if (o == 0) 127 else 0, 1, 0, 31, 0, 15, 0, 15); b.copyInto(song.d, S.INSTR + i * S.ISIZE) }
    private fun plain(i: Int, type: Int) { song.resetInstr(i, type); song[S.INSTR + i * S.ISIZE + S.I_ENV] = 0xF0 }

    /** The FM chip against samples from Nuked-OPN2, which copies the real chip's circuits: two sums and an envelope. */
    @Test fun chipMatchesTheRealOne() {
        val known = listOf(
            "B4C0 B01E 301A 400F 501F 6000 7000 804E 9000 3442 4422 549F 6400 7400 84AC 9400 3812 481D 58DF 6800 7800 8838 9800 3C4B 4C21 5CDF 6C00 7C00 8CEB 9C00 A423 A068" to
                intArrayOf(-19, 12, -31, -6, 6, -8, -19, 25, 12, 5, 40, 39, 30, 31, 18, -15, 14, -16, 19, 21, 29, 4, 14, 43, 8, 17, 33, 31, 18, -17, -3, -17, 3, 4, -4, 20, 25, -7, 26, 14),
            "B4C0 B019 305E 4003 505F 6000 7000 8071 9000 344F 440D 549F 6400 7400 84E0 9400 3818 480C 585F 6800 7800 882D 9800 3C7B 4C0C 5CDF 6C00 7C00 8CA6 9C00 A433 A079" to
                intArrayOf(48, -62, 89, -19, -75, 88, 66, 75, 80, 47, -88, -19, -83, -58, 44, 39, -10, 90, -39, 84, -64, -4, -12, -49, 77, -58, -47, 18, 20, -82, 73, -88, 84, 37, -81, 87, -19, 65, -12, -49),
            "B4C0 B019 3025 400D 50CD 601A 7016 803C 9000 345B 441D 540C 6417 740D 8422 9400 382D 4818 58D5 6800 7805 88D9 9800 3C24 4C1E 5CD4 6C0E 7C05 8CAF 9C00 A42A A076" to
                intArrayOf(-1, -1, -1, -1, -1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1, 0, 0, 0, 0, 0, 0, 0, 0, 0))
        for ((regs, want) in known) {
            val y = Ym2612()
            for (r in regs.split(' ')) y.write(0, r.take(2).toInt(16), r.drop(2).toInt(16))
            repeat(2000) { y.clock() }
            var ok = false
            for (skew in 0..5) { // where the envelope clock stands when the key goes down depends on when the chip was reset
                val c = Ym2612(); for (r in regs.split(' ')) c.write(0, r.take(2).toInt(16), r.drop(2).toInt(16))
                repeat(1998 + skew) { c.clock() }
                c.write(0, 0x28, 0xF0)
                val got = IntArray(2200) { c.clock(); c.out[0] }
                if ((0..got.size - want.size).any { at -> want.indices.all { abs(got[at + it] - want[it]) <= 1 } }) ok = true
            }
            assertTrue(regs, ok)
        }
    }

    @Test fun everyChannelPlaysInTune() {
        sine(0); plain(1, S.T_SQUARE); plain(2, S.T_NOISE); plain(3, S.T_KIT)
        for (ch in 0..8) {
            engine.preview(ch, GenDemo.note("A-5"), if (ch < 6) 0 else 1); play(.1)
            assertEquals(GenTracker.CHANNELS[ch], 440.0, pitch(play(.15), 380.0, 500.0), 3.0)
            engine.previewOff(ch); play(.1)
            assertTrue(rms(play(.1)) < .001)
        }
        for ((ch, i) in listOf(9 to 2, 5 to 3)) { engine.preview(ch, 33, i); assertTrue(rms(play(.1)) > .01); engine.previewOff(ch); play(.1); assertTrue(rms(play(.1)) < .001) }
        // Metallic noise plays its notes in tune, and every note of the FM channels is right within two cents.
        song[S.INSTR + 2 * S.ISIZE + S.I_METAL] = 1
        engine.preview(9, GenDemo.note("A-3"), 2); play(.1); assertEquals(110.0, pitch(play(.3), 95.0, 125.0), 1.0); engine.previewOff(9); play(.1)
        // An instrument for another channel is silent.
        engine.preview(0, 40, 1); assertTrue(rms(play(.1)) < .001)
    }

    @Test fun commandsWork() {
        sine(); plain(1, S.T_SQUARE)
        fun first(vararg rows: Pair<Int, String>): DoubleArray { // a note with a command, heard after an eighth
            for (r in 0..15) for (k in 0..3) song[S.PHRASE + r * 4 + k] = if (k == 1) S.NONE else 0
            put(0, 0, "A-5"); for ((r, c) in rows) put(0, r, cmd = c)
            engine.playPhrase(0, 0, 0); play(.25); val x = play(.1); engine.stop(); play(.05); return x
        }
        assertEquals(440.0, pitch(first(), 200.0, 900.0), 3.0)
        assertTrue(pitch(first(0 to "P10"), 440.0, 900.0) > 470)
        assertTrue(rms(first(0 to "K03")) < .001)
        assertTrue(rms(first(0 to "E50")) < rms(first()) * .2)
        first(0 to "O01").let { l -> assertTrue(rms(l) > .01) }
        put(0, 0, "A-5", cmd = "O02"); engine.playPhrase(0, 0, 0); play(.1); assertTrue(rms(play(.05)) < .006); engine.stop(); play(.05)
        // Operator 2 doubles the pitch when it is turned up with a multiple of 2, and operator 1 is turned off.
        assertEquals(880.0, pitch(first(0 to "I1F", 1 to "Q12"), 300.0, 1200.0), 6.0)
        song[S.INSTR + S.I_ALG] = 4; song[S.INSTR + S.I_OP + S.OSIZE] = 127; song[S.INSTR + S.I_OP] = 60
        fun highs(x: DoubleArray) = power(x, 880.0) + power(x, 1320.0)
        assertTrue(highs(first(0 to "U28")) > highs(first()) * 5); assertTrue(highs(first(0 to "X07")) > 0)
        // Slides, chords and vibrato
        first(); put(0, 1, "A-6", cmd = "L02"); engine.playPhrase(0, 0, 0); play(.3); assertEquals(880.0, pitch(play(.1), 700.0, 1000.0), 6.0); engine.stop(); play(.05)
        // With the wobble off nothing moves; J brings in the chip's own vibrato.
        song[S.LFO] = 4
        fun spread(x: DoubleArray) = power(x, 440.0) / rms(x).pow(2)
        assertTrue(spread(first(0 to "J07")) < spread(first()) * .8)
    }

    @Test fun drumsTakeTheSixthChannelAndNoiseTheThirdSquare() {
        sine(); plain(1, S.T_SQUARE); plain(2, S.T_NOISE); plain(3, S.T_KIT)
        engine.preview(5, 57, 0); play(.05); assertTrue(rms(play(.05)) > .05)
        engine.preview(5, 33, 3); assertTrue(rms(play(.05)) > .02); play(.5); assertTrue(rms(play(.05)) < .001)
        song[S.INSTR + 2 * S.ISIZE + S.I_ENV] = 0
        engine.preview(8, 57, 1); play(.05); val alone = power(play(.1), 440.0)
        engine.preview(9, 57, 2); play(.05); assertTrue(power(play(.1), 440.0) < alone * .1)
        song[S.INSTR + 2 * S.ISIZE + S.I_RATE] = 1; engine.preview(9, 57, 2); play(.05); assertTrue(power(play(.1), 440.0) > alone * .5)
    }

    @Test fun demoPlaysThroughWithoutOverload() {
        GenDemo.fill(song)
        var over = 0; var n = 0
        GenEngine.export(song, 48000) { b, k -> n += k; for (i in 0 until k * 2) if (abs(b[i].toInt()) > 25600) over++ }
        assertEquals(61.5, n / 48000.0, 1.0); assertTrue(over < n / 100)
    }

    @Test fun filesKeepEverythingAndRefuseOtherSystems() {
        GenDemo.fill(song); val b = song.toBytes()
        assertEquals(Chip.GENESIS, Chip.systemOf(b))
        val u = GenSong(); assertTrue(u.fromBytes(b)); assertArrayEquals(song.d, u.d)
        assertFalse(u.fromBytes(Song().toBytes())); assertFalse(u.fromBytes(NesSong().toBytes())); assertFalse(u.fromBytes(b.copyOf(100)))
        assertFalse(Song().fromBytes(b)); assertFalse(NesSong().fromBytes(b)); assertFalse(t.openBytes(Song().toBytes()))
        // Nonsense in a file is made safe.
        val r = Random(2); repeat(20) { r.nextBytes(song.d); assertTrue(u.fromBytes(song.toBytes())); val e = GenEngine(u, 48000, 1); e.playSong(0); e.render(ShortArray(9600), 4800) }
    }

    @Test fun everyPresetLoadsAndSounds() {
        for (n in GenPreset.NAMES) {
            song.clear(); assertTrue(GenPreset.load(song, 5, GenPreset.builtIn(n)!!))
            val type = song.instrType(5); val ch = (0..9).first { S.plays(it, type) }
            engine.preview(ch, 37, 5); assertTrue(n, rms(play(.3)) > .002); engine.previewOff(ch); play(.5)
            // Saved and loaded again, it is the same sound.
            val again = GenPreset.of(song, 5); val o = GenSong(); assertTrue(GenPreset.load(o, 0, again)); assertArrayEquals(n, again, GenPreset.of(o, 0))
        }
        assertFalse(GenPreset.load(song, 0, ByteArray(9))); assertFalse(GenPreset.load(song, 0, GenPreset.builtIn("BASS")!!.copyOf(40)))
        assertNull(GenPreset.typeOf(Preset.ofInstr(Song(), 0)))
    }

    @Test fun writingASongWithButtons() {
        tap(Btn.A); quick(Btn.A)                                       // a new chain on FM1
        t.goTo(GenTracker.Page.CHAIN); tap(Btn.A); quick(Btn.A)
        t.goTo(GenTracker.Page.PHRASE); tap(Btn.A)
        assertNotEquals(0, song[S.PHRASE]); assertEquals(0, song[S.PHRASE + 1])
        tap(Btn.START); assertTrue(rms(play(.2)) > .01); tap(Btn.START); play(.1)
        // Ten columns, and a square instrument appears by itself on a square channel.
        t.goTo(GenTracker.Page.SONG); repeat(12) { tap(Btn.RIGHT) }; tap(Btn.A); quick(Btn.A); assertNotEquals(S.NONE, song[S.SONG + 9])
        tap(Btn.LEFT); tap(Btn.A); quick(Btn.A); t.goTo(GenTracker.Page.CHAIN); tap(Btn.A); quick(Btn.A); t.goTo(GenTracker.Page.PHRASE); tap(Btn.A)
        val p = song[S.CHAIN + song[S.SONG + 8] * 32]; assertEquals(S.T_SQUARE, song.instrType(song[S.PHRASE + p * 64 + 1]))
        // Its screens for FM say so, and undo takes everything back.
        t.goTo(GenTracker.Page.INSTR); t.goTo(GenTracker.Page.SHAPE); tap(Btn.A); assertEquals(GenTracker.Page.INSTR, t.screen)
        repeat(100) { t.undo() }; assertArrayEquals(GenSong().d, song.d)
    }

    @Test fun presetsFillTheInstrumentOnTheScreen() {
        t.goTo(GenTracker.Page.INSTR); quick(Btn.B, Btn.RIGHT)
        assertEquals(1, t.instr); assertTrue("BASS" in t.presetsFor()); assertFalse("CRASH" in t.presetsFor()); assertTrue("DRUM KIT" in t.presetsFor())
        t.goTo(GenTracker.Page.PRESETS); tap(Btn.A)
        assertEquals(GenTracker.Page.INSTR, t.screen); assertEquals("BASS", song.instrName(1)); assertEquals("", song.instrName(0))
    }

    /** Presses, touches and plays at random, with random song data, looking for crashes. */
    @Test fun survivesRandomUse() {
        val r = Random(4); val p = Pixels(); val buf = ShortArray(1024)
        for (round in 0 until 40) {
            if (round % 4 == 0) { r.nextBytes(song.d); song.fromBytes(song.toBytes()) } else if (round % 4 == 2) GenDemo.fill(song)
            repeat(150) {
                now += r.nextInt(600)
                when (r.nextInt(12)) {
                    0 -> t.tap(r.nextInt(178), r.nextInt(200))
                    1 -> { val x = r.nextInt(178); val y = r.nextInt(200); if (t.inWave(x, y)) { t.drawWave(x, y, true); t.drawWave(r.nextInt(178), r.nextInt(200), false); t.endWave() } }
                    2 -> t.goToTab(r.nextInt(10))
                    3 -> { t.scrollBy(r.nextInt(9) - 4); t.scrollSide(r.nextInt(9) - 4) }
                    4 -> t.undo()
                    else -> { repeat(1 + r.nextInt(3)) { t.press(Btn.entries[r.nextInt(8)]) }; t.releaseAll() }
                }
                t.draw(p); engine.render(buf, 64)
            }
        }
    }

    @Test fun phrasesGoPastTwoDigits() {
        // Fill the first 254, so that a new one gets a number with three digits.
        for (p in 0 until 254) song[S.phrase(p) + 3] = 0.also { song[S.phrase(p)] = 1 }
        assertEquals(256, song.freePhrase())
        t.goTo(GenTracker.Page.SONG); tap(Btn.A); quick(Btn.A); t.goTo(GenTracker.Page.CHAIN); tap(Btn.A); quick(Btn.A)
        val step = S.CHAIN + song[S.SONG] * 32
        assertEquals(256, song.step(step))
        t.goTo(GenTracker.Page.PHRASE); tap(Btn.A); assertNotEquals(0, song[S.phrase(256)])
        engine.playSong(0); play(.05); assertEquals(256, engine.voices[0].phrase); assertTrue(rms(play(.1)) > .01); engine.stop(); play(.05)
        // Counting steps over the two unused numbers, and copies keep all three digits.
        assertEquals(253, S.nextPhrase(256, -1)); assertEquals(256, S.nextPhrase(253, 1)); assertEquals(1023, S.nextPhrase(1020, 16))
        t.goTo(GenTracker.Page.CHAIN); t.press(Btn.A); t.press(Btn.RIGHT); t.releaseAll(); assertEquals(257, song.step(step))
        val l = GenSong(); assertTrue(l.fromBytes(song.toBytes())); assertArrayEquals(song.d, l.d)
        t.undo(); assertEquals(256, song.step(step))
    }

    @Test fun songsWithFewerPhrasesStillOpen() {
        val s = GenSong().also { GenDemo.fill(it) }; val l = GenSong()
        assertTrue(l.fromBytes(Chip.write(Chip.GENESIS, s.d.copyOf(S.CHAIN_HIGH)))); assertArrayEquals(s.d, l.d)
    }
}
