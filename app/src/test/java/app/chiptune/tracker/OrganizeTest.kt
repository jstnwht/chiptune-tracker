package app.chiptune.tracker

import app.chiptune.tracker.Song.Companion.NONE
import org.junit.Assert.*
import org.junit.Test

/** Many phrases, finding them again, and files. */
class OrganizeTest {
    private fun file(n: String) = javaClass.getResourceAsStream("/$n")!!.readBytes()
    private fun sound(s: Song) = java.io.ByteArrayOutputStream().also { o -> Engine.export(s, 22050) { b, n -> for (i in 0 until n * 2) { o.write(b[i].toInt()); o.write(b[i].toInt() shr 8) } } }.toByteArray()

    private fun nesSound(s: NesSong) = java.util.Arrays.hashCode(java.io.ByteArrayOutputStream().also { o -> NesEngine.export(s, 22050) { b, k -> for (i in 0 until k * 2) { o.write(b[i].toInt()); o.write(b[i].toInt() shr 8) } } }.toByteArray())

    @Test fun songsFromBeforeStillOpen() {
        val demo = Song().also { Demo.fill(it) }
        for (n in listOf("old-gb.chip", "oldest-gb.chip")) { val s = Song(); assertTrue(s.fromBytes(file(n))); assertTrue(n, s.same(demo.moment())) }
        val g = GenSong(); assertTrue(g.fromBytes(file("old-genesis.chip"))); assertTrue(g.same(GenSong().also { GenDemo.fill(it) }.moment()))
        val n = NesSong(); assertTrue(n.fromBytes(file("old-nes.chip"))); assertEquals(nesSound(NesSong().also { NesDemo.fill(it) }), nesSound(n))
        for (s in listOf(demo, g, n)) {
            val was = s.moment(); val b = when (s) { is Song -> s.toBytes(); is GenSong -> s.toBytes(); else -> (s as NesSong).toBytes() }
            when (s) { is Song -> { s.clear(); assertTrue(s.fromBytes(b)) }; is GenSong -> { s.clear(); assertTrue(s.fromBytes(b)) }; is NesSong -> { s.clear(); assertTrue(s.fromBytes(b)) } }
            assertTrue(s.same(was)); println("file ${b.size} bytes")
        }
    }

    /** 3000 different phrases in 1500 chains, played, saved and opened. */
    @Test fun aSongHasRoomForThousands() {
        val s = GenSong(); val S = GenSong
        for (r in 0 until 1500) {
            val c = s.newChain(r, 0); assertEquals(1, s.newPhrase(c, 5))
            for (p in s.steps(c)) { s[S.phrase(p)] = 20 + p % 60; s[S.phrase(p) + 1] = 0; s[S.phrase(p, 9)] = 20 + p / 60 }
        }
        assertEquals(1500, s.length()); val parts = s.parts(0); assertEquals(3000, parts.size); assertEquals(3000, parts.map { it.number }.toSet().size)
        val back = GenSong(); assertTrue(back.fromBytes(s.toBytes())); assertTrue(back.same(s.moment()))
        val e = GenEngine(back, 22050, 1); e.playSong(1490); e.render(ShortArray(4410), 2205); assertEquals(parts.first { it.row == 1490 }.number, e.voices[0].phrase)
    }

    @Test fun sortingChangesNumbersButNotTheSound() {
        val s = Song().also { Demo.fill(it) }; val was = sound(s)
        s[Song.CHAIN + 77 * 32] = 900; s[Song.PHRASE + 900 * 64] = 12; s.setPhraseName(900, "KEEP")
        val names = (0..3).map { c -> s.parts(c).size }
        s.sortNumbers()
        assertArrayEquals(was, sound(s))
        for (c in 0..3) { val n = s.parts(c); assertEquals(names[c], n.size); assertEquals(n.map { it.number }.sorted(), n.map { it.number }); assertEquals(0, n[0].number % 256) }
        assertEquals(listOf("KEEP"), s.spare().map { s.phraseName(it.number) })
        val n = NesSong().also { NesDemo.fill(it) }
        val heard = nesSound(n); n.sortNumbers(); assertEquals(heard, nesSound(n))
    }

    /** Down past the last row goes on in the next phrase of the chain, on every system. */
    @Test fun phrasesFollowEachOther() {
        fun check(s: ChainSong, t: Deck, chains: Int, songs: Int, phraseScreen: () -> Unit) {
            fun <T> get(n: String): T { val f = t.javaClass.getDeclaredField(n); f.isAccessible = true; @Suppress("UNCHECKED_CAST") return f.get(t) as T }
            fun row() = get<IntArray>("curRow")[t.javaClass.getDeclaredField(if (t is NesTracker) "page" else "screen").let { it.isAccessible = true; (it.get(t) as Enum<*>).ordinal }]
            fun go(b: Btn, n: Int = 1) = repeat(n) { t.press(b, it > 0); t.release(b) }
            // Phrase 7 twice in a row, and an empty step after the third.
            for ((i, p) in listOf(5, 7, 7, NONE, 9).withIndex()) s[chains + i * 2] = p
            s[songs] = 0; phraseScreen()
            assertEquals(5, get<Int>("phrase")); go(Btn.UP); assertEquals(0, row()); assertEquals(5, get<Int>("phrase"))
            go(Btn.DOWN, 15); assertEquals(15, row()); assertEquals(5, get<Int>("phrase"))
            go(Btn.DOWN); assertEquals(0, row()); assertEquals(7, get<Int>("phrase"))
            go(Btn.UP); assertEquals(15, row()); assertEquals(5, get<Int>("phrase"))
            go(Btn.DOWN, 60); assertEquals(15, row()); assertEquals(7, get<Int>("phrase"))
            go(Btn.UP, 31); assertEquals(0, row()); assertEquals(7, get<Int>("phrase")); go(Btn.UP); assertEquals(5, get<Int>("phrase"))
            // A block to copy stays within its phrase.
            t.press(Btn.SELECT, false); t.press(Btn.B, false); t.releaseAll(); go(Btn.DOWN); assertEquals(5, get<Int>("phrase"))
        }
        Song().let { s -> Tracker(s, Engine(s, 48000, 1), FakeHost()).let { t -> check(s, t, Song.CHAIN, Song.SONG) { t.goTo(Screen.CHAIN); t.goTo(Screen.PHRASE) } } }
        GenSong().let { s -> GenTracker(s, GenEngine(s, 48000, 1), FakeHost()).let { t -> check(s, t, GenSong.CHAIN, GenSong.SONG) { t.goTo(GenTracker.Page.CHAIN); t.goTo(GenTracker.Page.PHRASE) } } }
        NesSong().let { s -> NesTracker(s, NesEngine(s, 48000), FakeHost()).let { t -> check(s, t, NesSong.CHAIN, NesSong.SONG) { t.goTo(NesTracker.Page.CHAIN); t.goTo(NesTracker.Page.PHRASE) } } }
        SidSong().let { s -> SidTracker(s, SidEngine(s, 48000, 1), FakeHost()).let { t -> check(s, t, SidSong.CHAIN, SidSong.SONG) { t.goTo(SidTracker.Page.CHAIN); t.goTo(SidTracker.Page.PHRASE) } } }
    }

    private val song = Song().also { Demo.fill(it) }
    private val engine = Engine(song, 48000, 1)
    private val host = FakeHost()
    private var now = 0L
    private val t = Tracker(song, engine, host).also { it.clock = { now } }
    private fun tap(vararg b: Btn) { now += 3000; b.forEach { t.press(it) }; b.reversed().forEach { t.release(it) } }
    private fun touch(x: Int, y: Int) { now += 3000; t.tap(x, y) }
    private val new = 155; private val copy = 165; private val list = 175

    @Test fun newAndCopyOnTheGameBoy() {
        val first = song[Song.SONG]; val steps = song.steps(first)
        t.goTo(Screen.CHAIN); touch(140, new)                                  // after the step under the cursor
        assertEquals(steps.size + 1, song.steps(first).size); val added = song.steps(first)[1]
        assertFalse(added in steps); assertTrue(song.phraseEmpty(added)); assertEquals(steps[0], song.steps(first)[0])
        t.undo(); assertEquals(steps, song.steps(first))
        t.goTo(Screen.SONG); t.goTo(Screen.PHRASE); touch(140, copy)
        val own = song.steps(first)[0]; assertNotEquals(steps[0], own)
        assertArrayEquals(song.cells(Song.PHRASE + steps[0] * 64, Song.PHRASE + steps[0] * 64 + 64), song.cells(Song.PHRASE + own * 64, Song.PHRASE + own * 64 + 64))
        t.goTo(Screen.SONG); val at = Song.SONG + (0 until 1000).first { song[Song.SONG + it * 4] == NONE } * 4
        touch(140, new); val made = song[at]; assertEquals(1, song.steps(made).size); assertEquals(1, song.chainUses(made))
        touch(140, copy); assertNotEquals(made, song[at]); assertEquals(song.steps(made), song.steps(song[at]))
    }

    @Test fun theListFindsPhrases() {
        touch(140, list); assertEquals(Screen.LIST, t.screen); t.draw(Pixels())
        val parts = song.parts(0)
        tap(Btn.DOWN); tap(Btn.B)                                              // takes the number of the second one
        tap(Btn.A); assertEquals(Screen.PHRASE, t.screen)
        now += 3000; val note = song[Song.PHRASE + parts[1].number * 64]; tap(Btn.B, Btn.A); assertEquals(0, song[Song.PHRASE + parts[1].number * 64]); if (note != 0) t.undo()
        assertTrue(t.back()); assertEquals(Screen.LIST, t.screen)
        tap(Btn.START); engine.render(ShortArray(960), 480); assertTrue(engine.playing); tap(Btn.START)
        // The number that B took goes into a chain, and B with a direction takes none.
        t.goTo(Screen.LIST); tap(Btn.B); tap(Btn.B, Btn.DOWN)
        t.goTo(Screen.CHAIN); val free = Song.CHAIN + song[Song.SONG] * 32 + song.steps(song[Song.SONG]).size * 2
        for (i in 0..16) if (song[free] == NONE) { tap(Btn.DOWN); tap(Btn.SELECT, Btn.A) }
        assertEquals(parts[1].number, song[free]); repeat(20) { t.undo() }
        // One that the song doesn't play is on the last page, and only there it can be emptied.
        song[Song.PHRASE + 500 * 64] = 40
        t.goTo(Screen.SONG); touch(140, list); tap(Btn.B, Btn.A); assertEquals(parts.size, song.parts(0).size)
        tap(Btn.LEFT); tap(Btn.B); tap(Btn.B, Btn.A); assertTrue(song.phraseEmpty(500))
    }

    @Test fun namesAndWarnings() {
        val shared = (0..3).flatMap { song.parts(it) }.first { it.uses > 1 }
        t.goTo(Screen.PHRASE); touch(30, 4); assertEquals("TYPED", song.phraseName(song[Song.CHAIN + song[Song.SONG] * 32]))
        t.goTo(Screen.SONG); touch(4, 45); assertEquals("TYPED", song.rowName(2)); assertEquals("TYPED", song.partName(3)); assertEquals("", song.partName(1))
        // Named parts and phrases are in the file.
        val s = Song(); assertTrue(s.fromBytes(song.toBytes())); assertEquals("TYPED", s.partName(9))
        assertEquals(shared.uses, song.uses(shared.number))
    }

    @Test fun newAndCopyOnTheNes() {
        val s = NesSong().also { NesDemo.fill(it) }; val e = NesEngine(s, 48000); val n = NesTracker(s, e, FakeHost()); var time = 0L; n.clock = { time }
        fun tapAt(x: Int, y: Int) { time += 3000; n.tap(x, y) }
        val first = NesSong.CHAIN + s[NesSong.SONG] * 32; val was = s[first]
        n.goTo(NesTracker.Page.CHAIN); n.goTo(NesTracker.Page.PHRASE); tapAt(140, copy); val own = s[first]; assertNotEquals(was, own)
        assertArrayEquals(s.cells(NesSong.phrase(was), NesSong.phrase(was + 1)), s.cells(NesSong.phrase(own), NesSong.phrase(own + 1)))
        assertArrayEquals(s.cells(NesSong.more(was), NesSong.more(was + 1)), s.cells(NesSong.more(own), NesSong.more(own + 1)))
        tapAt(140, new); assertTrue(s.phraseEmpty(s[first + 2])); n.undo(); n.undo(); assertEquals(was, s[first])
        tapAt(140, list); assertEquals(NesTracker.Page.LIST, n.page); n.draw(Pixels()); n.press(Btn.A); n.releaseAll(); assertEquals(NesTracker.Page.PHRASE, n.page)
        n.goTo(NesTracker.Page.SONG); tapAt(4, 25); assertEquals("TYPED", s.rowName(0))
    }

    @Test fun valuesReadTheSameEverywhere() {
        assertEquals("47", Values.text(0x47)); assertEquals("FD", Values.text(0xFD)); assertEquals("1A3", Values.text(0x1A3)); assertEquals("0C", Values.number(12)); assertEquals("270F", Values.number(9999))
        assertEquals("OFF", Values.text(ChainSong.STOP)); assertEquals("--", Values.number(NONE)); assertEquals("TEMPO, 120 BPM", Values.help('T', 120, ""))
        assertEquals(0x57, Values.step('V', 0x47, 0, 1)); assertEquals(0xFF, Values.step('P', 0, -1, 0)); assertEquals(7, Values.step('X', 7, 1, 0, most = 7))
        for (c in (Cmd.LETTERS + GenCmd.LETTERS + SidCmd.LETTERS + Fx.LETTERS).toSet() - '-') for (nes in listOf(false, true)) {
            var v = Values.step(c, 0, 0, 0, nes)
            repeat(400) { v = Values.step(c, v, if (it % 3 == 0) -1 else 1, if (it % 7 == 0) -1 else if (it % 5 == 0) 1 else 0, nes); assertTrue("$c $v", Values.text(v).length <= 4 && (v == NONE || v in 0..9999)) }
        }
        // Down from the first table stops tables, and up starts them again.
        assertEquals(ChainSong.STOP, Values.step('A', 0, -1, 0)); assertEquals(0, Values.step('A', ChainSong.STOP, 1, 0))
    }
}
