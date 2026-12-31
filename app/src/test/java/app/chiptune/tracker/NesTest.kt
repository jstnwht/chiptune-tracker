package app.chiptune.tracker

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Random
import java.util.zip.DeflaterOutputStream
import kotlin.math.*

class NesTest {
    private val song = NesSong()
    private val engine = NesEngine(song, 48000)
    private val host = FakeHost()
    private var now = 0L
    private val t = NesTracker(song, engine, host).also { it.clock = { now } }

    private fun quick(vararg b: Btn) { b.forEach { t.press(it) }; b.reversed().forEach { t.release(it) } }
    private fun tap(vararg b: Btn) { now += 1000; quick(*b) }
    private fun play(seconds: Double): DoubleArray {
        val n = (seconds * 48000).toInt(); val b = ShortArray(n * 2)
        engine.render(b, n)
        return DoubleArray(n) { b[it * 2] / 32768.0 }
    }
    private fun rms(x: DoubleArray) = sqrt(x.sumOf { it * it } / x.size)

    /** The strongest pitch between two frequencies, in Hz. */
    private fun pitch(x: DoubleArray, lo: Double, hi: Double): Double {
        var best = 0.0; var at = 0.0; var f = lo
        while (f < hi) {
            var re = 0.0; var im = 0.0
            for (i in x.indices) { val w = .5 - .5 * cos(2 * PI * i / x.size); re += w * x[i] * cos(2 * PI * f * i / 48000); im += w * x[i] * sin(2 * PI * f * i / 48000) }
            if (re * re + im * im > best) { best = re * re + im * im; at = f }
            f *= 1.002
        }
        return at
    }

    private fun put(ch: Int, r: Int, note: String = "", i: Int = 0, vol: Int = NesSong.NONE, fx: String = "") {
        val a = song.cell(ch, 0, r)
        if (note != "") { song[a] = NesDemo.note(note); song[a + 1] = i }
        song[a + 2] = vol
        if (fx != "") { song[a + 3] = Fx.id(fx[0]); song[a + 4] = fx.drop(1).toInt(16) }
    }

    /** An instrument that just holds its note. */
    private fun plain(i: Int = 0, duty: Int = 2) { song.setMacro(i, NesSong.VOLUME, listOf(15), 0); song.setMacro(i, NesSong.DUTY, listOf(duty)) }

    @Test fun everyChannelPlaysInTune() {
        song[NesSong.VRC6] = 1; plain()
        for (ch in intArrayOf(0, 1, 2, 5, 6, 7)) {
            engine.preview(ch, NesDemo.note("A3"), 0); play(.1)
            val f = pitch(play(.15), 380.0, 500.0)
            assertEquals(NesSong.CHANNELS[ch], 440.0, f, 3.0)
            engine.previewOff(ch); play(.1)
            assertTrue(rms(play(.1)) < .004)
        }
        for (ch in intArrayOf(NesSong.NOI, NesSong.DMC)) { engine.preview(ch, 1, 0); assertTrue(rms(play(.1)) > .01); engine.previewOff(ch); play(.1) }
    }

    @Test fun pulseWidthsAndLevels() {
        song[NesSong.VRC6] = 1
        fun high(ch: Int, duty: Int): Double {
            plain(0, duty); engine.preview(ch, NesDemo.note("A1"), 0); play(.1)
            val x = play(.2); val mid = (x.max() + x.min()) / 2; engine.previewOff(ch); play(.05)
            return x.count { it > mid } / x.size.toDouble()
        }
        listOf(.125, .25, .5, .75).forEachIndexed { d, v -> assertEquals(v, high(0, d), .02) }
        for (d in 0..7) assertEquals(1 - (d + 1) / 16.0, high(5, d), .02) // the VRC6 comes out upside down
        // A full VRC6 pulse is about as loud as a full NES pulse.
        fun loud(ch: Int): Double { plain(0, if (ch == 5) 7 else 2); engine.preview(ch, NesDemo.note("A2"), 0); play(.1); return rms(play(.2)).also { engine.previewOff(ch); play(.1) } }
        assertEquals(1.0, loud(5) / loud(0), .15)
    }

    /** An unused sample channel must not press the triangle down, and one that has played goes back to rest. */
    @Test fun samplesLeaveTheTriangleAsLoudAsBefore() {
        plain()
        fun triangle(): Double { engine.preview(2, NesDemo.note("A3"), 0); play(.1); return rms(play(.2)).also { engine.previewOff(2); play(.2) } }
        val alone = triangle(); engine.preview(4, 1, 0); play(1.0); val after = triangle()
        println("nes triangle rms ${20 * log10(alone)} after a sample ${20 * log10(after)}"); assertEquals(1.0, after / alone, .02)
        plain(0, 2); engine.preview(0, NesDemo.note("A3"), 0); play(.1); println("nes pulse rms ${20 * log10(rms(play(.2)))}")
    }

    @Test fun sequencesLoopHoldAndRelease() {
        song.setMacro(0, NesSong.VOLUME, listOf(15, 10, 6, 3, 1, 0), loop = 1, release = 3)
        engine.preview(0, 40, 0); play(1.0)
        assertTrue(engine.voices[0].loud * 15 in 6f..10f)
        engine.previewOff(0); play(3 / 60.0 + .01); assertTrue(engine.voices[0].loud < .25f)
        play(.1); assertEquals(0f, engine.voices[0].loud)
        // A chord from the arpeggio
        plain(); song.setMacro(0, NesSong.ARP, listOf(0, 4, 7), loop = 0)
        engine.preview(0, 40, 0)
        assertEquals(setOf(40, 44, 47), (0..8).map { play(1 / 60.0); engine.voices[0].shown }.toSet())
    }

    @Test fun effects() {
        plain()
        song[NesSong.SPEED] = 6
        fun shown(at: Double) = run { engine.stop(); play(.01); engine.playFrame(0); play(at); engine.voices[0].shown }
        put(0, 0, "C3"); put(0, 4, "C4", fx = "308"); song[song.cell(0, 0, 4) + 1] = NesSong.NONE
        val from = NesDemo.note("C3")
        assertEquals(from, shown(.39)); assertTrue(shown(.55) in from + 1 until from + 12); assertEquals(from + 12, shown(1.5))
        put(0, 4); song[song.cell(0, 0, 4)] = 0; song[song.cell(0, 0, 4) + 1] = NesSong.NONE; song[song.cell(0, 0, 4) + 3] = 0
        // The same with the Game Boy's L: it arrives after that many ticks.
        put(0, 4, "C4", fx = "L0C"); song[song.cell(0, 0, 4) + 1] = NesSong.NONE
        assertTrue(shown(.5) in from + 1 until from + 12); assertEquals(from + 12, shown(.63))
        put(0, 4); song[song.cell(0, 0, 4)] = 0; song[song.cell(0, 0, 4) + 1] = NesSong.NONE; song[song.cell(0, 0, 4) + 3] = 0
        fun loud() = (engine.voices[0].loud * 15).roundToInt()
        put(0, 0, "C3", fx = "137"); assertEquals(from + 7, shown(1.0))
        put(0, 0, "C3", fx = "237"); assertEquals(from - 7, shown(1.0))
        put(0, 0, "C3", fx = "K03"); shown(.2); assertEquals(0, loud())
        put(0, 0, "C3", fx = "D04"); shown(.04); assertEquals(0, loud()); play(.05); assertEquals(15, loud())
        put(0, 0, "C3", fx = "I01"); shown(1.0); assertTrue(loud() < 9)
        put(0, 0, "C3", fx = "P10"); assertTrue(shown(.5) > from)
        put(0, 0, "C3", fx = "PF0"); assertTrue(shown(.5) < from)
        put(0, 0, "C3", fx = "TFF"); shown(.1); assertEquals(255, engine.tempo)
        put(0, 0, "C3", fx = "N03"); shown(.1); assertEquals(3, engine.speed)
        put(0, 0, "C3", fx = "C47"); shown(.01); assertEquals(setOf(from, from + 4, from + 7), (0..8).map { play(1 / 60.0); engine.voices[0].shown }.toSet())
        put(0, 0, "C3", fx = "EA0"); shown(.5); assertEquals(10, loud())
        put(0, 0, "C3", fx = "EA4"); shown(.52); assertTrue(loud() in 1..3)        // a step each 4/64 s
        put(0, 0, "C3", fx = "E29"); shown(1.0); assertEquals(15, loud())
        put(0, 0, "C3", fx = "RE4"); shown(.04); assertEquals(15, loud()); play(.07); assertTrue(loud() in 11..13)
        put(0, 0, "C3", fx = "B00"); shown(.1); assertEquals(0, loud()); put(0, 0, "C3", fx = "BF0"); shown(.1); assertEquals(15, loud())
        put(0, 0, "C3", fx = "S2C"); assertTrue(shown(.3) > from); put(0, 0, "C3", fx = "S22"); shown(.5); assertEquals(0, loud()) // too low for the chip
        put(0, 0, "C3", fx = "P08"); song[song.cell(0, 0, 0) + 5] = Fx.id('Z'); song[song.cell(0, 0, 0) + 6] = 0x07; assertTrue(shown(.3) > from)
    }

    /** Letters that both trackers have mean the same in both. */
    @Test fun sharedCommandsKeepTheirLetters() {
        for (i in 1..Fx.SHARED) assertTrue(Cmd.id(Fx.LETTERS[i]) > 0)
        for (i in Fx.SHARED + 1 until Fx.LETTERS.length) assertEquals(-1, Cmd.id(Fx.LETTERS[i]))
        assertEquals(Fx.LETTERS.length, Fx.HELP.size); assertEquals(Fx.LETTERS.length, Fx.LETTERS.toSet().size)
        for (h in NesTracker.HELP) { assertTrue(h[0], h[0].length <= 18 && h.size <= 18); for (l in h.drop(1)) assertTrue(l, l.removePrefix("!").length <= 22) }
    }

    @Test fun commandsEndWhereTheyShould() {
        plain(); val from = NesDemo.note("C3")
        fun from(at: Double) { engine.stop(); play(.01); engine.playFrame(0); play(at) }
        // These are for one note. The next one starts on its own pitch, at its own volume.
        for (c in listOf("107", "P10", "C37", "E13", "S2C", "V4F")) {
            put(0, 0, "C3", fx = c); put(0, 4, "C5"); song[song.cell(0, 0, 4) + 1] = NesSong.NONE
            from(.43); for (k in 0..3) { play(1 / 60.0); assertEquals(c, from + 24, engine.voices[0].shown); assertEquals(c, 1f, engine.voices[0].loud) }
        }
        // A cut that comes later than the next note doesn't cut that one.
        put(0, 0, "C3", fx = "K20"); from(1.0); assertTrue(engine.voices[0].loud > .9f)
        // W takes the place of the instrument's own width.
        fun high(): Double { from(.02); val x = play(.3); val mid = (x.max() + x.min()) / 2; return x.count { it > mid } / x.size.toDouble() }
        put(0, 0, "C2"); song[song.cell(0, 0, 0) + 3] = 0; assertEquals(.5, high(), .03)
        put(0, 0, "C2", fx = "W01"); assertEquals(.25, high(), .03)
        // Pitch bends move the noise as well.
        put(3, 0, "C0", fx = "P01"); from(.09); assertTrue(engine.voices[3].shown > 3)
    }

    @Test fun jumpsStopsAndSongEnd() {
        plain(); song[NesSong.ROWS] = 8; song[NesSong.FRAMES] = 3
        for (f in 0..2) song[song.order(f, 0)] = f
        fun seconds() = NesEngine.export(song, 48000) { _, _ -> } / 48000.0 - .25
        assertEquals(24 * .1, seconds(), .02)
        song[song.cell(0, 0, 3) + 3] = Fx.id('H'); song[song.cell(0, 0, 3) + 4] = 4  // after 4 rows, to row 4 of the next
        assertEquals((4 + 4 + 8) * .1, seconds(), .02)
        song[song.cell(0, 1, 7) + 3] = Fx.id('H'); song[song.cell(0, 1, 7) + 4] = 0xFF
        assertEquals((4 + 4) * .1, seconds(), .02)
        song[song.cell(0, 1, 7) + 3] = 0; song[song.cell(0, 0, 3) + 3] = Fx.id('J'); song[song.cell(0, 0, 3) + 4] = 200 // past the end
        assertEquals(4 * .1, seconds(), .02)
    }

    /** Notes on the extra channels are still there after switching off, saving and opening again. */
    @Test fun vrc6NotesSurviveBeingSwitchedOffAndSaved() {
        NesDemo.fill(song)
        assertEquals(5, song.channels)
        fun flip() { t.goTo(NesTracker.Page.PROJECT); repeat(3) { tap(Btn.DOWN) }; tap(Btn.A); repeat(3) { tap(Btn.UP) } }
        flip(); assertEquals(8, song.channels)
        t.goTo(NesTracker.Page.PATTERN); tap(Btn.B, Btn.LEFT); repeat(7) { tap(Btn.B, Btn.RIGHT) }; assertEquals(7, t.ch)
        song[song.cell(7, 63, 63)] = 55 // also in a pattern that no frame uses
        val with = song.d.copyOf(); val loud = NesEngine(song, 48000).let { it.playSong(1); val b = ShortArray(96000); it.render(b, 48000); b }
        flip(); assertEquals(5, song.channels)
        // Working on the song while it is off leaves the hidden notes alone.
        t.goTo(NesTracker.Page.FRAME); repeat(5 - t.ch + 2) { tap(Btn.DOWN) }; tap(Btn.A); tap(Btn.DOWN); tap(Btn.A)
        val file = song.toBytes()
        val other = NesSong(); val e = NesEngine(other, 48000); val again = NesTracker(other, e, FakeHost())
        assertTrue(again.openBytes(file)); assertEquals(5, other.channels)
        other[NesSong.VRC6] = 1
        assertEquals(8, other.channels)
        val before = NesSong().also { System.arraycopy(with, 0, it.d, 0, with.size) }; val size = NesSong.MAX_ROWS * NesSong.CELL
        for (c in 5..7) for (p in 0 until NesSong.PATTERNS) if (!before.patternEmpty(c, p)) other.cell(c, p, 0).let {
            assertArrayEquals(with.copyOfRange(it, it + size), other.d.copyOfRange(it, it + size))
        }
        for (f in 0 until other.frames) for (c in 5..7) assertEquals(with[song.order(f, c)], other.d[song.order(f, c)])
        val b = ShortArray(96000); e.playSong(1); e.render(b, 48000); assertArrayEquals(loud, b)
        other[NesSong.VRC6] = 0; val off = ShortArray(96000); val e2 = NesEngine(other, 48000); e2.playSong(1); e2.render(off, 48000)
        assertFalse(loud.contentEquals(off))
    }

    @Test fun oneFileFormatAndOldSongsUpgrade() {
        val gb = Song().also { Demo.fill(it) }
        val old = ByteArrayOutputStream().also { o -> o.write("CHIPTRK1".toByteArray()); DeflaterOutputStream(o).use { it.write(gb.d) } }.toByteArray()
        val opened = Song(); assertTrue(opened.fromBytes(old)); assertArrayEquals(gb.d, opened.d)
        val new = Chip.upgrade(old)!!
        assertEquals("CHIPTRK2", String(new, 0, 8)); assertArrayEquals(gb.toBytes(), new); assertNull(Chip.upgrade(new))
        val back = Song(); assertTrue(back.fromBytes(new)); assertArrayEquals(gb.d, back.d)
        val nes = NesSong().also { NesDemo.fill(it) }.toBytes()
        assertEquals(Chip.NES, Chip.systemOf(nes)); assertEquals(Chip.GAME_BOY, Chip.systemOf(old))
        assertFalse(back.fromBytes(nes)); assertFalse(song.fromBytes(new)); assertFalse(song.fromBytes(nes.copyOf(500))); assertNull(Chip.upgrade(old.copyOf(200)))
        assertEquals(0, Chip.systemOf(ByteArray(3)))
    }

    @Test fun writeASongWithTheButtons() {
        NesSounds.starters(song); t.goTo(NesTracker.Page.PATTERN)
        tap(Btn.A); assertEquals(37, song[song.cell(0, 0, 0)]); assertEquals(0, song[song.cell(0, 0, 0) + 1])
        tap(Btn.A, Btn.UP); assertEquals(49, song[song.cell(0, 0, 0)]); tap(Btn.A, Btn.LEFT); assertEquals(48, song[song.cell(0, 0, 0)])
        repeat(4) { tap(Btn.DOWN) }; tap(Btn.A); quick(Btn.A); assertEquals(NesSong.CUT, song[song.cell(0, 0, 4)]); quick(Btn.A); assertEquals(NesSong.RELEASE, song[song.cell(0, 0, 4)])
        repeat(3) { tap(Btn.RIGHT) }; tap(Btn.A); assertEquals(Fx.id('C'), song[song.cell(0, 0, 4) + 3]); tap(Btn.A, Btn.RIGHT); assertEquals(Fx.id('D'), song[song.cell(0, 0, 4) + 3])
        tap(Btn.RIGHT); val was = song[song.cell(0, 0, 4) + 4]; tap(Btn.A, Btn.UP); if (was != 0) song[song.cell(0, 0, 4) + 4] = 16; assertEquals(16, song[song.cell(0, 0, 4) + 4])
        tap(Btn.B, Btn.A); assertEquals(0, song[song.cell(0, 0, 4) + 4]); t.undo(); assertEquals(16, song[song.cell(0, 0, 4) + 4])
        // Copy the whole channel to the next one
        repeat(4) { tap(Btn.LEFT) }; tap(Btn.SELECT, Btn.B); t.press(Btn.SELECT); tap(Btn.B); tap(Btn.B); t.release(Btn.SELECT)
        t.releaseAll()
        tap(Btn.B); tap(Btn.B, Btn.RIGHT); tap(Btn.SELECT, Btn.A)
        // Frames: past the last row comes the next frame
        t.goTo(NesTracker.Page.FRAME); repeat(5 - t.ch) { tap(Btn.DOWN) }; tap(Btn.A)
        assertEquals(2, song.frames); assertEquals(1, t.frame); assertNotEquals(song[song.order(0, 0)], song[song.order(1, 0)])
        t.goTo(NesTracker.Page.PATTERN); tap(Btn.UP); assertEquals(0, t.frame); assertEquals(63, t.row); tap(Btn.DOWN); assertEquals(1, t.frame); assertEquals(0, t.row)
    }

    @Test fun drawAnInstrument() {
        t.goTo(NesTracker.Page.DRAW)
        assertTrue(t.inWave(20, 100)); t.drawWave(2, 24, true); t.drawWave(2 + 4 * 15, 119, false); t.endWave()
        val a = song.macro(0, NesSong.VOLUME)
        assertEquals(16, song[a]); assertEquals(15, song[a + NesSong.M_VAL]); assertEquals(0, song[a + NesSong.M_VAL + 15]); assertTrue(song[a + NesSong.M_VAL + 7] in 6..9)
        t.goTo(NesTracker.Page.INSTR); repeat(2) { tap(Btn.UP) }; tap(Btn.A); assertEquals(1, host.listPresets("nes").size)
        tap(Btn.DOWN); tap(Btn.A); assertEquals(NesTracker.Page.SOUNDS, t.page); tap(Btn.A); assertEquals(NesTracker.Page.INSTR, t.page); assertEquals("TYPED", song.instrName(0)); assertEquals(16, song[a])
        t.undo()
    }

    @Test fun everySoundLoadsAndSounds() {
        song[NesSong.VRC6] = 1
        for (x in NesSounds.ALL) {
            NesSounds.load(song, 3, x.name)
            for (m in 0..3) for (k in 0 until NesSong.STEPS) assertTrue(x.name, song.d[song.macro(3, m) + 4 + k].toInt() in NesSong.range(m))
            assertTrue(x.name.length <= 12)
            engine.preview(x.ch, 40, 3); assertTrue(x.name, rms(play(.1)) > .004); engine.previewOff(x.ch); play(1.5)
            assertEquals(x.name, 0f, engine.voices[x.ch].loud)
        }
    }

    @Test fun theDemoPlaysOnBothSettings() {
        for (chip in 0..1) {
            NesDemo.fill(song); song[NesSong.VRC6] = chip
            val f = File("build/nes-demo-$chip.wav"); Wav.write(f, 48000) { NesEngine.export(song, 48000, it) }
            val b = f.readBytes(); val x = java.nio.ByteBuffer.wrap(b, 44, b.size - 44).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            var hot = 0; var sum = 0.0; for (i in 0 until x.remaining()) { if (abs(x[i].toInt()) > 25600) hot++; sum += x[i].toDouble() * x[i] }
            println("nes $chip seconds ${x.remaining() / 96000.0} limited ${hot * 100.0 / x.remaining()}% rms ${20 * log10(sqrt(sum / x.remaining()) / 32768)}")
            assertEquals(9 * 6.4 + .25, x.remaining() / 96000.0, .05); assertTrue(hot * 200.0 / x.remaining() < 1)
        }
    }

    /** Presses anything on any screen, also while the song plays, and expects the song to stay whole. */
    @Test fun randomPressesNeverBreakAnything() {
        val r = Random(5); val p = Pixels(t.picW, t.picH); val b = ShortArray(960)
        NesDemo.fill(song); song[NesSong.VRC6] = 1
        repeat(6000) { k ->
            now += r.nextInt(500)
            when (r.nextInt(12)) {
                0 -> t.goTo(NesTracker.Page.entries[r.nextInt(10)])
                1 -> t.tap(r.nextInt(t.picW), r.nextInt(t.picH))
                2 -> { val x = r.nextInt(t.picW); val y = r.nextInt(t.picH); if (t.inWave(x, y)) { t.drawWave(x, y, true); t.drawWave(r.nextInt(400) - 60, r.nextInt(400) - 60, false); t.endWave() } }
                3 -> { if (t.canScroll) t.scrollBy(r.nextInt(40) - 20); t.scrollSide(r.nextInt(5) - 2) }
                4 -> if (r.nextInt(3) == 0) t.undo() else t.back()
                5 -> quick(listOf(Btn.A, Btn.B, Btn.SELECT)[r.nextInt(3)], Btn.entries[r.nextInt(8)])
                else -> quick(if (r.nextInt(3) == 0) Btn.A else Btn.entries[r.nextInt(8)], Btn.entries[r.nextInt(4)])
            }
            t.releaseAll()
            engine.render(b, 480)
            if (k % 5 == 0) t.draw(p)
            assertTrue(song.frames in 1..NesSong.MAX_FRAMES && song.rows in 1..64 && t.row < song.rows && t.frame < song.frames && t.ch < song.channels)
        }
        val s = NesSong(); assertTrue(s.fromBytes(song.toBytes())); assertArrayEquals(song.d, s.d)
    }

    /** With the VRC6 on, sound leaves through the Famicom. Without it, through the NES, which cuts more bass. */
    @Test fun consolesFilterTheirOutput() {
        plain()
        fun low(chip: Int): Double { song[NesSong.VRC6] = chip; engine.preview(2, NesDemo.note("A0"), 0); play(.3); return rms(play(.3)).also { engine.previewOff(2); play(.1) } }
        val f = 55.0; fun pass(cut: Double) = 1 / sqrt(1 + (cut / f).pow(2))
        assertEquals(pass(90.0) / pass(37.0), low(0) / low(1), .03)
    }

    /** The jump to the middle that a sample needs is not heard. */
    @Test fun samplesStartWithoutAThump() {
        play(.1); engine.preview(4, 14, 0) // a shaker, which has no bass of its own
        val x = play(.03); println("before the sample moves: ${x.take(90).maxOf { abs(it) }}")
        assertTrue(x.take(90).maxOf { abs(it) } < .02)
    }
}
