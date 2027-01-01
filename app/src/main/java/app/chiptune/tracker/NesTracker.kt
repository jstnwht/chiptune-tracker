package app.chiptune.tracker

import app.chiptune.tracker.NesSong.Companion.NONE
import app.chiptune.tracker.Tracker.Cell
import app.chiptune.tracker.Tracker.Kind
import app.chiptune.tracker.NesSong.Companion as S

/**
 * All behavior and drawing of the NES tracker, free of Android code. SONG, CHAIN and PHRASE are those of [Tracker], for eight
 * channels and with a volume and a second command on every row. The other screens are the NES's own.
 */
class NesTracker(val song: NesSong, private val engine: NesEngine, private val host: Host) : Deck {
    /** Laid out like the other trackers' screens: two rows of five. */
    enum class Page(val tab: String) {
        PROJECT("PROJ"), FILES("FILE"), MIXER("MIXR"), SOUNDS("SNDS"), HELP("HELP"),
        SONG("SONG"), CHAIN("CHAN"), PHRASE("PHRS"), INSTR("INST"), DRAW("DRAW"),
        LIST("")
    }

    /** One spot on a screen that isn't a grid. [edit] gets the steps to the right and up. */
    private class Field(
        val col: Int, val row: Int, val text: String, val w: Int, val help: String, val label: String = "", val labelCol: Int = 1,
        val edit: ((Int, Int) -> Unit)? = null, val act: (() -> Unit)? = null,
    )

    override val sound: Sound get() = engine
    override val picW get() = Pixels.W
    override val picH get() = Pixels.H
    override val colors get() = Tracker.THEMES[theme]
    override val tabs = Page.entries.take(10).map { it.tab }
    override val tab get() = page.ordinal
    override var theme = 0
    override var currentFile = ""
    override val songName get() = song.name
    override fun songBytes() = song.toBytes()
    override fun wavMaker(): (java.io.File) -> Unit {
        val copy = NesSong().also { it.back(song.moment()) }
        return { f -> Wav.write(f, 48000) { NesEngine.export(copy, 48000, it) } }
    }

    var page = Page.SONG; private set
    private val held = java.util.EnumSet.noneOf(Btn::class.java)

    var ch = 0; private set
    private var songRow = 0
    private var songTop = 0
    private var left = 0 // the first channel that SONG shows
    private var chain = 0
    private var phrase = 0
    var instr = 0; private set
    private var macro = 0
    private var stepAt = 0
    private val curRow = IntArray(Page.entries.size)
    private val curCol = IntArray(Page.entries.size)
    private var listTop = 0
    private var helpPage = 0

    // The values that A puts into an empty spot.
    private var lastChain = 0
    private var lastPhrase = 0
    private val lastNote = intArrayOf(37, 37, 37, 9, 1, 37, 37, 25)
    private val lastInstr = IntArray(8)
    private var lastVol = 15
    private var lastFx = Fx.id('C')
    private val lastValue = IntArray(Fx.LETTERS.length).also { it[Fx.id('C')] = 0x37; it[Fx.id('T')] = 150; it[Fx.id('N')] = 6; it[Fx.id('Y')] = 15; it[Fx.id('V')] = 0x45 }

    private var insertAt = -1
    private var insertTime = 0L
    private var swapFrom = -1 // the instrument that a second A replaces, if it was there before the first A
    private var previewing = -1

    private var markRow = -1; private var markCol = 0; private var markCh = 0; private var markStage = 0
    private var clip: List<List<Pair<Kind, Int>>> = emptyList()

    private var before: Cells.Moment? = null
    private val undo = ArrayDeque<Cells.Moment>()
    private val redo = ArrayDeque<Cells.Moment>()
    private var message = ""; private var messageTime = 0L
    private var files: List<String> = emptyList()
    private var mine: List<String> = emptyList()
    var clock: () -> Long = { System.nanoTime() / 1_000_000 }

    override fun say(s: String) { message = s; messageTime = clock() }

    // ================================ buttons ============================================

    /** Whether B went down by itself. In the list it does something when it is let go, as B with a direction moves. */
    private var onlyB = false

    override fun press(b: Btn, repeat: Boolean) {
        onlyB = b == Btn.B && held.isEmpty()
        if (held.isEmpty()) before = song.moment()
        held.add(b)
        val sel = Btn.SELECT in held; val a = Btn.A in held; val bb = Btn.B in held
        when (b) {
            Btn.UP, Btn.DOWN, Btn.LEFT, Btn.RIGHT -> {
                val dx = if (b == Btn.LEFT) -1 else if (b == Btn.RIGHT) 1 else 0
                val dy = if (b == Btn.UP) -1 else if (b == Btn.DOWN) 1 else 0
                when {
                    sel && page == Page.LIST -> if (!repeat) back()
                    page == Page.LIST -> if (bb) list.jump(dx, dy) else if (!a) list.move(dx, dy)
                    sel -> if (!repeat) {
                        val x = page.ordinal % 5 + dx; val y = page.ordinal / 5 + dy
                        if (x in 0..4 && y in 0..1) goTo(Page.entries[y * 5 + x])
                    }
                    a && bb -> {}
                    a -> edit(dx, -dy)
                    bb && markRow < 0 -> browse(dx, dy)
                    else -> move(dx, dy)
                }
            }
            Btn.A -> if (!repeat) when {
                page == Page.LIST -> if (bb) clearSpare() else if (!sel) openPart()
                sel && markRow >= 0 -> { markRow = -1; cloneUnderCursor() }
                sel -> paste()
                bb -> cut()
                else -> { markRow = -1; activate() }
            }
            Btn.B -> if (!repeat) when {
                page == Page.LIST -> if (a) clearSpare()
                sel -> mark()
                a -> cut()
                markRow >= 0 -> { copy(); markRow = -1; say("COPIED") }
                page == Page.HELP -> goTo(Page.PHRASE)
            }
            Btn.START -> if (!repeat) startStop(sel)
            Btn.SELECT -> {}
        }
    }

    override fun release(b: Btn) {
        held.remove(b)
        if (onlyB && b == Btn.B && page == Page.LIST) takeNumber()
        onlyB = false
        if (b == Btn.A) quiet()
        if (held.isEmpty()) commit()
    }

    override fun releaseAll() { for (b in Btn.entries) if (b in held) release(b) }

    private fun quiet() { if (previewing >= 0) { engine.previewOff(previewing); previewing = -1 } }

    private fun commit() {
        val was = before ?: return
        before = null
        if (song.same(was)) return
        undo.addLast(was)
        if (undo.size > 40) undo.removeFirst()
        redo.clear()
        warn()
    }

    private fun change(f: () -> Unit) { if (before != null) f() else { before = song.moment(); f(); commit() } }

    override fun undo() = swap(undo, redo, "UNDO")
    override fun redo() = swap(redo, undo, "REDO")

    private fun swap(from: ArrayDeque<Cells.Moment>, to: ArrayDeque<Cells.Moment>, what: String) {
        releaseAll()
        val b = from.removeLastOrNull() ?: return say("NOTHING TO $what")
        to.addLast(song.moment())
        song.back(b)
        stayInside()
        if (page == Page.LIST) list.open(list.ch)
        say(what)
    }

    /** After the song changed as a whole, the cursor may stand on something that is gone. */
    private fun stayInside() {
        markRow = -1
        if (ch >= song.active) {
            ch = song.active - 1
            chain = song[songAt()].let { if (it == NONE) 0 else it }
            curRow[Page.CHAIN.ordinal] = 0
            phrase = song[chainAt(0)].let { if (it == NONE) 0 else it }
        }
        showChannel()
        scroll()
    }

    private fun startStop(wholeSong: Boolean) {
        if (engine.playing) return engine.stop()
        markRow = -1
        when {
            page == Page.LIST -> list.here?.let { engine.playPhrase(it.ch, it.number) }
            wholeSong || page == Page.SONG || page == Page.PROJECT || page == Page.FILES || page == Page.MIXER -> {
                if ((0 until song.active).all { song[S.SONG + songRow * 8 + it] == NONE }) say("NOTHING ON THIS ROW")
                engine.playSong(songRow)
            }
            page == Page.CHAIN -> {
                if (song[chainAt(0)] == NONE) say("EMPTY CHAIN")
                engine.playChain(ch, chain)
            }
            else -> engine.playPhrase(ch, phrase)
        }
    }

    // ================================ organizing phrases ================================

    private val phrases = ChainPhrases(song, S.CHANNELS) { p -> engine.playing && engine.voices.any { it.playing && it.phrase == p.number && it.ch == p.ch } }
    private val list = PhraseList(object : PhraseList.Source by phrases {
        override val channelNames get() = S.CHANNELS.copyOfRange(0, song.active)
        override fun notes(p: Part) = phrases.notes(p).also { for (i in it.indices) if (it[i] > S.NOTES) it[i] = 0 }
    })

    /** The buttons at the lower right of SONG, CHAIN and PHRASE. */
    private val hasButtons get() = page == Page.SONG || page == Page.CHAIN || page == Page.PHRASE

    private fun button(i: Int) {
        if (i == 2) return goTo(Page.LIST)
        quiet()
        change { if (i == 0) addNew() else copyHere() }
    }

    private fun songAt(r: Int = songRow) = S.SONG + r * 8 + ch
    private fun chainAt(r: Int) = S.CHAIN + (chain * 16 + r) * 2

    /** NEW: a chain with a phrase in it on SONG, and a phrase after the one here on CHAIN and PHRASE. */
    private fun addNew() {
        if (page == Page.SONG) {
            var r = songRow
            while (r < ChainSong.MANY - 1 && song[songAt(r)] != NONE) r++
            if (song[songAt(r)] != NONE) return say("NO ROOM")
            val c = song.newChain(r, ch); if (c < 0) return say("NONE LEFT")
            songRow = r; scroll(); chain = c; phraseOfChain(0)
            lastChain = chain; lastPhrase = phrase
            return say("CHAIN ${Values.number(c)}, PHRASE ${Values.number(phrase)}")
        }
        val here = curRow[Page.CHAIN.ordinal]
        if (page == Page.PHRASE && song[chainAt(here)] != phrase) {
            val p = song.freePhrase(phrase + 1); if (p < 0) return say("NONE LEFT")
            phrase = p; lastPhrase = p
            return say("${Values.number(p)} IS IN NO CHAIN YET")
        }
        val at = song.newPhrase(chain, if (song[chainAt(here)] == NONE) here else here + 1)
        if (at < 0) return say(if (song.steps(chain).size == 16) "THE CHAIN IS FULL" else "NONE LEFT")
        phraseOfChain(at); lastPhrase = phrase; curRow[Page.PHRASE.ordinal] = 0
        say("NEW PHRASE ${Values.number(phrase)}")
    }

    /** COPY: what is here becomes one of its own, so that changing it changes nothing else. */
    private fun copyHere() {
        if (page == Page.SONG) {
            val c = song[songAt()]; if (c == NONE) return say("NO CHAIN HERE")
            val to = song.copyChain(c); if (to < 0) return say("NONE LEFT")
            song[songAt()] = to; chain = to; lastChain = to
            return say("${Values.number(to)} IS A COPY OF ${Values.number(c)}")
        }
        val a = chainAt(curRow[Page.CHAIN.ordinal])
        val p = if (page == Page.CHAIN) song[a] else phrase
        if (p == NONE) return say("NO PHRASE HERE")
        val to = song.copyPhrase(p); if (to < 0) return say("NONE LEFT")
        val inChain = song[a] == p
        if (inChain) song[a] = to
        phrase = to; lastPhrase = to
        say(if (inChain) "${Values.number(to)} IS A COPY OF ${Values.number(p)}" else "${Values.number(to)} IS IN NO CHAIN YET")
    }

    /** Opens what the list's cursor is on, where the song plays it. */
    private fun openPart() {
        val q = list.here ?: return
        ch = q.ch; showChannel(); phrase = q.number; lastPhrase = phrase
        if (q.row >= 0) { songRow = q.row; chain = q.chain; curRow[Page.CHAIN.ordinal] = q.step; scroll() }
        curRow[Page.PHRASE.ordinal] = 0
        goTo(Page.PHRASE)
    }

    private fun takeNumber() {
        val q = list.here ?: return
        clip = listOf(listOf(Kind.PHRASE to q.number)); lastPhrase = q.number
        say("${Values.number(q.number)}: PASTE IN CHAIN")
    }

    private fun clearSpare() {
        val q = list.here ?: return
        if (!list.onSpare) return say("IN USE, IT STAYS")
        song.clearPhrase(q.number)
        list.open(list.ch); say("${Values.number(q.number)} IS EMPTY NOW")
    }

    private fun sortNumbers() {
        engine.stop()
        song.sortNumbers()
        chain = song[songAt()].let { if (it == NONE) 0 else it }
        phrase = song[S.CHAIN + chain * 32].let { if (it == NONE) 0 else it }
        curRow[Page.CHAIN.ordinal] = 0; lastChain = chain; lastPhrase = phrase
        say("NUMBERS ARE IN ORDER")
    }

    private fun nameIt() {
        if (page == Page.PHRASE) phrase.let { p -> host.askText("Name of phrase ${Values.number(p)}", song.phraseName(p), 8) { n -> change { song.setPhraseName(p, n.trim()) } } }
        else songRow.let { r -> host.askText("Name of the part from row ${Values.number(r)}", song.rowName(r), 8) { n -> change { song.setRowName(r, n.trim()) } } }
    }

    // Where the open chain or phrase stands in the song, looked up a few times a second.
    private var placeOf = -1; private var placeTime = 0L; private var place = ""; private var uses = 0

    private fun look() {
        val key = chain * 100000 + phrase * 8 + songRow * 3 + ch + page.ordinal * 7
        if (key == placeOf && clock() - placeTime in 0..400) return
        placeOf = key; placeTime = clock()
        if (page == Page.SONG) {
            uses = song[songAt()].let { if (it == NONE) 0 else song.chainUses(it) }
            place = song.partName(songRow).let { if (it.isEmpty()) "TAP A ROW NO. TO NAME" else "PART: $it" } + if (uses > 1) "  ${uses}X" else ""
            return
        }
        uses = if (page == Page.CHAIN) song.chainUses(chain) else song.uses(phrase)
        val at = if (page == Page.PHRASE && phrase !in song.steps(chain)) null else song.rowOf(chain, ch, songRow)
        place = if (uses == 0) "NOT IN THE SONG" else if (at == null) "PLAYED ${uses}X"
            else "${S.CHANNELS[at.second]} ROW ${Values.number(at.first)} ${song.partName(at.first)}".trim() + if (uses > 1) " ${uses}X" else ""
    }

    // Said once each time one is opened, as a change to something that plays in many places is easily made by mistake.
    private var warned = false
    private fun warn() {
        if (warned || page != Page.PHRASE && page != Page.CHAIN || message.isNotEmpty() && clock() - messageTime in 0..1500) return
        placeOf = -1; look()
        if (uses > 1) say("CHANGED IN $uses PLACES")
        warned = true
    }

    private val visited = ArrayList<Page>()

    override fun back(): Boolean {
        val p = visited.removeLastOrNull() ?: return false
        goTo(p)
        visited.removeLastOrNull()
        return true
    }

    override fun goToTab(i: Int) = goTo(Page.entries[i])

    fun goTo(p: Page) {
        markRow = -1
        if (p == page) return
        visited += page
        if (visited.size > 20) visited.removeAt(0)
        // Moving to the right follows whatever is under the cursor.
        if (page == Page.SONG && (p == Page.CHAIN || p == Page.PHRASE)) song[songAt()].let { if (it != NONE) { chain = it; if (p == Page.PHRASE) phraseOfChain(0) } }
        else if (page == Page.CHAIN && p == Page.PHRASE) phraseOfChain(row)
        else if (page == Page.PHRASE && (p == Page.INSTR || p == Page.DRAW || p == Page.SOUNDS) && ch != S.DMC) instr = instrHere()
        if (p == Page.LIST) list.open(ch, if (page == Page.SONG) song[songAt()].let { if (it == NONE) -1 else song[S.CHAIN + it * 32] } else phrase, songRow)
        page = p; warned = false
        if (p == Page.FILES) files = host.listSongs()
        if (p == Page.SOUNDS) mine = host.listPresets(KIND)
        if (p == Page.FILES || p == Page.SOUNDS) curRow[p.ordinal] = 0
        listTop = 0
        stayInside()
    }

    private fun phraseOfChain(r: Int) {
        val p = song[chainAt(r)]
        if (p != NONE) { if (p != phrase) warned = false; phrase = p; curRow[Page.CHAIN.ordinal] = r }
    }

    /** The instrument in use at the cursor: the last one named above it, or the last one used on the channel. */
    private fun instrHere(): Int {
        for (r in curRow[Page.PHRASE.ordinal] downTo 0) song[S.phrase(phrase, r) + 1].let { if (it != NONE) return it }
        return lastInstr[ch]
    }

    // ================================ screens ============================================

    private val isGrid get() = page == Page.SONG || page == Page.CHAIN || page == Page.PHRASE

    private var row: Int
        get() = if (page == Page.SONG) songRow else curRow[page.ordinal]
        set(v) { if (page == Page.SONG) songRow = v else curRow[page.ordinal] = v }
    private var col: Int
        get() = if (page == Page.SONG) ch - left else curCol[page.ordinal]
        set(v) { if (page == Page.SONG) ch = v + left else curCol[page.ordinal] = v }

    private fun grid(r: Int, x: Int, room: Int, kind: Kind, addr: Int, help: String = "") = Cell(x / 8, r, kind, addr, help = help, x = x, room = room)

    /** The cells of row [r] on a grid screen. */
    private fun gridRow(r: Int): List<Cell> = when (page) {
        Page.SONG -> List(4) { grid(2 + r - songTop, 24 + it * 24, 18, Kind.CHAIN, S.SONG + r * 8 + it + left, "CHAIN") }
        Page.CHAIN -> chainAt(r).let { listOf(grid(2 + r, 24, 18, Kind.PHRASE, it, "PHRASE"), grid(2 + r, 45, 25, Kind.SIGNED, it + 1, if (ch == S.NOI || ch == S.DMC) "NO EFFECT ON ${S.CHANNELS[ch]}" else "TRANSPOSE SEMITONES")) }
        Page.PHRASE -> {
            val a = S.phrase(phrase, r); val m = S.more(phrase, r); val xs = if (col < 5) COL_X else COL_X2; val ws = if (col < 5) COL_W else COL_W2
            listOf(
                Kind.NOTE to a, Kind.INSTR to a + 1, Kind.VOLUME to m, Kind.CMD to a + 2, Kind.VALUE to a + 3, Kind.CMD to m + 1, Kind.VALUE to m + 2,
            ).mapIndexed { k, (kind, at) -> grid(2 + r, xs[k], ws[k], kind, at) }
        }
        else -> emptyList()
    }

    private fun cursorCell(): Cell? = if (isGrid) gridRow(row).getOrNull(col) else null

    private fun act(row: Int, text: String, help: String, col: Int = 1, f: () -> Unit) = listOf(Field(col, row, text, text.length.coerceAtMost(14), help, act = f))

    /** The rows of a screen that isn't a grid. */
    private fun fields(): List<List<Field>> = when (page) {
        Page.PROJECT -> {
            fun num(r: Int, label: String, a: Int, x10: Int, range: IntRange, help: String) =
                listOf(Field(9, r, if (a == NesSong.TEMPO) "${song[a]}" else Values.number(song[a]), 3, help, label, edit = { x, up -> song[a] = (song[a] + x + up * x10).coerceIn(range); stayInside() }))
            listOf(
                num(2, "TEMPO", NesSong.TEMPO, 10, 32..999, "150 IS NORMAL"),
                num(3, "SPEED", NesSong.SPEED, 1, 1..31, "TICKS PER ROW"),
                listOf(Field(9, 4, Values.number(song[S.TRANSPOSE]), 3, "TRANSPOSE SEMITONES", "TRANSP", edit = { x, up -> song[S.TRANSPOSE] = (song[S.TRANSPOSE] + x + up * 16) and 255 })),
                listOf(Field(9, 5, if (song.vrc6) "ON" else "OFF", 3, "3 MORE CHANNELS", "VRC6", edit = { _, _ -> switchVrc6() }, act = { switchVrc6() })),
                listOf(Field(9, 7, colors.name, 5, "A+LEFT/RIGHT: CHANGE", "COLOR", edit = { x, up ->
                    theme = (theme + x + up).mod(Tracker.THEMES.size); host.themeChanged() })),
                act(9, "HELP", "A: OPEN") { goTo(Page.HELP) },
                act(11, "LICENSES", "A: SHOW") { host.showLicenses() },
                act(13, "SYSTEM: NES", "A: CHANGE") { host.pickSystem() },
                act(14, if (host.mono) "AUDIO: MONO" else "AUDIO: STEREO", "A: MONO OR STEREO") { host.mono = !host.mono },
                act(16, "PHRASE LIST", "A: OPEN") { goTo(Page.LIST) },
                act(17, "SORT NUMBERS", "A: IN SONG ORDER") { sortNumbers() },
            )
        }
        Page.FILES -> listOf(
            act(2, "SAVE", "A: SAVE " + song.name.take(12)) { save(song.name) },
            act(3, "SAVE AS...", "A: SAVE A COPY") {
                host.askText("Save as", if (song.name == "UNTITLED") "" else song.name, 16) { n ->
                    if (n.isNotBlank()) { change { song.name = n.trim() }; save(song.name) }
                }
            },
            act(4, "NEW SONG", "A: START EMPTY") { replaceSong { song.clear(); NesSounds.starters(song) } },
            act(5, "EXPORT WAV", "A: MAKE AUDIO FILE") { host.exportWav() },
            act(6, "EXPORT SONG", "A: MAKE SONG FILE") { host.exportSong() },
            act(7, "OPEN FILE", "A: OPEN SONG FILE") { host.importSong() },
            act(8, "DEMO SONG", "A: OPEN THE DEMO") { replaceSong { NesDemo.fill(song) } },
        ) + files.mapIndexed { i, n ->
            act(10 + i - listTop, n, "A: LOAD  B+A: DELETE") {
                val b = host.loadSong(n)
                if (b == null || !openBytes(b) && !host.openElsewhere(b)) say("CAN'T READ SONG")
            }
        }
        Page.SOUNDS -> sounds().mapIndexed { i, n -> act(2 + i - listTop, n, if (n in mine) "A: LOAD  B+A: DELETE" else "A: LOAD") { loadSound(n) } }
        Page.MIXER -> (0 until song.active).map { c ->
            listOf(Field(11, 2 + c, if (engine.mute[c]) "OFF" else "ON", 3, "A: MUTE  A+RIGHT:SOLO", LONG_NAMES[c], edit = { _, _ -> solo(c) },
                act = { engine.mute[c] = !engine.mute[c] }))
        }
        Page.INSTR -> listOf(listOf(Field(7, 2, song.instrName(instr).ifEmpty { "------" }.take(8), 8, "A: TYPE A NAME", "NAME", 0,
            edit = { x, up -> instr = (instr + x + up * 16).coerceIn(0, NesSong.INSTRUMENTS - 1) },
            act = { host.askText("Name of the instrument", song.instrName(instr), 12) { n -> change { song.setInstrName(instr, n.trim()) } } }))) +
            (0 until NesSong.MACROS).map { m -> List(3) { k -> setting(m, k, 6 + k * 3, 5 + m, if (k == 0) arrayOf("VOL", "ARP", "PITCH", "DUTY")[m] else "", 0) } } +
            listOf(listOf(arpMode(7, 10, "ARP IS")), act(12, "SEE OR DRAW>", "A: OPEN") { goTo(Page.DRAW) },
                act(15, "SAVE>", "A: KEEP AS PRESET", 16) { saveSound() }, act(16, "LOAD>", "A: PICK A PRESET", 16) { goTo(Page.SOUNDS) })
        Page.DRAW -> listOf(List(NesSong.STEPS) { Field(0, 0, "", 0, "DRAW WITH A FINGER") },
            MACRO_NAMES.mapIndexed { m, n -> Field(m * 4, 14, n.take(3), 3, VALUE_HELP[m], edit = { x, _ -> macro = (macro + x).mod(4); curCol[page.ordinal] = macro }, act = { macro = m }) },
            listOf(setting(macro, 0, 4, 15, "LEN", 0), setting(macro, 1, 12, 15, "LOOP", 7), setting(macro, 2, 19, 15, "REL", 15))) +
            if (macro == NesSong.ARP) listOf(listOf(arpMode(7, 17, "ARP IS"))) else emptyList()
        else -> emptyList()
    }

    /** Length, loop or release of a sequence. */
    private fun setting(m: Int, k: Int, col: Int, row: Int, label: String, labelCol: Int): Field {
        val a = song.macro(instr, m)
        val v = song[a + k]
        return Field(col, row, if (k == 0) Values.number(v) else if (v == NONE) "--" else Values.number(v), 2, SETTING_HELP[k], label, labelCol, edit = { x, up ->
            if (k == 0) setLength(m, v + x + up * 8)
            else song[a + k] = ((if (v == NONE) -1 else v) + x + up * 8).coerceIn(-1, song[a] - 1).let { if (it < 0) NONE else it }
        }, act = {
            // A puts the loop or release where the cursor was in the drawing, or takes it away.
            if (k > 0) { if (song[a] == 0) say("DRAW FIRST") else song[a + k] = if (v == NONE) stepAt.coerceAtMost(song[a] - 1) else NONE }
        })
    }

    private fun arpMode(col: Int, row: Int, label: String): Field {
        val a = song.macro(instr, NesSong.ARP) + NesSong.M_FIXED
        val flip = { song[a] = if (song[a] == 0) 1 else 0 }
        return Field(col, row, if (song[a] == 0) "ADDED" else "FIXED", 5, "TO THE NOTE, OR ALONE", label, 0, edit = { _, _ -> flip() }, act = { flip() })
    }


    /** Only decides whether the three channels show and sound. What is written on them stays in the song and its file. */
    private fun switchVrc6() {
        song[NesSong.VRC6] = if (song.vrc6) 0 else 1
        stayInside()
        say(if (song.vrc6) "VP1 VP2 SAW ADDED" else "THEIR NOTES ARE KEPT")
    }

    private fun save(name: String) {
        val go = {
            say(if (host.saveSong(name, song.toBytes())) "SAVED" else "SAVING FAILED")
            files = host.listSongs(); currentFile = name
        }
        if (name != currentFile && name in host.listSongs()) host.confirm("Replace the saved song “$name”?") { go() } else go()
    }

    override fun openBytes(b: ByteArray): Boolean {
        val s = NesSong()
        if (!s.fromBytes(b)) return false
        replaceSong { song.back(s.moment()) }
        currentFile = song.name
        return true
    }

    private fun replaceSong(f: () -> Unit) {
        engine.stop()
        change(f)
        currentFile = ""
        songRow = 0; songTop = 0; ch = 0; left = 0; curRow.fill(0); curCol.fill(0); instr = 0; stepAt = 0
        chain = song[S.SONG].let { if (it == NONE) 0 else it }
        phrase = song[S.CHAIN + chain * 32].let { if (it == NONE) 0 else it }
        lastChain = chain; lastPhrase = phrase; lastInstr.fill(0)
        page = Page.SONG
        markRow = -1
        say("UNDO GOES BACK")
    }

    // Saved instruments, apart from songs

    private fun sounds() = mine + NesSounds.ALL.map { it.name }.filter { it !in mine }

    private fun saveSound() {
        val b = song.instrBytes(instr)
        host.askText("Save instrument as", song.instrName(instr), 12) { n ->
            val name = n.trim().uppercase()
            if (name.isNotEmpty()) {
                val go = { say(if (host.savePreset(KIND, name, b)) "SAVED" else "SAVING FAILED"); mine = host.listPresets(KIND) }
                if (name in mine) host.confirm("Replace your sound “$name”?") { go() } else go()
            }
        }
    }

    private fun loadSound(n: String) {
        if (n in mine) {
            val b = host.loadPreset(KIND, n)
            if (b == null || b.size != NesSong.INSTR_SIZE) return say("CAN'T READ IT")
            song.putInstr(instr, b)
            song.setInstrName(instr, n)
        } else NesSounds.load(song, instr, n)
        goTo(Page.INSTR)
        say("LOADED $n")
        val on = NesSounds.ALL.firstOrNull { it.name == n }?.ch ?: ch
        hear(if (n in mine) ch else on, instr)
    }

    // ================================ cursor =============================================

    private fun move(dx: Int, dy: Int) {
        when (page) {
            Page.SONG -> {
                songRow = (songRow + dy).coerceIn(0, ChainSong.MANY - 1); ch = (ch + dx).coerceIn(0, song.active - 1); showChannel()
                // A marked block stays within the channels on the screen.
                if (markRow >= 0) markCol = (markCh - left).coerceIn(0, 3)
                scroll()
            }
            Page.CHAIN, Page.PHRASE -> {
                if (page == Page.PHRASE && markRow < 0 && row + dy !in 0..15) {
                    // The phrases of a chain follow each other without a seam. At its ends the cursor stays where it is.
                    val r = song.stepBeside(chain, curRow[Page.CHAIN.ordinal], phrase, dy)
                    if (r >= 0) { phraseOfChain(r); row = if (dy > 0) 0 else 15 }
                    return
                }
                row = (row + dy).mod(16)
                col = (col + dx).coerceIn(0, gridRow(row).size - 1)
            }
            Page.HELP -> helpPage = (helpPage + dx + dy).mod(HELP.size)
            else -> {
                val f = fields(); val i = page.ordinal
                if (f.isEmpty()) return
                curRow[i] = (curRow[i] + dy).mod(f.size)
                val w = f[curRow[i]].size
                if (dy != 0) curCol[i] = if (page == Page.DRAW) (if (curRow[i] == 0) stepAt else if (curRow[i] == 1) macro else 0) else curCol[i].coerceAtMost(w - 1)
                else curCol[i] = if (page == Page.DRAW && curRow[i] == 0) (curCol[i] + dx).mod(w) else (curCol[i] + dx).coerceIn(0, w - 1)
                landed()
                scroll()
            }
        }
    }

    private fun showChannel() { left = left.coerceIn((ch - 3).coerceAtLeast(0), ch).coerceAtMost(song.active - 4) }

    /** Some screens show what the cursor stands on. */
    private fun landed() {
        if (page == Page.DRAW && curRow[page.ordinal] == 0) stepAt = curCol[page.ordinal]
        if (page == Page.DRAW && curRow[page.ordinal] == 1) macro = curCol[page.ordinal]
        if (page == Page.INSTR && curRow[page.ordinal] in 1..4) macro = curRow[page.ordinal] - 1
    }

    private fun scroll() {
        songTop = songTop.coerceIn((songRow - 15).coerceAtLeast(0), songRow)
        if (isGrid || page == Page.HELP || page == Page.LIST) return
        val i = page.ordinal
        // The list has to be where it was to know how long it is.
        val f = fields()
        curRow[i] = curRow[i].coerceIn(0, (f.size - 1).coerceAtLeast(0))
        curCol[i] = curCol[i].coerceIn(0, ((f.getOrNull(curRow[i])?.size ?: 1) - 1).coerceAtLeast(0))
        if (page == Page.SOUNDS) listTop = listTop.coerceIn((curRow[i] - 15).coerceAtLeast(0), curRow[i])
        if (page == Page.FILES) listTop = if (curRow[i] < ACTIONS) 0 else listTop.coerceIn((curRow[i] - ACTIONS - 7).coerceAtLeast(0), curRow[i] - ACTIONS)
    }

    /** B with a direction: jump to neighboring chains, phrases, channels or numbers. */
    private fun browse(dx: Int, dy: Int) {
        when (page) {
            Page.SONG -> { songRow = (songRow + dy * 16).coerceIn(0, ChainSong.MANY - 1); ch = (ch + dx).coerceIn(0, song.active - 1); showChannel(); scroll() }
            Page.CHAIN -> {
                val r = songRow + dy; val c = ch + dx
                if (r in 0 until ChainSong.MANY && c in 0 until song.active) {
                    val v = song[S.SONG + r * 8 + c]
                    if (v != NONE) { songRow = r; ch = c; chain = v; warned = false; scroll() }
                }
            }
            Page.PHRASE -> if (dx != 0) {
                val c = ch + dx
                if (c in 0 until song.active) {
                    val v = song[S.SONG + songRow * 8 + c]
                    if (v != NONE) { ch = c; chain = v; phraseOfChain(0) }
                }
            } else {
                val r = curRow[Page.CHAIN.ordinal] + dy
                if (r in 0..15) phraseOfChain(r)
            }
            Page.INSTR, Page.DRAW -> instr = (instr + dx - dy * 16).coerceIn(0, S.INSTRUMENTS - 1)
            else -> move(dx, dy)
        }
    }

    // ================================ editing ============================================

    private fun emptyValue(k: Kind) = when (k) { Kind.CHAIN, Kind.PHRASE, Kind.INSTR, Kind.VOLUME -> NONE; else -> 0 }

    private fun isEmpty(c: Cell) = when (c.kind) {
        Kind.CHAIN, Kind.PHRASE, Kind.INSTR, Kind.VOLUME -> song[c.addr] == NONE
        Kind.NOTE, Kind.CMD -> song[c.addr] == 0
        else -> false
    }

    /** A by itself. */
    private fun activate() {
        if (page == Page.HELP) { helpPage = (helpPage + 1) % HELP.size; return }
        val c = cursorCell() ?: run {
            fields().getOrNull(curRow[page.ordinal])?.getOrNull(curCol[page.ordinal])?.act?.invoke()
            if (page == Page.DRAW) hear(ch, instr)
            return
        }
        val again = insertAt == c.addr && clock() - insertTime < 450
        if (again && c.kind == Kind.NOTE) {
            // Pressed again on a new note: first a cut, then a release.
            song[c.addr + 1] = NONE
            song[c.addr] = if (song[c.addr] == S.CUT) S.RELEASE else S.CUT
            say(if (song[c.addr] == S.CUT) "CUT: STOPS THE NOTE" else "REL: LETS IT FADE")
            insertTime = clock()
            return quiet()
        }
        insertAt = -1
        if (isEmpty(c)) { insert(c); insertAt = c.addr; insertTime = clock(); swapFrom = -1 }
        else if (again) insertNew(c)
        else {
            remember(c)
            // An instrument number can be swapped for a new one without clearing it first.
            if (c.kind == Kind.INSTR) { insertAt = c.addr; insertTime = clock(); swapFrom = song[c.addr] }
        }
        hearCell(c)
    }

    private fun insert(c: Cell) {
        when (c.kind) {
            Kind.CHAIN -> song[c.addr] = lastChain
            Kind.PHRASE -> song[c.addr] = lastPhrase
            Kind.NOTE -> { song[c.addr] = lastNote[ch]; if (ch != S.DMC && song[c.addr + 1] == NONE) song[c.addr + 1] = lastInstr[ch] }
            Kind.INSTR -> song[c.addr] = lastInstr[ch]
            Kind.VOLUME -> song[c.addr] = lastVol
            Kind.CMD -> { song[c.addr] = lastFx; song[c.addr + 1] = lastValue[lastFx] }
            else -> {}
        }
    }

    /** A pressed twice: use the next free chain, phrase or instrument. */
    private fun insertNew(c: Cell) {
        val free = when (c.kind) {
            Kind.CHAIN -> { song[c.addr] = NONE; song.freeChain() }
            Kind.PHRASE -> { song[c.addr] = NONE; song.freePhrase() }
            Kind.INSTR -> { song[c.addr] = NONE; song.freeInstr(swapFrom) }
            else -> return remember(c)
        }
        if (free < 0) { if (swapFrom >= 0 && c.kind == Kind.INSTR) song[c.addr] = swapFrom; return say("NONE LEFT") }
        song[c.addr] = free
        remember(c)
        say((if (c.kind == Kind.INSTR) "NEW INSTR " else "NEW ") + Values.number(free))
    }

    private fun remember(c: Cell) {
        val v = song[c.addr]
        when (c.kind) {
            Kind.CHAIN -> if (v != NONE) lastChain = v
            Kind.PHRASE -> if (v != NONE) lastPhrase = v
            Kind.NOTE -> if (v in 1..S.NOTES) { lastNote[ch] = v; song[c.addr + 1].let { if (it != NONE) lastInstr[ch] = it } }
            Kind.INSTR -> if (v != NONE) lastInstr[ch] = v
            Kind.VOLUME -> if (v != NONE) lastVol = v
            Kind.CMD -> if (v != 0) { lastFx = v; lastValue[v] = song[c.addr + 1] }
            Kind.VALUE -> song[c.addr - 1].let { if (it != 0) lastValue[it] = v }
            else -> {}
        }
    }

    /** A with a direction. [up] is 1 for up and -1 for down. */
    private fun edit(dx: Int, up: Int) {
        insertAt = -1
        if (page == Page.HELP) return
        val c = cursorCell() ?: run {
            if (page == Page.DRAW && curRow[page.ordinal] == 0) {
                val a = song.macro(instr, macro)
                if (stepAt >= song[a]) setLength(macro, stepAt + 1)
                else (a + NesSong.M_VAL + stepAt).let { song[it] = (song.signed(it) + dx + up).coerceIn(NesSong.range(macro)) and 255 }
            } else fields().getOrNull(curRow[page.ordinal])?.getOrNull(curCol[page.ordinal])?.edit?.invoke(dx, up)
            if (page == Page.DRAW || page == Page.INSTR) hear(ch, instr)
            return
        }
        val v = song[c.addr]
        if (c.kind == Kind.VALUE && song[c.addr - 1] == 0) return say("PICK A COMMAND FIRST")
        if (isEmpty(c)) insert(c)
        else song[c.addr] = when (c.kind) {
            Kind.CHAIN, Kind.PHRASE -> (v + dx + up * 16).coerceIn(0, ChainSong.MANY - 1)
            // Past the highest note come the cut and the release.
            Kind.NOTE -> if (v > S.NOTES) (v + dx).coerceIn(S.NOTES, S.RELEASE) else {
                val few = ch == S.NOI || ch == S.DMC; val n = v + dx + up * if (few) 4 else 12
                if (n in 1..(if (few) 16 else S.NOTES)) n else v
            }
            Kind.INSTR -> (v + dx + up * 16).coerceIn(0, S.INSTRUMENTS - 1)
            Kind.VOLUME -> (v + dx + up * 4).coerceIn(0, 15)
            Kind.CMD -> (v + dx + up).let { if (it < 1) Fx.LETTERS.length - 1 else if (it >= Fx.LETTERS.length) 1 else it }.also { song[c.addr + 1] = lastValue[it] }
            Kind.VALUE -> Values.step(letter(c.addr - 1), v, dx, up, true, when (letter(c.addr - 1)) { 'N' -> 31; 'Y' -> 15; else -> 255 })
            else -> (v + dx + up * 16) and 255
        }
        remember(c)
        hearCell(c)
    }

    /** The letter of the command at an address. */
    private fun letter(a: Int) = Fx.LETTERS[song[a]]

    private fun setLength(m: Int, n: Int) {
        val a = song.macro(instr, m); val was = song[a]; val len = n.coerceIn(0, NesSong.STEPS)
        // New steps start out like the last one, or as something that can be heard.
        val v = if (was > 0) song[a + NesSong.M_VAL + was - 1] else if (m == NesSong.VOLUME) 15 else 0
        for (k in was until len) song[a + NesSong.M_VAL + k] = v
        song[a] = len
        for (k in intArrayOf(NesSong.M_LOOP, NesSong.M_REL)) if (song[a + k] != NONE && song[a + k] >= len) song[a + k] = NONE
    }

    private fun hearCell(c: Cell) {
        if (engine.playing || page != Page.PHRASE || c.kind != Kind.NOTE && c.kind != Kind.INSTR) return
        val n = song[S.phrase(phrase, row)]
        if (n !in 1..S.NOTES) return
        quiet()
        engine.preview(ch, n, instrHere()); previewing = ch
    }

    private fun hear(c: Int, i: Int) {
        if (engine.playing) return
        val on = if (c == NesSong.DMC) 0 else c
        quiet()
        engine.preview(on, lastNote[on], i); previewing = on
    }

    // ================================ mark, copy, paste ==================================

    private fun mark() {
        if (!isGrid) return
        if (markRow < 0) { markRow = row; markCol = col; markCh = ch; markStage = 0; return say("MARK: B COPY") }
        // Pressing B again while SELECT is held marks the column, then the whole screen.
        if (page == Page.SONG) return
        markStage++
        markRow = 0; row = 15
        if (markStage > 1) { markCol = 0; col = gridRow(0).size - 1 }
    }

    private fun block(): List<List<Cell>> {
        if (markRow < 0) return listOf(listOfNotNull(cursorCell()))
        val c = minOf(markCol, col)..maxOf(markCol, col)
        return (minOf(markRow, row)..maxOf(markRow, row)).map { r -> gridRow(r).slice(c) }
    }

    private fun copy() {
        clip = block().map { r -> r.map { it.kind to song[it.addr] } }
        if (markRow >= 0) { row = minOf(markRow, row); col = minOf(markCol, col) }
    }

    /** B and A together: clear, keeping a copy to paste. */
    private fun cut() {
        when (page) {
            Page.SONG, Page.CHAIN, Page.PHRASE -> {
                val marked = markRow >= 0; val cells = block()
                copy()
                if (!marked) cells[0].firstOrNull()?.let { c ->
                    // A single note goes together with its instrument and volume, and a command with its value.
                    val with = gridRow(row).drop(col).take(when (c.kind) { Kind.NOTE -> 3; Kind.CMD -> 2; else -> 1 })
                    clip = listOf(with.map { it.kind to song[it.addr] })
                    for (k in with) song[k.addr] = emptyValue(k.kind)
                } else for (r in cells) for (c in r) song[c.addr] = emptyValue(c.kind)
                markRow = -1
                quiet()
            }
            Page.INSTR, Page.DRAW -> if (page == Page.INSTR && curRow[page.ordinal] == 0) { song.resetInstr(instr); say("CLEARED") } else if (page == Page.DRAW || curRow[page.ordinal] in 1..4) { val a = song.macro(instr, macro)
                for (k in 0 until NesSong.MACRO_SIZE) song[a + k] = 0
                song[a + NesSong.M_LOOP] = NONE; song[a + NesSong.M_REL] = NONE }
            Page.FILES -> files.getOrNull(curRow[page.ordinal] - ACTIONS)?.let { n ->
                host.confirm("Delete the saved song “$n”?") { host.deleteSong(n); files = host.listSongs(); stayInside() }
            }
            Page.SOUNDS -> sounds().getOrNull(curRow[page.ordinal])?.let { n ->
                if (n !in mine) say("BUILT IN, IT STAYS")
                else host.confirm("Delete your sound “$n”?") { host.deletePreset(KIND, n); mine = host.listPresets(KIND); stayInside() }
            }
            else -> {}
        }
    }

    private fun paste() {
        if (!isGrid) return
        if (clip.isEmpty()) return say("NOTHING COPIED")
        var pasted = false
        clip.forEachIndexed { i, r ->
            if (page != Page.SONG && row + i > 15 || row + i >= ChainSong.MANY) return@forEachIndexed
            val target = gridRow(row + i)
            r.forEachIndexed { j, (kind, v) ->
                val c = target.getOrNull(col + j)
                if (c != null && c.kind == kind) { song[c.addr] = v; pasted = true }
            }
        }
        say(if (pasted) "PASTED" else "DOESN'T FIT HERE")
    }

    /** Copies the chain, phrase or instrument under the cursor to a free number. */
    private fun cloneUnderCursor() {
        val c = cursorCell() ?: return
        if (isEmpty(c)) return
        val from = song[c.addr]
        val to = when (c.kind) {
            Kind.CHAIN -> song.copyChain(from)
            Kind.PHRASE -> song.copyPhrase(from)
            Kind.INSTR -> song.freeInstr().also { if (it >= 0) song.copy(S.INSTR + from * S.INSTR_SIZE, S.INSTR + it * S.INSTR_SIZE, S.INSTR_SIZE) }
            else -> return say("CAN'T CLONE THIS")
        }
        if (to < 0) return say("NONE LEFT")
        song[c.addr] = to
        remember(c)
        say("CLONED ${Values.number(from)} TO ${Values.number(to)}")
    }

    override fun solo(c: Int) {
        val already = (0..7).all { engine.mute[it] == (it != c) }
        for (i in 0..7) engine.mute[i] = !already && i != c
    }

    // ================================ touch ==============================================

    /** The first of the five channels on the right. */
    private fun sideFirst() = if (ch < 5) 0 else song.active - 5

    override fun channelAt(x: Int, y: Int) =
        if (page != Page.HELP && page != Page.LIST && page != Page.DRAW && x >= 15 * 8 && y in 30 until 130) sideFirst() + (y - 30) / 20 else -1

    override val canScroll get() = page == Page.SONG || page == Page.LIST || page == Page.FILES || page == Page.SOUNDS
    override val canScrollSide get() = page == Page.SONG
    override val rowHeight get() = Pixels.CH

    override fun scrollBy(rows: Int) {
        when (page) {
            Page.LIST -> list.scroll(rows)
            Page.SONG -> {
                songTop = (songTop + rows).coerceIn(0, (song.length() + 16).coerceIn(songTop.coerceAtLeast(240), ChainSong.MANY - 16))
                songRow = songRow.coerceIn(songTop, songTop + 15)
            }
            Page.FILES, Page.SOUNDS -> { curRow[page.ordinal] = (curRow[page.ordinal] + rows).coerceIn(0, (fields().size - 1).coerceAtLeast(0)); scroll() }
            else -> {}
        }
    }

    /** Dragging sideways goes to the next channels. */
    override fun scrollSide(cols: Int) {
        if (page != Page.SONG) return
        left = (left + cols).coerceIn(0, song.active - 4); ch = ch.coerceIn(left, left + 3)
    }

    override fun tap(x: Int, y: Int) {
        fun a() { press(Btn.A); release(Btn.A) }
        channelAt(x, y).let { if (it >= 0) { engine.mute[it] = !engine.mute[it]; return } }
        if (page == Page.LIST) { if (list.tap(x, y)) a(); return }
        if (page == Page.HELP) { helpPage = (helpPage + 1) % HELP.size; return }
        if (hasButtons && x >= 126 && y in 150 until 180) return button((y - 150) / 10)
        if (y < 10 && x < 140 && (page == Page.PHRASE || page == Page.SONG)) return nameIt()
        val r = y / Pixels.CH
        if (isGrid) {
            if (page == Page.PHRASE && r == 1) { col = if (col < 5) 5 else 0; return } // to the second command and back
            val at = r - 2 + if (page == Page.SONG) songTop else 0
            if (r !in 2..17 || at >= ChainSong.MANY) return
            if (page == Page.SONG && x < 18) { songRow = at; return nameIt() }
            val cs = gridRow(at)
            val k = cs.indices.filter { cs[it].x >= 0 }.minBy { Math.abs(cs[it].x + cs[it].room / 2 - x) }
            if (at == row && k == col && markRow < 0) a() else { row = at; col = k; insertAt = -1 }
            return
        }
        val f = fields(); val i = page.ordinal
        val k = f.indices.firstOrNull { f[it].first().row == r && (f[it].first().col < 16) == (x < 15 * 8 || page == Page.DRAW) }?.takeIf { r in 2..17 } ?: return
        val c = f[k].indices.minBy { Math.abs(f[k][it].col * 8 + f[k][it].w * 4 - x) }
        if (k == curRow[i] && c == curCol[i]) a() else { curRow[i] = k; curCol[i] = c; insertAt = -1; landed(); if (page == Page.MIXER) a() }
    }

    override fun inWave(x: Int, y: Int) = page == Page.DRAW && x < WX + 134 && y in WY - 8..WY + 100
    private var drawX = -1; private var drawV = 0

    /** Draws a sequence with a finger. Drawing past the end makes it longer. */
    override fun drawWave(x: Int, y: Int, start: Boolean) {
        if (start) { before = song.moment(); drawX = -1 }
        val i = ((x - WX) / 4).coerceIn(0, NesSong.STEPS - 1)
        val r = NesSong.range(macro); val n = r.last - r.first + 1
        val v = (r.last - ((y - WY) * n).floorDiv(96)).coerceIn(r)
        val from = if (drawX < 0) i else drawX
        val a = song.macro(instr, macro)
        if (i >= song[a]) setLength(macro, i + 1)
        val steps = Math.abs(i - from)
        for (k in 0..steps) song[a + NesSong.M_VAL + from + (if (i > from) k else -k)] =
            (if (steps == 0) v else Math.round(drawV + (v - drawV) * k / steps.toFloat())) and 255
        drawX = i; drawV = v; curRow[page.ordinal] = 0; curCol[page.ordinal] = i; stepAt = i
        if (start) hear(ch, instr)
    }

    override fun endWave() { quiet(); commit() }

    // ================================ drawing ============================================

    override fun draw(p: Pixels) {
        val t = colors
        p.rect(0, 0, picW, picH, t.bg)
        if (page == Page.HELP) return drawHelp(p, t)
        if (page == Page.LIST) { list.draw(p, t); return drawStatus(p, t) }
        val title = when (page) {
            Page.SONG -> "SONG " + song.name.take(12); Page.CHAIN -> "CHAIN ${Values.number(chain)}"; Page.PHRASE -> "PHRASE ${Values.number(phrase)}"
            Page.INSTR -> "INSTR ${Values.number(instr)}"; Page.DRAW -> "INSTR ${Values.number(instr)} ${MACRO_NAMES[macro]}"
            Page.SOUNDS -> "PRESETS"; Page.PROJECT -> "PROJECT"; Page.FILES -> "FILES"; else -> "MIXER"
        }
        p.text(0, 0, title, t.accent)
        if (page == Page.PHRASE) song.phraseName(phrase).let { p.textAt(title.length * 8 + 6, 0, it.ifEmpty { "+NAME" }, if (it.isEmpty()) t.dim else t.fg, 7) }
        if (isGrid) {
            look()
            p.text(16, 14, if (page == Page.SONG) "CHAIN" else "PHRASE", t.dim)
            BUTTONS.forEachIndexed { i, b -> p.text(16, 15 + i, b, t.fg) }
            drawGrid(p, t)
        } else {
            if (page == Page.DRAW) drawGraph(p, t)
            if (page == Page.INSTR) {
                for ((k, s) in listOf("LN", "LP", "RL").withIndex()) p.text(6 + k * 3, 4, s, t.dim)
                p.text(16, 14, "PRESET", t.dim)
                for (m in 0 until NesSong.MACROS) { mini(p, t, 2 + m * 30, 143, m); p.textAt(2 + m * 30, 170, MACRO_NAMES[m].take(3), t.dim) }
            }
            if (page == Page.SOUNDS) p.text(0, 1, "FOR INSTR ${Values.number(instr)}", t.dim)
            if (page == Page.FILES) { p.text(0, 1, song.name.take(14), t.dim); p.text(0, 9, if (files.isEmpty()) "NO SAVED SONGS" else "SAVED SONGS", t.dim) }
            fields().forEachIndexed { r, cs ->
                if (page == Page.FILES && r >= ACTIONS && cs[0].row !in 10..17 || cs[0].row !in 2..17) return@forEachIndexed
                cs.forEachIndexed { i, c ->
                    if (c.label != "") p.text(c.labelCol, c.row, c.label, t.fg)
                    val on = r == curRow[page.ordinal] && i == curCol[page.ordinal]
                    val open = page == Page.DRAW && r == 1 && i == macro
                    if (on) p.text(c.col, c.row, c.text.take(14), t.bg, t.accent) else p.text(c.col, c.row, c.text.take(14), if (open) t.accent else t.fg)
                }
            }
        }
        drawSidebar(p, t)
        drawStatus(p, t)
    }

    private fun valueText(c: Cell): String = song[c.addr].let { v ->
        when (c.kind) {
            Kind.NOTE -> S.noteName(ch, v)
            Kind.VOLUME -> if (v == NONE) "-" else Values.small(v)
            Kind.CMD -> Fx.LETTERS[v].toString()
            Kind.VALUE -> if (song[c.addr - 1] == 0) "--" else Values.text(v)
            else -> Values.number(v)
        }
    }

    private fun drawGrid(p: Pixels, t: Tracker.Theme) {
        when (page) {
            Page.SONG -> {
                for (i in 0..3) p.textAt(21 + i * 24, 10, S.CHANNELS[left + i], if (left + i == ch) t.accent else t.dim, 6)
                // More channels wait to the left or right.
                if (left > 0) p.textAt(8, 10, "<", t.accent); if (left + 4 < song.active) p.textAt(112, 10, ">", t.accent)
            }
            Page.CHAIN -> p.text(0, 1, "   PH TSP NAME", t.dim)
            else -> for ((x, s) in if (col < 5) listOf(22 to "NOTE", 48 to "IN", 66 to "VL", 83 to "CMD") else listOf(23 to "IN", 41 to "VL", 57 to "CMD", 89 to "CMD")) p.textAt(x, 10, s, t.dim, 6)
        }
        for (i in 0..15) {
            val r = i + if (page == Page.SONG) songTop else 0; val y = (i + 2) * 10
            if (r % 4 == 0) p.rect(0, y, 118, 10, t.stripe)
            (if (page == Page.SONG) Values.number(r) else Values.small(r)).let { p.textAt(0, y, it, if (page == Page.SONG && song.rowName(r).isNotEmpty()) t.accent else t.dim, maxOf(5, Values.spread(it, 18))) }
            val marked = markRow >= 0 && r in minOf(markRow, row)..maxOf(markRow, row)
            gridRow(r).forEachIndexed { k, c ->
                if (c.x < 0) return@forEachIndexed
                val here = r == row && k == col; val lit = here || marked && k in minOf(markCol, col)..maxOf(markCol, col)
                val s = valueText(c); val step = maxOf(5, Values.spread(s, c.room))
                if (lit) p.rect(c.x - 1, y, s.length * step + 1, 10, if (here) t.accent else t.fg)
                p.textAt(c.x, y, s, if (lit) t.bg else if (isEmpty(c) || c.kind == Kind.VALUE && song[c.addr - 1] == 0 || c.kind == Kind.SIGNED && song[c.addr] == 0) t.dim else t.fg, step)
            }
            if (page == Page.CHAIN) song[chainAt(r)].let { if (it != NONE) p.textAt(72, y, song.phraseName(it), t.dim, 6) }
            if (engine.playing) for (v in engine.voices) if (v.playing && v.ch < song.active) {
                val here = when (page) {
                    Page.SONG -> engine.mode == Engine.Mode.SONG && v.songRow == r && v.ch - left in 0..3
                    Page.CHAIN -> engine.mode != Engine.Mode.PHRASE && v.chain == chain && v.chainRow == r
                    else -> v.phrase == phrase && v.phraseRow == r
                }
                if (here) arrow(p, if (page == Page.SONG) 18 + (v.ch - left) * 24 else 17, y + 1, t.accent)
            }
        }
    }

    private fun arrow(p: Pixels, x: Int, y: Int, c: Int) { for (i in 0..3) p.rect(x + i, y + i, 1, 7 - i * 2, c) }

    /** One step of a sequence in a box: where its bar starts from the top, and how tall it is. */
    private fun bar(m: Int, v: Int, h: Int): Pair<Int, Int> {
        val r = NesSong.range(m); val n = r.last - r.first + 1
        return (r.last - v) * h / n to maxOf(h / n, 1)
    }

    private fun mini(p: Pixels, t: Tracker.Theme, x: Int, y: Int, m: Int) {
        p.rect(x, y, 28, 24, t.stripe)
        val a = song.macro(instr, m); val len = song[a]
        for (i in 0 until 28) {
            val k = i * NesSong.STEPS / 28
            if (k < len) p.rect(x + i, y + bar(m, song.signed(a + NesSong.M_VAL + k), 22).first, 1, 2, t.fg)
        }
    }

    private fun drawGraph(p: Pixels, t: Tracker.Theme) {
        p.rect(WX, WY, 128, 96, t.stripe)
        if (macro == NesSong.ARP || macro == NesSong.PITCH) p.rect(WX, WY + 15 * 3 + 1, 128, 1, t.dim)
        val a = song.macro(instr, macro); val len = song[a]
        for (i in 0 until NesSong.STEPS) {
            val cur = curRow[page.ordinal] == 0 && i == stepAt
            if (cur) p.rect(WX + i * 4, WY, 4, 96, t.dim)
            if (i >= len) continue
            val (y, h) = bar(macro, song.signed(a + NesSong.M_VAL + i), 96)
            p.rect(WX + i * 4, WY + y, 4, h, if (cur) t.accent else t.fg)
        }
        for ((k, s) in listOf(NesSong.M_LOOP to "LOOP", NesSong.M_REL to "REL")) {
            val v = song[a + k]; if (v == NONE) continue
            val y = WY + 98 + if (k == NesSong.M_LOOP) 9 else 0
            p.rect(WX + v * 4, WY + 96, 1, y - WY - 89, t.accent); p.textAt(WX + v * 4 + 1, y - 1, s, t.accent, 6)
        }
        if (len == 0) p.text(4, 7, "DRAW HERE", t.dim)
        p.text(0, 16, if (stepAt < len) "STEP ${Values.number(stepAt)} IS ${song.signed(a + NesSong.M_VAL + stepAt)}" else "", t.dim)
    }

    private fun drawSidebar(p: Pixels, t: Tracker.Theme) {
        p.textAt(SIDE_X, 0, "T${song[NesSong.TEMPO]}", t.dim)
        if (page == Page.DRAW) return
        for (k in 0..4) {
            val c = sideFirst() + k; val v = engine.voices[c]; val y = 3 + k * 2
            p.textAt(NOTE_X, y * 10, v.shown.let { if (it == 0 || engine.mute[c]) "" else NesSong.noteName(c, it) }, t.accent)
            p.textAt(SIDE_X, y * 10, NesSong.CHANNELS[c], if (engine.mute[c]) t.dim else if (c == ch) t.accent else t.fg)
            if (engine.mute[c]) p.textAt(SIDE_X, (y + 1) * 10, "MUTE", t.dim)
            else {
                p.rect(SIDE_X, y * 10 + 13, 30, 4, t.stripe)
                p.rect(SIDE_X, y * 10 + 13, (v.loud * 30).toInt(), 4, t.accent)
            }
        }
        p.textAt(SIDE_X, 130, when (engine.mode) { Engine.Mode.STOP -> "STOP"; Engine.Mode.SONG -> "SONG"; Engine.Mode.CHAIN -> "CHN"; Engine.Mode.PHRASE -> "PHR" }, if (engine.playing) t.accent else t.dim)
    }

    private fun drawStatus(p: Pixels, t: Tracker.Theme) {
        p.text(0, 18, help().take(22), t.dim)
        if (message.isNotEmpty() && clock() - messageTime < 1800) p.text(0, 19, message.take(22), t.accent)
        else if (markRow >= 0) p.text(0, 19, "B COPY   B+A CUT", t.accent)
        else if (page == Page.LIST) p.text(0, 19, if (list.onSpare) "B+A: EMPTY IT" else "B: TAKE ITS NUMBER", t.dim)
        else if (hasButtons) p.text(0, 19, place.take(22), if (uses > 1 && page != Page.SONG) t.accent else t.dim)
    }

    private fun help(): String {
        if (page == Page.LIST) return "A:OPEN START:HEAR IT"
        val c = cursorCell() ?: return fields().getOrNull(curRow[page.ordinal])?.getOrNull(curCol[page.ordinal])?.help ?: ""
        return when (c.kind) {
            Kind.NOTE -> if (ch == S.DMC) "DRUM SAMPLE" else if (ch == S.NOI) "NOISE PITCH" else "NOTE"
            Kind.INSTR -> if (ch == S.DMC) "NOT USED BY SAMPLES" else song[c.addr].let { if (it == NONE) "INSTRUMENT" else song.instrName(it).ifEmpty { "INSTRUMENT" } }
            Kind.VOLUME -> if (ch == S.TRI) "0 IS OFF, REST IS ON" else if (ch == S.DMC) "NOT USED BY SAMPLES" else "VOLUME"
            Kind.CMD, Kind.VALUE -> Fx.HELP[song[if (c.kind == Kind.CMD) c.addr else c.addr - 1]]
            else -> c.help
        }
    }

    private fun drawHelp(p: Pixels, t: Tracker.Theme) {
        val h = HELP[helpPage]
        p.text(0, 0, h[0], t.accent)
        "${helpPage + 1}/${HELP.size}".let { p.textAt(Pixels.W - it.length * 8 - 2, 0, it, t.dim) }
        for (i in 1 until h.size) {
            val s = h[i]
            if (s.startsWith("!")) p.text(0, i + 1, s.substring(1), t.fg) else p.text(1, i + 1, s, t.dim)
        }
        p.text(0, 19, "TAP: NEXT   B: CLOSE", t.accent)
    }

    companion object {
        const val KIND = "nes"
        private val BUTTONS = arrayOf("NEW>", "COPY>", "LIST>")
        private const val ACTIONS = 7 // rows of commands above the list of saved songs
        // Where the columns of a phrase are, in pixels, and where after scrolling to the second command
        private val COL_X = intArrayOf(22, 48, 66, 83, 94, -1, -1)
        private val COL_X2 = intArrayOf(-1, 23, 41, 57, 67, 89, 99)
        // How wide each may be
        private val COL_W = intArrayOf(24, 16, 12, 8, 24, 0, 0)
        private val COL_W2 = intArrayOf(0, 16, 12, 8, 20, 8, 20)
        private const val WX = 2; private const val WY = 24
        private const val SIDE_X = 146; private const val NOTE_X = 120

        private val LONG_NAMES = arrayOf("PULSE 1", "PULSE 2", "TRIANGLE", "NOISE", "SAMPLES", "VRC6 P1", "VRC6 P2", "VRC6 SAW")
        private val MACRO_NAMES = arrayOf("VOLUME", "ARPEGGIO", "PITCH", "DUTY")
        private val VALUE_HELP = arrayOf("HOW LOUD, 0 TO 15", "SEMITONES UP OR DOWN", "BENDS A BIT EACH TICK", "PULSE WIDTH, NOISE 1")
        private val SETTING_HELP = arrayOf("STEPS, 60 A SECOND", "GOES BACK TO HERE", "FROM HERE AFTER REL")

        internal val HELP = arrayOf(
            arrayOf("BASICS",
                "!D-PAD OR TAP", "MOVE THE CURSOR", "!A", "PUT IN LAST VALUE", "!A, A ON A NEW NOTE", "CUT. AND AGAIN: REL",
                "!HOLD A + D-PAD", "CHANGE THE VALUE", "!HOLD B + A", "DELETE", "!START", "PLAY / STOP",
                "!SELECT + START", "PLAY WHOLE SONG"),
            arrayOf("MOVING AROUND",
                "!TABS", "OPEN A SCREEN", "!GO RIGHT, OR DRAG", "MORE CHANNELS", "!B + LEFT/RIGHT", "NEXT CHANNEL", "!B + UP/DOWN", "NEXT PHRASE OR CHAIN",
                "!TAP PU1 PU2 TRI...", "MUTE. HOLD: SOLO", "!TAP THE TOP OF PHRS", "SECOND COMMAND"),
            arrayOf("PHRASES",
                "!NEW>", "ADD A PHRASE AFTER", "THIS ONE", "!COPY>", "MAKE THIS ITS OWN. 3X", "BELOW MEANS THE SONG", "PLAYS IT 3 TIMES",
                "!LIST>", "ALL PHRASES, IN SONG", "ORDER. B TAKES A", "NUMBER TO PASTE IN A", "CHAIN"),
            arrayOf("NAMES AND ORDER",
                "!TAP A PHRASE'S TITLE", "GIVE IT A NAME", "!TAP A SONG ROW NO.", "NAME THE PART THAT", "STARTS THERE", "!PROJ, SORT NUMBERS",
                "NUMBERS IN SONG ORDER", "EACH CHANNEL STARTS", "AT A NEW HUNDRED. IT", "SOUNDS THE SAME"),
            arrayOf("NUMBERS",
                "!00 TO FF", "0 TO 9, THEN A TO F.", "10 IS SIXTEEN. AFTER", "FF COMES 100", "!HOLD A + UP, DOWN", "CHANGES THE FIRST OF",
                "TWO DIGITS", "!HOLD A + LEFT, RIGHT", "CHANGES THE LAST ONE", "!PROJ, TEMPO", "PLAIN BEATS A MINUTE"),
            arrayOf("COPYING",
                "!SELECT + B", "START MARKING, THEN", "MOVE. AGAIN: MARK", "COLUMN, THEN ALL", "!B", "COPY THE MARK",
                "!B + A", "CUT THE MARK", "!SELECT + A", "PASTE", "!SELECT + B, THEN A", "CLONE THE NUMBER",
                "!UNDO", "HOLD FOR REDO"),
            arrayOf("CHANNELS",
                "!PU1 PU2", "SQUARE WAVES", "!TRI", "BASS. ONLY ON OR OFF", "!NOI", "NOISE, 16 PITCHES", "!DMC", "16 DRUM SAMPLES",
                "!VP1 VP2 SAW", "THE VRC6 CHIP. IT IS", "ON PROJ. OFF HIDES", "THEM, BUT THE NOTES", "STAY IN THE SONG"),
            arrayOf("THE SONG",
                "!SONG", "WHICH CHAIN PLAYS ON", "EACH CHANNEL", "!CHAN", "PHRASES OF A CHAIN,", "AND THEIR TRANSPOSE", "!PHRS", "16 ROWS OF NOTES WITH",
                "A VOLUME, 2 COMMANDS", "!A, A", "A NEW CHAIN OR PHRASE"),
            arrayOf("INSTRUMENTS",
                "!DRAW", "WHAT HAPPENS WHILE A", "NOTE PLAYS, 60 STEPS", "A SECOND", "!LOOP", "GOES BACK TO HERE", "!REL",
                "PLAYS FROM HERE AFTER", "REL IN A PHRASE", "!ARP FIXED", "THE PITCH ITSELF, AS", "DRUMS NEED", "!SNDS", "READY-MADE SOUNDS"),
            commands("SAME AS GAME BOY", 1, Fx.SHARED), commands("NES COMMANDS", Fx.SHARED + 1, Fx.LETTERS.length - 1),
        )

        private fun commands(title: String, from: Int, to: Int) = arrayOf(title, *(from..to).map { "!" + Fx.LETTERS[it] + " " + Fx.HELP[it] }.toTypedArray())
    }
}
