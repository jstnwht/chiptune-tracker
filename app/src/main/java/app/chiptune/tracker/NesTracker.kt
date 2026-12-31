package app.chiptune.tracker

import app.chiptune.tracker.NesSong.Companion.NONE

/**
 * All behavior and drawing of the NES tracker, free of Android code. It looks like the Game Boy style tracker and its
 * buttons do the same. SONG shows four channels at a time and scrolls right to the others.
 */
class NesTracker(val song: NesSong, private val engine: NesEngine, private val host: Host) : Deck {
    /** Laid out like the Game Boy style tracker's screens: two rows of five. */
    enum class Page(val tab: String) {
        PROJECT("PROJ"), FILES("FILE"), MIXER("MIXR"), SOUNDS("SNDS"), HELP("HELP"),
        SONG("SONG"), FRAME("FRAM"), PATTERN("PATT"), INSTR("INST"), DRAW("DRAW"),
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

    // The cursor in the song. A channel has seven columns: note, instrument, volume, and two commands with their values.
    var frame = 0; private set
    var row = 0; private set
    var ch = 0; private set
    var col = 0; private set
    var instr = 0; private set
    private var macro = 0
    private var stepAt = 0
    private var songTop = 0
    private val curRow = IntArray(Page.entries.size)
    private val curCol = IntArray(Page.entries.size)
    private var listTop = 0
    private var helpPage = 0

    /** Whether the pattern screen moves along with the song. Moving the cursor ends that. */
    private var follow = false

    private val lastNote = intArrayOf(37, 37, 37, 9, 1, 37, 37, 25)
    private val lastInstr = IntArray(8)
    private var lastVol = 15
    private var lastFx = Fx.id('C')
    private val lastValue = IntArray(Fx.LETTERS.length).also { it[Fx.id('C')] = 0x37; it[Fx.id('T')] = 150; it[Fx.id('N')] = 6; it[Fx.id('Y')] = 15; it[Fx.id('V')] = 0x45 }

    private var insertAt = -1
    private var insertTime = 0L
    private var previewing = -1

    private var markRow = -1; private var markCol = 0; private var markStage = 0
    private var clip: List<List<Pair<Int, Int>>> = emptyList() // for each row, what kind of column and its value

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
                sel -> paste()
                bb -> cut()
                else -> { markRow = -1; activate() }
            }
            Btn.B -> if (!repeat) when {
                page == Page.LIST -> if (a) clearSpare()
                sel -> mark()
                a -> cut()
                markRow >= 0 -> { copy(); say("COPIED") }
                page == Page.HELP -> goTo(Page.PATTERN)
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

    /** After the song changed as a whole, the cursor may stand on a row or frame that is gone. */
    private fun stayInside() {
        markRow = -1
        frame = frame.coerceAtMost(song.frames - 1); row = row.coerceAtMost(song.rows - 1)
        ch = ch.coerceAtMost(song.channels - 1)
        scroll()
    }

    private fun startStop(wholeSong: Boolean) {
        if (engine.playing) return engine.stop()
        markRow = -1
        if (page == Page.LIST) return list.here?.let { if (it.row >= 0) { follow = false; engine.playFrame(it.row) } } ?: Unit
        if (!wholeSong && (page == Page.PATTERN || page == Page.INSTR || page == Page.SOUNDS || page == Page.DRAW)) { follow = false; engine.playFrame(frame) }
        else { follow = true; engine.playSong(frame) }
    }

    // ================================ screens ============================================

    // ================================ organizing patterns ===============================

    private val list = PhraseList(object : PhraseList.Source {
        override val channelNames get() = NesSong.CHANNELS.copyOf(song.channels).requireNoNulls()
        override val title = "PATTERNS"
        override val rowWord = "FRAME"
        override fun parts(ch: Int) = song.parts(ch)
        override fun spare() = (0 until song.channels).flatMap { song.spare(it) }
        override fun partName(row: Int) = song.partName(row)
        override fun nameOf(p: Part) = song.patternName(p.ch, p.number).ifEmpty { if (p.row < 0) NesSong.CHANNELS[p.ch] else "" }
        // The picture has 16 steps for the whole pattern, however long it is.
        override fun notes(p: Part) = IntArray(16) { i ->
            (song.rows * i / 16 until maxOf(song.rows * (i + 1) / 16, song.rows * i / 16 + 1)).map { song[song.cell(p.ch, p.number, it)] }.firstOrNull { it in 1..NesSong.NOTES } ?: 0
        }
        override fun sounding(p: Part) = engine.playing && pattern(p.ch, engine.frame.coerceIn(0, song.frames - 1)) == p.number
    })

    /** The buttons at the lower right of SONG and PATT. */
    private val hasButtons get() = page == Page.SONG || page == Page.PATTERN

    private fun button(i: Int) {
        if (i == 2) return goTo(Page.LIST)
        follow = false; quiet()
        change {
            val was = pattern()
            val p = if (i == 0) song.freePattern(ch, was + 1) else song.copyPattern(ch, was)
            if (p < 0) say("NONE LEFT") else {
                song[song.order(frame, ch)] = p
                say(if (i == 0) "NEW PATTERN ${Values.number(p)}" else "${Values.number(p)} IS A COPY OF ${Values.number(was)}")
            }
        }
    }

    /** Opens what the list's cursor is on, where the song plays it. */
    private fun openPart() {
        val q = list.here ?: return
        if (q.row < 0) return say("PASTE IT IN A FRAME").also { takeNumber() }
        follow = false
        ch = q.ch; frame = q.row; row = 0
        goTo(Page.PATTERN)
    }

    private fun takeNumber() {
        val q = list.here ?: return
        taken = q.number; takenFrom = q.ch
        say("${Values.number(q.number)}: PASTE ON SONG")
    }
    private var taken = -1; private var takenFrom = 0

    private fun clearSpare() {
        val q = list.here ?: return
        if (!list.onSpare) return say("IN USE, IT STAYS")
        for (r in 0 until NesSong.MAX_ROWS) for (k in 0 until COLS) song[song.cell(q.ch, q.number, r) + k] = emptyValue(k)
        song.setPatternName(q.ch, q.number, "")
        list.open(list.ch); say("${Values.number(q.number)} IS EMPTY NOW")
    }

    private fun sortNumbers() { engine.stop(); change { song.sortNumbers() }; say("NUMBERS ARE IN ORDER") }

    private fun nameIt() {
        val c = ch; val f = frame; val p = pattern()
        if (page == Page.PATTERN) host.askText("Name of pattern ${Values.number(p)}", song.patternName(c, p), 8) { n -> change { song.setPatternName(c, p, n.trim()) } }
        else host.askText("Name of the part from frame ${Values.number(f)}", song.frameName(f), 8) { n -> change { song.setFrameName(f, n.trim()) } }
    }

    private val uses get() = song.uses(ch, pattern())

    // Said once each time one is opened, as a change to something that plays in many places is easily made by mistake.
    private var warned = -1
    private fun warn() {
        val key = pattern() * 8 + ch
        if (page != Page.PATTERN || warned == key || message.isNotEmpty() && clock() - messageTime in 0..1500) return
        warned = key
        if (uses > 1) say("CHANGED IN $uses FRAMES")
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
        if (page == Page.PATTERN && (p == Page.INSTR || p == Page.DRAW || p == Page.SOUNDS) && ch != NesSong.DMC) instr = instrHere()
        page = p; warned = -1
        if (p == Page.LIST) list.open(ch, pattern(), frame)
        if (p == Page.FILES) files = host.listSongs()
        if (p == Page.SOUNDS) mine = host.listPresets(KIND)
        if (p == Page.FILES || p == Page.SOUNDS) curRow[p.ordinal] = 0
        if (p == Page.FRAME) curRow[p.ordinal] = ch
        listTop = 0
        stayInside()
    }

    private fun pattern(c: Int = ch, f: Int = frame) = song[song.order(f, c)]
    private fun cell(r: Int = row, c: Int = ch) = song.cell(c, pattern(c), r)

    /** The instrument in use at the cursor: the last one named above it, or the last one used on the channel. */
    private fun instrHere(): Int {
        for (r in row downTo 0) song[cell(r) + NesSong.C_INSTR].let { if (it != NONE) return it }
        return lastInstr[ch]
    }

    private fun act(row: Int, text: String, help: String, col: Int = 1, f: () -> Unit) = listOf(Field(col, row, text, text.length.coerceAtMost(14), help, act = f))

    /** The rows of a screen that isn't a grid. */
    private fun fields(): List<List<Field>> = when (page) {
        Page.PROJECT -> {
            fun num(r: Int, label: String, a: Int, x10: Int, range: IntRange, help: String) =
                listOf(Field(9, r, if (a == NesSong.TEMPO) "${song[a]}" else Values.number(song[a]), 3, help, label, edit = { x, up -> song[a] = (song[a] + x + up * x10).coerceIn(range); stayInside() }))
            listOf(
                num(2, "TEMPO", NesSong.TEMPO, 10, 32..999, "150 IS NORMAL"),
                num(3, "SPEED", NesSong.SPEED, 1, 1..31, "TICKS PER ROW"),
                num(4, "ROWS", NesSong.ROWS, 4, 1..NesSong.MAX_ROWS, "IN EACH PATTERN"),
                listOf(Field(9, 5, if (song.vrc6) "ON" else "OFF", 3, "3 MORE CHANNELS", "VRC6", edit = { _, _ -> switchVrc6() }, act = { switchVrc6() })),
                listOf(Field(9, 7, colors.name, 5, "A+LEFT/RIGHT: CHANGE", "COLOR", edit = { x, up ->
                    theme = (theme + x + up).mod(Tracker.THEMES.size); host.themeChanged() })),
                act(9, "HELP", "A: OPEN") { goTo(Page.HELP) },
                act(11, "LICENSES", "A: SHOW") { host.showLicenses() },
                act(13, "SYSTEM: NES", "A: CHANGE") { host.pickSystem() },
                act(14, if (host.mono) "AUDIO: MONO" else "AUDIO: STEREO", "A: MONO OR STEREO") { host.mono = !host.mono },
                act(16, "PATTERN LIST", "A: OPEN") { goTo(Page.LIST) },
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
        Page.MIXER -> (0 until song.channels).map { c ->
            listOf(Field(11, 2 + c, if (engine.mute[c]) "OFF" else "ON", 3, "A: MUTE  A+RIGHT:SOLO", LONG_NAMES[c], edit = { _, _ -> solo(c) },
                act = { engine.mute[c] = !engine.mute[c] }))
        }
        Page.FRAME -> (0 until song.channels).map { c ->
            listOf(Field(10, 2 + c, Values.number(pattern(c)), 2, "A, A: NEW PATTERN", LONG_NAMES[c].take(8), edit = { x, up -> stepPattern(c, x + up * 16) }, act = { newPattern(c) }))
        } + ORDER_ACTS.mapIndexed { i, (n, h) -> act(11 + i, n, h) { orderAction(i) } }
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


    private fun stepPattern(c: Int, by: Int) = song.order(frame, c).let { song[it] = (song[it] + by).coerceIn(0, NesSong.PATTERNS - 1) }

    /** A twice on a pattern number: one that is still empty. */
    private fun newPattern(c: Int) {
        val a = song.order(frame, c)
        if (insertAt == a && clock() - insertTime < 450) {
            val p = song.freePattern(c, song[a] + 1)
            if (p < 0) say("NONE LEFT") else { song[a] = p; say("NEW ${Values.number(p)}") }
            insertAt = -1
        } else { insertAt = a; insertTime = clock() }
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
        frame = 0; row = 0; ch = 0; col = 0; instr = 0; stepAt = 0; songTop = 0; follow = false
        lastInstr.fill(0)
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
            Page.PATTERN -> {
                follow = false
                if (markRow >= 0) { row = (row + dy).coerceIn(0, song.rows - 1); col = (col + dx).coerceIn(0, COLS - 1); return }
                // The frames follow each other without a seam.
                row += dy
                if (row < 0) { if (frame > 0) { frame--; row = song.rows - 1 } else row = 0 }
                if (row >= song.rows) { if (frame < song.frames - 1) { frame++; row = 0 } else row = song.rows - 1 }
                // So do the channels, to the left and right.
                val flat = (flat + dx).coerceIn(0, song.channels * COLS - 1)
                ch = flat / COLS; col = flat % COLS
            }
            Page.SONG -> {
                if (dy != 0) { follow = false; frame = (frame + dy).coerceIn(0, song.frames - 1); row = 0 }
                ch = (ch + dx).coerceIn(0, song.channels - 1)
                scroll()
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

    /** Some screens show what the cursor stands on. */
    private fun landed() {
        if (page == Page.DRAW && curRow[page.ordinal] == 0) stepAt = curCol[page.ordinal]
        if (page == Page.DRAW && curRow[page.ordinal] == 1) macro = curCol[page.ordinal]
        if (page == Page.INSTR && curRow[page.ordinal] in 1..4) macro = curRow[page.ordinal] - 1
        if (page == Page.FRAME && curRow[page.ordinal] < song.channels) ch = curRow[page.ordinal]
    }

    private fun scroll() {
        songTop = songTop.coerceIn((frame - 15).coerceAtLeast(0), frame)
        if (page == Page.SONG || page == Page.PATTERN || page == Page.HELP || page == Page.LIST) return
        val i = page.ordinal
        // The list has to be where it was to know how long it is.
        val f = fields()
        curRow[i] = curRow[i].coerceIn(0, (f.size - 1).coerceAtLeast(0))
        curCol[i] = curCol[i].coerceIn(0, ((f.getOrNull(curRow[i])?.size ?: 1) - 1).coerceAtLeast(0))
        if (page == Page.SOUNDS) listTop = listTop.coerceIn((curRow[i] - 15).coerceAtLeast(0), curRow[i])
        if (page == Page.FILES) listTop = if (curRow[i] < ACTIONS) 0 else listTop.coerceIn((curRow[i] - ACTIONS - 7).coerceAtLeast(0), curRow[i] - ACTIONS)
    }

    /** B with a direction: longer steps. */
    private fun browse(dx: Int, dy: Int) {
        when (page) {
            Page.PATTERN, Page.FRAME -> {
                follow = false
                ch = (ch + dx).coerceIn(0, song.channels - 1)
                frame = (frame + dy).coerceIn(0, song.frames - 1)
                if (page == Page.FRAME && dx != 0) curRow[page.ordinal] = ch
            }
            Page.SONG -> { follow = false; frame = (frame + dy * 16).coerceIn(0, song.frames - 1); row = 0; move(dx, 0) }
            Page.INSTR, Page.DRAW -> instr = (instr + dx - dy * 16).coerceIn(0, NesSong.INSTRUMENTS - 1)
            else -> move(dx, dy)
        }
    }

    // ================================ editing ============================================

    private fun emptyValue(c: Int) = if (c == 1 || c == 2) NONE else 0

    /** A by itself. */
    private fun activate() {
        val again = clock() - insertTime < 450
        when (page) {
            Page.PATTERN -> {
                follow = false
                val a = cell()
                if (again && insertAt == a + col && col == 0) {
                    // Pressed again on a new note: first a cut, then a release.
                    song[a + 1] = NONE
                    song[a] = if (song[a] == NesSong.CUT) NesSong.RELEASE else NesSong.CUT
                    say(if (song[a] == NesSong.CUT) "CUT: STOPS THE NOTE" else "REL: LETS IT FADE")
                    insertTime = clock()
                    return quiet()
                }
                insertAt = -1
                if (song[a + col] == emptyValue(col) && col != 4 && col != 6) { insert(a); insertAt = a + col; insertTime = clock() } else remember(a)
                if (col == 0 || col == 1) hearCell()
            }
            Page.SONG -> newPattern(ch)
            Page.HELP -> helpPage = (helpPage + 1) % HELP.size
            else -> {
                fields().getOrNull(curRow[page.ordinal])?.getOrNull(curCol[page.ordinal])?.act?.invoke()
                if (page == Page.DRAW) hear(ch, instr)
            }
        }
    }

    private fun insert(a: Int) {
        when (col) {
            0 -> { song[a] = lastNote[ch]; if (ch != NesSong.DMC && song[a + 1] == NONE) song[a + 1] = lastInstr[ch] }
            1 -> song[a + 1] = lastInstr[ch]
            2 -> song[a + 2] = lastVol
            3, 5 -> { song[a + col] = lastFx; song[a + col + 1] = lastValue[lastFx] }
        }
    }

    private fun remember(a: Int) {
        when (col) {
            0 -> if (song[a] in 1..NesSong.NOTES) { lastNote[ch] = song[a]; song[a + 1].let { if (it != NONE) lastInstr[ch] = it } }
            1 -> song[a + 1].let { if (it != NONE) lastInstr[ch] = it }
            2 -> song[a + 2].let { if (it != NONE) lastVol = it }
            3, 5 -> song[a + col].let { if (it != 0) { lastFx = it; lastValue[it] = song[a + col + 1] } }
            4, 6 -> song[a + col - 1].let { if (it != 0) lastValue[it] = song[a + col] }
        }
    }

    /** A with a direction. [up] is 1 for up and -1 for down. */
    private fun edit(dx: Int, up: Int) {
        insertAt = -1
        when (page) {
            Page.PATTERN -> {
                follow = false
                val a = cell(); val v = song[a + col]
                if ((col == 4 || col == 6) && song[a + col - 1] == 0) return say("PICK A COMMAND FIRST")
                if (v == emptyValue(col) && col != 4 && col != 6) insert(a)
                else song[a + col] = when (col) {
                    // Past the highest note come the cut and the release.
                    0 -> if (v > NesSong.NOTES) (v + dx).coerceIn(NesSong.NOTES, NesSong.RELEASE) else {
                        val n = v + dx + up * if (ch == NesSong.NOI || ch == NesSong.DMC) 4 else 12
                        if (n in 1..(if (ch == NesSong.NOI || ch == NesSong.DMC) 16 else NesSong.NOTES)) n else v
                    }
                    1 -> (v + dx + up * 16).coerceIn(0, NesSong.INSTRUMENTS - 1)
                    2 -> (v + dx + up * 4).coerceIn(0, 15)
                    3, 5 -> (v + dx + up).let { if (it < 1) Fx.LETTERS.length - 1 else if (it >= Fx.LETTERS.length) 1 else it }.also { song[a + col + 1] = lastValue[it] }
                    else -> Values.step(Fx.LETTERS[song[a + col - 1]], v, dx, up, true, when (Fx.LETTERS[song[a + col - 1]]) { 'N' -> 31; 'Y' -> 15; else -> 255 })
                }
                remember(a)
                if (col < 2) hearCell()
            }
            Page.SONG -> stepPattern(ch, dx + up * 16)
            Page.HELP -> {}
            else -> {
                if (page == Page.DRAW && curRow[page.ordinal] == 0) {
                    val a = song.macro(instr, macro)
                    if (stepAt >= song[a]) setLength(macro, stepAt + 1)
                    else (a + NesSong.M_VAL + stepAt).let { song[it] = (song.signed(it) + dx + up).coerceIn(NesSong.range(macro)) and 255 }
                } else fields().getOrNull(curRow[page.ordinal])?.getOrNull(curCol[page.ordinal])?.edit?.invoke(dx, up)
                if (page == Page.DRAW || page == Page.INSTR) hear(ch, instr)
            }
        }
    }

    private fun setLength(m: Int, n: Int) {
        val a = song.macro(instr, m); val was = song[a]; val len = n.coerceIn(0, NesSong.STEPS)
        // New steps start out like the last one, or as something that can be heard.
        val v = if (was > 0) song[a + NesSong.M_VAL + was - 1] else if (m == NesSong.VOLUME) 15 else 0
        for (k in was until len) song[a + NesSong.M_VAL + k] = v
        song[a] = len
        for (k in intArrayOf(NesSong.M_LOOP, NesSong.M_REL)) if (song[a + k] != NONE && song[a + k] >= len) song[a + k] = NONE
    }

    private fun orderAction(i: Int) {
        val f = song.frames
        if (i < 3) {
            if (f >= NesSong.MAX_FRAMES) return say("NONE LEFT")
            val at = frame + 1
            val fresh = IntArray(8)
            for (c in 0..7) {
                val now = song[song.order(frame, c)]
                fresh[c] = if (i == 1) now else song.freePattern(c, now + 1)
                // A hidden channel must not get in the way. It plays the same again, or an empty pattern.
                if (fresh[c] < 0 && c >= song.channels) fresh[c] = if (i == 2) now else (0 until NesSong.PATTERNS).firstOrNull { song.patternEmpty(c, it) } ?: -1
                if (fresh[c] < 0) return say("NONE LEFT")
                if (i == 2 && fresh[c] != now) { song.copy(song.cell(c, now, 0), song.cell(c, fresh[c], 0), NesSong.MAX_ROWS * NesSong.CELL); song.setPatternName(c, fresh[c], song.patternName(c, now)) }
            }
            song.copy(song.order(at, 0), song.order(at + 1, 0), (f - at) * 8)
            // The names of parts move along with their frames.
            song.copy(NesSong.FRAME_NAME + at * 8, NesSong.FRAME_NAME + (at + 1) * 8, (f - at) * 8); song.setFrameName(at, "")
            for (c in 0..7) song[song.order(at, c)] = fresh[c]
            song[NesSong.FRAMES] = f + 1
            frame = at; row = 0
            say(arrayOf("NEW", "REPEATED AS", "COPIED TO")[i] + " FRAME ${Values.number(at)}")
        } else {
            if (f == 1) return say("ONE HAS TO STAY")
            song.copy(song.order(frame + 1, 0), song.order(frame, 0), (f - frame) * 8)
            val name = song.frameName(frame)
            song.copy(NesSong.FRAME_NAME + (frame + 1) * 8, NesSong.FRAME_NAME + frame * 8, (f - frame) * 8)
            if (name.isNotEmpty() && song.frameName(frame).isEmpty()) song.setFrameName(frame, name)
            song[NesSong.FRAMES] = f - 1
            say("FRAME REMOVED")
        }
        stayInside()
    }

    private fun hearCell() {
        val n = song[cell()]
        if (engine.playing || n !in 1..NesSong.NOTES) return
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

    private val flat get() = ch * COLS + col

    private fun mark() {
        if (page != Page.PATTERN) return
        follow = false
        if (markRow < 0) { markRow = row; markCol = flat; markStage = 0; return say("MARK: B COPY") }
        // Pressing B again while SELECT is held marks the channel, then the whole frame.
        markStage++
        markRow = 0; row = song.rows - 1
        if (markStage == 1) { markCol = ch * COLS; col = COLS - 1 } else { markCol = 0; ch = song.channels - 1; col = COLS - 1 }
    }

    private fun area(): Pair<IntRange, IntRange> = if (markRow < 0) row..row to flat..flat
        else minOf(markRow, row)..maxOf(markRow, row) to minOf(markCol, flat)..maxOf(markCol, flat)

    private fun copy() {
        val (rs, cs) = area()
        clip = rs.map { r -> cs.map { it % COLS to song[song.cell(it / COLS, pattern(it / COLS), r) + it % COLS] } }
        if (markRow >= 0) { row = rs.first; ch = cs.first / COLS; col = cs.first % COLS }
        markRow = -1
    }

    private fun cut() {
        when (page) {
            Page.PATTERN -> {
                follow = false
                val (rs, cs) = area()
                if (markRow < 0) {
                    // A single note goes together with its instrument and volume, and a command with its value.
                    val with = when (col) { 0 -> 0..2; 3 -> 3..4; 5 -> 5..6; else -> col..col }
                    clip = listOf(with.map { it to song[cell() + it] })
                    for (k in with) song[cell() + k] = emptyValue(k)
                } else {
                    copy()
                    for (r in rs) for (c in cs) song[song.cell(c / COLS, pattern(c / COLS), r) + c % COLS] = emptyValue(c % COLS)
                }
                quiet()
            }
            Page.INSTR, Page.DRAW -> if (page == Page.INSTR && curRow[page.ordinal] == 0) { song.resetInstr(instr); say("CLEARED") } else if (page == Page.DRAW || curRow[page.ordinal] in 1..4) { val a = song.macro(instr, macro)
                for (k in 0 until NesSong.MACRO_SIZE) song[a + k] = 0
                song[a + NesSong.M_LOOP] = NONE; song[a + NesSong.M_REL] = NONE }
            Page.SONG -> orderAction(3)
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
        if (page == Page.SONG && taken >= 0) {
            // A number from the list. Each channel has its own patterns.
            if (takenFrom != ch) return say("IT IS FOR ${NesSong.CHANNELS[takenFrom]}")
            song[song.order(frame, ch)] = taken
            return say("PASTED")
        }
        if (page != Page.PATTERN) return
        if (clip.isEmpty()) return say("NOTHING COPIED")
        follow = false
        if (clip[0][0].first != col) {
            // The columns must match. The cursor may stand anywhere in the channel.
            col = clip[0][0].first
        }
        clip.forEachIndexed { i, r ->
            if (row + i < song.rows) r.forEachIndexed { j, (kind, v) ->
                val c = flat + j
                if (c < song.channels * COLS && c % COLS == kind) song[song.cell(c / COLS, pattern(c / COLS), row + i) + kind] = v
            }
        }
        say("PASTED")
    }

    override fun solo(c: Int) {
        val already = (0..7).all { engine.mute[it] == (it != c) }
        for (i in 0..7) engine.mute[i] = !already && i != c
    }

    // ================================ touch ==============================================

    /** The first of the four channels that SONG shows, and the first of the five on the right. */
    private fun songLeft() = (ch - 2).coerceIn(0, song.channels - 4)
    private fun sideFirst() = if (ch < 5) 0 else song.channels - 5

    /** Patterns are shown sixteen rows at a time, and four letters further when the second command is in use. */
    private val patternTop get() = row / 16 * 16
    private val colX get() = if (col < 5) COL_X else COL_X2
    private val colW get() = if (col < 5) COL_W else COL_W2

    override fun channelAt(x: Int, y: Int) =
        if (page != Page.HELP && page != Page.LIST && page != Page.DRAW && x >= 15 * 8 && y in 30 until 130) sideFirst() + (y - 30) / 20 else -1

    override val canScroll get() = page != Page.DRAW && page != Page.HELP
    override val canScrollSide get() = page == Page.SONG || page == Page.PATTERN
    override val rowHeight get() = Pixels.CH

    override fun scrollBy(rows: Int) {
        when (page) {
            Page.LIST -> list.scroll(rows)
            Page.PATTERN -> { follow = false; markRow = -1; row = (row + rows).coerceIn(0, song.rows - 1) }
            Page.SONG -> { follow = false; frame = (frame + rows).coerceIn(0, song.frames - 1); row = 0; scroll() }
            Page.FILES, Page.SOUNDS -> { curRow[page.ordinal] = (curRow[page.ordinal] + rows).coerceIn(0, (fields().size - 1).coerceAtLeast(0)); scroll() }
            else -> {}
        }
    }

    /** Dragging sideways goes to the next channels. */
    override fun scrollSide(cols: Int) {
        if (page != Page.SONG && page != Page.PATTERN) return
        markRow = -1
        ch = (ch + cols).coerceIn(0, song.channels - 1)
    }

    override fun tap(x: Int, y: Int) {
        fun a() { press(Btn.A); release(Btn.A) }
        channelAt(x, y).let { if (it >= 0) { engine.mute[it] = !engine.mute[it]; return } }
        if (page == Page.LIST) { if (list.tap(x, y)) a(); return }
        if (hasButtons && x >= 126 && y in 150 until 180) return button((y - 150) / 10)
        if (hasButtons && y < 10 && x < 140) return nameIt()
        val r = y / Pixels.CH
        when (page) {
            Page.PATTERN -> {
                if (r == 1) { col = if (col < 5) 5 else 0; return } // to the second command and back
                val at = patternTop + r - 2
                if (r !in 2..17 || at >= song.rows) return
                follow = false
                val k = (0 until COLS).filter { colX[it] >= 0 }.minBy { Math.abs(colX[it] + colW[it] / 2 - x) }
                if (at == row && k == col && markRow < 0) a() else { row = at; col = k; insertAt = -1 }
            }
            Page.SONG -> {
                val f = songTop + r - 2
                if (r !in 2..17 || f >= song.frames) return
                if (x < 18) { follow = false; if (f != frame) row = 0; frame = f; return nameIt() }
                val c = songLeft() + ((x - 20) / 24).coerceIn(0, 3)
                if (f == frame && c == ch) a() else { follow = false; if (f != frame) row = 0; frame = f; ch = c }
            }
            Page.HELP -> helpPage = (helpPage + 1) % HELP.size
            else -> {
                val f = fields(); val i = page.ordinal
                val k = f.indices.firstOrNull { f[it].first().row == r && (f[it].first().col < 16) == (x < 15 * 8 || page == Page.DRAW) }?.takeIf { r in 2..17 } ?: return
                val c = f[k].indices.minBy { Math.abs(f[k][it].col * 8 + f[k][it].w * 4 - x) }
                if (k == curRow[i] && c == curCol[i]) a() else { curRow[i] = k; curCol[i] = c; insertAt = -1; landed(); if (page == Page.MIXER) a() }
            }
        }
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
        if (follow && engine.mode == NesEngine.Mode.SONG) {
            frame = engine.frame.coerceIn(0, song.frames - 1); row = engine.row.coerceIn(0, song.rows - 1)
            songTop = songTop.coerceIn((frame - 15).coerceAtLeast(0), frame)
        }
        p.rect(0, 0, picW, picH, t.bg)
        if (page == Page.HELP) return drawHelp(p, t)
        if (page == Page.LIST) {
            list.draw(p, t)
            p.text(0, 18, if (list.onSpare) "B: TAKE  B+A: EMPTY IT" else "A:OPEN START:HEAR IT", t.dim)
            if (message.isNotEmpty() && clock() - messageTime < 1800) p.text(0, 19, message.take(22), t.accent)
            else p.text(0, 19, "B: TAKE ITS NUMBER", t.dim)
            return
        }
        p.text(0, 0, when (page) {
            Page.SONG -> "SONG"; Page.FRAME -> "FRAME ${Values.number(frame)}"; Page.PATTERN -> "${NesSong.CHANNELS[ch]} PATT ${Values.number(pattern())}"
            Page.INSTR -> "INSTR ${Values.number(instr)}"; Page.DRAW -> "INSTR ${Values.number(instr)} ${MACRO_NAMES[macro]}"
            Page.SOUNDS -> "PRESETS"; Page.PROJECT -> "PROJECT"; Page.FILES -> "FILES"; else -> "MIXER"
        }, t.accent)
        when (page) {
            Page.SONG -> drawSong(p, t)
            Page.PATTERN -> drawPattern(p, t)
            else -> {
                if (page == Page.DRAW) drawGraph(p, t)
                if (page == Page.INSTR) {
                    for ((k, s) in listOf("LN", "LP", "RL").withIndex()) p.text(6 + k * 3, 4, s, t.dim)
                    p.text(16, 14, "PRESET", t.dim)
                    for (m in 0 until NesSong.MACROS) { mini(p, t, 2 + m * 30, 143, m); p.textAt(2 + m * 30, 170, MACRO_NAMES[m].take(3), t.dim) }
                }
                if (page == Page.SOUNDS) p.text(0, 1, "FOR INSTR ${Values.number(instr)}", t.dim)
                if (page == Page.FRAME) p.text(0, 1, "PATTERNS", t.dim)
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
        }
        if (page == Page.PATTERN) song.patternName(ch, pattern()).let { p.textAt((9 + Values.number(pattern()).length) * 8 + 5, 0, it.ifEmpty { "+NAME" }, if (it.isEmpty()) t.dim else t.fg, 6) }
        if (hasButtons) {
            p.textAt(128, 140, "PATT", t.dim)
            BUTTONS.forEachIndexed { i, b -> p.text(16, 15 + i, b, t.fg) }
        }
        drawSidebar(p, t)
        val help = help()
        p.text(0, 18, help.take(22), t.dim)
        if (message.isNotEmpty() && clock() - messageTime < 1800) p.text(0, 19, message.take(22), t.accent)
        else if (markRow >= 0) p.text(0, 19, "B COPY   B+A CUT", t.accent)
        else if (hasButtons) {
            val n = uses; val part = song.partName(frame)
            p.text(0, 19, (if (page == Page.SONG && part.isEmpty()) "TAP A ROW NO. TO NAME" else "FRAME ${Values.number(frame)}/${Values.number(song.frames - 1)} $part".trim() + if (n > 1) " ${n}X" else "").take(22), if (n > 1 && page == Page.PATTERN) t.accent else t.dim)
        }
    }

    private fun arrow(p: Pixels, x: Int, y: Int, c: Int) { for (i in 0..3) p.rect(x + i, y + i, 1, 7 - i * 2, c) }

    private fun drawSong(p: Pixels, t: Tracker.Theme) {
        val left = songLeft()
        for (k in 0..3) p.textAt(21 + k * 24, 10, NesSong.CHANNELS[left + k], if (left + k == ch) t.accent else t.dim, 6)
        // More channels wait to the left or right.
        if (left > 0) p.textAt(8, 10, "<", t.accent); if (left + 4 < song.channels) p.textAt(112, 10, ">", t.accent)
        for (i in 0..15) {
            val f = songTop + i; val y = i + 2
            if (f % 4 == 0) p.rect(0, y * 10, 118, 10, t.stripe)
            Values.number(f).let { p.textAt(0, y * 10, it, if (f < song.frames && song.frameName(f).isNotEmpty()) t.accent else t.dim, maxOf(5, Values.spread(it, 18))) }
            for (k in 0..3) {
                val c = left + k
                if (f >= song.frames) { p.text(3 + k * 3, y, "--", t.dim); continue }
val n = Values.number(pattern(c, f)); val on = f == frame && c == ch; val step = maxOf(5, Values.spread(n, 18))
                if (on) p.rect(23 + k * 24, y * 10, n.length * step + 1, 10, t.accent)
                p.textAt(24 + k * 24, y * 10, n, if (on) t.bg else t.fg, step)
            }
            if (engine.playing && engine.frame == f) arrow(p, 18, y * 10 + 1, t.accent)
        }
    }

    private fun fieldText(k: Int, a: Int, c: Int) = song[a + k].let { v ->
        when (k) {
            0 -> NesSong.noteName(c, v)
            1 -> if (v == NONE) "--" else Values.number(v)
            2 -> if (v == NONE) "-" else Values.small(v)
            3, 5 -> Fx.LETTERS[v].toString()
            else -> if (song[a + k - 1] == 0) "--" else Values.text(v)
        }
    }

    private fun drawPattern(p: Pixels, t: Tracker.Theme) {
        for ((x, s) in if (col < 5) listOf(22 to "NOTE", 48 to "IN", 66 to "VL", 83 to "CMD") else listOf(23 to "IN", 41 to "VL", 57 to "CMD", 89 to "CMD")) p.textAt(x, 10, s, t.dim, 6)
        val (rs, cs) = area()
        for (i in 0..15) {
            val r = patternTop + i; val y = i + 2
            if (r >= song.rows) break
            if (r % 4 == 0) p.rect(0, y * 10, 118, 10, t.stripe)
            Values.number(r).let { p.textAt(0, y * 10, it, t.dim, Values.spread(it, 18)) }
            val a = cell(r)
            for (k in 0 until COLS) {
                val x = colX[k]; if (x < 0) continue
                val here = r == row && k == col; val marked = markRow >= 0 && r in rs && ch * COLS + k in cs
                val text = fieldText(k, a, ch); val step = maxOf(5, Values.spread(text, colW[k]))
                if (here || marked) p.rect(x - 1, y * 10, text.length * step + 1, 10, if (here) t.accent else t.fg)
                p.textAt(x, y * 10, text, if (here || marked) t.bg else if (song[a + k] == emptyValue(k)) t.dim else t.fg, step)
            }
            if (engine.playing && engine.frame == frame && engine.row == r) arrow(p, 18, y * 10 + 1, t.accent)
        }
    }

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
        p.textAt(SIDE_X, 130, when (engine.mode) { NesEngine.Mode.STOP -> "STOP"; NesEngine.Mode.SONG -> "SONG"; else -> "FRAM" }, if (engine.playing) t.accent else t.dim)
    }

    private fun help(): String = when (page) {
        Page.PATTERN -> {
            val a = cell()
            when (col) {
                0 -> if (ch == NesSong.DMC) "DRUM SAMPLE" else if (ch == NesSong.NOI) "NOISE PITCH" else "NOTE"
                1 -> if (ch == NesSong.DMC) "NOT USED BY SAMPLES" else song[a + 1].let { if (it == NONE) "INSTRUMENT" else song.instrName(it).ifEmpty { "INSTRUMENT" } }
                2 -> if (ch == NesSong.TRI) "0 IS OFF, REST IS ON" else if (ch == NesSong.DMC) "NOT USED BY SAMPLES" else "VOLUME"
                else -> Fx.HELP[song[a + if (col < 5) 3 else 5]]
            }
        }
        Page.SONG -> "A, A: NEW PATTERN"
        else -> fields().getOrNull(curRow[page.ordinal])?.getOrNull(curCol[page.ordinal])?.help ?: ""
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
        private const val COLS = 7
        // Where the columns of a pattern are, in pixels, and where after scrolling to the second command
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
        private val ORDER_ACTS = listOf("ADD NEW" to "WITH EMPTY PATTERNS", "REPEAT" to "THE SAME PATTERNS", "COPY" to "A COPY TO CHANGE", "REMOVE" to "TAKE THIS FRAME OUT")

        internal val HELP = arrayOf(
            arrayOf("BASICS",
                "!D-PAD OR TAP", "MOVE THE CURSOR", "!A", "PUT IN LAST VALUE", "!A, A ON A NEW NOTE", "CUT. AND AGAIN: REL",
                "!HOLD A + D-PAD", "CHANGE THE VALUE", "!HOLD B + A", "DELETE", "!START", "LOOP FRAME / STOP",
                "!SELECT + START", "PLAY WHOLE SONG"),
            arrayOf("MOVING AROUND",
                "!TABS", "OPEN A SCREEN", "!GO RIGHT, OR DRAG", "MORE CHANNELS", "!B + LEFT/RIGHT", "NEXT CHANNEL", "!B + UP/DOWN", "NEXT FRAME",
                "!TAP PU1 PU2 TRI...", "MUTE. HOLD: SOLO", "!TAP THE TOP OF PATT", "SECOND COMMAND"),
            arrayOf("PATTERNS",
                "!NEW>", "AN EMPTY ONE HERE", "!COPY>", "MAKE THIS ITS OWN. 3X", "BELOW MEANS 3 FRAMES", "PLAY IT", "!LIST>", "ALL PATTERNS, IN SONG",
                "ORDER. B TAKES A", "NUMBER TO PASTE ON", "SONG"),
            arrayOf("NAMES AND ORDER",
                "!TAP A PATTERN'S TITLE", "GIVE IT A NAME", "!TAP A SONG ROW NO.", "NAME THE PART THAT", "STARTS THERE", "!PROJ, SORT NUMBERS",
                "NUMBERS IN SONG ORDER", "IT SOUNDS THE SAME"),
            arrayOf("NUMBERS",
                "!00 TO FF", "0 TO 9, THEN A TO F.", "10 IS SIXTEEN. AFTER", "FF COMES 100", "!HOLD A + UP, DOWN", "CHANGES THE FIRST OF",
                "TWO DIGITS", "!HOLD A + LEFT, RIGHT", "CHANGES THE LAST ONE", "!PROJ, TEMPO", "PLAIN BEATS A MINUTE"),
            arrayOf("COPY AND PASTE",
                "!SELECT + B", "START MARKING", "!B AGAIN", "CHANNEL, THEN FRAME", "!B, WHILE MARKING", "COPY", "!SELECT + A", "PASTE",
                "!UNDO", "UNDO. HOLD: REDO"),
            arrayOf("CHANNELS",
                "!PU1 PU2", "SQUARE WAVES", "!TRI", "BASS. ONLY ON OR OFF", "!NOI", "NOISE, 16 PITCHES", "!DMC", "16 DRUM SAMPLES",
                "!VP1 VP2 SAW", "THE VRC6 CHIP. TURN IT", "ON IN PROJ. OFF HIDES", "THEM, BUT THE NOTES", "STAY IN THE SONG"),
            arrayOf("THE SONG",
                "!SONG", "A LIST OF FRAMES. EACH", "PLAYS ONE PATTERN ON", "EVERY CHANNEL", "!A, A", "A NEW PATTERN", "!B + A", "REMOVE THE FRAME",
                "!FRAM", "ADD, REPEAT, COPY OR", "REMOVE FRAMES", "!PATT", "NOTES, AND 2 COMMANDS", "ON EVERY ROW"),
            arrayOf("INSTRUMENTS",
                "!DRAW", "WHAT HAPPENS WHILE A", "NOTE PLAYS, 60 STEPS", "A SECOND", "!LOOP", "GOES BACK TO HERE", "!REL",
                "PLAYS FROM HERE AFTER", "REL IN A PATTERN", "!ARP FIXED", "THE PITCH ITSELF. GOOD", "FOR DRUMS", "!SNDS", "READY-MADE SOUNDS"),
            commands("SAME AS GAME BOY", 1, Fx.SHARED), commands("NES COMMANDS", Fx.SHARED + 1, Fx.LETTERS.length - 1),
        )

        private fun commands(title: String, from: Int, to: Int) = arrayOf(title, *(from..to).map { "!" + Fx.LETTERS[it] + " " + Fx.HELP[it] }.toTypedArray())
    }
}
