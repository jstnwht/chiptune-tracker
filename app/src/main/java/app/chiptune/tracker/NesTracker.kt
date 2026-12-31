package app.chiptune.tracker

import app.chiptune.tracker.NesSong.Companion.NONE

/**
 * All behavior and drawing of the NES tracker, free of Android code. Its main screen shows every channel side by side,
 * with the one under the cursor opened up. The buttons work as in the Game Boy style tracker.
 */
class NesTracker(val song: NesSong, private val engine: NesEngine, private val host: Host) : Deck {
    enum class Page(val tab: String) {
        PATTERN("PATT"), ORDER("ORDR"), INSTR("INST"), SOUNDS("SNDS"),
        PROJECT("PROJ"), FILES("FILE"), MIXER("MIXR"), HELP("HELP")
    }

    /** One line of a screen that is a list. */
    private class Item(
        val label: String, val help: String, val gap: Int = 0,
        val value: () -> String = { "" }, val edit: ((Int, Int) -> Unit)? = null, val act: (() -> Unit)? = null,
    )

    override val sound: Sound get() = engine
    override val picW get() = 270
    override val picH get() = 300
    override val colors get() = THEMES[theme]
    override val tabs = Page.entries.map { it.tab }
    override val tab get() = page.ordinal
    override var theme = 0
    override var currentFile = ""
    override val songName get() = song.name
    override fun songBytes() = song.toBytes()
    override fun wavMaker(): (java.io.File) -> Unit {
        val copy = NesSong().also { System.arraycopy(song.d, 0, it.d, 0, NesSong.SIZE) }
        return { f -> Wav.write(f, 48000) { NesEngine.export(copy, 48000, it) } }
    }

    var page = Page.PATTERN; private set
    private val held = java.util.EnumSet.noneOf(Btn::class.java)

    // The cursor in the song. A channel has seven columns: note, instrument, volume, and two effects with their values.
    var frame = 0; private set
    var row = 0; private set
    var ch = 0; private set
    var col = 0; private set
    var instr = 0; private set
    private var macro = 0
    private var stepAt = 0
    private var macroRow = 0           // which part of the instrument screen the cursor is on
    private var orderCol = 0           // past the channels come the buttons on the right
    private var orderAct = 0
    private var orderTop = 0
    private val line = IntArray(Page.entries.size)
    private var listTop = 0
    private var helpPage = 0

    /** Whether the pattern screen moves along with the song. Moving the cursor ends that. */
    private var follow = false

    private val lastNote = intArrayOf(37, 37, 37, 9, 1, 37, 37, 25)
    private val lastInstr = IntArray(8)
    private var lastVol = 15
    private var lastFx = 1
    private val lastValue = IntArray(Fx.LETTERS.length).also { it[Fx.id('P')] = 0x80; it[Fx.id('F')] = 6; it[Fx.id('W')] = 15; it[Fx.id('4')] = 0x45 }

    private var insertAt = -1
    private var insertTime = 0L
    private var previewing = -1

    private var markRow = -1; private var markCol = 0; private var markStage = 0
    private var clip: List<List<Pair<Int, Int>>> = emptyList() // for each row, what kind of column and its value

    private var before: ByteArray? = null
    private val undo = ArrayDeque<ByteArray>()
    private val redo = ArrayDeque<ByteArray>()
    private var message = ""; private var messageTime = 0L
    private var files: List<String> = emptyList()
    private var mine: List<String> = emptyList()
    var clock: () -> Long = { System.nanoTime() / 1_000_000 }

    override fun say(s: String) { message = s; messageTime = clock() }

    // ================================ buttons ============================================

    override fun press(b: Btn, repeat: Boolean) {
        if (held.isEmpty()) before = song.d.copyOf()
        held.add(b)
        val sel = Btn.SELECT in held; val a = Btn.A in held; val bb = Btn.B in held
        when (b) {
            Btn.UP, Btn.DOWN, Btn.LEFT, Btn.RIGHT -> {
                val dx = if (b == Btn.LEFT) -1 else if (b == Btn.RIGHT) 1 else 0
                val dy = if (b == Btn.UP) -1 else if (b == Btn.DOWN) 1 else 0
                when {
                    sel -> if (!repeat) {
                        val x = page.ordinal % 4 + dx; val y = page.ordinal / 4 + dy
                        if (x in 0..3 && y in 0..1) goTo(Page.entries[y * 4 + x])
                    }
                    a && bb -> {}
                    a -> edit(dx, -dy)
                    bb && markRow < 0 -> browse(dx, dy)
                    else -> move(dx, dy)
                }
            }
            Btn.A -> if (!repeat) when {
                sel -> paste()
                bb -> cut()
                else -> { markRow = -1; activate() }
            }
            Btn.B -> if (!repeat) when {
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
        if (b == Btn.A) quiet()
        if (held.isEmpty()) commit()
    }

    override fun releaseAll() { for (b in Btn.entries) if (b in held) release(b) }

    private fun quiet() { if (previewing >= 0) { engine.previewOff(previewing); previewing = -1 } }

    private fun commit() {
        val was = before ?: return
        before = null
        if (was.contentEquals(song.d)) return
        undo.addLast(was)
        if (undo.size > 40) undo.removeFirst()
        redo.clear()
    }

    private fun change(f: () -> Unit) { if (before != null) f() else { before = song.d.copyOf(); f(); commit() } }

    override fun undo() = swap(undo, redo, "UNDO")
    override fun redo() = swap(redo, undo, "REDO")

    private fun swap(from: ArrayDeque<ByteArray>, to: ArrayDeque<ByteArray>, what: String) {
        releaseAll()
        val b = from.removeLastOrNull() ?: return say("NOTHING TO $what")
        to.addLast(song.d.copyOf())
        System.arraycopy(b, 0, song.d, 0, NesSong.SIZE)
        stayInside()
        say(what)
    }

    /** After the song changed as a whole, the cursor may stand on a row or frame that is gone. */
    private fun stayInside() {
        markRow = -1
        frame = frame.coerceAtMost(song.frames - 1); row = row.coerceAtMost(song.rows - 1)
        ch = ch.coerceAtMost(song.channels - 1); orderCol = orderCol.coerceAtMost(song.channels)
        orderTop = orderTop.coerceIn((frame - ORDER_ROWS + 1).coerceAtLeast(0), frame)
        line[page.ordinal] = line[page.ordinal].coerceIn(0, (items().size - 1).coerceAtLeast(0))
    }

    private fun startStop(wholeSong: Boolean) {
        if (engine.playing) return engine.stop()
        markRow = -1
        if (!wholeSong && (page == Page.PATTERN || page == Page.INSTR || page == Page.SOUNDS)) { follow = false; engine.playFrame(frame) }
        else { follow = true; engine.playSong(frame) }
    }

    // ================================ screens ============================================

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
        if (page == Page.PATTERN && p == Page.INSTR && ch != NesSong.DMC) instr = instrHere()
        page = p
        if (p == Page.FILES) files = host.listSongs()
        if (p == Page.SOUNDS) mine = host.listPresets(KIND)
        if (p == Page.FILES || p == Page.SOUNDS) line[p.ordinal] = 0
        listTop = 0
        stayInside(); scrollList()
    }

    private fun pattern(c: Int = ch, f: Int = frame) = song[song.order(f, c)]
    private fun cell(r: Int = row, c: Int = ch) = song.cell(c, pattern(c), r)

    /** The instrument in use at the cursor: the last one named above it, or the last one used on the channel. */
    private fun instrHere(): Int {
        for (r in row downTo 0) song[cell(r) + NesSong.C_INSTR].let { if (it != NONE) return it }
        return lastInstr[ch]
    }

    private fun act(label: String, help: String, gap: Int = 0, f: () -> Unit) = Item(label, help, gap, act = f)

    private fun items(): List<Item> = when (page) {
        Page.PROJECT -> listOf(
            Item("SYSTEM", "A: CHANGE TO GAME BOY...", value = { "NES" }, act = { host.pickSystem() }),
            Item("TITLE", "A: CHANGE", 1, { song.name }, act = { host.askText("Song title", song.name, 16) { n -> change { song.name = n.trim() } } }),
            Item("SPEED", "TICKS FOR EACH ROW. LOWER IS FASTER", 1, { "${song[NesSong.SPEED]}" }, { x, _ -> bump(NesSong.SPEED, x, 1..31) }),
            Item("TEMPO", "150 IS THE NES'S OWN 60 TICKS A SECOND", 0, { "${song[NesSong.TEMPO]}" }, { x, y -> bump(NesSong.TEMPO, x + y * 10, 32..255) }),
            Item("ROWS", "LENGTH OF THE PATTERNS", 0, { "${song.rows}" }, { x, y -> bump(NesSong.ROWS, x + y * 4, 1..NesSong.MAX_ROWS); stayInside() }),
            Item("VRC6 CHIP", "3 MORE CHANNELS. OFF KEEPS THEIR NOTES", 0, { if (song.vrc6) "ON" else "OFF" }, { _, _ -> switchVrc6() }, { switchVrc6() }),
            Item("BEAT", "SPEED, TEMPO AND 4 ROWS A BEAT MAKE THIS", 0, { "${song[NesSong.TEMPO] * 6 / song[NesSong.SPEED]} BPM" }),
            Item("COLOR", "HOLD A + LEFT/RIGHT", 1, { THEMES[theme].name }, { x, y -> theme = (theme + x + y).mod(THEMES.size); host.themeChanged() }),
            act("LICENSES", "A: SHOW", 1) { host.showLicenses() },
        )
        Page.FILES -> listOf(
            act("SAVE", "A: SAVE ${song.name}") { save(song.name) },
            act("SAVE AS...", "A: SAVE A COPY") {
                host.askText("Save as", if (song.name == "UNTITLED") "" else song.name, 16) { n ->
                    if (n.isNotBlank()) { change { song.name = n.trim() }; save(song.name) }
                }
            },
            act("NEW SONG", "A: START EMPTY") { replaceSong { song.clear(); NesSounds.starters(song) } },
            act("EXPORT WAV", "A: MAKE AUDIO FILE") { host.exportWav() },
            act("EXPORT SONG", "A: MAKE SONG FILE") { host.exportSong() },
            act("OPEN FILE", "A: OPEN SONG FILE") { host.importSong() },
            act("DEMO SONG", "A: OPEN THE DEMO") { replaceSong { NesDemo.fill(song) } },
        ) + files.mapIndexed { i, n ->
            act(n, "A: LOAD   B+A: DELETE", if (i == 0) 1 else 0) {
                val b = host.loadSong(n)
                if (b == null || !openBytes(b) && !host.openElsewhere(b)) say("CAN'T READ SONG")
            }
        }
        Page.SOUNDS -> listOf(act("SAVE INSTRUMENT ${hex(instr)}...", "A: KEEP IT FOR OTHER SONGS") { saveSound() }) +
            sounds().mapIndexed { i, n ->
                act(n, if (n in mine) "A: LOAD INTO ${hex(instr)}   B+A: DELETE" else "A: LOAD INTO ${hex(instr)}", if (i == 0) 1 else 0) { loadSound(n) }
            }
        Page.MIXER -> (0 until song.channels).map { c ->
            Item(LONG_NAMES[c], "A: MUTE   HOLD A + RIGHT: ONLY THIS", value = { if (engine.mute[c]) "MUTED" else "ON" },
                edit = { _, _ -> solo(c) }, act = { engine.mute[c] = !engine.mute[c] })
        }
        else -> emptyList()
    }

    /** Only decides whether the three channels show and sound. What is written on them stays in the song and its file. */
    private fun switchVrc6() {
        song[NesSong.VRC6] = if (song.vrc6) 0 else 1
        stayInside()
        say(if (song.vrc6) "VP1, VP2 AND SAW ARE HERE" else "THEIR NOTES ARE KEPT")
    }

    private fun bump(a: Int, by: Int, r: IntRange) { song[a] = (song[a] + by).coerceIn(r) }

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
        replaceSong { System.arraycopy(s.d, 0, song.d, 0, NesSong.SIZE) }
        currentFile = song.name
        return true
    }

    private fun replaceSong(f: () -> Unit) {
        engine.stop()
        change(f)
        currentFile = ""
        frame = 0; row = 0; ch = 0; col = 0; instr = 0; stepAt = 0; orderCol = 0; orderTop = 0; follow = false
        lastInstr.fill(0)
        page = Page.PATTERN
        markRow = -1
        say("UNDO GOES BACK")
    }

    // Saved instruments, apart from songs

    private fun sounds() = mine + NesSounds.ALL.map { it.name }.filter { it !in mine }

    private fun saveSound() {
        val a = NesSong.INSTR + instr * NesSong.INSTR_SIZE
        val b = song.d.copyOfRange(a, a + NesSong.INSTR_SIZE)
        host.askText("Save instrument as", song.instrName(instr), 12) { n ->
            val name = n.trim().uppercase()
            if (name.isNotEmpty()) {
                val go = { say(if (host.savePreset(KIND, name, b)) "SAVED" else "SAVING FAILED"); mine = host.listPresets(KIND) }
                if (name in mine) host.confirm("Replace your sound “$name”?") { go() } else go()
            }
        }
    }

    private fun loadSound(n: String) {
        val a = NesSong.INSTR + instr * NesSong.INSTR_SIZE
        if (n in mine) {
            val b = host.loadPreset(KIND, n)
            if (b == null || b.size != NesSong.INSTR_SIZE) return say("CAN'T READ IT")
            System.arraycopy(b, 0, song.d, a, b.size)
            for (m in 0 until NesSong.MACROS) NesSong.sanitizeMacro(song.d, song.macro(instr, m), m)
            song.setInstrName(instr, n)
        } else NesSounds.load(song, instr, n)
        say("INSTRUMENT ${hex(instr)} IS $n")
        val on = NesSounds.ALL.firstOrNull { it.name == n }?.ch ?: ch
        hear(if (n in mine) ch else on, instr)
    }

    // ================================ cursor =============================================

    private fun move(dx: Int, dy: Int) {
        when (page) {
            Page.PATTERN -> {
                follow = false
                if (markRow >= 0) row = (row + dy).coerceIn(0, song.rows - 1)
                else {
                    // The frames follow each other without a seam.
                    row += dy
                    if (row < 0) { if (frame > 0) { frame--; row = song.rows - 1 } else row = 0 }
                    if (row >= song.rows) { if (frame < song.frames - 1) { frame++; row = 0 } else row = song.rows - 1 }
                }
                val flat = (ch * COLS + col + dx).coerceIn(0, song.channels * COLS - 1)
                ch = flat / COLS; col = flat % COLS
            }
            Page.ORDER -> {
                orderCol = (orderCol + dx).coerceIn(0, song.channels)
                if (orderCol < song.channels) {
                    if (dy != 0) { follow = false; frame = (frame + dy).coerceIn(0, song.frames - 1); row = 0 }
                } else orderAct = (orderAct + dy).mod(ORDER_ACTS.size)
                orderTop = orderTop.coerceIn((frame - ORDER_ROWS + 1).coerceAtLeast(0), frame)
            }
            Page.INSTR -> when {
                dy != 0 -> macroRow = (macroRow + dy).mod(4)
                macroRow == 1 -> macro = (macro + dx).mod(4)
                macroRow == 2 -> settingAt = (settingAt + dx).mod(settings())
                macroRow == 3 -> stepAt = (stepAt + dx).mod(NesSong.STEPS)
            }
            Page.HELP -> helpPage = (helpPage + dx + dy).mod(HELP.size)
            else -> { line[page.ordinal] = (line[page.ordinal] + dy).mod(items().size); scrollList() }
        }
    }

    private var settingAt = 0
    private fun settings() = if (macro == NesSong.ARP) 4 else 3

    /** B with a direction: longer steps. */
    private fun browse(dx: Int, dy: Int) {
        when (page) {
            Page.PATTERN -> {
                follow = false
                ch = (ch + dx).coerceIn(0, song.channels - 1)
                frame = (frame + dy).coerceIn(0, song.frames - 1)
            }
            Page.ORDER -> { follow = false; frame = (frame + dy * 16).coerceIn(0, song.frames - 1); row = 0; move(dx, 0) }
            Page.INSTR -> instr = (instr + dx - dy * 16).mod(NesSong.INSTRUMENTS)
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
                    say(if (song[a] == NesSong.CUT) "NOTE CUT" else "NOTE RELEASE")
                    insertTime = clock()
                    return quiet()
                }
                insertAt = -1
                if (song[a + col] == emptyValue(col) && col != 4 && col != 6) { insert(a); insertAt = a + col; insertTime = clock() } else remember(a)
                if (col == 0 || col == 1) hearCell()
            }
            Page.ORDER -> if (orderCol == song.channels) ORDER_ACTS[orderAct].let { orderAction(orderAct) } else {
                val a = song.order(frame, orderCol)
                if (again && insertAt == a) {
                    val p = song.freePattern(orderCol)
                    if (p < 0) say("NO PATTERN LEFT") else { song[a] = p; say("NEW PATTERN ${hex(p)}") }
                    insertAt = -1
                } else { insertAt = a; insertTime = clock() }
            }
            Page.INSTR -> when (macroRow) {
                0 -> host.askText("Name of the instrument", song.instrName(instr), 12) { n -> change { song.setInstrName(instr, n.trim()) } }
                2 -> if (settingAt == 3) edit(1, 0) else if (settingAt > 0) toggleMark(settingAt)
                else -> hear(ch, instr)
            }
            Page.HELP -> helpPage = (helpPage + 1) % HELP.size
            else -> items().getOrNull(line[page.ordinal])?.act?.invoke()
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
                if ((col == 4 || col == 6) && song[a + col - 1] == 0) return say("CHOOSE AN EFFECT FIRST")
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
                    else -> (v + dx + up * 16) and 255
                }
                remember(a)
                if (col < 2) hearCell()
            }
            Page.ORDER -> if (orderCol < song.channels) song.order(frame, orderCol).let { song[it] = (song[it] + dx + up * 16).coerceIn(0, NesSong.PATTERNS - 1) }
            Page.INSTR -> {
                val a = song.macro(instr, macro)
                when (macroRow) {
                    0 -> instr = (instr + dx + up * 16).mod(NesSong.INSTRUMENTS)
                    1 -> macro = (macro + dx).mod(4)
                    2 -> when (settingAt) {
                        0 -> setLength(song[a] + dx + up * 8)
                        3 -> song[a + NesSong.M_FIXED] = 1 - song[a + NesSong.M_FIXED].coerceAtMost(1)
                        else -> {
                            val k = a + settingAt; val v = if (song[k] == NONE) -1 else song[k]
                            song[k] = (v + dx + up * 8).coerceIn(-1, song[a] - 1).let { if (it < 0) NONE else it }
                        }
                    }
                    3 -> if (stepAt >= song[a]) setLength(stepAt + 1) else {
                        val k = a + NesSong.M_VAL + stepAt
                        song[k] = (song.d[k] + dx + up).coerceIn(NesSong.range(macro))
                    }
                }
                hear(ch, instr)
            }
            else -> items().getOrNull(line[page.ordinal])?.edit?.invoke(dx, up)
        }
    }

    private fun setLength(n: Int) {
        val a = song.macro(instr, macro); val was = song[a]; val len = n.coerceIn(0, NesSong.STEPS)
        // New steps start out like the last one, or as something that can be heard.
        val v = if (was > 0) song.d[a + NesSong.M_VAL + was - 1].toInt() else if (macro == NesSong.VOLUME) 15 else 0
        for (k in was until len) song[a + NesSong.M_VAL + k] = v
        song[a] = len
        for (k in intArrayOf(NesSong.M_LOOP, NesSong.M_REL)) if (song[a + k] != NONE && song[a + k] >= len) song[a + k] = NONE
    }

    /** Puts the loop or release point where the cursor stands in the graph, or takes it away. */
    private fun toggleMark(k: Int) {
        val a = song.macro(instr, macro)
        if (song[a] == 0) return say("DRAW SOMETHING FIRST")
        song[a + k] = if (song[a + k] == NONE) stepAt.coerceAtMost(song[a] - 1) else NONE
    }

    private fun orderAction(i: Int) {
        val f = song.frames
        if (i < 3) {
            if (f >= NesSong.MAX_FRAMES) return say("NO FRAME LEFT")
            val at = frame + 1
            val fresh = IntArray(8)
            for (c in 0..7) {
                val now = song[song.order(frame, c)]
                fresh[c] = if (i == 1) now else song.freePattern(c)
                // A hidden channel must not get in the way. It plays the same again, or an empty pattern.
                if (fresh[c] < 0 && c >= song.channels) fresh[c] = if (i == 2) now else (0 until NesSong.PATTERNS).firstOrNull { song.patternEmpty(c, it) } ?: -1
                if (fresh[c] < 0) return say("NO PATTERN LEFT")
                if (i == 2 && fresh[c] != now) for (k in 0 until NesSong.MAX_ROWS * NesSong.CELL) song.d[song.cell(c, fresh[c], 0) + k] = song.d[song.cell(c, now, 0) + k]
            }
            System.arraycopy(song.d, song.order(at, 0), song.d, song.order(at + 1, 0), (NesSong.MAX_FRAMES - at - 1) * 8)
            for (c in 0..7) song[song.order(at, c)] = fresh[c]
            song[NesSong.FRAMES] = f + 1
            frame = at; row = 0
            say(arrayOf("NEW FRAME", "SAME PATTERNS AGAIN", "COPIED TO NEW PATTERNS")[i])
        } else {
            if (f == 1) return say("A SONG NEEDS ONE FRAME")
            System.arraycopy(song.d, song.order(frame + 1, 0), song.d, song.order(frame, 0), (NesSong.MAX_FRAMES - frame - 1) * 8)
            song[NesSong.FRAMES] = f - 1
            say("FRAME REMOVED. PATTERNS STAY")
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
        if (markRow < 0) { markRow = row; markCol = flat; markStage = 0; return say("MARK: B COPIES") }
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
                    // A single note goes together with its instrument and volume, and an effect with its value.
                    val with = when (col) { 0 -> 0..2; 3 -> 3..4; 5 -> 5..6; else -> col..col }
                    clip = listOf(with.map { it to song[cell() + it] })
                    for (k in with) song[cell() + k] = emptyValue(k)
                } else {
                    copy()
                    for (r in rs) for (c in cs) song[song.cell(c / COLS, pattern(c / COLS), r) + c % COLS] = emptyValue(c % COLS)
                }
                quiet()
            }
            Page.INSTR -> if (macroRow == 0) { song.resetInstr(instr); say("CLEARED") } else { val a = song.macro(instr, macro)
                for (k in 0 until NesSong.MACRO_SIZE) song[a + k] = 0
                song[a + NesSong.M_LOOP] = NONE; song[a + NesSong.M_REL] = NONE }
            Page.ORDER -> if (orderCol < song.channels) song[song.order(frame, orderCol)] = 0
            Page.FILES -> files.getOrNull(line[page.ordinal] - 7)?.let { n ->
                host.confirm("Delete the saved song “$n”?") { host.deleteSong(n); files = host.listSongs(); stayInside(); scrollList() }
            }
            Page.SOUNDS -> sounds().getOrNull(line[page.ordinal] - 1)?.let { n ->
                if (n !in mine) say("BUILT IN, IT STAYS")
                else host.confirm("Delete your sound “$n”?") { host.deletePreset(KIND, n); mine = host.listPresets(KIND); stayInside(); scrollList() }
            }
            else -> {}
        }
    }

    private fun paste() {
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

    private val vrc get() = song.channels > 5
    private val gap get() = if (vrc) 3 else 7
    private val openW = 12 * CW + 5 * 3
    /** Left edge of a channel on the pattern screen. The one with the cursor is wide. */
    private fun chX(c: Int): Int {
        val small = if (vrc) 3 * CW else 5 * CW + 3
        return 2 * CW + 6 + c * (small + gap) + if (c > ch) openW - small else 0
    }
    private fun chW(c: Int) = if (c == ch) openW else if (vrc) 3 * CW else 5 * CW + 3

    /** The first visible row, which keeps the cursor near the middle. */
    private fun topRow() = (row - ROWS_SHOWN / 2).coerceIn(0, (song.rows - ROWS_SHOWN).coerceAtLeast(0))

    override fun channelAt(x: Int, y: Int): Int {
        if (page != Page.PATTERN || y !in 12 until TOP) return -1
        return (0 until song.channels).firstOrNull { x in chX(it) - 2..chX(it) + chW(it) + 2 } ?: -1
    }

    override val canScroll get() = page != Page.INSTR && page != Page.HELP
    override val rowHeight get() = if (page == Page.PATTERN) LH else if (page == Page.ORDER) OH else IH

    override fun scrollBy(rows: Int) {
        when (page) {
            Page.PATTERN -> { follow = false; markRow = -1; row = (row + rows).coerceIn(0, song.rows - 1) }
            Page.ORDER -> { follow = false; frame = (frame + rows).coerceIn(0, song.frames - 1); row = 0; stayInside() }
            else -> { line[page.ordinal] = (line[page.ordinal] + rows).coerceIn(0, items().size - 1); scrollList() }
        }
    }

    override fun tap(x: Int, y: Int) {
        fun a() { press(Btn.A); release(Btn.A) }
        when (page) {
            Page.PATTERN -> {
                channelAt(x, y).let { if (it >= 0) { engine.mute[it] = !engine.mute[it]; return } }
                val r = (y - TOP) / LH + topRow()
                if (y < TOP || r >= song.rows || y >= TOP + ROWS_SHOWN * LH) return
                follow = false
                val c = (0 until song.channels).minBy { if (x < chX(it)) chX(it) - x else (x - chX(it) - chW(it)).coerceAtLeast(0) }
                val k = if (c == ch) (0 until COLS).minBy { Math.abs(chX(c) + COL_X[it] + COL_W[it] * CW / 2 - x) }
                    else if (!vrc && x > chX(c) + 3 * CW + 1) 1 else 0
                if (r == row && c == ch && k == col && markRow < 0) a()
                else { row = r; ch = c; col = k; insertAt = -1 }
            }
            Page.ORDER -> {
                if (x >= SIDE) {
                    val i = (y - 24) / 20
                    if (i in ORDER_ACTS.indices) { orderCol = song.channels; orderAct = i; a() }
                    return
                }
                val r = (y - 24) / OH + orderTop; val c = ((x - 24) / 21).coerceIn(0, song.channels - 1)
                if (y < 24 || r >= song.frames || r >= orderTop + ORDER_ROWS) return
                if (r == frame && c == orderCol) a() else { follow = false; frame = r; orderCol = c; row = 0 }
            }
            Page.INSTR -> when {
                y < 26 -> { if (macroRow == 0) a() else macroRow = 0 }
                y < 46 -> { macroRow = 1; macro = (x * 4 / picW).coerceIn(0, 3); settingAt = settingAt.coerceAtMost(settings() - 1); a() }
                y < 72 -> { val k = (x * 4 / picW).coerceIn(0, settings() - 1); if (macroRow == 2 && k == settingAt) a() else { macroRow = 2; settingAt = k } }
                else -> {}
            }
            Page.HELP -> helpPage = (helpPage + 1) % HELP.size
            else -> {
                val k = (0 until items().size).firstOrNull { y in itemY(it) - 3 until itemY(it) + IH - 3 && y >= 20 } ?: return
                if (k == line[page.ordinal]) a()
                else {
                    line[page.ordinal] = k
                    // A plain button works on the first tap, unless it would replace something.
                    if (page == Page.MIXER) a()
                }
            }
        }
    }

    override fun inWave(x: Int, y: Int) = page == Page.INSTR && y in GY - 6..GY + GH + 6
    private var drawX = -1; private var drawV = 0

    /** Draws a sequence with a finger. Drawing past the end makes it longer. */
    override fun drawWave(x: Int, y: Int, start: Boolean) {
        if (start) { before = song.d.copyOf(); drawX = -1 }
        val i = ((x - GX) / 8).coerceIn(0, NesSong.STEPS - 1)
        val r = NesSong.range(macro); val n = r.last - r.first + 1
        val v = (r.last - ((y - GY) * n).floorDiv(GH)).coerceIn(r)
        val from = if (drawX < 0) i else drawX
        val a = song.macro(instr, macro)
        if (i >= song[a]) setLength(i + 1)
        val steps = Math.abs(i - from)
        for (k in 0..steps) song[a + NesSong.M_VAL + from + (if (i > from) k else -k)] =
            if (steps == 0) v else Math.round(drawV + (v - drawV) * k / steps.toFloat())
        drawX = i; drawV = v; macroRow = 3; stepAt = i
        if (start) hear(ch, instr)
    }

    override fun endWave() { quiet(); commit() }

    // ================================ drawing ============================================

    override fun draw(p: Pixels) {
        val t = THEMES[theme]
        if (follow && engine.mode == NesEngine.Mode.SONG) {
            frame = engine.frame.coerceIn(0, song.frames - 1); row = engine.row.coerceIn(0, song.rows - 1)
            orderTop = orderTop.coerceIn((frame - ORDER_ROWS + 1).coerceAtLeast(0), frame)
        }
        p.rect(0, 0, picW, picH, t.bg)
        if (page == Page.HELP) return drawHelp(p, t)
        val title = when (page) {
            Page.PATTERN -> "FRAME ${hex(frame)} OF ${hex(song.frames)}"
            Page.ORDER -> "ORDER"; Page.INSTR -> "INSTRUMENT ${hex(instr)}"; Page.SOUNDS -> "SOUNDS FOR INSTRUMENT ${hex(instr)}"
            Page.PROJECT -> "PROJECT"; Page.FILES -> "FILES"; else -> "MIXER"
        }
        text(p, 2, 1, title, t.accent)
        if (page != Page.SOUNDS) text(p, 114, 1, song.name, t.fg)
        text(p, picW - 48, 1, when (engine.mode) { NesEngine.Mode.STOP -> "STOPPED"; NesEngine.Mode.SONG -> "PLAYING"; else -> "LOOPING" },
            if (engine.playing) t.accent else t.dim)
        when (page) {
            Page.PATTERN -> drawPattern(p, t)
            Page.ORDER -> drawOrder(p, t)
            Page.INSTR -> drawInstr(p, t)
            else -> drawList(p, t)
        }
        text(p, 2, 282, help(), t.dim)
        if (message.isNotEmpty() && clock() - messageTime < 1800) text(p, 2, 291, message, t.accent)
        else if (markRow >= 0) text(p, 2, 291, "B: COPY   B+A: CUT", t.accent)
    }

    private fun text(p: Pixels, x: Int, y: Int, s: String, c: Int) = p.textAt(x - 1, y - 1, s, c, CW)

    private fun fieldText(k: Int, a: Int, c: Int) = song[a + k].let { v ->
        when (k) {
            0 -> NesSong.noteName(c, v)
            1 -> if (v == NONE) ".." else hex(v)
            2 -> if (v == NONE) "." else Tracker.hex1(v)
            3, 5 -> if (v == 0) "." else Fx.LETTERS[v].toString()
            else -> if (song[a + k - 1] == 0) ".." else hex(v)
        }
    }

    private fun drawPattern(p: Pixels, t: Tracker.Theme) {
        val more = MORE[theme]
        val top = topRow()
        val shown = minOf(ROWS_SHOWN, song.rows - top)
        val (rs, cs) = area()
        // Channel names with meters
        for (c in 0 until song.channels) {
            val x = chX(c); val v = engine.voices[c]; val off = engine.mute[c]
            p.rect(x - 2, 11, chW(c) + 3, 14, t.stripe)
            text(p, x, 12, NesSong.CHANNELS[c], if (off) t.dim else if (c == ch) t.accent else t.fg)
            if (c == ch) text(p, x + 24, 12, "P" + hex(pattern(c)), t.dim)
            if (off) text(p, x + chW(c) - 6, 12, "X", t.accent)
            else p.rect(x, 21, (v.loud * chW(c)).toInt(), 2, t.accent)
        }
        for (i in 0 until shown) {
            val r = top + i; val y = TOP + i * LH
            val here = r == row
            if (here) p.rect(0, y - 1, picW, LH, more.here) else if (r % 16 == 0) p.rect(0, y - 1, picW, LH, more.bar) else if (r % 4 == 0) p.rect(0, y - 1, picW, LH, t.stripe)
            if (engine.playing && engine.frame == frame && engine.row == r) p.rect(0, y - 1, 2 * CW + 2, LH, t.accent)
            text(p, 1, y, hex(r), if (engine.playing && engine.frame == frame && engine.row == r) t.bg else if (r % 4 == 0) t.fg else t.dim)
            for (c in 0 until song.channels) {
                val a = cell(r, c); val x = chX(c)
                for (k in 0 until if (c == ch) COLS else if (vrc) 1 else 2) {
                    val s = fieldText(k, a, c)
                    val none = song[a + k] == emptyValue(k) && (k != 4 && k != 6 || song[a + k - 1] == 0)
                    val f = c * COLS + k
                    val color = when {
                        here && f == flat -> { p.rect(x + COL_X[k] - 1, y - 1, COL_W[k] * CW + 1, LH, t.accent); t.bg }
                        markRow >= 0 && r in rs && f in cs -> { p.rect(x + COL_X[k] - 1, y - 1, COL_W[k] * CW + 1, LH, t.fg); t.bg }
                        none || engine.mute[c] -> t.dim
                        k == 0 -> t.fg; k == 1 -> more.instr; k == 2 -> more.vol; else -> more.fx
                    }
                    text(p, x + COL_X[k], y, s, color)
                }
            }
        }
    }

    private fun drawOrder(p: Pixels, t: Tracker.Theme) {
        for (c in 0 until song.channels) text(p, 24 + c * 21, 13, NesSong.CHANNELS[c], if (c == orderCol) t.accent else t.dim)
        for (i in 0 until minOf(ORDER_ROWS, song.frames - orderTop)) {
            val f = orderTop + i; val y = 24 + i * OH
            val on = engine.mode == NesEngine.Mode.SONG && engine.frame == f
            if (f == frame) p.rect(0, y - 1, 24 + song.channels * 21, OH, MORE[theme].here) else if (f % 4 == 0) p.rect(0, y - 1, 24 + song.channels * 21, OH, t.stripe)
            text(p, 1, y, hex(f), if (on) t.accent else if (f % 4 == 0) t.fg else t.dim)
            if (on) text(p, 14, y, ">", t.accent)
            for (c in 0 until song.channels) {
                val x = 24 + c * 21 + 3
                val cur = f == frame && c == orderCol
                if (cur) p.rect(x - 1, y - 1, 2 * CW + 1, OH - 1, t.accent)
                text(p, x, y, hex(pattern(c, f)), if (cur) t.bg else t.fg)
            }
        }
        ORDER_ACTS.forEachIndexed { i, (n, _) ->
            val y = 24 + i * 20; val cur = orderCol == song.channels && i == orderAct
            p.rect(SIDE, y, picW - SIDE - 2, 16, if (cur) t.accent else t.stripe)
            text(p, SIDE + 5, y + 5, n, if (cur) t.bg else t.fg)
        }
    }

    private fun drawInstr(p: Pixels, t: Tracker.Theme) {
        fun box(x: Int, y: Int, w: Int, s: String, cur: Boolean, on: Boolean = true) {
            p.rect(x, y - 3, w, 13, if (cur) t.accent else t.stripe)
            text(p, x + 4, y, s, if (cur) t.bg else if (on) t.fg else t.dim)
        }
        box(2, 16, 130, "NAME " + song.instrName(instr).ifEmpty { "..." }, macroRow == 0)
        val a = song.macro(instr, macro); val len = song[a]
        MACRO_NAMES.forEachIndexed { m, n ->
            val used = song[song.macro(instr, m)] > 0
            box(2 + m * 67, 34, 65, n, macroRow == 1 && m == macro, used)
            if (m == macro) p.rect(2 + m * 67, 44, 65, 2, t.accent)
        }
        fun at(k: Int) = song[a + k].let { if (it == NONE) "OFF" else "$it" }
        val s = listOf("LENGTH $len", "LOOP " + at(NesSong.M_LOOP), "REL " + at(NesSong.M_REL), if (song[a + NesSong.M_FIXED] != 0) "FIXED" else "ADD")
        for (k in 0 until settings()) box(2 + k * 67, 57, 65, s[k], macroRow == 2 && k == settingAt)

        // The sequence, one bar for each tick
        val r = NesSong.range(macro); val n = r.last - r.first + 1; val h = GH / n
        p.rect(GX, GY, NesSong.STEPS * 8, GH, t.stripe)
        val zero = GY + (r.last + 1) * h
        for (k in 0 until NesSong.STEPS) {
            val x = GX + k * 8; val cur = macroRow == 3 && k == stepAt
            if (cur) p.rect(x, GY, 7, GH, t.dim)
            if (k % 4 == 0) p.rect(x, GY + GH + 1, 1, 3, t.dim)
            if (k >= len) continue
            val v = song.d[a + NesSong.M_VAL + k].toInt(); val c = if (cur) t.accent else t.fg
            when {
                r.first < 0 -> p.rect(x, zero - (v + 1) * h, 7, h, c)
                macro == NesSong.DUTY -> p.rect(x, zero - (v + 1) * h, 7, (v + 1) * h, c)
                else -> { p.rect(x, zero - v * h, 7, v * h, c); if (v == 0) p.rect(x, zero - 1, 7, 1, c) }
            }
        }
        if (r.first < 0) p.rect(GX, zero - 1, NesSong.STEPS * 8, 1, t.dim)
        if (len == 0) text(p, GX + 74, GY + GH / 2 - 4, "DRAW HERE", t.dim)
        for ((k, n2, c) in listOf(Triple(NesSong.M_LOOP, "LOOP", MORE[theme].instr), Triple(NesSong.M_REL, "REL", MORE[theme].fx))) {
            val v = song[a + k]; if (v == NONE) continue
            val x = GX + v * 8; val y = GY + GH + if (k == NesSong.M_LOOP) 6 else 16
            p.rect(x, GY, 1, GH, c); text(p, x.coerceAtMost(picW - 28), y, n2, c)
        }
        // Where the sound that plays now is
        val loud = engine.voices.any { it.loud > 0 }
        text(p, 2, 250, VALUE_HELP[macro], if (loud) t.fg else t.dim)
        if (stepAt < len && macroRow == 3) text(p, 2, 262, "STEP $stepAt = ${song.d[a + NesSong.M_VAL + stepAt]}", t.fg)
    }

    private fun itemY(k: Int): Int { val l = items(); return 22 + (k - listTop) * IH + (listTop..k).sumOf { l[it].gap } * 6 }
    private fun scrollList() {
        if (page == Page.PATTERN || page == Page.ORDER || page == Page.INSTR || page == Page.HELP) return
        listTop = listTop.coerceIn((line[page.ordinal] - 17).coerceAtLeast(0), line[page.ordinal])
    }

    private fun drawList(p: Pixels, t: Tracker.Theme) {
        val l = items()
        var y = 22
        for (k in listTop until l.size) {
            y += l[k].gap * 6
            if (y > 268) break
            val cur = k == line[page.ordinal]
            if (cur) p.rect(0, y - 3, picW, IH - 1, t.accent)
            text(p, 6, y, l[k].label, if (cur) t.bg else t.fg)
            val v = l[k].value()
            text(p, 126, y, v, if (cur) t.bg else MORE[theme].instr)
            if (page == Page.MIXER) {
                p.rect(180, y - 1, 60, 8, if (cur) t.bg else t.stripe)
                p.rect(180, y - 1, (engine.voices[k].loud * 60).toInt(), 8, if (cur) t.fg else t.accent)
                text(p, 246, y, engine.voices[k].shown.let { if (it == 0) "" else NesSong.noteName(k, it) }, if (cur) t.bg else t.fg)
            }
            y += IH
        }
    }

    private fun help(): String = when (page) {
        Page.PATTERN -> {
            val a = cell()
            when (col) {
                0 -> when (ch) { NesSong.DMC -> "SAMPLE"; NesSong.NOI -> "NOISE PITCH, F IS HIGHEST"; else -> "NOTE" } +
                    "   A, A: CUT   A, A, A: RELEASE"
                1 -> if (ch == NesSong.DMC) "SAMPLES NEED NO INSTRUMENT" else song[a + 1].let { if (it == NONE) "INSTRUMENT" else "INSTRUMENT ${hex(it)} " + song.instrName(it) }
                2 -> when (ch) { NesSong.TRI -> "TRIANGLE: 0 IS OFF, THE REST IS ON"; NesSong.DMC -> "SAMPLES HAVE NO VOLUME"; else -> "VOLUME, STAYS UNTIL THE NEXT ONE" }
                else -> Fx.HELP[song[a + if (col < 5) 3 else 5]]
            }
        }
        Page.ORDER -> if (orderCol == song.channels) ORDER_ACTS[orderAct].second else "PATTERN ${hex(pattern(orderCol))}   A, A: NEW ONE"
        Page.INSTR -> when (macroRow) {
            0 -> "A: RENAME   HOLD A OR B + LEFT/RIGHT: OTHER"
            1 -> "A: HEAR IT ON ${NesSong.CHANNELS[if (ch == NesSong.DMC) 0 else ch]}"
            2 -> arrayOf("STEPS, 60 A SECOND", "GOES BACK HERE AT THE END", "PLAYS FROM HERE AFTER ===", "ADD TO THE NOTE, OR FIXED PITCHES")[settingAt]
            else -> "DRAW, OR HOLD A + UP/DOWN"
        }
        else -> items().getOrNull(line[page.ordinal])?.help ?: ""
    }

    private fun drawHelp(p: Pixels, t: Tracker.Theme) {
        val h = HELP[helpPage]
        text(p, 2, 1, h[0], t.accent)
        text(p, 246, 1, "${helpPage + 1}/${HELP.size}", t.dim)
        for (i in 1 until h.size) {
            val s = h[i]
            if (s.startsWith("!")) text(p, 2, 6 + i * 11, s.substring(1), t.fg) else text(p, 10, 6 + i * 11, s, MORE[theme].instr)
        }
        text(p, 2, 291, "TAP: NEXT   B: CLOSE", t.accent)
    }

    companion object {
        const val KIND = "nes"
        private const val CW = 6      // a letter's width
        private const val LH = 8      // height of a pattern row
        private const val OH = 10     // height of an order row
        private const val IH = 14     // height of a line in a list
        private const val TOP = 28    // where the pattern starts
        private const val ROWS_SHOWN = 31
        private const val ORDER_ROWS = 25
        private const val SIDE = 198
        private const val GX = 7; private const val GY = 78; private const val GH = 128
        private const val COLS = 7
        private val COL_X = intArrayOf(0, 21, 36, 45, 51, 66, 72)
        private val COL_W = intArrayOf(3, 2, 1, 1, 2, 1, 2)
        private fun hex(v: Int) = Tracker.hex(v)

        private val LONG_NAMES = arrayOf("PULSE 1", "PULSE 2", "TRIANGLE", "NOISE", "SAMPLES", "VRC6 PULSE 1", "VRC6 PULSE 2", "VRC6 SAWTOOTH")
        private val MACRO_NAMES = arrayOf("VOLUME", "ARPEGGIO", "PITCH", "DUTY")
        private val VALUE_HELP = arrayOf("HOW LOUD, 0 TO 15", "SEMITONES UP OR DOWN FROM THE NOTE", "BENDS THE PITCH A LITTLE EACH TICK",
            "0 THIN  1 NASAL  2 ROUND  ON NOISE, 1 IS METAL")
        private val ORDER_ACTS = listOf("NEW" to "ADD A FRAME WITH EMPTY PATTERNS", "REPEAT" to "ADD THE SAME PATTERNS AGAIN",
            "COPY" to "ADD A COPY THAT YOU CAN CHANGE", "REMOVE" to "TAKE THIS FRAME OUT OF THE SONG")

        private class More(val instr: Int, val vol: Int, val fx: Int, val here: Int, val bar: Int)
        private fun rgb(v: Int) = v or (0xFF shl 24)
        val THEMES = arrayOf(
            Tracker.Theme("GREY", rgb(0x101114), rgb(0xF0F0EC), rgb(0x5C5E68), rgb(0x1C1D23), rgb(0xE0342B), rgb(0xBDBAB2)),
            Tracker.Theme("FAMILY", rgb(0x2A0C12), rgb(0xF6E7C6), rgb(0x8A5A55), rgb(0x3A141B), rgb(0xE3B448), rgb(0xE6DFD0)),
            Tracker.Theme("TERMINAL", rgb(0x000000), rgb(0x55F07A), rgb(0x2C6B3C), rgb(0x0A1A10), rgb(0xF5F06A), rgb(0x20242A)),
            Tracker.Theme("DUSK", rgb(0x12132B), rgb(0xE6E4FA), rgb(0x5D5F96), rgb(0x1C1E40), rgb(0xFF8FA3), rgb(0x2A2C55)),
        )
        private val MORE = arrayOf(
            More(rgb(0x7ED957), rgb(0x6FB7FF), rgb(0xFFB54A), rgb(0x3A2326), rgb(0x2A2C35)),
            More(rgb(0x9CCB86), rgb(0x8FC1D9), rgb(0xF08A5D), rgb(0x5A2430), rgb(0x4B1C25)),
            More(rgb(0x4FC3F7), rgb(0xB39DFF), rgb(0xFF9E57), rgb(0x23402B), rgb(0x12301D)),
            More(rgb(0x7FE0C0), rgb(0x8FB8FF), rgb(0xFFD27A), rgb(0x3A3470), rgb(0x292B58)),
        )

        internal val HELP = arrayOf(
            arrayOf("THE FIVE CHANNELS",
                "!PU1 PU2", "SQUARE WAVES. DUTY SETS HOW THIN", "!TRI", "SOFT BASS. IT IS ON OR OFF, NO VOLUME",
                "!NOI", "NOISE, 16 PITCHES. DUTY 1 SOUNDS METALLIC", "!DMC", "DRUM SAMPLES. EACH NOTE IS ANOTHER ONE",
                "!TAP A CHANNEL'S NAME", "MUTE IT. HOLD: ONLY THAT ONE"),
            arrayOf("THE VRC6 CHIP",
                "!PROJ, VRC6 CHIP", "THREE MORE CHANNELS. SOME JAPANESE GAMES", "HAD THIS CHIP IN THE CARTRIDGE.",
                "!VP1 VP2", "SQUARE WAVES WITH 8 WIDTHS, DUTY 0 TO 7", "!SAW", "A BUZZING SAWTOOTH. DUTY 1 IS HARSHER",
                "!TURNING IT OFF", "HIDES THE CHANNELS AND KEEPS THEIR NOTES,", "ALSO IN THE SAVED FILE. TURN IT ON AGAIN", "AND EVERYTHING IS BACK."),
            arrayOf("WRITING NOTES",
                "!A", "PUT IN THE LAST NOTE", "!A, A", "CUT ---", "!A, A, A", "RELEASE ===", "!HOLD A + D-PAD", "CHANGE IT. UP AND DOWN: BY AN OCTAVE",
                "!HOLD B + A", "DELETE", "!START", "PLAY THIS FRAME AGAIN AND AGAIN, OR STOP", "!SELECT + START", "PLAY THE SONG FROM THIS FRAME"),
            arrayOf("MOVING AROUND",
                "!D-PAD, TAP OR DRAG", "MOVE THE CURSOR", "!HOLD B + LEFT/RIGHT", "NEXT CHANNEL", "!HOLD B + UP/DOWN", "NEXT FRAME",
                "!SELECT + B", "START MARKING. AGAIN: CHANNEL, FRAME", "!B, WHILE MARKING", "COPY", "!SELECT + A", "PASTE",
                "!UNDO", "UNDO. HOLD: REDO"),
            arrayOf("FRAMES AND PATTERNS",
                "!ORDR", "THE SONG IS A LIST OF FRAMES. A FRAME", "PLAYS ONE PATTERN ON EACH CHANNEL.", "THE SAME PATTERN CAN BE IN MANY FRAMES.",
                "!NEW", "A FRAME WITH EMPTY PATTERNS", "!REPEAT", "THE SAME PATTERNS AGAIN", "!COPY", "NEW PATTERNS WITH THE SAME NOTES",
                "!A, A ON A NUMBER", "A NEW PATTERN FOR THAT CHANNEL"),
            arrayOf("INSTRUMENTS",
                "!INST", "FOUR DRAWINGS THAT PLAY WHILE A NOTE", "LASTS, 60 STEPS A SECOND:", "VOLUME, ARPEGGIO, PITCH AND DUTY.",
                "!LOOP", "WHERE IT GOES BACK TO AT THE END", "!REL", "WHAT PLAYS AFTER A RELEASE ===",
                "!FIXED", "THE ARPEGGIO IS THE PITCH ITSELF.", "GOOD FOR DRUMS", "!SNDS", "READY-MADE INSTRUMENTS, AND YOUR OWN"),
            arrayOf("EFFECTS", *Fx.HELP.sliceArray(1 until Fx.HELP.size).map { "!$it" }.toTypedArray()),
        )
    }
}
