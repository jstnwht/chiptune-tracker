package app.chiptune.tracker

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

/** Each channel makes only its own kind of sound. */
class ChannelTest {
    private fun loudest(ch: Int, type: Int): Int {
        val s = Song(); s.resetInstr(0, type); s[Song.PHRASE] = 40; s[Song.PHRASE + 1] = 0
        val e = Engine(s, 48000, 1); e.playPhrase(ch, 0, 0)
        val b = ShortArray(9600); e.render(b, 4800)
        return b.maxOf { abs(it.toInt()) }
    }

    @Test fun channelsPlayOnlyTheirOwnType() {
        for (ch in 0..3) for (type in 0..3) {
            val want = when (ch) { 0, 1 -> type == Song.T_PULSE; 2 -> type == Song.T_WAVE || type == Song.T_KIT; else -> type == Song.T_NOISE }
            assertEquals("channel $ch type $type", want, loudest(ch, type) > 500)
        }
    }

    /** Follows every channel of a song and reports notes that the channel can't play. */
    private fun misfits(s: Song): List<String> {
        val out = sortedSetOf<String>()
        for (c in 0..3) for (r in 0..255) {
            val chain = s[Song.SONG + r * 4 + c]; if (chain == Song.NONE) continue
            for (k in 0..15) {
                val p = s[Song.CHAIN + (chain * 16 + k) * 2]; if (p == Song.NONE) continue
                for (q in 0..15) { val a = Song.PHRASE + (p * 16 + q) * 4
                    if (s[a] != 0 && !Song.plays(c, s.instrType(s[a + 1]))) out += "channel $c phrase $p" }
            }
        }
        return out.toList()
    }

    @Test fun theDemoFollowsTheRule() {
        assertEquals(emptyList<String>(), misfits(Song().also { Demo.fill(it) }))
    }

    @Test fun editorOnlyOffersFittingInstruments() {
        val s = Song(); val e = Engine(s, 48000, 1); val t = Tracker(s, e, FakeHost()); var now = 0L; t.clock = { now }
        fun tap(vararg b: Btn) { now += 1000; b.forEach { t.press(it) }; b.reversed().forEach { t.release(it) } }
        for (ch in 0..3) {
            t.goTo(Screen.SONG); if (ch > 0) tap(Btn.RIGHT)
            tap(Btn.A); t.press(Btn.A); t.release(Btn.A)               // a new chain
            t.goTo(Screen.CHAIN); tap(Btn.A); t.press(Btn.A); t.release(Btn.A)
            t.goTo(Screen.PHRASE); tap(Btn.A)
            val p = s[Song.CHAIN + s[Song.SONG + ch] * 32]
            assertNotEquals(0, s[Song.PHRASE + p * 64])
            assertTrue("channel $ch", Song.plays(ch, s.instrType(s[Song.PHRASE + p * 64 + 1])))
        }
    }

    @Test fun waveScreenHelpers() {
        val s = Song(); val e = Engine(s, 48000, 1); val t = Tracker(s, e, FakeHost()); val b = ShortArray(9600)
        t.goTo(Screen.WAVE)
        t.drawWave(4, 60, true); t.drawWave(120, 100, false)
        e.render(b, 4800); assertTrue("drawing is heard", b.maxOf { abs(it.toInt()) } > 500)
        t.endWave(); assertTrue(Synth.drawnOn(s, 0))
        t.press(Btn.DOWN); t.release(Btn.DOWN); t.press(Btn.DOWN); t.release(Btn.DOWN) // copy to all
        t.press(Btn.A); t.release(Btn.A)
        for (f in 1..15) for (i in 0..31) assertEquals(s[Song.WAVE + i], s[Song.WAVE + f * 32 + i])
        t.undo(); t.undo(); assertFalse(Synth.drawnOn(s, 0))
        e.render(b, 4800); e.render(b, 4800); assertTrue("quiet again", b.maxOf { abs(it.toInt()) } < 5)
    }

    /** The steps of a first song, with the sound running all along as it does on a phone. */
    @Test fun firstNoteInANewSong() {
        for (ch in 0..3) for (wait in listOf(1, 7, 50)) {
            val s = Song(); Demo.fill(s); val e = Engine(s, 48000, 1); val t = Tracker(s, e, FakeHost()); var now = 0L; t.clock = { now }
            val b = ShortArray(384)
            fun sound(): Int { var m = 0; repeat(wait) { e.render(b, 192); m = maxOf(m, b.maxOf { abs(it.toInt()) }) }; return m }
            fun tap(x: Btn): Int { t.press(x); val m = sound(); t.release(x); sound(); return m }
            sound()
            t.goTo(Screen.FILES); tap(Btn.DOWN); tap(Btn.DOWN); now += 1000; tap(Btn.A)
            assertEquals("UNTITLED", s.name)
            repeat(ch) { tap(Btn.RIGHT) }
            now += 1000; tap(Btn.A); tap(Btn.A)
            t.goTo(Screen.CHAIN); now += 1000; tap(Btn.A); tap(Btn.A)
            t.goTo(Screen.PHRASE); now += 1000
            val heard = tap(Btn.A)
            if (wait == 50) assertTrue("channel $ch is heard", heard > 500)
            t.goTo(Screen.SYNTH); tap(Btn.DOWN); t.press(Btn.A); tap(Btn.RIGHT); t.release(Btn.A); sound()
        }
    }

    @Test fun firstWavePreviewIsHeard() {
        val s = Song(); val e = Engine(s, 48000, 1); val b = ShortArray(384); e.render(b, 192)
        e.previewSynth(25, 0); var m = 0
        repeat(20) { e.render(b, 192); m = maxOf(m, b.maxOf { abs(it.toInt()) }) }
        assertTrue(m > 500)
    }
}
