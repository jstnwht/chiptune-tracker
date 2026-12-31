package app.chiptune.tracker

import org.junit.Assert.*
import org.junit.Test
import java.util.Random

class FakeHost : Host {
    val saved = sortedMapOf<String, ByteArray>()
    override fun listSongs() = saved.keys.toList()
    override fun loadSong(name: String) = saved[name]
    override fun saveSong(name: String, data: ByteArray): Boolean { saved[name] = data; return true }
    override fun deleteSong(name: String) { saved.remove(name) }
    override fun askText(title: String, initial: String, max: Int, done: (String) -> Unit) = done("TYPED")
    override fun confirm(message: String, yes: () -> Unit) = yes()
    val presets = sortedMapOf<String, ByteArray>()
    override fun listPresets(kind: String) = presets.keys.filter { it.startsWith("$kind ") }.map { it.substringAfter(' ') }
    override fun loadPreset(kind: String, name: String) = presets["$kind $name"]
    override fun savePreset(kind: String, name: String, data: ByteArray): Boolean { presets["$kind $name"] = data; return true }
    override fun deletePreset(kind: String, name: String) { presets.remove("$kind $name") }
    override fun exportWav() {}
    override fun exportSong() {}
    override fun importSong() {}
    override fun themeChanged() {}
    override fun showLicenses() {}
    override var mono = false
}

class TrackerTest {
    private val song = Song()
    private val engine = Engine(song, 48000, 1)
    private val host = FakeHost()
    private var now = 0L
    private val t = Tracker(song, engine, host).also { it.clock = { now } }

    private fun tap(vararg b: Btn) { now += 1000; quick(*b) }
    private fun quick(vararg b: Btn) { b.forEach { t.press(it) }; b.reversed().forEach { t.release(it) } }
    private fun phrase(r: Int, k: Int) = song[Song.PHRASE + r * 4 + k]

    @Test fun buildASongFromNothing() {
        tap(Btn.A); quick(Btn.A)                       // new chain
        assertEquals(0, song[Song.SONG])
        tap(Btn.SELECT, Btn.RIGHT); assertEquals(Screen.CHAIN, t.screen)
        tap(Btn.A)
        tap(Btn.SELECT, Btn.RIGHT); assertEquals(Screen.PHRASE, t.screen)
        tap(Btn.A)
        assertEquals(25, phrase(0, 0)); assertEquals(0, phrase(0, 1))
        tap(Btn.A, Btn.RIGHT); tap(Btn.A, Btn.UP)
        assertEquals(38, phrase(0, 0))
        tap(Btn.DOWN); tap(Btn.A)                      // the last note is remembered
        assertEquals(38, phrase(1, 0))
        tap(Btn.B, Btn.A); assertEquals(0, phrase(1, 0)); assertEquals(0xFF, phrase(1, 1))
        tap(Btn.SELECT, Btn.A); assertEquals(38, phrase(1, 0)); assertEquals(0, phrase(1, 1))
        t.undo(); assertEquals(0, phrase(1, 0))
        t.redo(); assertEquals(38, phrase(1, 0))
        t.goTo(Screen.SONG); tap(Btn.START); engine.render(ShortArray(512), 256)
        assertEquals(Engine.Mode.SONG, engine.mode)
    }

    @Test fun doubleTapUsesFreeNumbersAndCloneCopies() {
        tap(Btn.A); tap(Btn.DOWN); tap(Btn.A); quick(Btn.A)
        assertEquals(1, song[Song.SONG + 4])
        tap(Btn.SELECT, Btn.RIGHT); tap(Btn.A)
        t.goTo(Screen.SONG)
        t.press(Btn.SELECT); t.press(Btn.B); t.release(Btn.B); t.press(Btn.A); t.release(Btn.A); t.release(Btn.SELECT)
        assertEquals(2, song[Song.SONG + 4])
        assertEquals(song[Song.CHAIN + 32], song[Song.CHAIN + 64])
    }

    @Test fun markCopyPasteBlock() {
        t.goTo(Screen.PHRASE)
        tap(Btn.A); tap(Btn.DOWN); tap(Btn.A, Btn.UP); tap(Btn.A, Btn.UP); tap(Btn.UP)
        tap(Btn.SELECT, Btn.B); tap(Btn.DOWN); tap(Btn.RIGHT); tap(Btn.B)
        repeat(4) { tap(Btn.DOWN) }
        tap(Btn.SELECT, Btn.A)
        for (k in 0..1) { assertEquals(phrase(0, k), phrase(4, k)); assertEquals(phrase(1, k), phrase(5, k)) }
        assertEquals(49, phrase(5, 0))
    }

    @Test fun saveLoadAndUndoOfLoad() {
        Demo.fill(song)
        val demo = song.d.copyOf()
        t.goTo(Screen.FILES); tap(Btn.A)
        assertEquals(setOf("FIRST LIGHT"), host.saved.keys)
        tap(Btn.DOWN); tap(Btn.DOWN); tap(Btn.A)       // new song
        assertEquals("UNTITLED", song.name)
        t.undo(); assertArrayEquals(demo, song.d)
        t.redo(); t.goTo(Screen.FILES)
        repeat(4) { tap(Btn.DOWN) }; tap(Btn.A)        // the saved song in the list
        assertArrayEquals(demo, song.d)
    }

    @Test fun badFilesAreRefused() {
        Demo.fill(song); val was = song.d.copyOf(); val good = song.toBytes()
        assertFalse(t.openBytes(ByteArray(0))); assertFalse(t.openBytes(good.copyOf(good.size / 2)))
        assertFalse(t.openBytes(ByteArray(5000) { it.toByte() }))
        assertArrayEquals(was, song.d)
        assertTrue(t.openBytes(good))
    }

    @Test fun helpTextFitsTheScreen() {
        for (h in Cmd.HELP) assertTrue(h, h.length <= 20)
        for (p in Tracker.HELP) for (l in p.drop(1)) assertTrue(l, l.length <= if (l[0] == '!') 21 else 19)
        assertEquals(Cmd.LETTERS.length, Cmd.HELP.size)
    }

    /** Presses, touches and plays at random, with random song data, looking for crashes. */
    @Test fun survivesRandomUse() {
        val r = Random(4); val p = Pixels(); val buf = ShortArray(1024)
        Demo.fill(song)
        for (i in 0 until 40000) {
            now += r.nextInt(400)
            when (r.nextInt(12)) {
                0 -> t.goTo(Screen.entries[r.nextInt(12)])
                1 -> t.tap(r.nextInt(160), r.nextInt(200))
                2 -> { t.scrollBy(r.nextInt(9) - 4); if (t.drawsWave) { t.drawWave(r.nextInt(160), r.nextInt(200), true); t.drawWave(r.nextInt(160), r.nextInt(200), false); t.endWave() } }
                3 -> if (r.nextBoolean()) t.undo() else t.redo()
                else -> quick(*Array(1 + r.nextInt(3)) { Btn.entries[r.nextInt(8)] })
            }
            if (i % 5 == 0) t.draw(p)
            if (i % 3 == 0) engine.render(buf, 512)
            if (i % 2000 == 1999) {                    // a damaged but readable file
                val s = Song(); r.nextBytes(s.d); assertTrue(t.openBytes(s.toBytes()))
                engine.playSong(0)
            }
        }
    }

    @Test fun oneButtonChangesBetweenMonoAndStereo() {
        val nes = NesSong(); val gen = GenSong()
        val n = NesTracker(nes, NesEngine(nes, 48000), host).also { it.goTo(NesTracker.Page.PROJECT) }
        val g = GenTracker(gen, GenEngine(gen, 48000), host).also { it.goTo(GenTracker.Page.PROJECT) }
        t.goTo(Screen.PROJECT)
        for ((d, row) in listOf(t to 14, n to 14, g to 15)) {
            val before = d.songBytes()
            repeat(3) { val was = host.mono; d.tap(20, row * Pixels.CH + 4); d.press(Btn.A); d.releaseAll(); if (host.mono == was) d.press(Btn.A).also { d.releaseAll() }; assertNotEquals(was, host.mono) }
            assertArrayEquals(before, d.songBytes())
        }
    }

    @Test fun monoIsTheAverageOfBothSides() {
        val m = MonoMix(); val loud = ShortArray(400) { if (it % 2 == 0) 32767 else -32768 }
        val a = loud.copyOf(); m.mix(a, 200, false); assertArrayEquals(loud, a)
        m.mix(a, 200, true) // fades over
        for (i in 1 until 200) assertTrue(kotlin.math.abs(a[i * 2] - a[i * 2 - 2]) < 200)
        val b = ShortArray(400) { if (it % 2 == 0) 32767 else 32767 }; m.mix(b, 200, true); assertTrue(b.all { it.toInt() == 32767 })
        val c = ShortArray(400) { if (it % 2 == 0) 20000 else 0 }; m.mix(c, 200, true); assertTrue(c.all { it.toInt() == 10000 })
        m.mix(c, 200, false); val d = loud.copyOf(); m.mix(d, 200, false); assertArrayEquals(loud, d)
    }
}
