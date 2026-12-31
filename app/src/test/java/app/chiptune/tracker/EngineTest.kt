package app.chiptune.tracker

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.math.*

class EngineTest {
    private val rate = 48000

    private fun note(s: Song, row: Int, n: Int, i: Int = 0, c: Char = '-', v: Int = 0, phrase: Int = 0) {
        val a = Song.PHRASE + (phrase * 16 + row) * 4
        s[a] = n; s[a + 1] = i; s[a + 2] = Cmd.id(c); s[a + 3] = v
    }

    private fun plain(type: Int = 0) = Song().apply {
        resetInstr(0, type)
        if (type != Song.T_WAVE && type != Song.T_KIT) this[Song.INSTR + Song.I_ENV] = 0xF0
    }

    private fun play(s: Song, seconds: Double, ch: Int = 0, f: (Engine) -> Unit = { it.playPhrase(ch, 0, 0) }): DoubleArray {
        val e = Engine(s, rate, 1); f(e)
        val n = (seconds * rate).toInt(); val b = ShortArray(n * 2); e.render(b, n)
        return DoubleArray(n) { b[it * 2] / 32768.0 }
    }

    /** Strength of one frequency (a single Fourier bin with a Hann window). */
    private fun power(x: DoubleArray, hz: Double, from: Double, len: Double): Double {
        val a = (from * rate).toInt(); val n = (len * rate).toInt()
        var re = 0.0; var im = 0.0
        for (i in 0 until n) {
            val w = 0.5 - 0.5 * cos(2 * PI * i / n); val p = 2 * PI * hz * i / rate
            re += x[a + i] * w * cos(p); im += x[a + i] * w * sin(p)
        }
        return hypot(re, im) / n
    }

    private fun pitch(x: DoubleArray, from: Double, len: Double): Double =
        (0..1000).map { 50 * 2.0.pow(it / 150.0) }.maxByOrNull { power(x, it, from, len) }!!

    private fun rms(x: DoubleArray, from: Double, len: Double): Double {
        val a = (from * rate).toInt(); val n = (len * rate).toInt()
        return sqrt((a until a + n).sumOf { x[it] * x[it] } / n)
    }

    private fun near(want: Double, got: Double) = assertTrue("wanted $want Hz, got $got", abs(got / want - 1) < 0.012)

    @Test fun namesTheSoundingNote() {
        val s = plain(); s[Song.TEMPO] = 150                        // a row lasts 0.1 s
        note(s, 0, Demo.note("C-5")); note(s, 2, Demo.note("C-6"), c = 'L', v = 6); note(s, 4, 0, Song.NONE, 'K', 0); note(s, 6, Demo.note("F#4"))
        val e = Engine(s, rate, 1); fun go(sec: Double) = (sec * rate).toInt().let { e.render(ShortArray(it * 2), it) }
        val v = e.voices[0]
        assertEquals("", v.soundingNote()); e.playPhrase(0, 0, 2)
        go(.05); assertEquals("D-5", v.soundingNote())              // two semitones up, from the chain
        e.mute[0] = true; assertEquals("", v.soundingNote()); e.mute[0] = false
        go(.2); assertTrue(v.soundingNote(), v.soundingNote() in listOf("G-5", "G#5", "A-5"))   // half way up the slide
        go(.1); assertEquals("D-6", v.soundingNote())
        go(.1); assertEquals("", v.soundingNote())                  // killed
        go(.2); assertEquals("G#4", v.soundingNote())
        e.stop(); go(.01); assertEquals("", v.soundingNote())
        // A note that has faded out is no longer shown. Noise and drum samples read as they do in the phrase.
        s[Song.INSTR + Song.I_ENV] = 0x11; e.playPhrase(0, 0, 0); go(.09); assertEquals("", v.soundingNote()); e.stop()
        for ((type, ch, want) in listOf(Triple(Song.T_NOISE, 3, "C-5"), Triple(Song.T_KIT, 2, Kit.NAMES[(Demo.note("C-5") - 1) % 16]))) {
            val k = plain(type); note(k, 0, Demo.note("C-5"))
            val x = Engine(k, rate, 1); x.playPhrase(ch, 0, 0); x.render(ShortArray(1920), 960); assertEquals(want, x.voices[ch].soundingNote())
        }
    }

    @Test fun pulseAndWavePitch() {
        val s = plain(); note(s, 0, 25) // C-5
        near(261.6, pitch(play(s, .5), .05, .3))
        note(s, 0, 34); near(440.0, pitch(play(s, .5), .05, .3))
        val w = plain(Song.T_WAVE); w[Song.SYNTH + Song.SY_END_CUT] = 0x60; Synth.generate(w, 0); note(w, 0, 34)
        near(220.0, pitch(play(w, .5, 2), .05, .3))
    }

    @Test fun rowsFollowTempoAndGroove() {
        // 150 BPM is 60 ticks a second, so six ticks make a row last 0.1 s.
        val s = plain(); s[Song.TEMPO] = 150
        note(s, 0, 25); note(s, 4, 37)
        var x = play(s, 1.0)
        near(261.6, pitch(x, .05, .3)); near(523.3, pitch(x, .42, .3))
        s[Song.GROOVE] = 3; s[Song.GROOVE + 1] = 3
        x = play(s, 1.0)
        near(523.3, pitch(x, .22, .3))
    }

    @Test fun killDelayAndHopStop() {
        val s = plain(); s[Song.TEMPO] = 150
        note(s, 0, 25, 0, 'K', 6)
        var x = play(s, .6); assertTrue(rms(x, .02, .05) > .05); assertTrue(rms(x, .2, .2) < .005)
        note(s, 0, 25, 0, 'D', 12)
        x = play(s, .6); assertTrue(rms(x, 0.0, .19) < .001); 
        // The next row takes over before a delay longer than the row is up.
        note(s, 0, 25, 0, 'D', 3)
        x = play(s, .6); assertTrue(rms(x, 0.0, .045) < .001); assertTrue(rms(x, .06, .1) > .05)
        note(s, 0, 25); note(s, 2, 0, Song.NONE, 'H', 0xFF)
        x = play(s, .8); assertTrue(rms(x, .05, .1) > .05); assertTrue(rms(x, .4, .3) < .005)
    }

    @Test fun slideBendAndChord() {
        val s = plain(); s[Song.TEMPO] = 150
        note(s, 0, 25); note(s, 4, 37, 0, 'L', 24)
        var x = play(s, 1.4)
        near(261.6, pitch(x, .1, .25)); near(523.3, pitch(x, .95, .3))
        note(s, 4, 0, Song.NONE)
        note(s, 0, 25, 0, 'P', 0x18) // up 12 semitones a second
        x = play(s, 1.2)
        assertTrue(pitch(x, .8, .1) > 261.6 * 1.6)
        note(s, 0, 25, 0, 'C', 0x47)
        s[Song.TEMPO] = 40                             // 16 ticks a second, one chord tone each
        x = play(s, .3)
        near(261.6, pitch(x, .002, .058)); near(329.6, pitch(x, .0645, .058)); near(392.0, pitch(x, .127, .058))
    }

    @Test fun envelopeFadesAndPansWork() {
        val s = plain(); s[Song.INSTR + Song.I_ENV] = 0xF1; note(s, 0, 25)
        val x = play(s, 1.0)
        assertTrue(rms(x, .02, .05) > 4 * rms(x, .18, .04)); assertTrue(rms(x, .5, .3) < .003)
        s[Song.INSTR + Song.I_ENV] = 0xF0; s[Song.INSTR + Song.I_PAN] = 2
        assertTrue(rms(play(s, .3), .05, .2) < .001)
    }

    @Test fun tableTransposesAndHops() {
        val s = plain(); s[Song.TEMPO] = 150; note(s, 0, 25)
        s[Song.INSTR + Song.I_TABLE] = 0; s[Song.INSTR + Song.I_TBLSPD] = 12
        s[Song.TABLE + 6 + 1] = 12; s[Song.TABLE + 12 + 2] = Cmd.id('H'); s[Song.TABLE + 12 + 3] = 1
        val x = play(s, 1.0)
        near(261.6, pitch(x, .02, .16)); near(523.3, pitch(x, .25, .4))
    }

    @Test fun songLoopsAndExportsItsExactLength() {
        val s = plain(); s[Song.TEMPO] = 150
        s[Song.SONG] = 0; s[Song.SONG + 4] = 1
        s[Song.CHAIN] = 0; s[Song.CHAIN + 2] = 0; s[Song.CHAIN + 32] = 1; s[Song.CHAIN + 33] = 12
        note(s, 0, 25); note(s, 0, 25, phrase = 1)
        var n = 0; Engine.export(s, rate) { _, k -> n += k }
        assertEquals(3 * 1.6 + .5, n / rate.toDouble(), .005)
        val x = play(s, 6.0) { it.playSong(0) }
        near(523.3, pitch(x, 3.25, .3)); near(261.6, pitch(x, 4.85, .3))
    }

    @Test fun noiseIsNoiseAndKitsSound() {
        val s = plain(Song.T_NOISE); note(s, 0, 80)
        assertTrue(rms(play(s, .3, 3), .05, .2) > .03)
        val k = plain(Song.T_KIT)
        for (i in 1..16) { note(k, 0, i); assertTrue(Kit.NAMES[i - 1], rms(play(k, .1, 2), .0, .03) > .02) }
    }

    @Test fun silentWhenStopped() {
        val s = Song(); Demo.fill(s)
        val e = Engine(s, rate, 1); val b = ShortArray(rate * 2)
        e.playSong(0); e.render(b, rate); e.stop(); e.render(b, rate); e.render(b, rate)
        assertTrue(b.all { abs(it.toInt()) <= 1 })
    }

    @Test fun demoRendersCleanly() {
        val s = Song(); Demo.fill(s)
        val f = File("build/demo.wav"); f.parentFile!!.mkdirs()
        val t = System.nanoTime(); Wav.write(s, f)
        val took = (System.nanoTime() - t) / 1e9
        val d = f.readBytes(); val x = java.nio.ByteBuffer.wrap(d, 44, d.size - 44).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        var peak = 0; var hot = 0
        while (x.hasRemaining()) { val a = abs(x.get().toInt()); peak = max(peak, a); if (a > 26000) hot++ }
        val sec = (d.size - 44) / 4.0 / rate
        println("demo: $sec s, peak $peak, limited $hot samples, rendered in $took s")
        assertEquals(16 * 16 * 6 * 2.5 / 140 + .5, sec, .01)
        assertTrue(peak in 9000..31000)
    }

    /** All channels have the same range on the chip, and quiet waves lose their lowest bits. */
    @Test fun wavesAreAsLoudAsPulses() {
        fun swing(x: DoubleArray) = x.slice(12000 until 20000).let { it.max() - it.min() }
        val p = plain(); note(p, 0, 37); val w = plain(Song.T_WAVE); note(w, 0, 49)
        for (i in 0 until 512) w[Song.WAVE + i] = if (i % 32 < 16) 15 else 0
        val full = swing(play(p, .5))
        for ((v, part) in listOf(3 to 1.0, 2 to 7 / 15.0, 1 to 3 / 15.0)) {
            w[Song.INSTR + Song.I_ENV] = v; assertEquals("volume $v", part, swing(play(w, .5, 2)) / full, .02)
        }
    }

    /** The register moves by an eighth of itself each step, down to where nothing is left to take away. */
    @Test fun sweepFollowsTheChip() {
        val s = plain(); note(s, 0, 49, 0, 'S', 0x23)
        near(64.2, pitch(play(s, 1.0), .7, .3))
        note(s, 0, 25, 0, 'S', 0x2C); assertTrue(rms(play(s, .6), .2, .3) < .005) // too high for the register
        val x = play(s, .6, 1); near(261.6, pitch(x, .1, .4))                     // the second pulse has no sweep
    }
}
