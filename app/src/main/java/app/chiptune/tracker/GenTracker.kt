package app.chiptune.tracker

import app.chiptune.tracker.Song.Companion.NONE
import app.chiptune.tracker.Tracker.Cell
import app.chiptune.tracker.Tracker.Kind
import app.chiptune.tracker.Tracker.Theme
import app.chiptune.tracker.GenSong.Companion as S

/** The Sega Genesis tracker. Screens, buttons and editing are those of [Tracker], for ten channels and FM sounds. */
class GenTracker(val song: GenSong, private val engine: GenEngine, private val host: Host) : Deck {
    enum class Page(val tab: String) {
        PROJECT("PROJ"), FILES("FILE"), GROOVE("GROV"), SHAPE("SYNT"), DRAW("DRAW"),
        SONG("SONG"), CHAIN("CHAN"), PHRASE("PHRS"), INSTR("INST"), TABLE("TABL"),
        HELP("HELP"), PRESETS(""), LIST("")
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
        val copy = GenSong().also { it.back(song.moment()) }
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
    private val lastVal = IntArray(32).also { it[GenCmd.id('T')] = 120 }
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

    private var before: Cells.Moment? = null
    private val undo = ArrayDeque<Cells.Moment>()
    private val redo = ArrayDeque<Cells.Moment>()

    private var message = ""
    private var messageTime = 0L
    private var files: List<String> = emptyList()

    var clock: () -> Long = { System.nanoTime() / 1_000_000 }

    // ================================ input ==============================================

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
                    sel -> if (!repeat) navigate(dx, dy)
                    screen == Page.LIST -> if (bb) list.jump(dx, dy) else if (!a) list.move(dx, dy)
                    a && bb -> {}
                    a -> edit(dx, dy)
                    bb && markRow < 0 -> browse(dx, dy)
                    else -> move(dx, dy)
                }
            }
            Btn.A -> if (!repeat) when {
                screen == Page.LIST -> if (bb) clearSpare() else if (!sel) openPart()
                sel && markRow >= 0 -> { endMark(); cloneUnderCursor() }
                sel -> paste()
                bb -> cut()
                else -> { endMark(); activate() }
            }
            Btn.B -> if (!repeat) when {
                screen == Page.LIST -> if (a) clearSpare()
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
        if (onlyB && b == Btn.B && screen == Page.LIST) takeNumber()
        onlyB = false
        if (b == Btn.A && previewing >= 0) { engine.previewOff(previewing); previewing = -1 }
        if (held.isEmpty()) commit()
    }

    override fun releaseAll() { for (b in Btn.entries) if (b in held) release(b) }

    /** Closes one editing gesture, making it a single undo step. */
    private fun commit() {
        val was = before ?: return
        before = null
        if (song.same(was)) return
        undo.addLast(was)
        if (undo.size > 100) undo.removeFirst()
        redo.clear()
        dirty = true
        warn()
    }

    /** Runs a change that arrives outside a button press, such as a typed name. */
    fun change(f: () -> Unit) { if (before != null) f() else { before = song.moment(); f(); commit() } }

    override fun undo() = swap(undo, redo, "UNDO")
    override fun redo() = swap(redo, undo, "REDO")

    private fun swap(from: ArrayDeque<Cells.Moment>, to: ArrayDeque<Cells.Moment>, what: String) {
        releaseAll()
        val b = from.removeLastOrNull() ?: return say("NOTHING TO $what")
        to.addLast(song.moment())
        song.back(b)
        dirty = true
        endMark()
        if (screen == Page.LIST) list.open(list.ch)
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
        Page.SONG -> ChainSong.MANY
        Page.CHAIN, Page.PHRASE, Page.TABLE, Page.GROOVE -> 16
        Page.HELP, Page.LIST -> 0
        else -> cells().size
    }

    private fun grid(r: Int, x: Int, room: Int, kind: Kind, addr: Int, help: String = "") = Cell(x / 8, r, kind, addr, help = help, x = x, room = room)

    /** The cells of row [r] on a grid screen. */
    private fun gridRow(r: Int): List<Cell> = when (screen) {
        Page.SONG -> List(4) { grid(2 + r - songTop, 24 + it * 24, 18, Kind.CHAIN, S.SONG + r * S.CHANNELS + it + left, "CHAIN") }
        Page.CHAIN -> {
            val a = S.CHAIN + (chain * 16 + r) * 2
            listOf(grid(2 + r, 24, 18, Kind.PHRASE, a, "PHRASE"), grid(2 + r, 45, 25, Kind.SIGNED, a + 1, "TRANSPOSE SEMITONES"))
        }
        Page.PHRASE -> {
            val a = S.phrase(phrase, r)
            listOf(grid(2 + r, 22, 24, Kind.NOTE, a, "NOTE"), grid(2 + r, 51, 18, Kind.INSTR, a + 1, "INSTRUMENT"),
                grid(2 + r, 75, 8, Kind.CMD, a + 2), grid(2 + r, 85, 26, Kind.VALUE, a + 3))
        }
        Page.TABLE -> {
            val a = S.TABLE + (table * 16 + r) * 6
            listOf(grid(2 + r, 20, 18, Kind.HEX, a, "VOLUME / ENVELOPE"), grid(2 + r, 42, 20, Kind.SIGNED, a + 1, "TRANSPOSE SEMITONES"),
                grid(2 + r, 63, 8, Kind.CMD, a + 2), grid(2 + r, 71, 20, Kind.VALUE, a + 3),
                grid(2 + r, 92, 8, Kind.CMD, a + 4), grid(2 + r, 100, 20, Kind.VALUE, a + 5))
        }
        Page.GROOVE -> listOf(grid(2 + r, 32, 24, Kind.NUM, S.GROOVE + groove * 16 + r, "TICKS PER ROW, 0=END"))
        else -> emptyList()
    }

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
        add("KILL", Kind.NUM, S.I_LEN, help = "TICKS TO PLAY, 0=ALL")
        if (type == S.T_FM || type == S.T_KIT) add("OUTPUT", Kind.CHOICE, S.I_PAN, choices = PANS)
        add("FINE", Kind.SIGNED, S.I_FINE, help = "FINETUNE")
        add("TRANSP", Kind.CHOICE, S.I_TSP, choices = OFFON, help = "FOLLOW TRANSPOSE")
        if (type != S.T_KIT) {
            add("VIB", Kind.HEX, S.I_VIB, help = "SPEED X, DEPTH Y")
            add("VIB.TY", Kind.CHOICE, S.I_VIBTYPE, choices = VIBS)
        }
        add("TABLE", Kind.TABLEREF, S.I_TABLE, help = "A,A: NEW TABLE")
        add("TB.SPD", Kind.NUM, S.I_TBLSPD, help = "TICKS/ROW 0=PER NOTE")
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
        S.O_DETUNE, S.O_TREM -> Kind.CHOICE; else -> Kind.NUM
    }, opAddr(o, i), label, S.O_MAX[i], when (i) { S.O_DETUNE -> DETUNES; S.O_TREM -> TREMS; else -> null },
        room = 22, help = if (i == S.O_LEVEL) (if (heard(o)) "HOW LOUD" else "MORE = BRIGHTER") else OP_HELP[i])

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
        l += listOf(Cell(6, 4, Kind.NUM, label = "TONE", text = if (shapers.isEmpty()) "--" else Values.number(shapers.sumOf { song[opAddr(it, S.O_LEVEL)] } / shapers.size), w = 2,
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
        listOf(Cell(9, 2, Kind.NUM, S.TEMPO, "TEMPO", ChainSong.FASTEST, min = ChainSong.SLOWEST, w = 5, help = "BEATS PER MINUTE")),
        listOf(field(3, "TRANSP", Kind.SIGNED, S.TRANSPOSE, help = "WHOLE SONG, SEMITONES")),
        listOf(field(4, "LFO", Kind.CHOICE, S.LFO, choices = LFOS, help = "FM WOBBLE, IN HZ")),
        listOf(field(5, "SOUND", Kind.CHOICE, S.MODEL, choices = MODELS, help = if (song[S.MODEL] == 1) "SOFT, LIKE A MODEL 1" else "THE BARE CHIPS")),
        listOf(Cell(9, 7, Kind.CHOICE, label = "COLOR", max = Tracker.THEMES.size - 1, text = Tracker.THEMES[theme].name, w = 5,
            onEdit = { theme = (theme + it).mod(Tracker.THEMES.size); host.themeChanged() })),
        listOf(Cell(1, 9, Kind.ACTION, text = "HELP: CONTROLS", w = 14, help = "A: OPEN", action = { goTo(Page.HELP) })),
        listOf(Cell(1, 10, Kind.ACTION, text = "HELP: FM", w = 14, help = "A: OPEN", action = { goTo(Page.HELP); helpPage = FM_HELP })),
        listOf(Cell(1, 12, Kind.ACTION, text = "LICENSES", w = 14, help = "A: SHOW", action = { host.showLicenses() })),
        listOf(Cell(1, 14, Kind.ACTION, text = "SYSTEM: GENESIS", w = 15, help = "A: CHANGE", action = { host.pickSystem() })),
        listOf(Cell(1, 15, Kind.ACTION, text = if (host.mono) "AUDIO: MONO" else "AUDIO: STEREO", w = 15, help = "A: MONO OR STEREO", action = { host.mono = !host.mono })),
        listOf(Cell(1, 16, Kind.ACTION, text = "PHRASE LIST", w = 14, help = "A: OPEN", action = { goTo(Page.LIST) })),
        listOf(Cell(1, 17, Kind.ACTION, text = "SORT NUMBERS", w = 14, help = "A: IN SONG ORDER", action = { sortNumbers() })),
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
    private var beforeLoad: Cells.Moment? = null
    private var afterLoad: Cells.Moment? = null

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
        val was = song.moment()
        val ok = try {
            // After a preset that was only tried, its tables are free again.
            val back = beforeLoad
            if (back != null && afterLoad?.let { song.same(it) } == true) song.back(back)
            val clean = song.moment()
            (b != null && GenPreset.load(song, instr, b)).also { if (it) { beforeLoad = clean; afterLoad = song.moment() } }
        } catch (e: Preset.NoRoom) {
            song.back(was)
            return say(e.message!!)
        }
        if (!ok) { song.back(was); return say("CAN'T READ PRESET") }
        goTo(presetsFrom)
        say("LOADED $name")
        hearInstr()
    }

    /** The saved song that is open, which SAVE may replace without asking. */
    override var currentFile = ""

    override fun openBytes(b: ByteArray): Boolean {
        val s = GenSong()
        if (!s.fromBytes(b)) return false
        replaceSong { song.back(s.moment()) }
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
        phrase = song[S.CHAIN + chain * 32].let { if (it == NONE) 0 else it }
        instr = 0; table = 0; oper = 0; groove = 0
        lastChain = chain; lastPhrase = phrase; lastInstr.fill(-1)
        screen = Page.SONG
        say("UNDO GOES BACK")
    }

    // ================================ organizing phrases ================================

    private val list = PhraseList(ChainPhrases(song, CHANNELS) { p -> engine.mode != Engine.Mode.STOP && engine.voices.any { it.playing && it.phrase == p.number && it.ch == p.ch } })

    /** The buttons at the lower right of SONG, CHAIN and PHRASE. */
    private val hasButtons get() = screen == Page.SONG || screen == Page.CHAIN || screen == Page.PHRASE

    private fun button(i: Int) {
        if (i == 2) return goTo(Page.LIST)
        engine.previewOff(ch)
        change { if (i == 0) addNew() else copyHere() }
    }

    private fun songAt(r: Int = songRow) = S.SONG + r * S.CHANNELS + ch
    private fun chainAt(r: Int) = S.CHAIN + (chain * 16 + r) * 2

    /** NEW: a chain with a phrase in it on SONG, and a phrase after the one here on CHAIN and PHRASE. */
    private fun addNew() {
        if (screen == Page.SONG) {
            var r = songRow
            while (r < ChainSong.MANY - 1 && song[songAt(r)] != NONE) r++
            if (song[songAt(r)] != NONE) return say("NO ROOM")
            val c = song.newChain(r, ch); if (c < 0) return say("NONE LEFT")
            songRow = r; scroll(); chain = c; phraseOfChain(0)
            lastChain = chain; lastPhrase = phrase
            return say("CHAIN ${Values.number(c)}, PHRASE ${Values.number(phrase)}")
        }
        val here = curRow[Page.CHAIN.ordinal]
        if (screen == Page.PHRASE && song[chainAt(here)] != phrase) {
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
        if (screen == Page.SONG) {
            val c = song[songAt()]; if (c == NONE) return say("NO CHAIN HERE")
            val to = song.copyChain(c); if (to < 0) return say("NONE LEFT")
            song[songAt()] = to; chain = to; lastChain = to
            return say("${Values.number(to)} IS A COPY OF ${Values.number(c)}")
        }
        val a = chainAt(curRow[Page.CHAIN.ordinal])
        val p = if (screen == Page.CHAIN) song[a] else phrase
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
        if (q.row >= 0) { songRow = q.row; chain = q.chain; curRow[Page.CHAIN.ordinal] = q.step; scrollRows() }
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
        for (i in 0 until 64) song[S.PHRASE + q.number * 64 + i] = if (i % 4 == 1) NONE else 0
        song.setPhraseName(q.number, "")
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
        if (screen == Page.PHRASE) phrase.let { p -> host.askText("Name of phrase ${Values.number(p)}", song.phraseName(p), 8) { n -> change { song.setPhraseName(p, n.trim()) } } }
        else songRow.let { r -> host.askText("Name of the part from row ${Values.number(r)}", song.rowName(r), 8) { n -> change { song.setRowName(r, n.trim()) } } }
    }

    // Where the open chain or phrase stands in the song, looked up a few times a second.
    private var placeOf = -1; private var placeTime = 0L; private var place = ""; private var uses = 0

    private fun look() {
        val key = chain * 100000 + phrase * 8 + songRow * 3 + ch + screen.ordinal * 7
        if (key == placeOf && clock() - placeTime in 0..400) return
        placeOf = key; placeTime = clock()
        if (screen == Page.SONG) {
            uses = song[songAt()].let { if (it == NONE) 0 else song.chainUses(it) }
            place = song.partName(songRow).let { if (it.isEmpty()) "TAP A ROW NO. TO NAME" else "PART: $it" } + if (uses > 1) "  ${uses}X" else ""
            return
        }
        uses = if (screen == Page.CHAIN) song.chainUses(chain) else song.uses(phrase)
        val at = if (screen == Page.PHRASE && phrase !in song.steps(chain)) null else song.rowOf(chain, ch, songRow)
        place = if (uses == 0) "NOT IN THE SONG" else if (at == null) "PLAYED ${uses}X"
            else "${CHANNELS[at.second]} ROW ${Values.number(at.first)} ${song.partName(at.first)}".trim() + if (uses > 1) " ${uses}X" else ""
    }

    // Said once each time one is opened, as a change to something that plays in many places is easily made by mistake.
    private var warned = false
    private fun warn() {
        if (warned || screen != Page.PHRASE && screen != Page.CHAIN || message.isNotEmpty() && clock() - messageTime in 0..1500) return
        placeOf = -1; look()
        if (uses > 1) say("CHANGED IN $uses PLACES")
        warned = true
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
        val v = if (c != null && c.addr >= 0) song[c.addr] else NONE
        // Moving to the right follows whatever is under the cursor.
        when {
            screen == Page.SONG && (s == Page.CHAIN || s == Page.PHRASE) && v != NONE -> {
                chain = v
                if (s == Page.PHRASE) phraseOfChain(0)
            }
            screen == Page.CHAIN && s == Page.PHRASE -> phraseOfChain(row)
            screen == Page.PHRASE && s == Page.INSTR -> {
                // A channel that has no instrument yet gets its first one here.
                if ((0 until ChainSong.INSTRS).none { S.plays(ch, song.instrType(it)) }) { if (before != null) fittingInstr() else change { fittingInstr() } }
                instr = instrAtCursor()
            }
            screen == Page.PHRASE && s == Page.TABLE -> {
                val a = S.phrase(phrase, row)
                val t = song[S.INSTR + instrAtCursor() * S.ISIZE + S.I_TABLE]
                if (song[a + 2] == GenCmd.id('A') && song[a + 3] != NONE) table = song[a + 3]
                else if (t != NONE) table = t
            }
            screen == Page.PHRASE && s == Page.GROOVE -> {
                val a = S.phrase(phrase, row)
                if (song[a + 2] == GenCmd.id('G')) groove = song[a + 3]
            }
            screen == Page.INSTR && s == Page.TABLE ->
                song[S.INSTR + instr * S.ISIZE + S.I_TABLE].let { if (it != NONE) table = it }
            screen == Page.PHRASE && (s == Page.SHAPE || s == Page.DRAW) -> instr = instrAtCursor()
        }
        if (s == Page.FILES) files = host.listSongs()
        if (s == Page.LIST) list.open(ch, if (screen == Page.SONG) song[songAt()].let { if (it == NONE) -1 else song[S.CHAIN + it * 32] } else phrase, songRow)
        if (s == Page.PRESETS) { presetsFrom = screen; listPresets() }
        if (s == Page.SONG) showChannel()
        screen = s
        warned = false
        if (s == Page.HELP || s == Page.LIST) return
        row = row.coerceIn(0, rowCount - 1)
        col = col.coerceIn(0, rowCells(row).size - 1)
    }

    private fun phraseOfChain(r: Int) {
        val p = song[S.CHAIN + (chain * 16 + r) * 2]
        if (p != NONE) { if (p != phrase) warned = false; phrase = p; curRow[Page.CHAIN.ordinal] = r }
    }

    private fun instrAtCursor(): Int {
        for (r in curRow[Page.PHRASE.ordinal] downTo 0)
            song[S.phrase(phrase, r) + 1].let { if (it != NONE) return it }
        val fitting = (listOf(lastInstr[ch]) + (0 until ChainSong.INSTRS)).firstOrNull { it >= 0 && S.plays(ch, song.instrType(it)) }
        return fitting ?: 0
    }

    private fun navigate(dx: Int, dy: Int) {
        if (screen == Page.HELP) return goTo(Page.PROJECT)
        if (screen == Page.LIST) { back(); return }
        if (screen == Page.PRESETS) return goTo(presetsFrom)
        val x = screen.ordinal % 5 + dx; val y = screen.ordinal / 5 + dy
        if (x in 0..4 && y in 0..1) goTo(Page.entries[y * 5 + x])
    }

    // ================================ cursor =============================================

    private fun rowCells(r: Int) = if (isGrid) gridRow(r) else cells().getOrElse(r) { emptyList() }
    private fun cursorCell(): Cell? = if (screen == Page.HELP || screen == Page.LIST) null else rowCells(row).getOrNull(col)

    private fun move(dx: Int, dy: Int) {
        if (screen == Page.HELP) { helpPage = (helpPage + dx + dy).mod(HELP.size); return }
        if (screen == Page.PHRASE && markRow < 0 && row + dy !in 0..15) {
            // The phrases of a chain follow each other without a seam. At its ends the cursor stays where it is.
            val r = song.stepBeside(chain, curRow[Page.CHAIN.ordinal], phrase, dy)
            if (r >= 0) { phraseOfChain(r); row = if (dy > 0) 0 else 15 }
            return
        }
        if (screen == Page.SONG) {
            songRow = (songRow + dy).coerceIn(0, ChainSong.MANY - 1); ch = (ch + dx).coerceIn(0, S.CHANNELS - 1); showChannel()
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
            Page.SONG -> { songRow = (songRow + dy * 16).coerceIn(0, ChainSong.MANY - 1); ch = (ch + dx).coerceIn(0, S.CHANNELS - 1); showChannel(); scroll() }
            Page.CHAIN -> {
                val r = songRow + dy; val c = ch + dx
                if (r in 0 until ChainSong.MANY && c in 0 until S.CHANNELS) {
                    val v = song[S.SONG + r * S.CHANNELS + c]
                    if (v != NONE) { songRow = r; ch = c; chain = v; warned = false; scrollRows() }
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
            Page.INSTR -> instr = (instr + dx - dy * 16).coerceIn(0, ChainSong.INSTRS - 1)
            Page.TABLE -> table = (table + dx - dy * 16).coerceIn(0, ChainSong.TABLES - 1)
            Page.GROOVE -> groove = (groove + dx - dy * 16).coerceIn(0, ChainSong.GROOVES - 1)
            Page.SHAPE -> instr = (instr + dx - dy * 16).coerceIn(0, ChainSong.INSTRS - 1)
            Page.DRAW -> { oper = (oper + dx).mod(4); instr = (instr - dy).coerceIn(0, ChainSong.INSTRS - 1) }
            else -> move(dx, dy)
        }
        if (screen == Page.INSTR || screen == Page.SHAPE || screen == Page.DRAW) { row = row.coerceAtMost(rowCount - 1); col = col.coerceIn(0, rowCells(row).size - 1) }
    }

    private fun scrollRows() { songTop = songTop.coerceIn((songRow - 15).coerceAtLeast(0), songRow) }

    // ================================ editing ============================================

    private fun emptyValue(k: Kind) = when (k) {
        Kind.CHAIN, Kind.PHRASE, Kind.INSTR, Kind.TABLEREF -> NONE
        else -> 0
    }

    private fun isEmpty(c: Cell) = when (c.kind) {
        Kind.CHAIN, Kind.PHRASE, Kind.INSTR, Kind.TABLEREF -> song[c.addr] == NONE
        Kind.NOTE, Kind.CMD -> song[c.addr] == 0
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
            if (c.kind == Kind.INSTR) { insertAddr = c.addr; insertTime = clock(); swapFrom = song[c.addr] }
        }
        hear(c)
    }

    /** An instrument that the current channel can play: the last one used there, else any, else a new one. */
    private fun fittingInstr(): Int {
        fun fits(i: Int) = S.plays(ch, song.instrType(i))
        lastInstr[ch].let { if (it >= 0 && fits(it)) return it }
        val i = (0 until ChainSong.INSTRS).firstOrNull { fits(it) } ?: song.freeInstr().also {
            if (it < 0) { say("NO INSTRUMENT LEFT"); return 0 }
            song.resetInstr(it, S.channelType(ch))
            say("NEW ${TYPES[S.channelType(ch)]} INSTR ${Values.number(it)}")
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
        while (i in 0 until ChainSong.INSTRS) { if (S.plays(ch, song.instrType(i))) return i; i += dir }
        if (step < 0 || song.instrUntouched(from)) return from
        val free = song.freeInstr()
        if (free < 0) { say("NONE LEFT"); return from }
        song.resetInstr(free, S.channelType(ch))
        say("NEW ${TYPES[S.channelType(ch)]} INSTR ${Values.number(free)}")
        return free
    }

    private fun insert(c: Cell) {
        when (c.kind) {
            Kind.CHAIN -> song[c.addr] = lastChain
            Kind.PHRASE -> song[c.addr] = lastPhrase
            Kind.INSTR -> song[c.addr] = fittingInstr()
            Kind.TABLEREF -> song[c.addr] = lastTable
            Kind.CMD -> { song[c.addr] = lastCmd; song[c.addr + 1] = lastVal[lastCmd] }
            Kind.NOTE -> {
                song[c.addr] = lastNote
                if (song[c.addr + 1] == NONE) song[c.addr + 1] = fittingInstr()
            }
            else -> {}
        }
    }

    /** A pressed twice: use the next free chain, phrase, instrument or table. */
    private fun insertNew(c: Cell) {
        val free = when (c.kind) {
            Kind.CHAIN -> { song[c.addr] = NONE; song.freeChain() }
            Kind.PHRASE -> { song[c.addr] = NONE; song.freePhrase() }
            Kind.INSTR -> { song[c.addr] = NONE; song.freeInstr(swapFrom) }
            Kind.TABLEREF -> { song[c.addr] = NONE; song.freeTable() }
            else -> return remember(c)
        }
        if (free < 0) { if (swapFrom >= 0 && c.kind == Kind.INSTR) song[c.addr] = swapFrom; return say("NONE LEFT") }
        if (c.kind == Kind.INSTR) song.resetInstr(free, S.channelType(ch))
        song[c.addr] = free
        remember(c)
        say(if (c.kind == Kind.INSTR) "NEW ${TYPES[S.channelType(ch)]} INSTR ${Values.number(free)}" else "NEW " + Values.number(free))
    }

    private fun remember(c: Cell) {
        if (c.addr < 0) return
        val v = song[c.addr]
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
            Kind.VALUE ->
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
            val v = song[c.addr]
            val big = when (c.kind) { Kind.NOTE -> 12; Kind.CHOICE, Kind.WAVE, Kind.CMD -> 1; Kind.NUM -> if (c.max > 255) 10 else if (c.max > 15) 16 else 1; else -> 16 }
            val step = dx - dy * big
            song[c.addr] = when (c.kind) {
                Kind.NOTE -> (v + step).let { if (it in 1..S.NOTE_MAX) it else v }
                Kind.CHAIN, Kind.PHRASE -> (v + step).coerceIn(0, ChainSong.MANY - 1)
                Kind.INSTR -> stepInstr(v, step)
                Kind.TABLEREF -> (v + step).let { if (it < 0) NONE else it.coerceAtMost(ChainSong.TABLES - 1) }
                Kind.CMD -> (v + step).mod(GenCmd.LETTERS.length)
                Kind.CHOICE -> (v + step).mod(c.max + 1)
                Kind.NUM, Kind.WAVE -> (v + step).coerceIn(c.min, c.max)
                Kind.VALUE -> letter(c.addr - 1).let { Values.step(it, v, dx, -dy, most = when (it) { 'X' -> 7; 'N' -> 8; 'Y' -> 15; else -> 255 }) }
                else -> (v + step) and 255
            }
            if (c.kind == Kind.CMD) song[c.addr + 1] = lastVal[song[c.addr]]
        }
        c.onEdit?.invoke(song[c.addr])
        remember(c)
        hear(c)
    }

    /** The letter of the command at an address. */
    private fun letter(a: Int) = GenCmd.LETTERS[song[a].coerceIn(0, GenCmd.LETTERS.length - 1)]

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
        clip = block().map { r -> r.map { it.kind to song[it.addr] } }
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
                clip = listOf(listOf(Kind.NOTE to song[c.addr], Kind.INSTR to song[c.addr + 1]))
                song[c.addr + 1] = NONE
            }
            if (!marked && c.kind == Kind.CMD) {
                clip = listOf(listOf(Kind.CMD to song[c.addr], Kind.VALUE to song[c.addr + 1]))
                song[c.addr + 1] = 0
            }
            if (c.kind != Kind.CHOICE && c.kind != Kind.NUM) song[c.addr] = emptyValue(c.kind)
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
                    song[c.addr] = v; pasted = true
                }
            }
        }
        say(if (pasted) "PASTED" else "DOESN'T FIT HERE")
    }

    /** Copies the chain, phrase, instrument or table under the cursor to a free number. */
    private fun cloneUnderCursor() {
        val c = cursorCell() ?: return
        if (c.addr < 0 || isEmpty(c)) return
        val from = song[c.addr]
        val (to, base, size) = when (c.kind) {
            Kind.CHAIN -> Triple(song.freeChain(), S.CHAIN, 32)
            Kind.PHRASE -> Triple(song.freePhrase(), S.PHRASE, 64)
            Kind.INSTR -> Triple(song.freeInstr(), S.INSTR, S.ISIZE)
            Kind.TABLEREF -> Triple(song.freeTable(), S.TABLE, 96)
            else -> return say("CAN'T CLONE THIS")
        }
        if (to < 0) return say("NONE LEFT")
        song.copy(base + from * size, base + to * size, size)
        if (c.kind == Kind.INSTR) song.setInstrName(to, song.instrName(from))
        song[c.addr] = to
        remember(c)
        say("CLONED ${Values.number(from)} TO ${Values.number(to)}")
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
                if (song[S.CHAIN + chain * 32] == NONE) say("EMPTY CHAIN")
                engine.playChain(ch, chain)
            }
            screen == Page.LIST -> list.here?.let { engine.playPhrase(it.ch, it.number, 0) }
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
        if (screen != Page.HELP && screen != Page.LIST && screen != Page.DRAW && x >= 15 * 8 && y in 30 until 130) firstShown + (y - 30) / 20 else -1

    override val canScroll get() = screen == Page.SONG || screen == Page.LIST
    override val canScrollSide get() = screen == Page.SONG
    override fun scrollSide(cols: Int) {
        if (screen != Page.SONG) return
        left = (left + cols).coerceIn(0, S.CHANNELS - 4); ch = ch.coerceIn(left, left + 3)
    }

    override fun tap(x: Int, y: Int) {
        if (screen == Page.HELP) { helpPage = (helpPage + 1) % HELP.size; return }
        if (screen == Page.LIST) { if (list.tap(x, y)) { press(Btn.A); release(Btn.A) }; return }
        channelAt(x, y).let { if (it >= 0) return toggleMute(it) }
        if (hasButtons && x >= 126 && y in 150 until 180) return button((y - 150) / 10)
        if (y < 10 && x < 140 && (screen == Page.PHRASE || screen == Page.SONG)) return nameIt()
        if (screen == Page.DRAW && y in SMALL_Y until SMALL_Y + 26) { oper = (x / 44).coerceIn(0, 3); return }
        if (screen == Page.SHAPE && x >= 64 && y in 20 until 50 && song.instrType(instr) == S.T_FM) return
        val r = y / Pixels.CH
        val target = if (isGrid) (r - 2 + if (screen == Page.SONG) songTop else 0).takeIf { r in 2..17 }
            else cells().indexOfFirst { it.first().row == r }.takeIf { it >= 0 && r < 18 }
        if (target == null || target >= rowCount) return
        if (screen == Page.SONG && x < 18) { songRow = target; return nameIt() }
        val cs = rowCells(target)
        val c = cs.indices.minByOrNull { Math.abs(cs[it].x + (if (cs[it].room > 0) cs[it].room / 2 else cs[it].w * 4) - x) } ?: return
        if (target == row && c == col && markRow < 0) { press(Btn.A); release(Btn.A) }
        else { row = target; col = c; insertAddr = -1 }
    }

    override fun scrollBy(rows: Int) {
        if (screen == Page.LIST) return list.scroll(rows)
        if (screen != Page.SONG) return
        songTop = (songTop + rows).coerceIn(0, (song.length() + 16).coerceIn(songTop.coerceAtLeast(240), ChainSong.MANY - 16))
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
            before = song.moment()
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
        if (screen == Page.LIST) { list.draw(p, t); return drawStatus(p, t) }
        val title = when (screen) {
            Page.SONG -> "SONG " + song.name.take(12)
            Page.CHAIN -> "CHAIN ${Values.number(chain)}"
            Page.PHRASE -> "PHRASE ${Values.number(phrase)}"
            Page.INSTR -> "INSTR ${Values.number(instr)}"
            Page.TABLE -> "TABLE ${Values.number(table)}"
            Page.GROOVE -> "GROOVE ${Values.number(groove)}"
            Page.SHAPE, Page.DRAW -> "INSTR ${Values.number(instr)} ${song.instrName(instr)}"
            Page.PROJECT -> "PROJECT"
            Page.PRESETS -> "PRESETS"
            else -> "FILES"
        }
        p.text(0, 0, title, t.accent)
        val header = when (screen) {
            Page.SONG -> ""
            Page.CHAIN -> "   PH TSP NAME"
            Page.PHRASE -> ""
            Page.TABLE -> ""
            Page.GROOVE -> "    TICKS"
            Page.PRESETS -> "FOR INSTR ${Values.number(instr)}"
            Page.INSTR -> "ON " + PLAYS_ON[song.instrType(instr)]
            else -> ""
        }
        p.text(0, 1, header, t.dim)

        if (screen == Page.PHRASE) for ((x, w) in listOf(22 to "NOTE", 51 to "IN", 75 to "CMD")) p.textAt(x, 10, w, t.dim, 6)
        if (screen == Page.TABLE) for ((x, w) in listOf(20 to "VL", 42 to "TSP", 63 to "CMD", 92 to "CMD")) p.textAt(x, 10, w, t.dim, 6)
        if (screen == Page.PHRASE) song.phraseName(phrase).let { p.textAt(title.length * 8 + 6, 0, it.ifEmpty { "+NAME" }, if (it.isEmpty()) t.dim else t.fg, 7) }
        if (hasButtons) {
            look()
            p.text(16, 14, if (screen == Page.SONG) "CHAIN" else "PHRASE".take(6), t.dim)
            BUTTONS.forEachIndexed { i, b -> p.text(16, 15 + i, b, t.fg) }
        }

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
        val step = if (c.room == 0) Pixels.CW else Values.spread(s, c.room)
        if (on) p.rect(c.x - 1, c.row * 10, s.length * step + 1, 10, t.accent)
        p.textAt(c.x, c.row * 10, s, if (on) t.bg else t.fg, step)
    }

    private fun drawGrid(p: Pixels, t: Theme) {
        if (screen == Page.SONG) for (i in 0..3) p.text(3 + i * 3, 1, SHORT[left + i], if (left + i == ch) t.accent else t.dim)
        for (i in 0..15) {
            val r = i + if (screen == Page.SONG) songTop else 0
            val y = i + 2
            if (r % 4 == 0) p.rect(0, y * 10, 118, 10, t.stripe)
            (if (screen == Page.SONG) Values.number(r) else Values.small(r)).let { p.textAt(0, y * 10, it, if (screen == Page.SONG && song.rowName(r).isNotEmpty()) t.accent else t.dim, maxOf(5, Values.spread(it, 18))) }
            val marked = markRow >= 0 && r in minOf(markRow, row)..maxOf(markRow, row)
            gridRow(r).forEachIndexed { cI, c ->
                val inMark = marked && cI in minOf(markCol, col)..maxOf(markCol, col)
                val cursor = r == row && cI == col
                val s = valueText(c)
                val step = maxOf(5, Values.spread(s, c.room))
                if (cursor || inMark) p.rect(c.x - 1, y * 10, maxOf(s.length, 1) * step + 1, 10, if (cursor) t.accent else t.fg)
                p.textAt(c.x, y * 10, s, if (cursor || inMark) t.bg else if (isEmpty(c) || c.kind == Kind.VALUE && song[c.addr - 1] == 0 || (c.kind == Kind.HEX || c.kind == Kind.SIGNED || c.kind == Kind.NUM) && song[c.addr] == 0) t.dim else t.fg, step)
            }
            if (screen == Page.CHAIN) song[chainAt(r)].let { if (it != NONE) p.textAt(72, y * 10, song.phraseName(it), t.dim, 6) }
            if (engine.mode != Engine.Mode.STOP) for (v in engine.voices) if (v.playing) {
                val here = when (screen) {
                    Page.SONG -> engine.mode == Engine.Mode.SONG && v.songRow == r
                    Page.CHAIN -> engine.mode != Engine.Mode.PHRASE && v.chain == chain && v.chainRow == r
                    Page.PHRASE -> v.phrase == phrase && v.phraseRow == r
                    else -> false
                }
                if (here && (screen != Page.SONG || v.ch - left in 0..3)) arrow(p, if (screen == Page.SONG) 18 + (v.ch - left) * 24 else 17, y * 10 + 1, t.accent)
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
            screen == Page.LIST -> "A:OPEN START:HEAR IT"
            c == null -> ""
            isGrid && (c.kind == Kind.CMD || c.kind == Kind.VALUE) -> {
                val cmd = song[if (c.kind == Kind.CMD) c.addr else c.addr - 1]
                if (cmd == 0) "COMMAND" else Values.help(letter(if (c.kind == Kind.CMD) c.addr else c.addr - 1), song[if (c.kind == Kind.CMD) c.addr + 1 else c.addr], GenCmd.HELP[cmd])
            }
            screen == Page.PHRASE && c.kind == Kind.INSTR && song[c.addr] != NONE ->
                TYPES[song[S.INSTR + song[c.addr] * S.ISIZE] and 3] + " " + song.instrName(song[c.addr])
            else -> c.help
        }
        p.text(0, 18, help.take(20), t.dim)
        if (message.isNotEmpty() && clock() - messageTime < 1800) p.text(0, 19, message.take(20), t.accent)
        else if (screen == Page.PHRASE && silentHere()) p.text(0, 19, "SILENT ON ${CHANNELS[ch]}: " + TYPES[song.instrType(instrAtCursor())], t.accent)
        else if (screen == Page.PHRASE && ch in 6..8 && song[S.phrase(phrase, row)] in 1..21) p.text(0, 19, "LOWEST PITCH IS A-2", t.accent)
        else if (markRow >= 0) p.text(0, 19, "B COPY   B+A CUT", t.accent)
        else if (screen == Page.LIST) p.text(0, 19, if (list.onSpare) "B+A: EMPTY IT" else "B: TAKE ITS NUMBER", t.dim)
        else if (hasButtons) p.text(0, 19, place.take(22), if (uses > 1 && screen != Page.SONG) t.accent else t.dim)
    }

    /** Whether the row under the cursor has an instrument that this channel can't play. */
    private fun silentHere() = song[S.phrase(phrase, row) + 1].let { it != NONE && !S.plays(ch, song.instrType(it)) }

    private fun drawHelp(p: Pixels, t: Theme) {
        val page = HELP[helpPage]
        p.text(0, 0, page[0], t.accent)
        "${helpPage + 1}/${HELP.size}".let { p.textAt(Pixels.W - it.length * 8 - 2, 0, it, t.dim) }
        for (i in 1 until page.size) {
            val s = page[i]
            // A line that starts with ! is a control; the text under it says what it does.
            if (s.startsWith("!")) p.text(0, i + 1, s.substring(1), t.fg) else p.text(1, i + 1, s, t.dim)
        }
        p.text(0, 19, "TAP: NEXT   B: CLOSE", t.accent)
    }

    private fun valueText(c: Cell): String {
        val v = song[c.addr]
        return when (c.kind) {
            Kind.CHAIN, Kind.PHRASE, Kind.INSTR, Kind.TABLEREF -> if (v == NONE) "--" else Values.number(v)
            Kind.NOTE -> {
                val i = song[c.addr + 1]
                if (v != 0 && i != NONE && song[S.INSTR + i * S.ISIZE] == S.T_KIT) Kit.NAMES[(v - 1) % 16]
                else S.noteName(v)
            }
            Kind.CMD -> GenCmd.LETTERS[v.coerceIn(0, GenCmd.LETTERS.length - 1)].toString()
            Kind.CHOICE -> c.choices!![v.coerceIn(0, c.max)]
            // The tempo is the only setting with a plain number.
            Kind.NUM -> if (c.max > 255) "$v" else if (c.max > 15) Values.number(v) else Values.small(v)
            Kind.VALUE -> if (song[c.addr - 1] == 0) "--" else Values.text(v)
            else -> Values.number(v)
        }
    }

    companion object {
        private val BUTTONS = arrayOf("NEW>", "COPY>", "LIST>")
        private const val ACTIONS = 7 // rows of commands above the list of saved songs
        private const val FM_HELP = 7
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
                "!G GROOVE", "!H HOP TO ROW, OR END", "!K KILL NOTE", "!L SLIDE TO NOTE", "!O OUTPUT LEFT/RIGHT", "!P PITCH BEND",
                "!R RETRIGGER", "!T TEMPO", "!V VIBRATO", "!Z RANDOMIZE"),
            arrayOf("COMMANDS 2",
                "!W FM ALGORITHM 0-7", "OR NOISE 1=METAL", "!I OPERATOR X LEVEL Y", "!Q OPERATOR X MULT Y", "!U TONE, + BRIGHTER,", "- DARKER",
                "!X FEEDBACK 0-7", "!J LFO: X TREMOLO,", "Y VIBRATO", "!N LFO SPEED, ALL FM", "!Y SAMPLE SPEED"),
        )
    }
}
