package app.chiptune.tracker

import app.chiptune.tracker.Song.Companion.NONE
import app.chiptune.tracker.Tracker.Cell
import app.chiptune.tracker.Tracker.Companion.hex
import app.chiptune.tracker.Tracker.Companion.hex1
import app.chiptune.tracker.Tracker.Kind
import app.chiptune.tracker.Tracker.Theme
import app.chiptune.tracker.GenSong.Companion as S

/** The Sega Genesis tracker. Screens, buttons and editing are those of [Tracker], for ten channels and FM sounds. */
class GenTracker(val song: GenSong, private val engine: GenEngine, private val host: Host) : Deck {
    enum class Page(val tab: String) {
        PROJECT("PROJ"), FILES("FILE"), GROOVE("GROV"), SHAPE("SYNT"), DRAW("DRAW"),
        SONG("SONG"), CHAIN("CHAN"), PHRASE("PHRS"), INSTR("INST"), TABLE("TABL"),
        HELP("HELP"), PRESETS("")
    }

    override val sound: Sound get() = engine
    override val picW get() = Pixels.W
    override val picH get() = Pixels.H
    override val rowHeight get() = Pixels.CH
    override val colors get() = Tracker.THEMES[theme]
    override val tabs = Page.entries.take(10).map { it.tab }
    override val tab get() = screen.ordinal
    override fun goToTab(i: Int) = goTo(Page.entries[i])
    override val songName get() = song.name
    override fun songBytes() = song.toBytes()
    override fun wavMaker(): (java.io.File) -> Unit {
        val copy = GenSong().also { System.arraycopy(song.d, 0, it.d, 0, S.SIZE) }
        return { f -> Wav.write(f, 48000) { GenEngine.export(copy, 48000, write = it) } }
    }

    var screen = Page.SONG; private set
    override var theme = 0
    var dirty = false; private set
    private val held = java.util.EnumSet.noneOf(Btn::class.java)

    private var ch = 0
    private var songRow = 0
    private var songTop = 0
    private var chain = 0
    private var phrase = 0
    var instr = 0; private set
    private var table = 0
    private var groove = 0
    private var oper = 0 // the operator on DRAW
    private var left = 0 // the first channel that SONG shows
    private var fileTop = 0
    private var helpPage = 0
    private val curRow = IntArray(Page.entries.size)
    private val curCol = IntArray(Page.entries.size)

    // The values that A puts into an empty spot.
    private var lastChain = 0
    private var lastPhrase = 0
    private var lastNote = 37
    private val lastInstr = IntArray(S.CHANNELS) { -1 }
    private var lastCmd = 1
    private val lastVal = IntArray(32)
    private var lastTable = 0

    private var insertAddr = -1
    private var insertTime = 0L
    private var swapFrom = -1 // the instrument that a second A replaces, if it was there before the first A
    private var previewing = -1

    private var markRow = -1
    private var markCol = -1
    private var markCh = 0
    private var markStage = 0
    private var clip: List<List<Pair<Kind, Int>>> = emptyList()

    private var before: ByteArray? = null
    private val undo = ArrayDeque<ByteArray>()
    private val redo = ArrayDeque<ByteArray>()

    private var message = ""
    private var messageTime = 0L
    private var files: List<String> = emptyList()

    var clock: () -> Long = { System.nanoTime() / 1_000_000 }

    // ================================ input ==============================================

    override fun press(b: Btn, repeat: Boolean) {
        if (held.isEmpty()) before = song.d.copyOf()
        held.add(b)
        val sel = Btn.SELECT in held; val a = Btn.A in held; val bb = Btn.B in held
        when (b) {
            Btn.UP, Btn.DOWN, Btn.LEFT, Btn.RIGHT -> {
                val dx = if (b == Btn.LEFT) -1 else if (b == Btn.RIGHT) 1 else 0
                val dy = if (b == Btn.UP) -1 else if (b == Btn.DOWN) 1 else 0
                when {
                    sel -> if (!repeat) navigate(dx, dy)
                    a && bb -> {}
                    a -> edit(dx, dy)
                    bb && markRow < 0 -> browse(dx, dy)
                    else -> move(dx, dy)
                }
            }
            Btn.A -> if (!repeat) when {
                sel && markRow >= 0 -> { endMark(); cloneUnderCursor() }
                sel -> paste()
                bb -> cut()
                else -> { endMark(); activate() }
            }
            Btn.B -> if (!repeat) when {
                sel -> mark()
                a -> cut()
                markRow >= 0 -> { copy(); endMark(); say("COPIED") }
                screen == Page.HELP -> goTo(Page.PHRASE)
            }
            Btn.START -> if (!repeat) startStop(sel)
            Btn.SELECT -> {}
        }
    }

    override fun release(b: Btn) {
        held.remove(b)
        if (b == Btn.A && previewing >= 0) { engine.previewOff(previewing); previewing = -1 }
        if (held.isEmpty()) commit()
    }

    override fun releaseAll() { for (b in Btn.entries) if (b in held) release(b) }

    /** Closes one editing gesture, making it a single undo step. */
    private fun commit() {
        val was = before ?: return
        before = null
        if (was.contentEquals(song.d)) return
        undo.addLast(was)
        if (undo.size > 100) undo.removeFirst()
        redo.clear()
        dirty = true
    }

    /** Runs a change that arrives outside a button press, such as a typed name. */
    fun change(f: () -> Unit) { before = song.d.copyOf(); f(); commit() }

    override fun undo() = swap(undo, redo, "UNDO")
    override fun redo() = swap(redo, undo, "REDO")

    private fun swap(from: ArrayDeque<ByteArray>, to: ArrayDeque<ByteArray>, what: String) {
        releaseAll()
        val b = from.removeLastOrNull() ?: return say("NOTHING TO $what")
        to.addLast(song.d.copyOf())
        System.arraycopy(b, 0, song.d, 0, S.SIZE)
        dirty = true
        endMark()
        say(what)
    }

    override fun say(s: String) { message = s; messageTime = clock() }

    fun markSaved() { dirty = false }

    // ================================ screens ============================================

    private var row: Int
        get() = if (screen == Page.SONG) songRow else curRow[screen.ordinal]
        set(v) { if (screen == Page.SONG) songRow = v else curRow[screen.ordinal] = v }
    private var col: Int
        get() = if (screen == Page.SONG) ch - left else curCol[screen.ordinal]
        set(v) { if (screen == Page.SONG) ch = v + left else curCol[screen.ordinal] = v }

    private val rowCount get() = when (screen) {
        Page.SONG -> 256
        Page.CHAIN, Page.PHRASE, Page.TABLE, Page.GROOVE -> 16
        Page.HELP -> 0
        else -> cells().size
    }

    /** The cells of row [r] on a grid screen. */
    private fun gridRow(r: Int): List<Cell> = when (screen) {
        Page.SONG -> List(4) { Cell(3 + it * 3, 2 + r - songTop, Kind.CHAIN, S.SONG + r * S.CHANNELS + it + left, help = "CHAIN") }
        Page.CHAIN -> {
            val a = S.CHAIN + (chain * 16 + r) * 2
            listOf(Cell(3, 2 + r, Kind.PHRASE, a, w = if (song.step(a) > 255) 3 else 2, help = "PHRASE"),
                Cell(7, 2 + r, Kind.HEX, a + 1, help = "TRANSPOSE SEMITONES"))
        }
        Page.PHRASE -> {
            val a = S.phrase(phrase, r)
            listOf(Cell(2, 2 + r, Kind.NOTE, a, w = 3, help = "NOTE"),
                Cell(6, 2 + r, Kind.INSTR, a + 1, help = "INSTRUMENT"),
                Cell(9, 2 + r, Kind.CMD, a + 2, w = 1), Cell(11, 2 + r, Kind.HEX, a + 3))
        }
        Page.TABLE -> {
            val a = S.TABLE + (table * 16 + r) * 6
            listOf(Cell(2, 2 + r, Kind.HEX, a, help = "VOLUME / ENVELOPE"),
                Cell(5, 2 + r, Kind.HEX, a + 1, help = "TRANSPOSE SEMITONES"),
                Cell(8, 2 + r, Kind.CMD, a + 2, w = 1), Cell(9, 2 + r, Kind.HEX, a + 3),
                Cell(12, 2 + r, Kind.CMD, a + 4, w = 1), Cell(13, 2 + r, Kind.HEX, a + 5))
        }
        Page.GROOVE -> listOf(Cell(4, 2 + r, Kind.HEX, S.GROOVE + groove * 16 + r, help = "TICKS PER ROW, 0=END"))
        else -> emptyList()
    }

    /** What a cell holds. A phrase number can have three digits, so it is more than the one byte at its address. */
    private fun at(c: Cell) = if (c.kind == Kind.PHRASE) song.step(c.addr) else song[c.addr]
    private fun put(c: Cell, v: Int) = if (c.kind == Kind.PHRASE) song.setStep(c.addr, v) else song[c.addr] = v

    private val isGrid get() = screen == Page.SONG || screen == Page.CHAIN || screen == Page.PHRASE ||
        screen == Page.TABLE || screen == Page.GROOVE

    private fun cells(): List<List<Cell>> = when (screen) {
        Page.INSTR -> instrCells()
        Page.SHAPE -> shapeCells()
        Page.PROJECT -> projectCells()
        Page.FILES -> fileCells()
        Page.DRAW -> drawCells()
        Page.PRESETS -> presetCells()
        else -> emptyList()
    }

    private fun field(r: Int, label: String, kind: Kind, addr: Int, max: Int = 255, choices: Array<String>? = null,
                      help: String = "", onEdit: ((Int) -> Unit)? = null) =
        Cell(9, r, kind, addr, label, if (choices != null) choices.size - 1 else max, choices, w = 5, help = help, onEdit = onEdit)

    private fun instrCells(): List<List<Cell>> {
        val a = S.INSTR + instr * S.ISIZE
        val type = song[a] and 3
        val l = ArrayList<Cell>()
        fun add(label: String, kind: Kind, at: Int, max: Int = 255, choices: Array<String>? = null, help: String = "") {
            l += field(2 + l.size, label, kind, a + at, max, choices, help)
        }
        l += Cell(9, 2, Kind.ACTION, label = "NAME", text = song.instrName(instr).ifEmpty { "-----" }, w = 5,
            help = "A: TYPE A NAME", action = {
                val i = instr
                host.askText("Instrument name", song.instrName(i), 5) { change { song.setInstrName(i, it) } }
            })
        l += Cell(9, 3, Kind.CHOICE, a, "TYPE", 3, TYPES, w = 5, help = "PLAYS ON " + PLAYS_ON[type], onEdit = { song.resetInstr(instr, it) })
        add("ENV", Kind.HEX, S.I_ENV, help = "X VOL,1-7 DN,9-F UP")
        when (type) {
            S.T_FM -> {
                add("ALGO", Kind.NUM, S.I_ALG, 7, help = "WHICH SHAPES WHICH")
                add("FEEDBK", Kind.NUM, S.I_FB, 7, help = "MORE = ROUGHER")
                add("LFO.VB", Kind.NUM, S.I_PMS, 7, help = "WOBBLES THE PITCH")
                add("LFO.TR", Kind.NUM, S.I_AMS, 3, help = "WOBBLES TREM OPS")
            }
            S.T_NOISE -> {
                add("NOISE", Kind.CHOICE, S.I_METAL, choices = arrayOf("WHITE", "METAL"), help = "METAL: A THIN TONE")
                add("PITCH", Kind.CHOICE, S.I_RATE, choices = RATES, help = RATE_HELP[song[a + S.I_RATE].coerceAtMost(2)])
            }
            S.T_KIT -> add("SPEED", Kind.NUM, S.I_SPEED, 15, help = "HOW FAST DRUMS PLAY")
        }
        add("KILL", Kind.HEX, S.I_LEN, help = "TICKS TO PLAY, 0=ALL")
        if (type == S.T_FM || type == S.T_KIT) add("OUTPUT", Kind.CHOICE, S.I_PAN, choices = PANS)
        add("FINE", Kind.HEX, S.I_FINE, help = "FINETUNE")
        add("TRANSP", Kind.CHOICE, S.I_TSP, choices = OFFON, help = "FOLLOW TRANSPOSE")
        if (type != S.T_KIT) {
            add("VIB", Kind.HEX, S.I_VIB, help = "SPEED X, DEPTH Y")
            add("VIB.TY", Kind.CHOICE, S.I_VIBTYPE, choices = VIBS)
        }
        add("TABLE", Kind.TABLEREF, S.I_TABLE, help = "A,A: NEW TABLE")
        add("TB.SPD", Kind.HEX, S.I_TBLSPD, help = "TICKS/ROW 0=PER NOTE")
        val rows = l.mapTo(ArrayList()) { listOf(it) }
        if (type == S.T_FM) rows += listOf(
            Cell(1, 17, Kind.ACTION, text = "SYNTH>", w = 6, help = "A: SHAPE THE SOUND", action = { goTo(Page.SHAPE) }),
            Cell(9, 17, Kind.ACTION, text = "DRAW>", w = 5, help = "A: DRAW ENVELOPES", action = { goTo(Page.DRAW) }))
        for (c in listOf(saveButton(16, 15), loadButton(16, 16))) {
            val at = rows.indexOfFirst { it[0].row == c.row }
            if (at < 0) rows += listOf(c) else rows[at] = rows[at] + c
        }
        return rows
    }

    private fun saveButton(col: Int, r: Int) = Cell(col, r, Kind.ACTION, text = "SAVE>", w = 5, help = "A: SAVE AS PRESET", action = { savePreset() })
    private fun loadButton(col: Int, r: Int) = Cell(col, r, Kind.ACTION, text = "LOAD>", w = 5, help = "A: PICK A PRESET", action = { goTo(Page.PRESETS) })

    private fun opAddr(o: Int, i: Int) = S.INSTR + instr * S.ISIZE + S.I_OP + o * S.OSIZE + i
    private fun heard(o: Int) = S.CARRIERS[song[S.INSTR + instr * S.ISIZE + S.I_ALG] and 7][o]

    private fun opCell(col: Int, r: Int, o: Int, i: Int, label: String = "") = Cell(col, r, when (i) {
        S.O_DETUNE, S.O_TREM -> Kind.CHOICE; S.O_LEVEL, S.O_ATTACK, S.O_DECAY, S.O_FADE -> Kind.HEX; else -> Kind.NUM
    }, opAddr(o, i), label, S.O_MAX[i], when (i) { S.O_DETUNE -> DETUNES; S.O_TREM -> TREMS; else -> null },
        help = if (i == S.O_LEVEL) (if (heard(o)) "HOW LOUD" else "MORE = BRIGHTER") else OP_HELP[i])

    private fun notFm() = listOf(listOf(Cell(1, 2, Kind.ACTION, text = "NOT AN FM SOUND", w = 15, help = "A: BACK TO INST", action = { goTo(Page.INSTR) })))

    /** All four operators side by side. */
    private fun shapeCells(): List<List<Cell>> {
        if (song.instrType(instr) != S.T_FM) return notFm()
        val a = S.INSTR + instr * S.ISIZE
        val l = ArrayList<List<Cell>>()
        l += listOf(Cell(6, 2, Kind.NUM, a + S.I_ALG, "ALGO", 7, w = 1, help = "WHICH SHAPES WHICH"))
        l += listOf(Cell(6, 3, Kind.NUM, a + S.I_FB, "FEEDB", 7, w = 1, help = "OP 1 ON ITSELF"))
        // One slider for the whole tone: the operators that aren't heard decide how bright it is.
        val shapers = (0..3).filter { !heard(it) }
        l += listOf(Cell(6, 4, Kind.NUM, label = "TONE", text = if (shapers.isEmpty()) "--" else hex(shapers.sumOf { song[opAddr(it, S.O_LEVEL)] } / shapers.size), w = 2,
            help = "MORE = BRIGHTER", onEdit = { d ->
                if (shapers.none { song[opAddr(it, S.O_LEVEL)] + d !in 0..127 }) for (o in shapers) song[opAddr(o, S.O_LEVEL)] += d
                hearInstr()
            }))
        for (i in 0 until S.OSIZE) l += List(4) { o -> opCell(6 + o * 3, 6 + i, o, i, if (o == 0) OP_NAMES[i] else "") }
        l += listOf(saveButton(7, 17), loadButton(13, 17))
        return l
    }

    /** One operator: the picture's four corners, and its values underneath. */
    private fun drawCells(): List<List<Cell>> {
        if (song.instrType(instr) != S.T_FM) return notFm()
        fun two(r: Int, i: Int, j: Int) = listOf(opCell(7, r, oper, i, OP_NAMES[i]), opCell(18, r, oper, j, OP_NAMES[j]))
        return listOf(listOf(Cell(7, 11, Kind.NUM, label = "OP", text = "${oper + 1}" + if (heard(oper)) " HEARD" else " SHAPES", w = 8, help = "A+LEFT/RIGHT: CHANGE",
            onEdit = { oper = (oper + it).mod(4) })),
            two(12, S.O_LEVEL, S.O_ATTACK), two(13, S.O_DECAY, S.O_SUSTAIN), two(14, S.O_FADE, S.O_RELEASE))
    }

    private fun projectCells(): List<List<Cell>> = listOf(
        listOf(Cell(9, 2, Kind.HEX, S.TEMPO, "TEMPO", text = "${song.bpm}", w = 5, help = "BEATS PER MINUTE")),
        listOf(field(3, "TRANSP", Kind.HEX, S.TRANSPOSE, help = "WHOLE SONG, SEMITONES")),
        listOf(field(4, "LFO", Kind.CHOICE, S.LFO, choices = LFOS, help = "FM WOBBLE, IN HZ")),
        listOf(field(5, "SOUND", Kind.CHOICE, S.MODEL, choices = MODELS, help = if (song[S.MODEL] == 1) "SOFT, LIKE A MODEL 1" else "THE BARE CHIPS")),
        listOf(Cell(9, 7, Kind.CHOICE, label = "COLOR", max = Tracker.THEMES.size - 1, text = Tracker.THEMES[theme].name, w = 5,
            onEdit = { theme = (theme + it).mod(Tracker.THEMES.size); host.themeChanged() })),
        listOf(Cell(1, 9, Kind.ACTION, text = "HELP: CONTROLS", w = 14, help = "A: OPEN", action = { goTo(Page.HELP) })),
        listOf(Cell(1, 10, Kind.ACTION, text = "HELP: FM", w = 14, help = "A: OPEN", action = { goTo(Page.HELP); helpPage = FM_HELP })),
        listOf(Cell(1, 12, Kind.ACTION, text = "LICENSES", w = 14, help = "A: SHOW", action = { host.showLicenses() })),
        listOf(Cell(1, 14, Kind.ACTION, text = "SYSTEM: GENESIS", w = 15, help = "A: CHANGE", action = { host.pickSystem() })),
        listOf(Cell(1, 15, Kind.ACTION, text = if (host.mono) "AUDIO: MONO" else "AUDIO: STEREO", w = 15, help = "A: MONO OR STEREO", action = { host.mono = !host.mono })),
    )

    private fun fileCells(): List<List<Cell>> {
        fun act(r: Int, t: String, help: String, f: () -> Unit) =
            listOf(Cell(1, r, Kind.ACTION, text = t, w = 14, help = help, action = f))
        val top = listOf(
            act(2, "SAVE", "A: SAVE " + song.name.take(12)) { save(song.name) },
            act(3, "SAVE AS...", "A: SAVE A COPY") {
                host.askText("Save as", if (song.name == "UNTITLED") "" else song.name, 16) { n ->
                    if (n.isNotBlank()) { change { song.name = n.trim() }; save(song.name) }
                }
            },
            act(4, "NEW SONG", "A: START EMPTY") { replaceSong { song.clear() } },
            act(5, "EXPORT WAV", "A: MAKE AUDIO FILE") { host.exportWav() },
            act(6, "EXPORT SONG", "A: MAKE SONG FILE") { host.exportSong() },
            act(7, "OPEN FILE", "A: OPEN SONG FILE") { host.importSong() },
            act(8, "DEMO SONG", "A: OPEN THE DEMO") { replaceSong { GenDemo.fill(song) } },
        )
        return top + files.mapIndexed { i, n ->
            act(10 + i - fileTop, n, "A: LOAD  B+A: DELETE") {
                val b = host.loadSong(n)
                if (b == null || !openBytes(b) && !host.openElsewhere(b)) say("CAN'T READ SONG")
            }
        }
    }

    private fun save(name: String) {
        val go = {
            if (host.saveSong(name, song.toBytes())) { dirty = false; say("SAVED") } else say("SAVING FAILED")
            files = host.listSongs()
        }
        if (name != currentFile && name in host.listSongs())
            host.confirm("Replace the saved song “$name”?") { go(); currentFile = name }
        else { go(); currentFile = name }
    }

    // Presets are kept apart from songs, so any song can use them. Loading one only sets the values on the screen.

    private var presetsFrom = Page.INSTR
    private var presets: List<String> = emptyList()
    private var mine: List<String> = emptyList()
    private var presetTop = 0
    private var beforeLoad: ByteArray? = null
    private var afterLoad: ByteArray? = null

    private fun savePreset() {
        val b = GenPreset.of(song, instr)
        host.askText("Save preset as", song.instrName(instr), 14) { n ->
            val name = n.trim().uppercase()
            if (name.isNotEmpty()) {
                val go = { say(if (host.savePreset(KIND, name, b)) "PRESET SAVED" else "SAVING FAILED") }
                if (name in host.listPresets(KIND)) host.confirm("Replace your preset “$name”?", go) else go()
            }
        }
    }

    private fun presetBytes(name: String) = host.loadPreset(KIND, name) ?: GenPreset.builtIn(name)

    /** The user's presets and then the app's, but only those that the instrument's channel can play. */
    private fun listPresets() {
        fun fits(n: String): Boolean {
            val type = presetBytes(n)?.let { GenPreset.typeOf(it) } ?: return n in mine
            return (0 until S.CHANNELS).any { S.plays(it, type) && S.plays(it, song.instrType(instr)) }
        }
        mine = host.listPresets(KIND)
        presets = (mine + GenPreset.NAMES.filter { it !in mine }).filter { fits(it) }
        presetTop = 0
        curRow[Page.PRESETS.ordinal] = 0
    }

    /** What the list shows for the instrument on the screen, for tests. */
    internal fun presetsFor(): List<String> { listPresets(); return presets }

    private fun presetCells(): List<List<Cell>> =
        if (presets.isEmpty()) listOf(listOf(Cell(1, 2, Kind.ACTION, text = "NONE SAVED YET", w = 14, action = {})))
        else presets.mapIndexed { i, n ->
            listOf(Cell(1, 2 + i - presetTop, Kind.ACTION, text = n, w = 14,
                help = if (n in mine) "A: LOAD  B+A: DELETE" else "A: LOAD", action = { loadPreset(n) }))
        }

    /** Fills the instrument that was on the screen. Holding A lets it sound. */
    private fun loadPreset(name: String) {
        val b = presetBytes(name)
        val was = song.d.copyOf()
        val ok = try {
            // After a preset that was only tried, its tables are free again.
            val back = beforeLoad
            if (back != null && afterLoad.contentEquals(song.d)) System.arraycopy(back, 0, song.d, 0, S.SIZE)
            val clean = song.d.copyOf()
            (b != null && GenPreset.load(song, instr, b)).also { if (it) { beforeLoad = clean; afterLoad = song.d.copyOf() } }
        } catch (e: Preset.NoRoom) {
            System.arraycopy(was, 0, song.d, 0, S.SIZE)
            return say(e.message!!)
        }
        if (!ok) { System.arraycopy(was, 0, song.d, 0, S.SIZE); return say("CAN'T READ PRESET") }
        goTo(presetsFrom)
        say("LOADED $name")
        hearInstr()
    }

    /** The saved song that is open, which SAVE may replace without asking. */
    override var currentFile = ""

    override fun openBytes(b: ByteArray): Boolean {
        val s = GenSong()
        if (!s.fromBytes(b)) return false
        replaceSong { System.arraycopy(s.d, 0, song.d, 0, S.SIZE) }
        currentFile = song.name
        return true
    }

    private fun replaceSong(f: () -> Unit) {
        engine.stop()
        val inGesture = before != null
        if (inGesture) f() else change(f)
        currentFile = ""
        songRow = 0; songTop = 0; ch = 0; left = 0
        chain = song[S.SONG].let { if (it == NONE) 0 else it }
        phrase = song.step(S.CHAIN + chain * 32).let { if (it == NONE) 0 else it }
        instr = 0; table = 0; oper = 0; groove = 0
        lastChain = chain; lastPhrase = phrase; lastInstr.fill(-1)
        screen = Page.SONG
        say("UNDO GOES BACK")
    }

    private val visited = ArrayList<Page>()

    /** Returns to the screen before this one, or says false when there is none. */
    override fun back(): Boolean {
        val s = visited.removeLastOrNull() ?: return false
        goTo(s)
        visited.removeLastOrNull() // the screen just left
        return true
    }

    fun goTo(s: Page) {
        endMark()
        if (s == screen) return
        visited += screen
        if (visited.size > 20) visited.removeAt(0)
        val c = cursorCell()
        val v = if (c != null && c.addr >= 0) at(c) else NONE
        // Moving to the right follows whatever is under the cursor.
        when {
            screen == Page.SONG && (s == Page.CHAIN || s == Page.PHRASE) && v != NONE -> {
                chain = v
                if (s == Page.PHRASE) phraseOfChain(0)
            }
            screen == Page.CHAIN && s == Page.PHRASE -> phraseOfChain(row)
            screen == Page.PHRASE && s == Page.INSTR -> {
                // A channel that has no instrument yet gets its first one here.
                if ((0..63).none { S.plays(ch, song.instrType(it)) }) { if (before != null) fittingInstr() else change { fittingInstr() } }
                instr = instrAtCursor()
            }
            screen == Page.PHRASE && s == Page.TABLE -> {
                val a = S.phrase(phrase, row)
                val t = song[S.INSTR + instrAtCursor() * S.ISIZE + S.I_TABLE]
                if (song[a + 2] == GenCmd.id('A') && song[a + 3] < 32) table = song[a + 3]
                else if (t != NONE) table = t
            }
            screen == Page.PHRASE && s == Page.GROOVE -> {
                val a = S.phrase(phrase, row)
                if (song[a + 2] == GenCmd.id('G')) groove = song[a + 3] and 31
            }
            screen == Page.INSTR && s == Page.TABLE ->
                song[S.INSTR + instr * S.ISIZE + S.I_TABLE].let { if (it != NONE) table = it }
            screen == Page.PHRASE && (s == Page.SHAPE || s == Page.DRAW) -> instr = instrAtCursor()
        }
        if (s == Page.FILES) files = host.listSongs()
        if (s == Page.PRESETS) { presetsFrom = screen; listPresets() }
        if (s == Page.SONG) showChannel()
        screen = s
        if (s == Page.HELP) return
        row = row.coerceIn(0, rowCount - 1)
        col = col.coerceIn(0, rowCells(row).size - 1)
    }

    private fun phraseOfChain(r: Int) {
        val p = song.step(S.CHAIN + (chain * 16 + r) * 2)
        if (p != NONE) { phrase = p; curRow[Page.CHAIN.ordinal] = r }
    }

    private fun instrAtCursor(): Int {
        for (r in curRow[Page.PHRASE.ordinal] downTo 0)
            song[S.phrase(phrase, r) + 1].let { if (it != NONE) return it }
        val fitting = (listOf(lastInstr[ch]) + (0..63)).firstOrNull { it >= 0 && S.plays(ch, song.instrType(it)) }
        return fitting ?: 0
    }

    private fun navigate(dx: Int, dy: Int) {
        if (screen == Page.HELP) return goTo(Page.PROJECT)
        if (screen == Page.PRESETS) return goTo(presetsFrom)
        val x = screen.ordinal % 5 + dx; val y = screen.ordinal / 5 + dy
        if (x in 0..4 && y in 0..1) goTo(Page.entries[y * 5 + x])
    }

    // ================================ cursor =============================================

    private fun rowCells(r: Int) = if (isGrid) gridRow(r) else cells().getOrElse(r) { emptyList() }
    private fun cursorCell(): Cell? = if (screen == Page.HELP) null else rowCells(row).getOrNull(col)

    private fun move(dx: Int, dy: Int) {
        if (screen == Page.HELP) { helpPage = (helpPage + dx + dy).mod(HELP.size); return }
        if (screen == Page.SONG) {
            songRow = (songRow + dy).coerceIn(0, S.ROWS - 1); ch = (ch + dx).coerceIn(0, S.CHANNELS - 1); showChannel()
            // A marked block stays within the channels on the screen.
            if (markRow >= 0) markCol = (markCh - left).coerceIn(0, 3)
        } else {
            row = (row + dy).mod(rowCount)
            col = (col + dx).coerceIn(0, rowCells(row).size - 1)
        }
        scroll()
    }

    private fun showChannel() { left = left.coerceIn((ch - 3).coerceAtLeast(0), ch) }

    private fun scroll() {
        if (screen == Page.SONG) songTop = songTop.coerceIn((songRow - 15).coerceAtLeast(0), songRow)
        if (screen == Page.PRESETS) presetTop = presetTop.coerceIn((row - 15).coerceAtLeast(0), row)
        if (screen == Page.FILES) fileTop = if (row < ACTIONS) 0 else fileTop.coerceIn((row - ACTIONS - 7).coerceAtLeast(0), row - ACTIONS)
    }

    /** B with a direction: jump to neighboring chains, phrases, channels or numbers. */
    private fun browse(dx: Int, dy: Int) {
        when (screen) {
            Page.SONG -> { songRow = (songRow + dy * 16).coerceIn(0, 255); ch = (ch + dx).coerceIn(0, S.CHANNELS - 1); showChannel(); scroll() }
            Page.CHAIN -> {
                val r = songRow + dy; val c = ch + dx
                if (r in 0..255 && c in 0 until S.CHANNELS) {
                    val v = song[S.SONG + r * S.CHANNELS + c]
                    if (v != NONE) { songRow = r; ch = c; chain = v; scrollGenSong() }
                }
            }
            Page.PHRASE -> if (dx != 0) {
                val c = ch + dx
                if (c in 0 until S.CHANNELS) {
                    val v = song[S.SONG + songRow * S.CHANNELS + c]
                    if (v != NONE) { ch = c; chain = v; phraseOfChain(0) }
                }
            } else {
                val r = curRow[Page.CHAIN.ordinal] + dy
                if (r in 0..15) phraseOfChain(r)
            }
            Page.INSTR -> instr = (instr + dx - dy * 16).mod(64)
            Page.TABLE -> table = (table + dx - dy * 16).mod(32)
            Page.GROOVE -> groove = (groove + dx - dy * 16).mod(32)
            Page.SHAPE -> instr = (instr + dx - dy * 16).mod(64)
            Page.DRAW -> { oper = (oper + dx).mod(4); instr = (instr - dy).mod(64) }
            else -> move(dx, dy)
        }
        if (screen == Page.INSTR || screen == Page.SHAPE || screen == Page.DRAW) { row = row.coerceAtMost(rowCount - 1); col = col.coerceIn(0, rowCells(row).size - 1) }
    }

    private fun scrollGenSong() { songTop = songTop.coerceIn((songRow - 15).coerceAtLeast(0), songRow) }

    // ================================ editing ============================================

    private fun emptyValue(k: Kind) = when (k) {
        Kind.CHAIN, Kind.PHRASE, Kind.INSTR, Kind.TABLEREF -> NONE
        else -> 0
    }

    private fun isEmpty(c: Cell) = when (c.kind) {
        Kind.CHAIN, Kind.PHRASE, Kind.INSTR, Kind.TABLEREF -> at(c) == NONE
        Kind.NOTE, Kind.CMD -> at(c) == 0
        else -> false
    }

    /** A by itself. */
    private fun activate() {
        val c = cursorCell() ?: run {
            if (screen == Page.HELP) helpPage = (helpPage + 1) % HELP.size
            return
        }
        if (c.action != null) return c.action.invoke()
        if (c.addr < 0) return hear(c)
        val again = insertAddr == c.addr && clock() - insertTime < 450
        insertAddr = -1
        if (isEmpty(c)) {
            insert(c)
            insertAddr = c.addr; insertTime = clock(); swapFrom = -1
        } else if (again) insertNew(c)
        else {
            remember(c)
            // An instrument number can be swapped for a new one without clearing it first.
            if (c.kind == Kind.INSTR) { insertAddr = c.addr; insertTime = clock(); swapFrom = at(c) }
        }
        hear(c)
    }

    /** An instrument that the current channel can play: the last one used there, else any, else a new one. */
    private fun fittingInstr(): Int {
        fun fits(i: Int) = S.plays(ch, song.instrType(i))
        lastInstr[ch].let { if (it >= 0 && fits(it)) return it }
        val i = (0..63).firstOrNull { fits(it) } ?: song.freeInstr().also {
            if (it < 0) { say("NO INSTRUMENT LEFT"); return 0 }
            song.resetInstr(it, S.channelType(ch))
            say("NEW ${TYPES[S.channelType(ch)]} INSTR ${hex(it)}")
        }
        lastInstr[ch] = i
        return i
    }

    /**
     * The next instrument in a direction that the current channel can play. Past the last one comes a new one, unless
     * [from] is itself still new. Stays on [from] when there is nowhere to go.
     */
    private fun stepInstr(from: Int, step: Int): Int {
        var i = from + step
        val dir = if (step < 0) -1 else 1
        while (i in 0..63) { if (S.plays(ch, song.instrType(i))) return i; i += dir }
        if (step < 0 || song.instrUntouched(from)) return from
        val free = song.freeInstr()
        if (free < 0) { say("NONE LEFT"); return from }
        song.resetInstr(free, S.channelType(ch))
        say("NEW ${TYPES[S.channelType(ch)]} INSTR ${hex(free)}")
        return free
    }

    private fun insert(c: Cell) {
        when (c.kind) {
            Kind.CHAIN -> put(c, lastChain)
            Kind.PHRASE -> put(c, lastPhrase)
            Kind.INSTR -> put(c, fittingInstr())
            Kind.TABLEREF -> put(c, lastTable)
            Kind.CMD -> { put(c, lastCmd); song[c.addr + 1] = lastVal[lastCmd] }
            Kind.NOTE -> {
                put(c, lastNote)
                if (song[c.addr + 1] == NONE) song[c.addr + 1] = fittingInstr()
            }
            else -> {}
        }
    }

    /** A pressed twice: use the next free chain, phrase, instrument or table. */
    private fun insertNew(c: Cell) {
        val free = when (c.kind) {
            Kind.CHAIN -> { put(c, NONE); song.freeChain() }
            Kind.PHRASE -> { put(c, NONE); song.freePhrase() }
            Kind.INSTR -> { put(c, NONE); song.freeInstr(swapFrom) }
            Kind.TABLEREF -> { put(c, NONE); song.freeTable() }
            else -> return remember(c)
        }
        if (free < 0) { if (swapFrom >= 0 && c.kind == Kind.INSTR) put(c, swapFrom); return say("NONE LEFT") }
        if (c.kind == Kind.INSTR) song.resetInstr(free, S.channelType(ch))
        put(c, free)
        remember(c)
        say(if (c.kind == Kind.INSTR) "NEW ${TYPES[S.channelType(ch)]} INSTR ${hex(free)}" else "NEW " + hex(free))
    }

    private fun remember(c: Cell) {
        if (c.addr < 0) return
        val v = at(c)
        when (c.kind) {
            Kind.CHAIN -> if (v != NONE) lastChain = v
            Kind.PHRASE -> if (v != NONE) lastPhrase = v
            Kind.INSTR -> if (v != NONE) lastInstr[ch] = v
            Kind.TABLEREF -> if (v != NONE) lastTable = v
            Kind.CMD -> if (v != 0) { lastCmd = v; lastVal[v] = song[c.addr + 1] }
            Kind.NOTE -> if (v != 0) {
                lastNote = v
                song[c.addr + 1].let { if (it != NONE) lastInstr[ch] = it }
            }
            Kind.HEX -> if (screen == Page.PHRASE || screen == Page.TABLE && col > 1)
                song[c.addr - 1].let { if (it in 1 until lastVal.size) lastVal[it] = v }
            else -> {}
        }
    }

    /** A with a direction: change the value under the cursor. */
    private fun edit(dx: Int, dy: Int) {
        val c = cursorCell() ?: return
        insertAddr = -1
        if (c.addr < 0) { c.onEdit?.invoke(if (dx != 0) dx else -dy); hear(c); return }
        if (isEmpty(c)) insert(c)
        else {
            val v = at(c)
            val big = when (c.kind) { Kind.NOTE -> 12; Kind.NUM, Kind.CHOICE, Kind.WAVE, Kind.CMD -> 1; else -> if (c.max == 31) 8 else 16 }
            val step = dx - dy * big
            put(c, when (c.kind) {
                Kind.NOTE -> (v + step).let { if (it in 1..S.NOTE_MAX) it else v }
                Kind.CHAIN -> (v + step).coerceIn(0, S.CHAINS - 1)
                Kind.PHRASE -> S.nextPhrase(v, step)
                Kind.INSTR -> stepInstr(v, step)
                Kind.TABLEREF -> (v + step).let { if (it < 0) NONE else it.coerceAtMost(31) }
                Kind.CMD -> (v + step).mod(GenCmd.LETTERS.length)
                Kind.CHOICE -> (v + step).mod(c.max + 1)
                Kind.NUM, Kind.WAVE -> (v + step).coerceIn(0, c.max)
                else -> if (c.max == 255) (v + step) and 255 else (v + step).coerceIn(0, c.max)
            })
            if (c.kind == Kind.CMD) song[c.addr + 1] = lastVal[at(c)]
        }
        c.onEdit?.invoke(at(c))
        remember(c)
        hear(c)
    }

    private fun hear(c: Cell) {
        if (engine.mode != Engine.Mode.STOP) return
        val a = S.phrase(phrase, row)
        when {
            screen == Page.PHRASE && (c.kind == Kind.NOTE || c.kind == Kind.INSTR) && song[a] != 0 -> {
                engine.preview(ch, song[a], instrAtCursor()); previewing = ch
            }
            screen in SOUND_PAGES && c.addr >= 0 -> hearInstr()
        }
    }

    private fun hearInstr() {
        if (engine.mode != Engine.Mode.STOP) return
        val type = song.instrType(instr)
        val on = if (S.plays(ch, type)) ch else (0 until S.CHANNELS).first { S.plays(it, type) }
        engine.preview(on, lastNote, instr); previewing = on
    }

    // ================================ mark, copy, paste ==================================

    private fun mark() {
        if (!isGrid) return
        if (markRow < 0) { markRow = row; markCol = col; markCh = ch; markStage = 0; return say("MARK: B COPY") }
        // Pressing B again while SELECT is held marks the column, then the whole screen.
        if (screen == Page.SONG) return
        markStage++
        if (markStage == 1) { markRow = 0; row = 15 }
        else { markRow = 0; markCol = 0; row = 15; col = rowCells(0).size - 1 }
    }

    private fun endMark() { markRow = -1; markCol = -1 }

    private fun block(): List<List<Cell>> {
        if (markRow < 0) return listOf(listOfNotNull(cursorCell()?.takeIf { it.addr >= 0 && it.kind != Kind.ACTION }))
        val c = minOf(markCol, col)..maxOf(markCol, col)
        return (minOf(markRow, row)..maxOf(markRow, row)).map { r -> gridRow(r).slice(c) }
    }

    private fun copy() {
        clip = block().map { r -> r.map { it.kind to at(it) } }
        if (markRow >= 0) { row = minOf(markRow, row); col = minOf(markCol, col) }
    }

    /** B and A together: clear, keeping a copy to paste. */
    private fun cut() {
        if (screen == Page.FILES && row >= ACTIONS) {
            val n = files.getOrNull(row - ACTIONS) ?: return
            return host.confirm("Delete the saved song “$n”?") {
                host.deleteSong(n); files = host.listSongs(); row = row.coerceAtMost(rowCount - 1); scroll()
            }
        }
        if (screen == Page.PRESETS) {
            val n = presets.getOrNull(row) ?: return
            if (n !in mine) return say("BUILT IN, IT STAYS")
            return host.confirm("Delete your preset “$n”?") {
                val r = row; host.deletePreset(KIND, n); listPresets(); row = r.coerceIn(0, rowCount - 1); scroll()
            }
        }
        val marked = markRow >= 0
        val cells = block()
        if (cells.all { it.isEmpty() }) return
        copy()
        for (r in cells) for (c in r) {
            // A single note goes together with its instrument, and a command with its value.
            if (!marked && c.kind == Kind.NOTE) {
                clip = listOf(listOf(Kind.NOTE to at(c), Kind.INSTR to song[c.addr + 1]))
                song[c.addr + 1] = NONE
            }
            if (!marked && c.kind == Kind.CMD) {
                clip = listOf(listOf(Kind.CMD to at(c), Kind.HEX to song[c.addr + 1]))
                song[c.addr + 1] = 0
            }
            if (c.kind != Kind.CHOICE && c.kind != Kind.NUM) put(c, emptyValue(c.kind))
        }
        endMark()
        engine.previewOff(ch)
    }

    private fun paste() {
        if (clip.isEmpty()) return say("NOTHING COPIED")
        var pasted = false
        clip.forEachIndexed { i, r ->
            if (isGrid && row + i >= rowCount || !isGrid && i > 0) return@forEachIndexed
            val target = rowCells(row + i)
            r.forEachIndexed { j, (kind, v) ->
                val c = target.getOrNull(col + j)
                if (c != null && c.kind == kind && c.addr >= 0) {
                    put(c, v); pasted = true
                }
            }
        }
        say(if (pasted) "PASTED" else "DOESN'T FIT HERE")
    }

    /** Copies the chain, phrase, instrument or table under the cursor to a free number. */
    private fun cloneUnderCursor() {
        val c = cursorCell() ?: return
        if (c.addr < 0 || isEmpty(c)) return
        val from = at(c)
        val (to, base, size) = when (c.kind) {
            Kind.CHAIN -> Triple(song.freeChain(), S.CHAIN, 32).also { (to) -> if (to >= 0) System.arraycopy(song.d, S.CHAIN_HIGH + from * 16, song.d, S.CHAIN_HIGH + to * 16, 16) }
            Kind.PHRASE -> Triple(song.freePhrase(), S.PHRASE, 64)
            Kind.INSTR -> Triple(song.freeInstr(), S.INSTR, S.ISIZE)
            Kind.TABLEREF -> Triple(song.freeTable(), S.TABLE, 96)
            else -> return say("CAN'T CLONE THIS")
        }
        if (to < 0) return say("NONE LEFT")
        if (c.kind == Kind.PHRASE) System.arraycopy(song.d, S.phrase(from), song.d, S.phrase(to), size)
        else System.arraycopy(song.d, base + from * size, song.d, base + to * size, size)
        if (c.kind == Kind.INSTR) song.setInstrName(to, song.instrName(from))
        put(c, to)
        remember(c)
        say("CLONED ${hex(from)} TO ${hex(to)}")
    }

    // ================================ playing ============================================

    private fun startStop(wholeSong: Boolean) {
        if (engine.mode != Engine.Mode.STOP) return engine.stop()
        when {
            wholeSong || screen == Page.SONG || screen == Page.PROJECT || screen == Page.FILES -> {
                if ((0 until S.CHANNELS).all { song[S.SONG + songRow * S.CHANNELS + it] == NONE }) say("NOTHING ON THIS ROW")
                engine.playSong(songRow)
            }
            screen == Page.CHAIN -> {
                if (song.step(S.CHAIN + chain * 32) == NONE) say("EMPTY CHAIN")
                engine.playChain(ch, chain)
            }
            else -> engine.playPhrase(ch, phrase, 0)
        }
    }

    fun toggleMute(c: Int) { engine.mute[c] = !engine.mute[c] }

    override fun solo(c: Int) {
        val already = engine.mute.indices.all { engine.mute[it] == (it != c) }
        for (i in engine.mute.indices) engine.mute[i] = !already && i != c
    }

    // ================================ touch on the picture ===============================

    /** The side of the screen has room for five channels: the ones around the cursor's. */
    private val firstShown get() = if (screen == Page.SONG) left.coerceAtMost(5) else ch / 5 * 5

    /** The channel whose name is at this spot, or -1. */
    override fun channelAt(x: Int, y: Int) =
        if (screen != Page.HELP && screen != Page.DRAW && x >= 15 * 8 && y in 30 until 130) firstShown + (y - 30) / 20 else -1

    override val canScroll get() = screen == Page.SONG
    override val canScrollSide get() = screen == Page.SONG
    override fun scrollSide(cols: Int) {
        if (screen != Page.SONG) return
        left = (left + cols).coerceIn(0, S.CHANNELS - 4); ch = ch.coerceIn(left, left + 3)
    }

    override fun tap(x: Int, y: Int) {
        if (screen == Page.HELP) { helpPage = (helpPage + 1) % HELP.size; return }
        channelAt(x, y).let { if (it >= 0) return toggleMute(it) }
        if (screen == Page.DRAW && y in SMALL_Y until SMALL_Y + 26) { oper = (x / 44).coerceIn(0, 3); return }
        if (screen == Page.SHAPE && x >= 64 && y in 20 until 50 && song.instrType(instr) == S.T_FM) return
        val r = y / Pixels.CH
        val target = if (isGrid) (r - 2 + if (screen == Page.SONG) songTop else 0).takeIf { r in 2..17 }
            else cells().indexOfFirst { it.first().row == r }.takeIf { it >= 0 && r < 18 }
        if (target == null || target >= rowCount) return
        val cs = rowCells(target)
        val c = cs.indices.minByOrNull { Math.abs(cs[it].col * 8 + cs[it].w * 4 - x) } ?: return
        if (target == row && c == col && markRow < 0) { press(Btn.A); release(Btn.A) }
        else { row = target; col = c; insertAddr = -1 }
    }

    override fun scrollBy(rows: Int) {
        if (screen != Page.SONG) return
        songTop = (songTop + rows).coerceIn(0, 240)
        songRow = songRow.coerceIn(songTop, songTop + 15)
    }

    // The four corners of an envelope: the top of its attack, the end of its decay, the end of its fade, and silence.

    private fun ov(o: Int, i: Int) = song[opAddr(o, i)]
    private fun corners(o: Int): List<Pair<Int, Int>> {
        val top = 127 - ov(o, S.O_LEVEL)
        val x1 = 31 - ov(o, S.O_ATTACK)
        val holds = ov(o, S.O_DECAY) == 0
        val x2 = x1 + 4 + 31 - ov(o, S.O_DECAY)
        val y2 = if (holds) top else minOf(top + (15 - ov(o, S.O_SUSTAIN)) * 8, 127)
        val x3 = x2 + 40
        val y3 = y2 + (127 - y2) * ov(o, S.O_FADE) / 31
        return listOf(x1 to top, x2 to y2, x3 to y3, x3 + 2 + (15 - ov(o, S.O_RELEASE)) * 2 to 127)
    }

    private var corner = -1

    /** A finger moves the corner that it landed next to. */
    override fun drawWave(x: Int, y: Int, start: Boolean) {
        val px = x - EX; val py = (y - EY) * 127 / EH
        if (start) {
            before = song.d.copyOf()
            corner = corners(oper).indices.minByOrNull { i -> val c = corners(oper)[i]; Math.abs(c.first - px) * 2 + Math.abs(c.second - py) }!!
        }
        val c = corners(oper); val at = opAddr(oper, 0)
        when (corner) {
            0 -> { song[at + S.O_ATTACK] = (31 - px).coerceIn(1, 31); song[at + S.O_LEVEL] = (127 - py).coerceIn(0, 127) }
            1 -> {
                song[at + S.O_DECAY] = (35 + c[0].first - px).coerceIn(1, 31)
                song[at + S.O_SUSTAIN] = 15 - ((py - c[0].second + 4) / 8).coerceIn(0, 15)
            }
            2 -> song[at + S.O_FADE] = if (c[1].second >= 127) 0 else ((py - c[1].second) * 31 / (127 - c[1].second)).coerceIn(0, 31)
            3 -> song[at + S.O_RELEASE] = (15 - (px - c[2].first - 2) / 2).coerceIn(0, 15)
        }
        if (start) hearInstr()
    }

    override fun endWave() {
        if (previewing >= 0) { engine.previewOff(previewing); previewing = -1 }
        commit()
    }

    override fun inWave(x: Int, y: Int) = screen == Page.DRAW && song.instrType(instr) == S.T_FM && y in EY - 6..EY + EH + 6

    private fun envelope(p: Pixels, o: Int, x0: Int, y0: Int, w: Int, h: Int, color: Int) {
        val c = listOf(0 to 127) + corners(o)
        for (i in 1 until c.size) {
            val (xa, ya) = c[i - 1]; val (xb, yb) = c[i]
            val n = maxOf(1, xb - xa) * 2
            // Between two columns the line is drawn as an upright stroke, so that steep parts have no holes.
            var last = y0 + ya * h / 127
            for (k in 0..n) {
                val x = x0 + (xa + (xb - xa) * k / n.toFloat()) * w / 144; val y = y0 + ((ya + (yb - ya) * k / n.toFloat()) * h / 127).toInt()
                p.rect(x.toInt(), minOf(last, y), if (h > 40) 2 else 1, Math.abs(y - last) + 1, color); last = y
            }
        }
    }

    private fun drawEnvelopes(p: Pixels, t: Theme) {
        p.rect(EX - 2, EY, 174, EH, t.stripe)
        for (o in 0..3) if (o != oper) envelope(p, o, EX, EY, 144, EH - 3, t.dim)
        envelope(p, oper, EX, EY, 144, EH - 3, t.fg)
        for ((x, y) in corners(oper)) p.rect(EX + x - 2, EY + y * (EH - 3) / 127 - 2, 6, 6, t.accent)
        drawCells().forEachIndexed { r, cs -> cs.forEachIndexed { i, c ->
            p.text(if (i == 0) 0 else 11, c.row, c.label, t.fg); drawField(p, t, c, r == row && i == col)
        } }
        // The four operators in small. Tapping one opens it.
        for (o in 0..3) {
            p.rect(o * 44, SMALL_Y, 42, 25, if (o == oper) t.accent else t.stripe)
            envelope(p, o, o * 44 + 2, SMALL_Y + 2, 38, 20, if (o == oper) t.bg else t.fg)
        }
    }

    /** The operators as boxes, with lines from each to what it shapes and down to the output. */
    private fun drawShape(p: Pixels, t: Theme) {
        val alg = song[S.INSTR + instr * S.ISIZE + S.I_ALG] and 7
        val spots = SPOTS[alg]; val x0 = 78
        fun x(o: Int) = x0 + spots[o * 2] * 6
        fun y(o: Int) = 20 + spots[o * 2 + 1] * 7
        for ((from, to) in LINES[alg]) {
            // A level line, then an upright one where the two are not in the same row
            val xa = x(from) + 9; val ya = y(from) + 5; val xb = x(to); val yb = y(to) + 5
            p.rect(xa, ya, maxOf(1, xb - xa - 2), 1, t.dim); p.rect(xb - 3, minOf(ya, yb), 1, Math.abs(yb - ya) + 1, t.dim); p.rect(xb - 3, yb, 3, 1, t.dim)
        }
        for (o in 0..3) {
            val on = S.CARRIERS[alg][o]
            if (on) p.rect(x(o) + 9, y(o) + 5, 138 - x(o) - 9, 1, t.accent)
            p.rect(x(o), y(o), 9, 10, if (on) t.accent else t.stripe); p.textAt(x(o) + 1, y(o) + 1, "${o + 1}", if (on) t.bg else t.fg)
            p.text(6 + o * 3, 5, "${o + 1}", if (on) t.accent else t.dim)
        }
        p.text(0, 5, "OP", t.dim)
    }

    // ================================ drawing ============================================

    override fun draw(p: Pixels) {
        val t = colors
        p.rect(0, 0, Pixels.W, Pixels.H, t.bg)
        if (screen == Page.HELP) return drawHelp(p, t)
        val title = when (screen) {
            Page.SONG -> "SONG " + song.name.take(12)
            Page.CHAIN -> "CHAIN ${hex(chain)}"
            Page.PHRASE -> "PHRASE ${hex(phrase)}"
            Page.INSTR -> "INSTR ${hex(instr)}"
            Page.TABLE -> "TABLE ${hex(table)}"
            Page.GROOVE -> "GROOVE ${hex(groove)}"
            Page.SHAPE, Page.DRAW -> "INSTR ${hex(instr)} ${song.instrName(instr)}"
            Page.PROJECT -> "PROJECT"
            Page.PRESETS -> "PRESETS"
            else -> "FILES"
        }
        p.text(0, 0, title, t.accent)
        val header = when (screen) {
            Page.SONG -> ""
            Page.CHAIN -> "   PH  TSP"
            Page.PHRASE -> "  NOTE IN CMD"
            Page.TABLE -> "  VL TS CMD CMD"
            Page.GROOVE -> "    TICKS"
            Page.PRESETS -> "FOR INSTR ${hex(instr)}"
            Page.INSTR -> "ON " + PLAYS_ON[song.instrType(instr)]
            else -> ""
        }
        p.text(0, 1, header, t.dim)

        when {
            isGrid -> drawGrid(p, t)
            screen == Page.DRAW && song.instrType(instr) == S.T_FM -> drawEnvelopes(p, t)
            else -> {
                if (screen == Page.SHAPE && song.instrType(instr) == S.T_FM) drawShape(p, t)
                if (screen == Page.INSTR) p.text(16, 14, "PRESET", t.dim)
                if (screen == Page.FILES) {
                    p.text(0, 9, if (files.isEmpty()) "NO SAVED SONGS" else "SAVED SONGS", t.dim)
                }
                cells().forEachIndexed { r, cs ->
                    if (screen == Page.FILES && r >= ACTIONS && cs[0].row !in 10..17) return@forEachIndexed
                    if (screen == Page.PRESETS && cs[0].row !in 2..17) return@forEachIndexed
                    p.text(if (screen == Page.SHAPE) 0 else 1, cs[0].row, cs[0].label, t.fg)
                    cs.forEachIndexed { i, c -> drawField(p, t, c, r == row && i == col) }
                }
            }
        }
        drawSidebar(p, t)
        drawStatus(p, t)
    }

    private fun drawField(p: Pixels, t: Theme, c: Cell, on: Boolean) {
        val s = (c.text ?: valueText(c)).take(15)
        if (on) p.text(c.col, c.row, s, t.bg, t.accent) else p.text(c.col, c.row, s, t.fg)
    }

    private fun drawGrid(p: Pixels, t: Theme) {
        if (screen == Page.SONG) for (i in 0..3) p.text(3 + i * 3, 1, SHORT[left + i], if (left + i == ch) t.accent else t.dim)
        for (i in 0..15) {
            val r = i + if (screen == Page.SONG) songTop else 0
            val y = i + 2
            if (r % 4 == 0) p.rect(0, y * 10, 118, 10, t.stripe)
            p.text(0, y, if (screen == Page.SONG) hex(r) else hex1(r), t.dim)
            val marked = markRow >= 0 && r in minOf(markRow, row)..maxOf(markRow, row)
            gridRow(r).forEachIndexed { cI, c ->
                val inMark = marked && cI in minOf(markCol, col)..maxOf(markCol, col)
                val cursor = r == row && cI == col
                val s = valueText(c)
                when {
                    cursor -> p.text(c.col, y, s, t.bg, t.accent)
                    inMark -> p.text(c.col, y, s, t.bg, t.fg)
                    else -> p.text(c.col, y, s, if (isEmpty(c) || c.kind == Kind.HEX && at(c) == 0) t.dim else t.fg)
                }
            }
            if (engine.mode != Engine.Mode.STOP) for (v in engine.voices) if (v.playing) {
                val here = when (screen) {
                    Page.SONG -> engine.mode == Engine.Mode.SONG && v.songRow == r
                    Page.CHAIN -> engine.mode != Engine.Mode.PHRASE && v.chain == chain && v.chainRow == r
                    Page.PHRASE -> v.phrase == phrase && v.phraseRow == r
                    else -> false
                }
                if (here && (screen != Page.SONG || v.ch - left in 0..3)) arrow(p, if (screen == Page.SONG) 18 + (v.ch - left) * 24 else 9, y * 10 + 1, t.accent)
            }
        }
    }

    private fun arrow(p: Pixels, x: Int, y: Int, c: Int) { for (i in 0..3) p.rect(x + i, y + i, 1, 7 - i * 2, c) }

    private fun drawSidebar(p: Pixels, t: Theme) {
        p.textAt(SIDE_X, 0, "T${song.bpm}", t.dim)
        if (screen == Page.DRAW) return
        for (c in firstShown until firstShown + 5) {
            val v = engine.voices[c]
            val y = 3 + (c - firstShown) * 2
            val color = if (engine.mute[c]) t.dim else if (c == ch) t.accent else t.fg
            if (screen != Page.SHAPE) p.textAt(NOTE_X, y * Pixels.CH, v.soundingNote(), t.accent)
            p.textAt(SIDE_X, y * Pixels.CH, CHANNELS[c], color)
            if (engine.mute[c]) p.textAt(SIDE_X, (y + 1) * Pixels.CH, "MUTE", t.dim)
            else {
                p.rect(SIDE_X, y * 10 + 13, 30, 4, t.stripe)
                p.rect(SIDE_X, y * 10 + 13, (v.level * 30).toInt(), 4, t.accent)
            }
        }
        val playing = when (engine.mode) {
            Engine.Mode.STOP -> "STOP"; Engine.Mode.SONG -> "SONG"
            Engine.Mode.CHAIN -> "CHN"; Engine.Mode.PHRASE -> "PHR"
        }
        p.textAt(SIDE_X, 13 * Pixels.CH, playing, if (engine.mode == Engine.Mode.STOP) t.dim else t.accent)
    }

    private fun drawStatus(p: Pixels, t: Theme) {
        val c = cursorCell()
        val help = when {
            c == null -> ""
            isGrid && (c.kind == Kind.CMD || c.kind == Kind.HEX && c.help.isEmpty()) -> {
                val cmd = song[if (c.kind == Kind.CMD) c.addr else c.addr - 1]
                if (cmd == 0) "COMMAND" else GenCmd.HELP[cmd]
            }
            screen == Page.PHRASE && c.kind == Kind.INSTR && at(c) < 64 ->
                TYPES[song[S.INSTR + at(c) * S.ISIZE] and 3] + " " + song.instrName(at(c))
            else -> c.help
        }
        p.text(0, 18, help.take(20), t.dim)
        if (message.isNotEmpty() && clock() - messageTime < 1800) p.text(0, 19, message.take(20), t.accent)
        else if (screen == Page.PHRASE && silentHere()) p.text(0, 19, "SILENT ON ${CHANNELS[ch]}: " + TYPES[song.instrType(instrAtCursor())], t.accent)
        else if (screen == Page.PHRASE && ch in 6..8 && song[S.phrase(phrase, row)] in 1..21) p.text(0, 19, "LOWEST PITCH IS A-2", t.accent)
        else if (markRow >= 0) p.text(0, 19, "B COPY   B+A CUT", t.accent)
    }

    /** Whether the row under the cursor has an instrument that this channel can't play. */
    private fun silentHere() = song[S.phrase(phrase, row) + 1].let { it < 64 && !S.plays(ch, song.instrType(it)) }

    private fun drawHelp(p: Pixels, t: Theme) {
        val page = HELP[helpPage]
        p.text(0, 0, page[0], t.accent)
        p.text(19, 0, "${helpPage + 1}/${HELP.size}", t.dim)
        for (i in 1 until page.size) {
            val s = page[i]
            // A line that starts with ! is a control; the text under it says what it does.
            if (s.startsWith("!")) p.text(0, i + 1, s.substring(1), t.fg) else p.text(1, i + 1, s, t.dim)
        }
        p.text(0, 19, "TAP: NEXT   B: CLOSE", t.accent)
    }

    private fun valueText(c: Cell): String {
        val v = at(c)
        return when (c.kind) {
            Kind.CHAIN, Kind.PHRASE, Kind.INSTR, Kind.TABLEREF -> if (v == NONE) "--" else hex(v)
            Kind.NOTE -> {
                val i = song[c.addr + 1]
                if (v != 0 && i < 64 && song[S.INSTR + i * S.ISIZE] == S.T_KIT) Kit.NAMES[(v - 1) % 16]
                else S.noteName(v)
            }
            Kind.CMD -> GenCmd.LETTERS[v.coerceIn(0, GenCmd.LETTERS.length - 1)].toString()
            Kind.CHOICE -> c.choices!![v.coerceIn(0, c.max)]
            Kind.NUM -> hex1(v)
            else -> hex(v)
        }
    }

    companion object {
        private const val ACTIONS = 7 // rows of commands above the list of saved songs
        private const val FM_HELP = 4
        private const val SIDE_X = 146 // pixel where the channel names and meters start
        private const val NOTE_X = 120 // pixel where the sounding notes start
        private const val EX = 4 // the envelope's picture
        private const val EY = 14
        private const val EH = 92
        private const val SMALL_Y = 152
        /** The kind of preset that this tracker's are kept as. */
        const val KIND = "instr-gen"

        private val SOUND_PAGES = setOf(Page.INSTR, Page.SHAPE, Page.DRAW)
        val CHANNELS = arrayOf("FM1", "FM2", "FM3", "FM4", "FM5", "FM6", "SQ1", "SQ2", "SQ3", "NOI")
        private val SHORT = arrayOf("F1", "F2", "F3", "F4", "F5", "F6", "S1", "S2", "S3", "NO")
        private val TYPES = arrayOf("FM", "SQUAR", "NOISE", "KIT")
        private val PLAYS_ON = arrayOf("FM1 TO FM6", "SQ1, 2, 3", "NOI", "FM6")
        private val PANS = arrayOf("NONE", "LEFT", "RIGHT", "BOTH")
        private val OFFON = arrayOf("OFF", "ON")
        private val VIBS = arrayOf("TRI", "SAW", "SQUAR")
        private val MODELS = arrayOf("CHIPS", "MODEL")
        private val LFOS = arrayOf("OFF", "4.0", "5.6", "6.0", "6.4", "6.9", "9.6", "48", "72")
        private val RATES = arrayOf("NOTE", "STEPS", "SQ3")
        private val RATE_HELP = arrayOf("SQ3 RESTS MEANWHILE", "3 PITCHES OF ITS OWN", "AS HIGH AS SQ3 PLAYS")
        private val DETUNES = arrayOf("-3", "-2", "-1", "0", "+1", "+2", "+3")
        private val TREMS = arrayOf("-", "ON")
        private val OP_NAMES = arrayOf("LEVEL", "MULT", "TUNE", "ATTK", "DECAY", "HOLD", "FADE", "REL", "KEY", "TREM", "LOOP")
        private val OP_HELP = arrayOf("", "X NOTE, 0 = HALF", "SLIGHTLY OFF = FAT", "1F=AT ONCE, LOW=SLOW", "1F=FAST, 0=NONE", "WHERE DECAY ENDS",
            "AFTER DECAY, 0=NONE", "WHEN LET GO, F=FAST", "HIGH NOTES SHORTER", "FOLLOW THE LFO", "1-8: REPEAT, TURN...")

        /** Where each algorithm's operators stand, across and down. */
        private val SPOTS = arrayOf(
            intArrayOf(0, 1, 2, 1, 4, 1, 6, 1), intArrayOf(0, 0, 0, 2, 3, 1, 6, 1), intArrayOf(3, 0, 0, 2, 3, 2, 6, 1), intArrayOf(0, 0, 3, 0, 3, 2, 6, 1),
            intArrayOf(2, 0, 5, 0, 2, 2, 5, 2), intArrayOf(1, 1, 5, -1, 5, 1, 5, 3), intArrayOf(2, -1, 5, -1, 5, 1, 5, 3), intArrayOf(2, -1, 5, 1, 2, 2, 5, 3))
        private val LINES = arrayOf(listOf(0 to 1, 1 to 2, 2 to 3), listOf(0 to 2, 1 to 2, 2 to 3), listOf(0 to 3, 1 to 2, 2 to 3), listOf(0 to 1, 1 to 3, 2 to 3),
            listOf(0 to 1, 2 to 3), listOf(0 to 1, 0 to 2, 0 to 3), listOf(0 to 1), emptyList())

        internal val HELP = arrayOf(
            arrayOf("BASICS",
                "!D-PAD OR TAP", "MOVE THE CURSOR", "!A", "PUT IN LAST VALUE", "!A, A (EMPTY SPOT)", "USE A NEW NUMBER",
                "!HOLD A + D-PAD", "CHANGE THE VALUE", "!HOLD B + A", "DELETE", "!START", "PLAY / STOP",
                "!SELECT + START", "PLAY WHOLE SONG"),
            arrayOf("MOVING AROUND",
                "!TABS", "OPEN A SCREEN", "!SELECT + D-PAD", "SAME, BY BUTTON", "!B + D-PAD",
                "NEXT PHRASE, CHAIN,", "CHANNEL OR NUMBER", "!TAP FM1 ... NOI", "MUTE. HOLD: SOLO",
                "!DRAG ON SONG", "SCROLL. SIDEWAYS FOR", "ALL 10 CHANNELS", "!DRAG ON DRAW", "MOVE THE CORNERS"),
            arrayOf("COPYING",
                "!SELECT + B", "START MARKING, THEN", "MOVE. AGAIN: MARK", "COLUMN, THEN ALL", "!B", "COPY THE MARK",
                "!B + A", "CUT THE MARK", "!SELECT + A", "PASTE", "!SELECT + B, THEN A", "CLONE THE NUMBER",
                "!UNDO", "HOLD FOR REDO"),
            arrayOf("CHANNELS",
                "!FM1 TO FM6", "FM: BELLS, BASS,", "BRASS, STRINGS...", "!FM6 WITH A KIT", "DRUM SAMPLES. NO FM", "AT THE SAME TIME",
                "!SQ1 SQ2 SQ3", "SQUARE WAVES", "!NOI", "NOISE. INST, PITCH:", "NOTE BORROWS SQ3", "!OUTPUT",
                "FM GOES LEFT, RIGHT.", "SQ AND NOI CAN'T"),
            arrayOf("FM SOUNDS",
                "!1 INST, LOAD>", "START FROM A PRESET", "!2 SYNT", "FOUR OPERATORS. LIT", "ONES ARE HEARD, THE", "OTHERS SHAPE THEM", "!TONE",
                "DARK TO BRIGHT, THE", "EASIEST CHANGE", "!MULT", "PITCH OF AN OP. 1, 2", "WARM, 3 HOLLOW, 7", "LIKE A BELL"),
            arrayOf("FM SHAPES",
                "!ATTK, DECAY, HOLD", "A SHAPER THAT DECAYS", "GOES BRIGHT TO DARK", "!FADE, REL", "AFTER THAT, AND WHEN", "LET GO",
                "!DRAW", "DRAG THE CORNERS OF", "ONE OP. TAP THE", "SMALL ONES BELOW", "!FEEDB", "UP TO 7 ADDS BUZZ,", "THEN NOISE"),
            arrayOf("COMMANDS 1",
                "!A TABLE", "!B MAYBE PLAY NOTE", "!C CHORD / ARPEGGIO", "!D DELAY NOTE", "!E ENVELOPE", "!F FINETUNE",
                "!G GROOVE", "!H HOP / HFF STOP", "!K KILL NOTE", "!L SLIDE TO NOTE", "!O OUTPUT LEFT/RIGHT", "!P PITCH BEND",
                "!R RETRIGGER", "!T TEMPO", "!V VIBRATO", "!Z RANDOMIZE"),
            arrayOf("COMMANDS 2",
                "!W FM ALGORITHM 0-7", "OR NOISE 1=METAL", "!I OPERATOR X LEVEL Y", "!Q OPERATOR X MULT Y", "!U TONE, BRIGHTER 01+", "DARKER FF-",
                "!X FEEDBACK 0-7", "!J LFO: X TREMOLO,", "Y VIBRATO", "!N LFO SPEED, ALL FM", "!Y SAMPLE SPEED"),
        )
    }
}
