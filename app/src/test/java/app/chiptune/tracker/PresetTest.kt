package app.chiptune.tracker

import org.junit.Assert.*
import org.junit.Test
import java.util.Random

class PresetTest {
    private fun hear(s: Song, ch: Int, i: Int): ShortArray {
        val own = s.d.copyOf(); s[Song.TEMPO] = 120; s[Song.MASTER] = 7; s[Song.TRANSPOSE] = 0
        s[Song.PHRASE + 254 * 64] = 30; s[Song.PHRASE + 254 * 64 + 1] = i
        val e = Engine(s, 48000, 1); e.playPhrase(ch, 254, 0)
        val b = ShortArray(48000); e.render(b, 24000)
        System.arraycopy(own, 0, s.d, 0, own.size)
        return b
    }

    /** A wave sound with drawn waves, and a table that starts another table and a groove. */
    private fun rich() = Song().also { s ->
        s.resetInstr(9, Song.T_WAVE); s.setInstrName(9, "RICH")
        s[Song.INSTR + 9 * 16 + Song.I_SHAPE] = 7; s[Song.INSTR + 9 * 16 + Song.I_TABLE] = 12
        val r = Random(3); for (i in 0 until 512) s[Song.WAVE + 7 * 512 + i] = r.nextInt(16)
        val a = Song.TABLE + 12 * 96
        s[a + 1] = 7; s[a + 2] = Cmd.id('G'); s[a + 3] = 5; s[a + 6 + 2] = Cmd.id('A'); s[a + 6 + 3] = 20
        val b = Song.TABLE + 20 * 96
        s[b + 1] = 12; s[b + 6 + 1] = 3; s[b + 12 + 2] = Cmd.id('H'); s[b + 12 + 3] = 0
        s[Song.GROOVE + 5 * 16] = 3; s[Song.GROOVE + 5 * 16 + 1] = 9
    }

    @Test fun everyInstrumentMovesToAnotherSongUnchanged() {
        val songs = listOf(Song().also { Demo.fill(it) }) + Preset.builtIns("instr").map { n -> Song().also { assertTrue(Preset.loadInstr(it, 0, Preset.builtIn("instr", n)!!)) } }
        var n = 0
        for (from in songs + rich()) for (i in 0..63) {
            if (from.instrUntouched(i)) continue
            val to = Song(); Demo.fill(to); val old = Song(); Demo.fill(old)
            val ch = (0..3).first { Song.plays(it, from.instrType(i)) }; val at = to.freeInstr()
            assertTrue(Preset.loadInstr(to, at, Preset.ofInstr(from, i)))
            assertArrayEquals("${from.name} $i", hear(from, ch, i), hear(to, ch, at)); n++
            // Everything that the song already used is as it was.
            for (k in 0..63) if (!old.instrUntouched(k)) {
                val c = (0..3).first { Song.plays(it, old.instrType(k)) }
                assertArrayEquals(hear(old, c, k), hear(to, c, k))
            }
        }
        assertTrue("$n sounds", n > 30)
    }

    @Test fun fullSongsAndDamagedPresets() {
        val good = Preset.ofInstr(rich(), 9); val s = Song(); val other = rich(); var n = 0
        while (true) {
            // Each one is a little different, so that nothing can be shared.
            other[Song.WAVE + 7 * 512] = n and 15; other[Song.WAVE + 7 * 512 + 1] = n shr 4
            try { assertTrue(Preset.loadInstr(s, n + 1, Preset.ofInstr(other, 9))); n++ }
            catch (e: Preset.NoRoom) { assertTrue(e.message!!.length <= 20); break }
        }
        assertTrue("$n fit", n in 14..16)
        val was = s.d.copyOf(); val synth = Preset.ofSynth(rich(), 7)
        assertFalse(Preset.loadInstr(s, 1, good.copyOf(good.size / 2))); assertFalse(Preset.loadInstr(s, 1, ByteArray(30)))
        assertFalse(Preset.loadInstr(s, 1, synth)); assertFalse(Preset.loadSynth(s, 1, good)); assertFalse(Preset.loadSynth(s, 1, synth.copyOf(40)))
        assertArrayEquals(was, s.d)
        val r = Random(5)
        for (k in 0 until 3000) {
            val c = (if (k % 2 == 0) good else synth).copyOf(); c[8 + r.nextInt(c.size - 8)] = r.nextInt().toByte()
            val t = Song(); try { Preset.loadInstr(t, 0, c) } catch (e: Preset.NoRoom) {}; Preset.loadSynth(t, 0, c)
        }
    }

    private val s = Song().also { Demo.fill(it) }
    private val host = FakeHost()
    private val e = Engine(s, 48000, 1)
    private var now = 0L
    private val t = Tracker(s, e, host).also { it.clock = { now } }
    private fun tap(vararg b: Btn) { now += 1000; b.forEach { t.press(it) }; b.reversed().forEach { t.release(it) } }
    /** Touches the character at a column and row, twice when the cursor isn't there yet. */
    private fun touch(col: Int, row: Int) { now += 1000; t.tap(col * 8 + 4, row * 10 + 5) }
    private fun newSong() { t.goTo(Screen.FILES); repeat(2) { tap(Btn.DOWN) }; tap(Btn.A); assertEquals("UNTITLED", s.name) }

    @Test fun synthPresets() {
        t.goTo(Screen.SYNTH); s[Song.SYNTH + Song.SY_RES] = 9; Synth.generate(s, 0); s[Song.WAVE + 40] = 3   // one drawn spot
        val synth = s.d.copyOfRange(Song.SYNTH, Song.SYNTH + 16); val waves = s.d.copyOfRange(Song.WAVE, Song.WAVE + 512)
        touch(17, 15); touch(17, 15); assertEquals(setOf("synth TYPED"), host.presets.keys)
        newSong(); t.goTo(Screen.SYNTH); val before = s.d.copyOf()
        touch(17, 16); touch(17, 16); assertEquals(Screen.PRESETS, t.screen); t.draw(Pixels())
        t.press(Btn.A); val b = ShortArray(9600); e.render(b, 4800); assertTrue("heard while A is held", b.any { it > 500 }); t.release(Btn.A)
        assertEquals(Screen.SYNTH, t.screen)
        assertArrayEquals(synth, s.d.copyOfRange(Song.SYNTH, Song.SYNTH + 16)); assertArrayEquals(waves, s.d.copyOfRange(Song.WAVE, Song.WAVE + 512))
        t.undo(); assertArrayEquals(before, s.d)
    }

    @Test fun instrumentPresetsShowWhatFitsTheChannel() {
        for (type in 0..3) { val x = Song(); x.resetInstr(0, type); x.setInstrName(0, "N$type"); x[Song.INSTR + Song.I_FINE] = 9; host.presets["instr N$type"] = Preset.ofInstr(x, 0) }
        host.presets["instr BROKEN"] = ByteArray(9)
        newSong()
        for (type in 0..3) {
            t.goTo(Screen.INSTR); s.resetInstr(0, type)
            val shown = t.presetsFor(); assertTrue("BROKEN" in shown)
            assertEquals(when (type) { 0 -> listOf("N0"); 3 -> listOf("N3"); else -> listOf("N1", "N2") }, shown.filter { it.length == 2 })
        }
        // Loading sets the instrument on the screen, and changing it leaves the preset as it was.
        s.resetInstr(0, 1); s[Song.INSTR + 16] = 1; val used = s.d.copyOf(); val kept = host.presets["instr N1"]!!.copyOf()
        t.goTo(Screen.SONG); t.goTo(Screen.INSTR); tap(Btn.UP); tap(Btn.UP); repeat(2) { tap(Btn.RIGHT) }; tap(Btn.A)
        assertEquals(Screen.PRESETS, t.screen); tap(Btn.DOWN); tap(Btn.A)
        assertEquals(Screen.INSTR, t.screen); assertEquals("N1", s.instrName(0)); assertEquals(9, s[Song.INSTR + Song.I_FINE])
        s[Song.INSTR + Song.I_FINE] = 44; assertArrayEquals(kept, host.presets["instr N1"]); s[Song.INSTR + Song.I_FINE] = 9
        t.undo(); assertArrayEquals(used, s.d)
        // B+A deletes the user's own.
        t.goTo(Screen.INSTR); touch(17, 16); if (t.screen != Screen.PRESETS) touch(17, 16)
        assertEquals(Screen.PRESETS, t.screen); tap(Btn.B, Btn.A); assertFalse("instr BROKEN" in host.presets); assertEquals(4, host.presets.size)
        repeat(9) { tap(Btn.DOWN) }
    }

    /** Trying many presets doesn't use up the synths. */
    @Test fun tryingPresetsLeavesNothingBehind() {
        for (k in 0 until 40) { val x = rich(); x[Song.WAVE + 7 * 512] = k and 15; x[Song.WAVE + 7 * 512 + 1] = k shr 4; host.presets["instr P${10 + k}"] = Preset.ofInstr(x, 9) }
        newSong(); t.goTo(Screen.INSTR); s.resetInstr(0, Song.T_WAVE)
        for (k in 0 until 40) {
            t.goTo(Screen.INSTR); touch(17, 16); if (t.screen != Screen.PRESETS) touch(17, 16)
            repeat(k) { tap(Btn.DOWN) }; t.draw(Pixels()); tap(Btn.A); assertEquals(Screen.INSTR, t.screen)
            assertEquals("RICH", s.instrName(0)); assertEquals(k and 15, s[Song.WAVE + s[Song.INSTR + Song.I_SHAPE] * 512])
        }
        val blank = Song(); assertEquals(1, (0..15).count { b -> (0 until 512).any { s[Song.WAVE + b * 512 + it] != blank[Song.WAVE + b * 512 + it] } })
    }
}
