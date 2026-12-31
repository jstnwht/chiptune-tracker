package app.chiptune.tracker

import org.junit.Assert.*
import org.junit.Test
import java.util.Random
import kotlin.math.*
import app.chiptune.tracker.SidSong.Companion as S

class SidTest {
    private val song = SidSong()
    private val engine = SidEngine(song, 48000, 1)
    private val host = FakeHost()
    private var now = 0L
    private val t = SidTracker(song, engine, host).also { it.clock = { now } }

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
        if (note != "") { song[a] = SidDemo.note(note); song[a + 1] = ins }
        if (cmd != "") { song[a + 2] = SidCmd.id(cmd[0]); song[a + 3] = cmd.drop(1).toInt(16) }
    }
    private fun voice(i: Int, wave: Int) { song.resetInstr(i, S.T_VOICE); val a = S.INSTR + i * S.ISIZE; song[a + S.I_WAVE] = wave; song[a + S.I_SUSTAIN] = 15; song[a + S.I_RELEASE] = 0 }

    /** The chip against samples from reSIDfp in Furnace: every kind of wave, sync, ring modulation, envelopes and the filter's types. */
    @Test fun chipMatchesTheReference() {
        val script = "24=31 1=28 0=77 5=41 6=166 3=6 4=65 8=40 12=9 13=240 11=19 15=50 19=8 20=200 18=129 22=70 23=163 c20000 4=53 11=81 10=8 18=23 24=111 22=120 c20000 4=64 11=99 18=128 24=47 c20000"
        val known = listOf(intArrayOf(-13219, -11590, -7423, -16105, -7389, -9300, -16375, -15048, -5856, -18769, -17908, -3717, -16287, -3051, -246, -1678, -3033, 1029, 798, -342, -2293, -3775, -4200, -280, 756, 928, 406, 3112, -1122, -3108, -949, 2086, -3639, -279, -450, 1491, -258, 1369, 522, -1210),
            intArrayOf(-7407, -8052, -2685, -9925, 235, -1695, -11345, -8230, 1887, -13067, -12782, 600, -10245, -7442, -3680, -6125, -7250, -3567, -3072, -3030, -4622, -8950, -8117, -4505, -3375, -3222, -4557, -2287, -6030, -7180, -6247, -2422, -7245, -5535, -5427, -2832, -5605, -3627, -3340, -6140))
        for (model in 0..1) {
            val c = Sid(model == 0, 0f); var n = 0
            for (l in script.split(' ')) if (l[0] == 'c') repeat(l.drop(1).toInt()) {
                val v = c.clock() * (if (model == 0) 3 else 5) / 2; n++
                if (n % 1500 == 0 && n < 60000) assertEquals("chip $model at $n", known[model][n / 1500 - 1].toDouble(), v.toDouble(), 8.0)
            } else l.split('=').let { c.write(it[0].toInt(), it[1].toInt()) }
        }
    }

    @Test fun everyVoicePlaysInTuneOnBothChips() {
        for (i in 0..2) voice(i, 1 shl i); voice(3, 8); song.resetInstr(4, S.T_KIT)
        for (model in 0..1) {
            song[S.MODEL] = model
            for (ch in 0..2) for (i in 0..2) {
                engine.preview(ch, SidDemo.note("A-5"), i); play(.15); val x = play(.2)
                assertEquals("$model $ch $i", 440.0, pitch(x, 380.0, 500.0), 2.0); assertTrue("$model $ch $i ${rms(x)}", rms(x) in .03..0.35)
                engine.previewOff(ch); play(.3); assertTrue(rms(play(.1)) < .004)
            }
            engine.preview(1, 60, 3); play(.1); assertTrue(rms(play(.1)) > .02); engine.previewOff(1); play(.4)
            // Drums come out of the volume control. An instrument for another channel is silent.
            engine.preview(3, 33, 4); assertTrue("$model ${rms(play(.1))}", rms(play(.05)) > .01); play(1.0); assertTrue(rms(play(.1)) < .004)
            engine.preview(0, 40, 4); play(.05); assertTrue(rms(play(.1)) < .004)
        }
    }

    private fun first(vararg rows: Pair<Int, String>, note: String = "A-5", wait: Double = .3): DoubleArray {
        for (r in 0..15) for (k in 0..3) song[S.PHRASE + r * 4 + k] = if (k == 1) S.NONE else 0
        put(0, 0, note); for ((r, c) in rows) put(0, r, cmd = c)
        engine.playPhrase(0, 0, 0); play(wait); val x = play(.1); engine.stop(); play(.05); return x
    }

    @Test fun commandsWork() {
        voice(0, 2); song[S.MODEL] = 1
        val plain = first(); assertEquals(440.0, pitch(plain, 200.0, 900.0), 3.0)
        assertTrue(pitch(first(0 to "P10"), 440.0, 900.0) > 470)
        assertTrue(rms(first(0 to "K03")) < .002)
        assertTrue(rms(first(0 to "E50")) < rms(plain) * .5); assertTrue(rms(first(0 to "M05")) < rms(plain) * .5)
        fun highs(x: DoubleArray) = (4..12).sumOf { power(x, 440.0 * it) } / power(x, 440.0)
        // The filter on every voice, dark and open
        val dark = first(0 to "J17", 1 to "N10"); val opened = first(0 to "J17", 1 to "N10", 2 to "U7F", 3 to "U70")
        assertTrue("${highs(plain)} ${highs(dark)} ${highs(opened)}", highs(dark) < highs(plain) * .1 && highs(opened) > highs(dark) * 10)
        song[S.INSTR + S.I_FILTER] = 1; song[S.INSTR + S.I_CUTOFF] = 16; song[S.INSTR + S.I_FEND] = 250; song[S.INSTR + S.I_FTIME] = 120
        val early = first(wait = .04); assertTrue("${highs(early)} ${highs(first(wait = 2.6))}", highs(first(wait = 2.6)) > highs(early) * 5); song[S.INSTR + S.I_FILTER] = 0
        // A square has no second overtone, and a narrow pulse has.
        fun second(x: DoubleArray) = power(x, 880.0) / power(x, 440.0)
        assertTrue(second(first(0 to "W04")) < .02); assertTrue(second(first(0 to "W04", 1 to "Q20")) > .2); assertTrue(second(first(0 to "W04", 1 to "S0A")) > .05)
        // The slide, the attack and a chord
        put(0, 1, "A-6", cmd = "L02"); engine.playPhrase(0, 0, 0); play(.3); assertEquals(880.0, pitch(play(.1), 700.0, 1000.0), 6.0); engine.stop(); play(.05)
        song[S.INSTR + S.I_VIB] = 0
        assertTrue(rms(first(0 to "I90", wait = .04)) < rms(first(wait = .04)) * .6)
        assertTrue(power(first(0 to "C70"), 659.3) > power(plain, 659.3) * 10)
    }

    @Test fun notesStartOnTime() {
        // A long decay and then a new note: the chip's timer would miss its turn without the reset before the note.
        voice(0, 4); for ((k, v) in listOf(S.I_DECAY to 10, S.I_SUSTAIN to 8, S.I_RELEASE to 9)) song[S.INSTR + k] = v
        for (r in 0..15) { put(0, r, if (r % 4 == 0) "A-5" else "") }
        song[S.TEMPO] = 125
        for (hard in 0..1) {
            song[S.INSTR + S.I_HARD] = hard; engine.playPhrase(0, 0, 0)
            var late = 0
            play(.034); for (n in 0 until 40) { val x = play(.02); play(.46); if (rms(x) < .02) late++ } // a note every 0.48 seconds
            if (hard == 1) assertEquals(0, late)
            engine.stop(); play(.3)
        }
    }

    @Test fun demoPlaysThroughWithoutOverload() {
        SidDemo.fill(song)
        var over = 0; var n = 0
        SidEngine.export(song, 48000) { b, k -> n += k; for (i in 0 until k * 2) if (abs(b[i].toInt()) > 25600) over++ }
        assertEquals(62.4, n / 48000.0, 1.0); assertTrue("$over", over < n / 100)
    }

    @Test fun filesKeepEverythingAndRefuseOtherSystems() {
        SidDemo.fill(song); val b = song.toBytes()
        assertEquals(Chip.C64, Chip.systemOf(b))
        val u = SidSong(); assertTrue(u.fromBytes(b)); assertTrue(u.same(song.moment()))
        assertFalse(u.fromBytes(Song().toBytes())); assertFalse(u.fromBytes(NesSong().toBytes())); assertFalse(u.fromBytes(b.copyOf(100)))
        assertFalse(Song().fromBytes(b)); assertFalse(NesSong().fromBytes(b)); assertFalse(GenSong().fromBytes(b)); assertFalse(t.openBytes(Song().toBytes()))
        // Nonsense in a file is made safe.
        val r = Random(2); repeat(20) { song.noise(r); assertTrue(u.fromBytes(song.toBytes())); val e = SidEngine(u, 48000, 1); e.playSong(0); e.render(ShortArray(9600), 4800) }
    }

    @Test fun everyPresetLoadsAndSounds() {
        for (n in SidPreset.NAMES) {
            song.clear(); assertTrue(SidPreset.load(song, 5, SidPreset.builtIn(n)!!))
            val type = song.instrType(5); val ch = (0..3).first { S.plays(it, type) }
            engine.preview(ch, 37, 5); assertTrue(n, rms(play(.3)) > .002); engine.previewOff(ch); play(.5)
            // Saved and loaded again, it is the same sound.
            val again = SidPreset.of(song, 5); val o = SidSong(); assertTrue(SidPreset.load(o, 0, again)); assertArrayEquals(n, again, SidPreset.of(o, 0))
        }
        assertFalse(SidPreset.load(song, 0, ByteArray(9))); assertFalse(SidPreset.load(song, 0, SidPreset.builtIn("BASS")!!.copyOf(40)))
        assertNull(SidPreset.typeOf(Preset.ofInstr(Song(), 0)))
    }

    @Test fun writingASongWithButtons() {
        tap(Btn.A); quick(Btn.A)                                       // a new chain on FM1
        t.goTo(SidTracker.Page.CHAIN); tap(Btn.A); quick(Btn.A)
        t.goTo(SidTracker.Page.PHRASE); tap(Btn.A)
        assertNotEquals(0, song[S.PHRASE]); assertEquals(0, song[S.PHRASE + 1])
        tap(Btn.START); assertTrue(rms(play(.2)) > .01); tap(Btn.START); play(.1)
        // A drum kit appears by itself on the channel for samples, and it has no screens for waves or filters.
        t.goTo(SidTracker.Page.SONG); repeat(5) { tap(Btn.RIGHT) }; tap(Btn.A); quick(Btn.A); t.goTo(SidTracker.Page.CHAIN); tap(Btn.A); quick(Btn.A); t.goTo(SidTracker.Page.PHRASE); tap(Btn.A)
        val p = song[S.CHAIN + song[S.SONG + 3] * 32]; assertEquals(S.T_KIT, song.instrType(song[S.PHRASE + p * 64 + 1]))
        t.goTo(SidTracker.Page.INSTR); t.goTo(SidTracker.Page.SHAPE); tap(Btn.A); assertEquals(SidTracker.Page.INSTR, t.screen)
        repeat(100) { t.undo() }; assertTrue(song.same(SidSong().moment()))
    }

    @Test fun presetsFillTheInstrumentOnTheScreen() {
        t.goTo(SidTracker.Page.INSTR); quick(Btn.B, Btn.RIGHT)
        assertEquals(1, t.instr); assertTrue("BASS" in t.presetsFor()); assertFalse("DRUM KIT" in t.presetsFor())
        t.goTo(SidTracker.Page.PRESETS); tap(Btn.A)
        assertEquals(SidTracker.Page.INSTR, t.screen); assertEquals("BASS", song.instrName(1)); assertEquals("", song.instrName(0))
    }

    @Test fun fingersShapeTheSound() {
        t.goTo(SidTracker.Page.INSTR); t.goTo(SidTracker.Page.SHAPE); val a = S.INSTR
        fun drag(x: Int, y: Int, x2: Int, y2: Int) { assertTrue(t.inWave(x, y)); t.drawWave(x, y, true); t.drawWave(x2, y2, false); t.endWave() }
        drag(80, 30, 45, 30); assertEquals(63, song[a + S.I_WIDTH])
        drag(5, 61, 30, 61); assertEquals(10, song[a + S.I_ATTACK])
        t.goTo(SidTracker.Page.FILTER); drag(80, 60, 87, 104); assertEquals(1, song[a + S.I_FILTER]); assertEquals(128, song[a + S.I_CUTOFF]); assertEquals(0, song[a + S.I_RESO])
        repeat(3) { t.undo() }; assertTrue(song.same(SidSong().moment()))
    }

    /** Presses, touches and plays at random, with random song data, looking for crashes. */
    @Test fun survivesRandomUse() {
        val r = Random(4); val p = Pixels(); val buf = ShortArray(1024)
        for (round in 0 until 40) {
            if (round % 4 == 0) { song.noise(r); song.fromBytes(song.toBytes()) } else if (round % 4 == 2) SidDemo.fill(song)
            repeat(150) {
                now += r.nextInt(600)
                when (r.nextInt(12)) {
                    0 -> t.tap(r.nextInt(178), r.nextInt(200))
                    1 -> { val x = r.nextInt(178); val y = r.nextInt(200); if (t.inWave(x, y)) { t.drawWave(x, y, true); t.drawWave(r.nextInt(178), r.nextInt(200), false); t.endWave() } }
                    2 -> t.goTo(SidTracker.Page.entries[r.nextInt(13)])
                    3 -> { t.scrollBy(r.nextInt(9) - 4) }
                    4 -> t.undo()
                    else -> { repeat(1 + r.nextInt(3)) { t.press(Btn.entries[r.nextInt(8)]) }; t.releaseAll() }
                }
                t.draw(p); engine.render(buf, 64)
            }
        }
    }
}
