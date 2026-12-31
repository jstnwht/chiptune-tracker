package app.chiptune.tracker

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class ViewTest {
    private val song = Song().also { Demo.fill(it) }
    private val engine = Engine(song, 48000, 1)
    private val tracker = Tracker(song, engine, FakeHost())

    private fun view(w: Int, h: Int, deck: Deck = tracker) = TrackerView(Robolectric.buildActivity(android.app.Activity::class.java).create().get(), deck) {
        deck.sound.playing
    }.also {
        it.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        it.layout(0, 0, w, h)
    }

    private fun shot(v: TrackerView, name: String) {
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        val f = File("build/shots/$name.png"); f.parentFile!!.mkdirs()
        f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun touch(v: View, action: Int, x: Float, y: Float) {
        val t = SystemClock.uptimeMillis()
        MotionEvent.obtain(t, t, action, x, y, 0).also { v.dispatchTouchEvent(it); it.recycle() }
    }

    @Test fun pictures() {
        val v = view(1080, 2400)
        engine.playSong(2); engine.render(ShortArray(96000), 48000)
        shot(v, "song")
        for (s in listOf(Screen.CHAIN, Screen.PHRASE, Screen.INSTR, Screen.TABLE, Screen.GROOVE, Screen.SYNTH, Screen.WAVE, Screen.PROJECT, Screen.FILES, Screen.LIST, Screen.HELP)) {
            tracker.goTo(s); shot(v, s.name.lowercase())
        }
        engine.stop(); engine.render(ShortArray(960), 480)
        tracker.goTo(Screen.INSTR); tracker.press(Btn.UP); tracker.release(Btn.UP); tracker.press(Btn.A); tracker.release(Btn.A); shot(v, "presets")
        tracker.goTo(Screen.HELP)
        repeat(10) { tracker.tap(80, 100); shot(v, "help${it + 2}") }
        val bass = Song.INSTR; song.resetInstr(0, Song.T_WAVE)
        tracker.goTo(Screen.PHRASE); shot(v, "silent"); tracker.goTo(Screen.INSTR); shot(v, "instr_wave"); song[bass] = Song.T_WAVE
        tracker.goTo(Screen.PHRASE)
        shot(view(2400, 1080), "wide"); shot(view(1080, 1920), "short"); shot(view(1600, 2560), "tablet"); shot(view(480, 800), "tiny")
    }

    @Test fun nesPictures() {
        val s = NesSong().also { NesDemo.fill(it) }; val e = NesEngine(s, 48000); val t = NesTracker(s, e, FakeHost()); val v = view(1080, 2400, t)
        shot(v, "nes_open")
        for (chip in 0..1) {
            s[NesSong.VRC6] = chip
            t.goTo(NesTracker.Page.PATTERN); t.press(Btn.SELECT); t.press(Btn.START); t.releaseAll(); e.render(ShortArray(48000 * 18), 48000 * 9)
            shot(v, "nes_play$chip")
            for (p in NesTracker.Page.entries) { t.goTo(p); shot(v, "nes_${p.name.lowercase()}$chip") }
            e.stop(); e.render(ShortArray(960), 480)
        }
        t.goTo(NesTracker.Page.SONG); repeat(8) { t.press(Btn.RIGHT); t.releaseAll() }; shot(v, "nes_right")
        t.goTo(NesTracker.Page.PATTERN); t.press(Btn.RIGHT); t.releaseAll(); repeat(5) { t.press(Btn.RIGHT); t.releaseAll() }; shot(v, "nes_second")
        t.goTo(NesTracker.Page.HELP); repeat(11) { t.tap(80, 100); shot(v, "nes_help${it + 2}") }
        t.goTo(NesTracker.Page.PATTERN); t.theme = 1; shot(view(2400, 1080, t), "nes_wide"); t.theme = 2; shot(view(480, 800, t), "nes_tiny"); t.theme = 3; shot(v, "nes_dusk")
        // Tabs and touches land on the right screen and note.
        for (p in NesTracker.Page.entries.take(10)) { val at = v.spots()[p.tab]!!; event(v, MotionEvent.ACTION_DOWN, at); event(v, MotionEvent.ACTION_UP, at); assertEquals(p, t.page) }
    }

    @Test fun genesisPictures() {
        val s = GenSong().also { GenDemo.fill(it) }; val e = GenEngine(s, 48000, 1); val t = GenTracker(s, e, FakeHost()); val v = view(1080, 2400, t)
        e.playSong(1); e.render(ShortArray(48000 * 4), 48000 * 2)
        for (p in GenTracker.Page.entries.sortedBy { (it.ordinal + 5) % 10 + it.ordinal / 10 * 10 }) { t.goTo(p); shot(v, "gen_${p.name.lowercase()}") }
        t.goTo(GenTracker.Page.HELP); repeat(10) { t.tap(80, 100); shot(v, "gen_help${it + 2}") }
        t.goTo(GenTracker.Page.SONG); repeat(9) { t.press(Btn.RIGHT); t.releaseAll() }; shot(v, "gen_right")
        t.goTo(GenTracker.Page.PHRASE); shot(v, "gen_noise"); t.goTo(GenTracker.Page.INSTR); shot(v, "gen_noise_inst")
        t.goTo(GenTracker.Page.SHAPE); shot(v, "gen_not_fm")
        for (alg in 0..7) { s[GenSong.INSTR + GenSong.I_ALG] = alg; t.goTo(GenTracker.Page.INSTR); repeat(20) { t.press(Btn.B); t.press(Btn.LEFT); t.releaseAll() }
            while (t.instr != 0) { t.press(Btn.B); t.press(Btn.LEFT); t.releaseAll() }; t.goTo(GenTracker.Page.SHAPE); shot(v, "gen_alg$alg") }
        for (p in GenTracker.Page.entries.take(10)) { val at = v.spots()[p.tab]!!; event(v, MotionEvent.ACTION_DOWN, at); event(v, MotionEvent.ACTION_UP, at); assertEquals(p, t.screen) }
    }

    @Test fun commodorePictures() {
        val s = SidSong().also { SidDemo.fill(it) }; val e = SidEngine(s, 48000, 1); val t = SidTracker(s, e, FakeHost()); val v = view(1080, 2400, t)
        e.playSong(0); e.render(ShortArray(48000 * 4), 48000 * 2)
        for (p in SidTracker.Page.entries) { t.goTo(p); shot(v, "sid_${p.name.lowercase()}") }
        t.goTo(SidTracker.Page.HELP); repeat(10) { t.tap(80, 100); shot(v, "sid_help${it + 2}") }
        t.goTo(SidTracker.Page.SONG); repeat(3) { t.press(Btn.RIGHT); t.releaseAll() }; t.goTo(SidTracker.Page.CHAIN); t.goTo(SidTracker.Page.PHRASE); shot(v, "sid_dig")
        t.goTo(SidTracker.Page.INSTR); shot(v, "sid_dig_inst")
        for (p in SidTracker.Page.entries.take(10)) { val at = v.spots()[p.tab]!!; event(v, MotionEvent.ACTION_DOWN, at); event(v, MotionEvent.ACTION_UP, at); assertEquals(p, t.screen) }
    }

    /** From one system to the other and back, keeping both songs, and an old song file still opens. */
    @Test fun changingSystemsKeepsBothSongs() {
        val old = javaClass.getResourceAsStream("/oldest-gb.chip")!!.readBytes()
        val nes = NesSong().also { NesDemo.fill(it); it.name = "MINE" }.toBytes()
        val c = Robolectric.buildActivity(MainActivity::class.java).create(); val app = c.get()
        val f = File(app.filesDir, "songs/OLD+ONE.chip").apply { parentFile!!.mkdirs(); writeBytes(old) }
        c.destroy()
        val d = Robolectric.buildActivity(MainActivity::class.java).setup(); val again = d.get()
        assertArrayEquals(f.readBytes(), again.loadSong("OLD ONE"))
        val gen = GenSong().also { GenDemo.fill(it); it.name = "BLAST" }.toBytes(); assertTrue(again.openElsewhere(gen))
        assertTrue(again.openElsewhere(nes)); assertFalse(again.openElsewhere(nes)); assertFalse(again.openElsewhere(byteArrayOf(1, 2, 3)))
        d.pause().stop()
        assertArrayEquals(gen, File(again.filesDir, "current-genesis.chip").readBytes())
        assertEquals(Chip.NES, Chip.systemOf(File(again.filesDir, "current-nes.chip").readBytes())); assertEquals(Chip.GAME_BOY, Chip.systemOf(File(again.filesDir, "current.chip").readBytes()))
        d.start().resume().pause().stop().destroy()
        val e = Robolectric.buildActivity(MainActivity::class.java).setup()       // comes back on the NES, with the song
        assertFalse(e.get().openElsewhere(nes)); assertTrue(e.get().openElsewhere(old)); e.pause().stop().destroy()
    }

    @Test fun touchButtonsAndCells() {
        val v = view(1080, 2400)
        tracker.goTo(Screen.PHRASE)
        val a = Song.PHRASE
        // Tap the note on row 1, then tap it again: it is empty, so a note goes in.
        val s = 6f; val left = (1080 - Pixels.W * s) / 2f; val top = left + 1
        fun cell(col: Int, row: Int) { val x = left + (col * 8 + 4) * s; val y = top + (row * 10 + 5) * s
            touch(v, MotionEvent.ACTION_DOWN, x, y); touch(v, MotionEvent.ACTION_UP, x, y) }
        assertEquals(0, song[a + 4])
        cell(3, 3); assertEquals(0, song[a + 4])
        cell(3, 3); assertNotEquals(0, song[a + 4])
    }

    @Test fun theAppKeepsPresets() {
        fun app() = Robolectric.buildActivity(MainActivity::class.java).create().get()
        app().apply { assertTrue(savePreset("instr", "MY/KICK 1", byteArrayOf(1, 2))); assertTrue(savePreset("synth", "WOW", byteArrayOf(3))) }
        app().apply {
            assertEquals(listOf("MY/KICK 1"), listPresets("instr")); assertEquals(listOf("WOW"), listPresets("synth"))
            assertArrayEquals(byteArrayOf(1, 2), loadPreset("instr", "MY/KICK 1")); assertNull(loadPreset("instr", "WOW"))
            deletePreset("instr", "MY/KICK 1"); assertTrue(listPresets("instr").isEmpty())
        }
    }

    @Test fun realActivityStartsAndSurvivesRestart() {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        c.pause().stop()
        assertTrue(File(c.get().filesDir, "current.chip").exists())
        c.start().resume().pause().stop().destroy()
        Robolectric.buildActivity(MainActivity::class.java).setup().pause().stop().destroy()
    }

    private fun event(v: View, action: Int, vararg at: Pair<Float, Float>) {
        val t = SystemClock.uptimeMillis()
        val props = Array(at.size) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val xy = Array(at.size) { i -> MotionEvent.PointerCoords().apply { x = at[i].first; y = at[i].second; pressure = 1f; size = 1f } }
        MotionEvent.obtain(t, t, action, at.size, props, xy, 0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0).also { v.dispatchTouchEvent(it); it.recycle() }
    }

    /** From every screen to every other while the song plays, by tab, also with a thumb resting on a button. */
    @Test fun navigationWorksWhilePlaying() {
        val v = view(1080, 2400); val canvas = Canvas(Bitmap.createBitmap(1080, 2400, Bitmap.Config.ARGB_8888)); val b = ShortArray(960)
        val spots = v.spots()
        for (resting in listOf(null, "A", "B", "PAD", "START")) {
            engine.stop(); engine.render(b, 480); engine.playSong(0)
            for (from in 0..9) for (to in 0..9) {
                tracker.goTo(Screen.entries[from]); engine.render(b, 480); v.draw(canvas)
                val tab = spots[Screen.entries[to].tab]!!
                if (resting == null) { event(v, MotionEvent.ACTION_DOWN, tab); event(v, MotionEvent.ACTION_UP, tab) }
                else {
                    val rest = spots[resting]!!
                    event(v, MotionEvent.ACTION_DOWN, rest)
                    event(v, MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), rest, tab)
                    event(v, MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), rest, tab)
                    event(v, MotionEvent.ACTION_UP, rest)
                }
                assertEquals("resting on $resting, from ${Screen.entries[from]}", Screen.entries[to], tracker.screen)
            }
        }
    }

    /** The same with SELECT and the direction pad, one step at a time, along the top row and back. */
    @Test fun selectAndPadWorkWhilePlaying() {
        val v = view(1080, 2400); val b = ShortArray(960)
        val spots = v.spots(); val sel = spots["SELECT"]!!; val left = spots["PAD"]!!
        engine.playSong(0)
        tracker.goTo(Screen.INSTR)
        for (to in listOf(Screen.PHRASE, Screen.CHAIN, Screen.SONG)) {
            event(v, MotionEvent.ACTION_DOWN, sel)
            event(v, MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), sel, left)
            event(v, MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), sel, left)
            event(v, MotionEvent.ACTION_UP, sel)
            engine.render(b, 480)
            assertEquals(to, tracker.screen)
        }
    }

    @Test fun backRetracesTheScreens() {
        engine.playSong(0)
        for (s in listOf(Screen.CHAIN, Screen.PHRASE, Screen.SONG)) tracker.goTo(s)
        for (s in listOf(Screen.PHRASE, Screen.CHAIN, Screen.SONG)) { assertTrue(tracker.back()); assertEquals(s, tracker.screen) }
        assertFalse(tracker.back())
    }

    /** A touch that never ended must not block the ones after it. */
    @Test fun aLostTouchDoesNotBlockTheTabs() {
        val v = view(1080, 2400); val spots = v.spots()
        event(v, MotionEvent.ACTION_DOWN, spots["SELECT"]!!)
        event(v, MotionEvent.ACTION_DOWN, spots["A"]!!)
        event(v, MotionEvent.ACTION_UP, spots["A"]!!)
        val tab = spots[Screen.CHAIN.tab]!!
        event(v, MotionEvent.ACTION_DOWN, tab); event(v, MotionEvent.ACTION_UP, tab)
        assertEquals(Screen.CHAIN, tracker.screen)
    }

    @Test fun drawingIsQuick() {
        val v = view(1080, 2400); val canvas = Canvas(Bitmap.createBitmap(1080, 2400, Bitmap.Config.ARGB_8888)); val p = Pixels()
        engine.playSong(0); engine.render(ShortArray(9600), 4800)
        for (s in listOf(Screen.SONG, Screen.PHRASE, Screen.SYNTH, Screen.WAVE)) {
            tracker.goTo(s); repeat(300) { tracker.draw(p) }
            val t = System.nanoTime(); repeat(300) { tracker.draw(p) }; val u = System.nanoTime(); repeat(30) { v.draw(canvas) }
            println("draw $s: picture ${(u - t) / 300000} us, whole view ${(System.nanoTime() - u) / 30000} us")
        }
    }
}
