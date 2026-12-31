package app.chiptune.tracker

import app.chiptune.tracker.Song.Companion.NONE

enum class Btn { UP, DOWN, LEFT, RIGHT, A, B, SELECT, START }

/** Laid out as two rows of five; SELECT with a direction moves around this map. */
enum class Screen(val tab: String) {
    PROJECT("PROJ"), FILES("FILE"), GROOVE("GROV"), SYNTH("SYNT"), WAVE("WAVE"),
    SONG("SONG"), CHAIN("CHAN"), PHRASE("PHRS"), INSTR("INST"), TABLE("TABL"),
    HELP("HELP"), PRESETS(""), LIST("")
}

/** What the tracker needs from the phone. */
interface Host {
    fun listSongs(): List<String>
    fun loadSong(name: String): ByteArray?
    fun saveSong(name: String, data: ByteArray): Boolean
    fun deleteSong(name: String)
    fun askText(title: String, initial: String, max: Int, done: (String) -> Unit)
    fun confirm(message: String, yes: () -> Unit)
    /** The user's presets. [kind] is "instr" or "synth". */
    fun listPresets(kind: String): List<String>
    fun loadPreset(kind: String, name: String): ByteArray?
    fun savePreset(kind: String, name: String, data: ByteArray): Boolean
    fun deletePreset(kind: String, name: String)
    fun exportWav()
    fun exportSong()
    fun importSong()
    fun themeChanged()
    fun showLicenses()
    /** Lets the user change to the tracker of another system. */
    fun pickSystem() {}
    /** Whether both sides are heard as one. This is only for listening, so no song holds it. */
    var mono: Boolean
        get() = false
        set(_) {}
    /** Opens a song that is for another system, changing to its tracker. */
    fun openElsewhere(b: ByteArray) = false
}

/** All behavior and drawing of the Game Boy style tracker, free of Android code. */
class Tracker(val song: Song, private val engine: Engine, private val host: Host) : Deck {
    override val sound: Sound get() = engine
    override val picW get() = Pixels.W
    override val picH get() = Pixels.H
    override val rowHeight get() = Pixels.CH
    override val colors get() = THEMES[theme]
    override val tabs = Screen.entries.take(10).map { it.tab }
    override val tab get() = screen.ordinal
    override fun goToTab(i: Int) = goTo(Screen.entries[i])
    override val songName get() = song.name
    override fun songBytes() = song.toBytes()
    override fun wavMaker(): (java.io.File) -> Unit {
        val copy = Song().also { it.back(song.moment()) }
        return { Wav.write(copy, it) }
    }

    class Theme(val name: String, val bg: Int, val fg: Int, val dim: Int, val stripe: Int, val accent: Int, val body: Int)

    /** HEX is a pair of values with a digit each, and VALUE belongs to the command before it. See [Values]. */
    enum class Kind { CHAIN, PHRASE, NOTE, INSTR, CMD, VALUE, HEX, SIGNED, TABLEREF, NUM, CHOICE, WAVE, ACTION }

    /** One editable spot on a screen, backed by one cell of the song unless it is an action. */
    class Cell(
        val col: Int, val row: Int, val kind: Kind, val addr: Int = -1,
        val label: String = "", val max: Int = 255, val choices: Array<String>? = null,
        val text: String? = null, val w: Int = 2, val help: String = "",
        val onEdit: ((Int) -> Unit)? = null, val action: (() -> Unit)? = null, val min: Int = 0,
        /** Where it starts, and how wide it may be if its letters have to move closer together to fit. */
        val x: Int = col * 8, val room: Int = 0,
    )

    var screen = Screen.SONG; private set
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
    private var synth = 0
    private var frame = 0
    private var fileTop = 0
    private var helpPage = 0
    private val curRow = IntArray(Screen.entries.size)
    private val curCol = IntArray(Screen.entries.size)

    // The values that A puts into an empty spot.
    private var lastChain = 0
    private var lastPhrase = 0
    private var lastNote = 25
    private val lastInstr = intArrayOf(-1, -1, -1, -1) // one for each channel
    private var lastCmd = 1
    private val lastVal = IntArray(32).also { it[Cmd.id('T')] = 120 }
    private var lastTable = 0

    private var insertAddr = -1
    private var insertTime = 0L
    private var swapFrom = -1 // the instrument that a second A replaces, if it was there before the first A
    private var previewing = -1

    private var markRow = -1
    private var markCol = -1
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
                    screen == Screen.LIST -> if (bb) list.jump(dx, dy) else if (!a) list.move(dx, dy)
                    a && bb -> {}
                    a -> edit(dx, dy)
                    bb && markRow < 0 -> browse(dx, dy)
                    else -> move(dx, dy)
                }
            }
            Btn.A -> if (!repeat) when {
                screen == Screen.LIST -> if (bb) clearSpare() else if (!sel) openPart()
                sel && markRow >= 0 -> { endMark(); cloneUnderCursor() }
                sel -> paste()
                bb -> cut()
                else -> { endMark(); activate() }
            }
            Btn.B -> if (!repeat) when {
                screen == Screen.LIST -> if (a) clearSpare()
                sel -> mark()
                a -> cut()
                markRow >= 0 -> { copy(); endMark(); say("COPIED") }
                screen == Screen.HELP -> goTo(Screen.PHRASE)
            }
            Btn.START -> if (!repeat) startStop(sel)
            Btn.SELECT -> {}
        }
    }

    override fun release(b: Btn) {
        held.remove(b)
        if (onlyB && b == Btn.B && screen == Screen.LIST) takeNumber()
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
        if (screen == Screen.LIST) list.open(list.ch)
        say(what)
    }

    override fun say(s: String) { message = s; messageTime = clock() }

    fun markSaved() { dirty = false }

    // ================================ screens ============================================

    private var row: Int
        get() = if (screen == Screen.SONG) songRow else curRow[screen.ordinal]
        set(v) { if (screen == Screen.SONG) songRow = v else curRow[screen.ordinal] = v }
    private var col: Int
        get() = if (screen == Screen.SONG) ch else curCol[screen.ordinal]
        set(v) { if (screen == Screen.SONG) ch = v else curCol[screen.ordinal] = v }

    private val rowCount get() = when (screen) {
        Screen.SONG -> ChainSong.MANY
        Screen.CHAIN, Screen.PHRASE, Screen.TABLE, Screen.GROOVE -> 16
        Screen.HELP, Screen.LIST -> 0
        else -> cells().size
    }

    private fun grid(r: Int, x: Int, room: Int, kind: Kind, addr: Int, help: String = "") = Cell(x / 8, r, kind, addr, help = help, x = x, room = room)

    /** The cells of row [r] on a grid screen. */
    private fun gridRow(r: Int): List<Cell> = when (screen) {
        Screen.SONG -> List(4) { grid(2 + r - songTop, 24 + it * 24, 18, Kind.CHAIN, Song.SONG + r * 4 + it, "CHAIN") }
        Screen.CHAIN -> {
            val a = Song.CHAIN + (chain * 16 + r) * 2
            listOf(grid(2 + r, 24, 18, Kind.PHRASE, a, "PHRASE"), grid(2 + r, 45, 25, Kind.SIGNED, a + 1, "TRANSPOSE SEMITONES"))
        }
        Screen.PHRASE -> {
            val a = Song.PHRASE + (phrase * 16 + r) * 4
            listOf(grid(2 + r, 22, 24, Kind.NOTE, a, "NOTE"), grid(2 + r, 51, 18, Kind.INSTR, a + 1, "INSTRUMENT"),
                grid(2 + r, 75, 8, Kind.CMD, a + 2), grid(2 + r, 85, 26, Kind.VALUE, a + 3))
        }
        Screen.TABLE -> {
            val a = Song.TABLE + (table * 16 + r) * 6
            listOf(grid(2 + r, 20, 18, Kind.HEX, a, "VOLUME / ENVELOPE"), grid(2 + r, 42, 20, Kind.SIGNED, a + 1, "TRANSPOSE SEMITONES"),
                grid(2 + r, 63, 8, Kind.CMD, a + 2), grid(2 + r, 71, 20, Kind.VALUE, a + 3),
                grid(2 + r, 92, 8, Kind.CMD, a + 4), grid(2 + r, 100, 20, Kind.VALUE, a + 5))
        }
        Screen.GROOVE -> listOf(grid(2 + r, 32, 24, Kind.NUM, Song.GROOVE + groove * 16 + r, "TICKS PER ROW, 0=END"))
        else -> emptyList()
    }

    private val isGrid get() = screen == Screen.SONG || screen == Screen.CHAIN || screen == Screen.PHRASE ||
        screen == Screen.TABLE || screen == Screen.GROOVE

    private fun cells(): List<List<Cell>> = when (screen) {
        Screen.INSTR -> instrCells()
        Screen.SYNTH -> synthCells()
        Screen.PROJECT -> projectCells()
        Screen.FILES -> fileCells()
        Screen.WAVE -> waveCells()
        Screen.PRESETS -> presetCells()
        else -> emptyList()
    }

    private fun field(r: Int, label: String, kind: Kind, addr: Int, max: Int = 255, choices: Array<String>? = null,
                      help: String = "", onEdit: ((Int) -> Unit)? = null) =
        Cell(9, r, kind, addr, label, if (choices != null) choices.size - 1 else max, choices, w = 5, help = help, onEdit = onEdit)

    private fun instrCells(): List<List<Cell>> {
        val a = Song.INSTR + instr * 16
        val type = song[a] and 3
        val l = ArrayList<Cell>()
        fun add(label: String, kind: Kind, at: Int, max: Int = 255, choices: Array<String>? = null, help: String = "") {
            l += field(3 + l.size, label, kind, a + at, max, choices, help)
        }
        l += Cell(9, 2, Kind.ACTION, label = "NAME", text = song.instrName(instr).ifEmpty { "-----" }, w = 5,
            help = "A: TYPE A NAME", action = {
                val i = instr
                host.askText("Instrument name", song.instrName(i), 5) { change { song.setInstrName(i, it) } }
            })
        l += Cell(9, 3, Kind.CHOICE, a, "TYPE", 3, TYPES, w = 5, help = "PLAYS ON " + PLAYS_ON[type], onEdit = { song.resetInstr(instr, it) })
        when (type) {
            Song.T_PULSE -> {
                l += field(4, "ENV", Kind.HEX, a + Song.I_ENV, help = "X VOL,1-7 DN,9-F UP")
                l += field(5, "WIDTH", Kind.CHOICE, a + Song.I_SHAPE, choices = DUTIES, help = "PULSE WIDTH")
                l += field(6, "SWEEP", Kind.HEX, a + Song.I_SWEEP, help = "X TIME,1-7 DN 9-F UP")
            }
            Song.T_WAVE -> {
                l += field(4, "VOLUME", Kind.CHOICE, a + Song.I_ENV, choices = VOLS)
                l += field(5, "SYNTH", Kind.NUM, a + Song.I_SHAPE, Song.SYNTHS - 1, help = "ITS SET OF 16 WAVES")
                l += field(6, "PLAY", Kind.CHOICE, a + Song.I_WPLAY, choices = PLAYS, help = PLAY_HELP[song[a + Song.I_WPLAY] and 3])
                l += field(7, "SPEED", Kind.NUM, a + Song.I_WSPD, help = "TICKS ON EACH WAVE")
                l += field(8, "LENGTH", Kind.NUM, a + Song.I_WLEN, 15, help = "LAST WAVE TO PLAY")
            }
            Song.T_KIT -> l += field(4, "VOLUME", Kind.CHOICE, a + Song.I_ENV, choices = VOLS)
            else -> {
                l += field(4, "ENV", Kind.HEX, a + Song.I_ENV, help = "X VOL,1-7 DN,9-F UP")
                l += field(5, "NOISE", Kind.CHOICE, a + Song.I_SHAPE, choices = arrayOf("LONG", "SHORT"), help = "SHORT IS METALLIC")
            }
        }
        val first = 3 + l.size - 1
        val rest = arrayListOf<Cell>()
        rest += field(first, "KILL", Kind.NUM, a + Song.I_LEN, help = "TICKS TO PLAY, 0=ALL")
        rest += field(first + 1, "OUTPUT", Kind.CHOICE, a + Song.I_PAN, choices = PANS)
        rest += field(first + 2, "FINE", Kind.SIGNED, a + Song.I_FINE, help = "FINETUNE")
        rest += field(first + 3, "TRANSP", Kind.CHOICE, a + Song.I_TSP, choices = OFFON, help = "FOLLOW TRANSPOSE")
        if (type != Song.T_KIT) {
            rest += field(first + 4, "VIB", Kind.HEX, a + Song.I_VIB, help = "SPEED X, DEPTH Y")
            rest += field(first + 5, "VIB.TY", Kind.CHOICE, a + Song.I_VIBTYPE, choices = VIBS)
        }
        rest += field(first + rest.size, "TABLE", Kind.TABLEREF, a + Song.I_TABLE, help = "A,A: NEW TABLE")
        rest += field(first + rest.size, "TB.SPD", Kind.NUM, a + Song.I_TBLSPD, help = "TICKS/ROW 0=PER NOTE")
        l += rest
        val rows = l.mapTo(ArrayList()) { listOf(it) }
        if (type == Song.T_WAVE) rows += listOf(
            Cell(1, 17, Kind.ACTION, text = "SYNTH>", w = 6, help = "A: SHAPE THE WAVES", action = { goTo(Screen.SYNTH) }),
            Cell(9, 17, Kind.ACTION, text = "DRAW>", w = 5, help = "A: DRAW THE WAVES", action = { goTo(Screen.WAVE) }))
        for (c in presetButtons("instr")) {
            val at = rows.indexOfFirst { it[0].row == c.row }
            if (at < 0) rows += listOf(c) else rows[at] = rows[at] + c
        }
        return rows
    }

    /** They stand in the free space at the lower right, under the word PRESET. */
    private fun presetButtons(kind: String) = listOf(
        Cell(16, 15, Kind.ACTION, text = "SAVE>", w = 5, help = "A: SAVE AS PRESET", action = { savePreset(kind) }),
        Cell(16, 16, Kind.ACTION, text = "LOAD>", w = 5, help = "A: PICK A PRESET", action = { presetKind = kind; goTo(Screen.PRESETS) }))

    private fun synthPicker(r: Int) = Cell(9, r, Kind.NUM, label = "SYNTH", text = Values.number(synth), w = 5,
        help = "A+LEFT/RIGHT: CHANGE", onEdit = { synth = (synth + it).coerceIn(0, Song.SYNTHS - 1) })

    private fun synthCells(): List<List<Cell>> {
        val a = Song.SYNTH + synth * 16
        val regen: (Int) -> Unit = { Synth.generate(song, synth) }
        fun choice(r: Int, label: String, at: Int, help: String, choices: Array<String>) =
            listOf(field(r, label, Kind.CHOICE, a + at, choices = choices, help = help, onEdit = regen))
        // The settings of the first and the last wave stand side by side.
        fun pair(r: Int, label: String, first: Int, last: Int, help: String) = listOf(
            Cell(8, r, Kind.NUM, a + first, label, help = help, onEdit = regen),
            Cell(12, r, Kind.NUM, a + last, help = help, onEdit = regen))
        return listOf(
            listOf(synthPicker(2)),
            choice(3, "SHAPE", Song.SY_SHAPE, "STARTING SOUND", Synth.SHAPES),
            choice(4, "FILTER", Song.SY_FILTER, FILTER_HELP[song[a + Song.SY_FILTER] and 3], Synth.FILTERS),
            listOf(field(5, "RESO", Kind.NUM, a + Song.SY_RES, 15, help = "MORE = MORE SQUELCHY", onEdit = regen)),
            choice(6, "DIST", Song.SY_DIST, "GRIT, WITH VOLUME>16", Synth.DISTS),
            pair(9, "VOLUME", Song.SY_START_VOL, Song.SY_END_VOL, "16 = NORMAL"),
            pair(10, "CUTOFF", Song.SY_START_CUT, Song.SY_END_CUT, "LOW=DARK HIGH=BRIGHT"),
            pair(11, "WARP", Song.SY_START_WARP, Song.SY_END_WARP, "MORE = HARDER, SHARP"),
            listOf(Cell(1, 13, Kind.ACTION, text = "SEE OR DRAW>", w = 12, help = "A: OPEN THE WAVES", action = { goTo(Screen.WAVE) })),
        ) + presetButtons("synth").map { listOf(it) }
    }

    private fun waveCells(): List<List<Cell>> {
        val a = Song.WAVE + (synth * 16 + frame) * 32
        fun fill(col: Int, name: String, f: (Int) -> Double) = Cell(col, 13, Kind.ACTION, text = name, w = name.length,
            help = "A: FILL WITH $name", action = {
                for (i in 0..31) song[a + i] = Math.round(7.5 + 7.5 * f(i)).toInt().coerceIn(0, 15)
            })
        return listOf(
            List(32) { Cell(0, 0, Kind.WAVE, a + it, max = 15, help = "DRAW WITH A FINGER") },
            listOf(fill(0, "SINE") { Math.sin((it + .5) / 16 * Math.PI) },
                fill(5, "TRI") { if (it < 16) (it + .5) / 8 - 1 else 3 - (it + .5) / 8 },
                fill(9, "SAW") { 1 - (it + .5) / 16 }, fill(13, "SQUARE") { if (it < 16) 1.0 else -1.0 }),
            listOf(Cell(0, 14, Kind.ACTION, text = "COPY TO ALL 16", w = 14, help = "A: ONE STEADY SOUND", action = {
                for (f in 0..15) if (f != frame) song.copy(a, Song.WAVE + (synth * 16 + f) * 32, 32)
                say("ALL 16 ARE THE SAME")
            })),
            listOf(Cell(6, 15, Kind.NUM, label = "WAVE", text = "${Values.small(frame)} OF 0-F", w = 8, help = "A+LEFT/RIGHT: CHANGE",
                onEdit = { frame = (frame + it).mod(16) })),
        )
    }

    private fun projectCells(): List<List<Cell>> = listOf(
        listOf(Cell(9, 2, Kind.NUM, Song.TEMPO, "TEMPO", ChainSong.FASTEST, min = ChainSong.SLOWEST, w = 5, help = "BEATS PER MINUTE")),
        listOf(field(3, "TRANSP", Kind.SIGNED, Song.TRANSPOSE, help = "WHOLE SONG, SEMITONES")),
        listOf(field(4, "VOLUME", Kind.NUM, Song.MASTER, 7)),
        listOf(Cell(9, 6, Kind.CHOICE, label = "COLOR", max = THEMES.size - 1, text = THEMES[theme].name, w = 5,
            onEdit = { theme = (theme + it).mod(THEMES.size); host.themeChanged() })),
        listOf(Cell(1, 8, Kind.ACTION, text = "HELP: CONTROLS", w = 14, help = "A: OPEN", action = { goTo(Screen.HELP) })),
        listOf(Cell(1, 9, Kind.ACTION, text = "HELP: WAVES", w = 14, help = "A: OPEN", action = { goTo(Screen.HELP); helpPage = WAVE_HELP })),
        listOf(Cell(1, 11, Kind.ACTION, text = "LICENSES", w = 14, help = "A: SHOW", action = { host.showLicenses() })),
        listOf(Cell(1, 13, Kind.ACTION, text = "SYSTEM: GB", w = 14, help = "A: CHANGE", action = { host.pickSystem() })),
        listOf(Cell(1, 14, Kind.ACTION, text = if (host.mono) "AUDIO: MONO" else "AUDIO: STEREO", w = 14, help = "A: MONO OR STEREO", action = { host.mono = !host.mono })),
        listOf(Cell(1, 16, Kind.ACTION, text = "PHRASE LIST", w = 14, help = "A: OPEN", action = { goTo(Screen.LIST) })),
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
            act(8, "DEMO SONG", "A: OPEN THE DEMO") { replaceSong { Demo.fill(song) } },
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

    private var presetKind = "instr"
    private var presets: List<String> = emptyList()
    private var mine: List<String> = emptyList()
    private var presetTop = 0
    private var beforeLoad: Cells.Moment? = null
    private var afterLoad: Cells.Moment? = null

    private fun savePreset(kind: String) {
        val b = if (kind == "synth") Preset.ofSynth(song, synth) else Preset.ofInstr(song, instr)
        host.askText("Save preset as", if (kind == "synth") "" else song.instrName(instr), 14) { n ->
            val name = n.trim().uppercase()
            if (name.isNotEmpty()) {
                val go = { say(if (host.savePreset(kind, name, b)) "PRESET SAVED" else "SAVING FAILED") }
                if (name in host.listPresets(kind)) host.confirm("Replace your preset “$name”?", go) else go()
            }
        }
    }

    private fun presetBytes(name: String) = host.loadPreset(presetKind, name) ?: Preset.builtIn(presetKind, name)

    /** The user's presets and then the app's, but for an instrument only those that its channel can play. */
    private fun listPresets() {
        fun fits(n: String): Boolean {
            if (presetKind == "synth") return true
            val type = presetBytes(n)?.let { Preset.typeOf(it) } ?: return n in mine
            return (0..3).any { Song.plays(it, type) && Song.plays(it, song.instrType(instr)) }
        }
        mine = host.listPresets(presetKind)
        presets = (mine + Preset.builtIns(presetKind).filter { it !in mine }).filter { fits(it) }
        presetTop = 0
        curRow[Screen.PRESETS.ordinal] = 0
    }

    /** What the list shows for the instrument on the screen, for tests. */
    internal fun presetsFor(): List<String> { presetKind = "instr"; listPresets(); return presets }

    private fun presetCells(): List<List<Cell>> =
        if (presets.isEmpty()) listOf(listOf(Cell(1, 2, Kind.ACTION, text = "NONE SAVED YET", w = 14, action = {})))
        else presets.mapIndexed { i, n ->
            listOf(Cell(1, 2 + i - presetTop, Kind.ACTION, text = n, w = 14,
                help = if (n in mine) "A: LOAD  B+A: DELETE" else "A: LOAD", action = { loadPreset(n) }))
        }

    /** Fills the synth or instrument that was on the screen. Holding A lets it sound. */
    private fun loadPreset(name: String) {
        val b = presetBytes(name)
        val was = song.moment()
        val ok = try {
            if (presetKind == "synth") b != null && Preset.loadSynth(song, synth, b)
            else {
                // After a preset that was only tried, its synth and tables are free again.
                val back = beforeLoad
                if (back != null && afterLoad?.let { song.same(it) } == true) song.back(back)
                val clean = song.moment()
                (b != null && Preset.loadInstr(song, instr, b)).also { if (it) { beforeLoad = clean; afterLoad = song.moment() } }
            }
        } catch (e: Preset.NoRoom) {
            song.back(was)
            return say(e.message!!)
        }
        if (!ok) { song.back(was); return say("CAN'T READ PRESET") }
        goTo(if (presetKind == "synth") Screen.SYNTH else Screen.INSTR)
        say("LOADED $name")
        if (engine.mode != Engine.Mode.STOP) return
        if (presetKind == "synth") { engine.previewSynth(lastNote, synth); previewing = 2 }
        else {
            val on = (listOf(ch) + (0..3)).first { Song.plays(it, song.instrType(instr)) }
            engine.preview(on, lastNote, instr); previewing = on
        }
    }

    /** The saved song that is open, which SAVE may replace without asking. */
    override var currentFile = ""

    override fun openBytes(b: ByteArray): Boolean {
        val s = Song()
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
        songRow = 0; songTop = 0; ch = 0
        chain = song[Song.SONG].let { if (it == NONE) 0 else it }
        phrase = song[Song.CHAIN + chain * 32].let { if (it == NONE) 0 else it }
        instr = 0; table = 0; synth = 0; frame = 0; groove = 0
        lastChain = chain; lastPhrase = phrase; lastInstr.fill(-1)
        screen = Screen.SONG
        say("UNDO GOES BACK")
    }

    // ================================ organizing phrases ================================

    private val list = PhraseList(ChainPhrases(song, CHANNELS) { p -> engine.mode != Engine.Mode.STOP && engine.voices.any { it.playing && it.phrase == p.number && it.ch == p.ch } })

    /** The buttons at the lower right of SONG, CHAIN and PHRASE. */
    private val hasButtons get() = screen == Screen.SONG || screen == Screen.CHAIN || screen == Screen.PHRASE

    private fun button(i: Int) {
        if (i == 2) return goTo(Screen.LIST)
        engine.previewOff(ch)
        change { if (i == 0) addNew() else copyHere() }
    }

    private fun songAt(r: Int = songRow) = Song.SONG + r * 4 + ch
    private fun chainAt(r: Int) = Song.CHAIN + (chain * 16 + r) * 2

    /** NEW: a chain with a phrase in it on SONG, and a phrase after the one here on CHAIN and PHRASE. */
    private fun addNew() {
        if (screen == Screen.SONG) {
            var r = songRow
            while (r < ChainSong.MANY - 1 && song[songAt(r)] != NONE) r++
            if (song[songAt(r)] != NONE) return say("NO ROOM")
            val c = song.newChain(r, ch); if (c < 0) return say("NONE LEFT")
            songRow = r; scroll(); chain = c; phraseOfChain(0)
            lastChain = chain; lastPhrase = phrase
            return say("CHAIN ${Values.number(c)}, PHRASE ${Values.number(phrase)}")
        }
        val here = curRow[Screen.CHAIN.ordinal]
        if (screen == Screen.PHRASE && song[chainAt(here)] != phrase) {
            val p = song.freePhrase(phrase + 1); if (p < 0) return say("NONE LEFT")
            phrase = p; lastPhrase = p
            return say("${Values.number(p)} IS IN NO CHAIN YET")
        }
        val at = song.newPhrase(chain, if (song[chainAt(here)] == NONE) here else here + 1)
        if (at < 0) return say(if (song.steps(chain).size == 16) "THE CHAIN IS FULL" else "NONE LEFT")
        phraseOfChain(at); lastPhrase = phrase; curRow[Screen.PHRASE.ordinal] = 0
        say("NEW PHRASE ${Values.number(phrase)}")
    }

    /** COPY: what is here becomes one of its own, so that changing it changes nothing else. */
    private fun copyHere() {
        if (screen == Screen.SONG) {
            val c = song[songAt()]; if (c == NONE) return say("NO CHAIN HERE")
            val to = song.copyChain(c); if (to < 0) return say("NONE LEFT")
            song[songAt()] = to; chain = to; lastChain = to
            return say("${Values.number(to)} IS A COPY OF ${Values.number(c)}")
        }
        val a = chainAt(curRow[Screen.CHAIN.ordinal])
        val p = if (screen == Screen.CHAIN) song[a] else phrase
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
        ch = q.ch; phrase = q.number; lastPhrase = phrase
        if (q.row >= 0) { songRow = q.row; chain = q.chain; curRow[Screen.CHAIN.ordinal] = q.step; scrollRows() }
        curRow[Screen.PHRASE.ordinal] = 0
        goTo(Screen.PHRASE)
    }

    private fun takeNumber() {
        val q = list.here ?: return
        clip = listOf(listOf(Kind.PHRASE to q.number)); lastPhrase = q.number
        say("${Values.number(q.number)}: PASTE IN CHAIN")
    }

    private fun clearSpare() {
        val q = list.here ?: return
        if (!list.onSpare) return say("IN USE, IT STAYS")
        for (i in 0 until 64) song[Song.PHRASE + q.number * 64 + i] = if (i % 4 == 1) NONE else 0
        song.setPhraseName(q.number, "")
        list.open(list.ch); say("${Values.number(q.number)} IS EMPTY NOW")
    }

    private fun sortNumbers() {
        engine.stop()
        song.sortNumbers()
        chain = song[songAt()].let { if (it == NONE) 0 else it }
        phrase = song[Song.CHAIN + chain * 32].let { if (it == NONE) 0 else it }
        curRow[Screen.CHAIN.ordinal] = 0; lastChain = chain; lastPhrase = phrase
        say("NUMBERS ARE IN ORDER")
    }

    private fun nameIt() {
        if (screen == Screen.PHRASE) phrase.let { p -> host.askText("Name of phrase ${Values.number(p)}", song.phraseName(p), 8) { n -> change { song.setPhraseName(p, n.trim()) } } }
        else songRow.let { r -> host.askText("Name of the part from row ${Values.number(r)}", song.rowName(r), 8) { n -> change { song.setRowName(r, n.trim()) } } }
    }

    // Where the open chain or phrase stands in the song, looked up a few times a second.
    private var placeOf = -1; private var placeTime = 0L; private var place = ""; private var uses = 0

    private fun look() {
        val key = chain * 100000 + phrase * 8 + songRow * 3 + ch + screen.ordinal * 7
        if (key == placeOf && clock() - placeTime in 0..400) return
        placeOf = key; placeTime = clock()
        if (screen == Screen.SONG) {
            uses = song[songAt()].let { if (it == NONE) 0 else song.chainUses(it) }
            place = song.partName(songRow).let { if (it.isEmpty()) "TAP A ROW NO. TO NAME" else "PART: $it" } + if (uses > 1) "  ${uses}X" else ""
            return
        }
        uses = if (screen == Screen.CHAIN) song.chainUses(chain) else song.uses(phrase)
        val at = if (screen == Screen.PHRASE && phrase !in song.steps(chain)) null else song.rowOf(chain, ch, songRow)
        place = if (uses == 0) "NOT IN THE SONG" else if (at == null) "PLAYED ${uses}X"
            else "${CHANNELS[at.second]} ROW ${Values.number(at.first)} ${song.partName(at.first)}".trim() + if (uses > 1) " ${uses}X" else ""
    }

    // Said once each time one is opened, as a change to something that plays in many places is easily made by mistake.
    private var warned = false
    private fun warn() {
        if (warned || screen != Screen.PHRASE && screen != Screen.CHAIN || message.isNotEmpty() && clock() - messageTime in 0..1500) return
        placeOf = -1; look()
        if (uses > 1) say("CHANGED IN $uses PLACES")
        warned = true
    }

    private val visited = ArrayList<Screen>()

    /** Returns to the screen before this one, or says false when there is none. */
    override fun back(): Boolean {
        val s = visited.removeLastOrNull() ?: return false
        goTo(s)
        visited.removeLastOrNull() // the screen just left
        return true
    }

    fun goTo(s: Screen) {
        endMark()
        if (s == screen) return
        visited += screen
        if (visited.size > 20) visited.removeAt(0)
        val c = cursorCell()
        val v = if (c != null && c.addr >= 0) song[c.addr] else NONE
        // Moving to the right follows whatever is under the cursor.
        when {
            screen == Screen.SONG && (s == Screen.CHAIN || s == Screen.PHRASE) && v != NONE -> {
                chain = v
                if (s == Screen.PHRASE) phraseOfChain(0)
            }
            screen == Screen.CHAIN && s == Screen.PHRASE -> phraseOfChain(row)
            screen == Screen.PHRASE && s == Screen.INSTR -> {
                // A channel that has no instrument yet gets its first one here.
                if ((0 until ChainSong.INSTRS).none { Song.plays(ch, song.instrType(it)) }) { if (before != null) fittingInstr() else change { fittingInstr() } }
                instr = instrAtCursor()
            }
            screen == Screen.PHRASE && s == Screen.TABLE -> {
                val a = Song.PHRASE + (phrase * 16 + row) * 4
                val t = song[Song.INSTR + instrAtCursor() * 16 + Song.I_TABLE]
                if (song[a + 2] == Cmd.id('A') && song[a + 3] != NONE) table = song[a + 3]
                else if (t != NONE) table = t
            }
            screen == Screen.PHRASE && s == Screen.GROOVE -> {
                val a = Song.PHRASE + (phrase * 16 + row) * 4
                if (song[a + 2] == Cmd.id('G')) groove = song[a + 3]
            }
            screen == Screen.INSTR && s == Screen.TABLE ->
                song[Song.INSTR + instr * 16 + Song.I_TABLE].let { if (it != NONE) table = it }
            screen == Screen.PHRASE && (s == Screen.SYNTH || s == Screen.WAVE) ->
                instrAtCursor().let { if (song.instrType(it) == Song.T_WAVE) synth = song[Song.INSTR + it * 16 + Song.I_SHAPE] }
            screen == Screen.INSTR && (s == Screen.SYNTH || s == Screen.WAVE) ->
                if (song[Song.INSTR + instr * 16] == Song.T_WAVE) synth = song[Song.INSTR + instr * 16 + Song.I_SHAPE]
        }
        if (s == Screen.FILES) files = host.listSongs()
        if (s == Screen.LIST) list.open(ch, if (screen == Screen.SONG) song[songAt()].let { if (it == NONE) -1 else song[Song.CHAIN + it * 32] } else phrase, songRow)
        if (s == Screen.PRESETS) listPresets()
        screen = s
        warned = false
        if (s == Screen.HELP || s == Screen.LIST) return
        row = row.coerceIn(0, rowCount - 1)
        col = col.coerceIn(0, rowCells(row).size - 1)
    }

    private fun phraseOfChain(r: Int) {
        val p = song[Song.CHAIN + (chain * 16 + r) * 2]
        if (p != NONE) { if (p != phrase) warned = false; phrase = p; curRow[Screen.CHAIN.ordinal] = r }
    }

    private fun instrAtCursor(): Int {
        for (r in curRow[Screen.PHRASE.ordinal] downTo 0)
            song[Song.PHRASE + (phrase * 16 + r) * 4 + 1].let { if (it != NONE) return it }
        val fitting = (listOf(lastInstr[ch]) + (0 until ChainSong.INSTRS)).firstOrNull { it >= 0 && Song.plays(ch, song.instrType(it)) }
        return fitting ?: 0
    }

    private fun navigate(dx: Int, dy: Int) {
        if (screen == Screen.HELP) return goTo(Screen.PROJECT)
        if (screen == Screen.LIST) { back(); return }
        if (screen == Screen.PRESETS) return goTo(if (presetKind == "synth") Screen.SYNTH else Screen.INSTR)
        val x = screen.ordinal % 5 + dx; val y = screen.ordinal / 5 + dy
        if (x in 0..4 && y in 0..1) goTo(Screen.entries[y * 5 + x])
    }

    // ================================ cursor =============================================

    private fun rowCells(r: Int) = if (isGrid) gridRow(r) else cells().getOrElse(r) { emptyList() }
    private fun cursorCell(): Cell? = if (screen == Screen.HELP || screen == Screen.LIST) null else rowCells(row).getOrNull(col)

    private fun move(dx: Int, dy: Int) {
        if (screen == Screen.HELP) { helpPage = (helpPage + dx + dy).mod(HELP.size); return }
        if (screen == Screen.PHRASE && markRow < 0 && row + dy !in 0..15) {
            // The phrases of a chain follow each other without a seam. At its ends the cursor stays where it is.
            val r = song.stepBeside(chain, curRow[Screen.CHAIN.ordinal], phrase, dy)
            if (r >= 0) { phraseOfChain(r); row = if (dy > 0) 0 else 15 }
            return
        }
        val n = rowCount
        row = if (screen == Screen.SONG) (row + dy).coerceIn(0, ChainSong.MANY - 1) else (row + dy).mod(n)
        val w = rowCells(row).size
        col = if (screen == Screen.WAVE && row == 0) (col + dx).mod(w) else (col + dx).coerceIn(0, w - 1)
        scroll()
    }

    private fun scroll() {
        if (screen == Screen.SONG) songTop = songTop.coerceIn((songRow - 15).coerceAtLeast(0), songRow)
        if (screen == Screen.PRESETS) presetTop = presetTop.coerceIn((row - 15).coerceAtLeast(0), row)
        if (screen == Screen.FILES) fileTop = if (row < ACTIONS) 0 else fileTop.coerceIn((row - ACTIONS - 7).coerceAtLeast(0), row - ACTIONS)
    }

    /** B with a direction: jump to neighboring chains, phrases, channels or numbers. */
    private fun browse(dx: Int, dy: Int) {
        when (screen) {
            Screen.SONG -> { songRow = (songRow + dy * 16).coerceIn(0, ChainSong.MANY - 1); ch = (ch + dx).coerceIn(0, 3); scroll() }
            Screen.CHAIN -> {
                val r = songRow + dy; val c = ch + dx
                if (r in 0 until ChainSong.MANY && c in 0..3) {
                    val v = song[Song.SONG + r * 4 + c]
                    if (v != NONE) { songRow = r; ch = c; chain = v; warned = false; scrollRows() }
                }
            }
            Screen.PHRASE -> if (dx != 0) {
                val c = ch + dx
                if (c in 0..3) {
                    val v = song[Song.SONG + songRow * 4 + c]
                    if (v != NONE) { ch = c; chain = v; phraseOfChain(0) }
                }
            } else {
                val r = curRow[Screen.CHAIN.ordinal] + dy
                if (r in 0..15) phraseOfChain(r)
            }
            Screen.INSTR -> instr = (instr + dx - dy * 16).coerceIn(0, ChainSong.INSTRS - 1)
            Screen.TABLE -> table = (table + dx - dy * 16).coerceIn(0, ChainSong.TABLES - 1)
            Screen.GROOVE -> groove = (groove + dx - dy * 16).coerceIn(0, ChainSong.GROOVES - 1)
            Screen.SYNTH -> synth = (synth + dx - dy * 16).coerceIn(0, Song.SYNTHS - 1)
            Screen.WAVE -> { frame = (frame + dx).mod(16); synth = (synth - dy).coerceIn(0, Song.SYNTHS - 1) }
            else -> move(dx, dy)
        }
        if (screen == Screen.INSTR) { row = row.coerceAtMost(rowCount - 1); col = 0 }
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
            if (screen == Screen.HELP) helpPage = (helpPage + 1) % HELP.size
            return
        }
        if (c.action != null) { c.action.invoke(); if (screen == Screen.WAVE) hear(c); return }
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
        fun fits(i: Int) = Song.plays(ch, song.instrType(i))
        lastInstr[ch].let { if (it >= 0 && fits(it)) return it }
        val i = (0 until ChainSong.INSTRS).firstOrNull { fits(it) } ?: song.freeInstr().also {
            if (it < 0) { say("NO INSTRUMENT LEFT"); return 0 }
            song.resetInstr(it, Song.CHANNEL_TYPE[ch])
            say("NEW ${TYPES[Song.CHANNEL_TYPE[ch]]} INSTR ${Values.number(it)}")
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
        while (i in 0 until ChainSong.INSTRS) { if (Song.plays(ch, song.instrType(i))) return i; i += dir }
        if (step < 0 || song.instrUntouched(from)) return from
        val free = song.freeInstr()
        if (free < 0) { say("NONE LEFT"); return from }
        song.resetInstr(free, Song.CHANNEL_TYPE[ch])
        say("NEW ${TYPES[Song.CHANNEL_TYPE[ch]]} INSTR ${Values.number(free)}")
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
        if (c.kind == Kind.INSTR) song.resetInstr(free, Song.CHANNEL_TYPE[ch])
        song[c.addr] = free
        remember(c)
        say(if (c.kind == Kind.INSTR) "NEW ${TYPES[Song.CHANNEL_TYPE[ch]]} INSTR ${Values.number(free)}" else "NEW " + Values.number(free))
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
        val drawn = screen == Screen.SYNTH && Synth.drawnOn(song, synth)
        if (isEmpty(c)) insert(c)
        else {
            val v = song[c.addr]
            val big = when (c.kind) { Kind.NOTE -> 12; Kind.CHOICE, Kind.WAVE, Kind.CMD -> 1; Kind.NUM -> if (c.max > 255) 10 else if (c.max > 15) 16 else 1; else -> 16 }
            val step = dx - dy * big
            song[c.addr] = when (c.kind) {
                Kind.NOTE -> (v + step).let { if (it in 1..Song.NOTE_MAX) it else v }
                Kind.CHAIN, Kind.PHRASE -> (v + step).coerceIn(0, ChainSong.MANY - 1)
                Kind.INSTR -> stepInstr(v, step)
                Kind.TABLEREF -> (v + step).let { if (it < 0) NONE else it.coerceAtMost(ChainSong.TABLES - 1) }
                Kind.CMD -> (v + step).mod(Cmd.LETTERS.length)
                Kind.CHOICE -> (v + step).mod(c.max + 1)
                Kind.NUM, Kind.WAVE -> (v + step).coerceIn(c.min, c.max)
                Kind.VALUE -> Values.step(letter(c.addr - 1), v, dx, -dy)
                else -> (v + step) and 255
            }
            if (c.kind == Kind.CMD) song[c.addr + 1] = lastVal[song[c.addr]]
        }
        c.onEdit?.invoke(song[c.addr])
        if (drawn) say("REPLACED DRAWN WAVES")
        remember(c)
        hear(c)
    }

    /** The letter of the command at an address. */
    private fun letter(a: Int) = Cmd.LETTERS[song[a].coerceIn(0, Cmd.LETTERS.length - 1)]

    private fun hear(c: Cell) {
        if (engine.mode != Engine.Mode.STOP) return
        val a = Song.PHRASE + (phrase * 16 + row) * 4
        when {
            screen == Screen.PHRASE && (c.kind == Kind.NOTE || c.kind == Kind.INSTR) && song[a] != 0 -> {
                engine.preview(ch, song[a], instrAtCursor()); previewing = ch
            }
            screen == Screen.INSTR && c.addr >= 0 -> {
                val type = song.instrType(instr)
                val on = if (Song.plays(ch, type)) ch else Song.CHANNEL_TYPE.indexOf(if (type == Song.T_KIT) Song.T_WAVE else type)
                engine.preview(on, lastNote, instr); previewing = on
            }
            screen == Screen.SYNTH && c.addr >= 0 -> { engine.previewSynth(lastNote, synth); previewing = 2 }
            screen == Screen.WAVE -> { engine.previewSynth(lastNote, synth, frame); previewing = 2 }
        }
    }

    // ================================ mark, copy, paste ==================================

    private fun mark() {
        if (!isGrid) return
        if (markRow < 0) { markRow = row; markCol = col; markStage = 0; return say("MARK: B COPY") }
        // Pressing B again while SELECT is held marks the column, then the whole screen.
        if (screen == Screen.SONG) return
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
        if (screen == Screen.FILES && row >= ACTIONS) {
            val n = files.getOrNull(row - ACTIONS) ?: return
            return host.confirm("Delete the saved song “$n”?") {
                host.deleteSong(n); files = host.listSongs(); row = row.coerceAtMost(rowCount - 1); scroll()
            }
        }
        if (screen == Screen.PRESETS) {
            val n = presets.getOrNull(row) ?: return
            if (n !in mine) return say("BUILT IN, IT STAYS")
            return host.confirm("Delete your preset “$n”?") {
                val r = row; host.deletePreset(presetKind, n); listPresets(); row = r.coerceIn(0, rowCount - 1); scroll()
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
            c.onEdit?.takeIf { screen == Screen.SYNTH }?.invoke(song[c.addr])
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
                    c.onEdit?.takeIf { screen == Screen.SYNTH }?.invoke(v)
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
            Kind.CHAIN -> Triple(song.freeChain(), Song.CHAIN, 32)
            Kind.PHRASE -> Triple(song.freePhrase(), Song.PHRASE, 64)
            Kind.INSTR -> Triple(song.freeInstr(), Song.INSTR, 16)
            Kind.TABLEREF -> Triple(song.freeTable(), Song.TABLE, 96)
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
            wholeSong || screen == Screen.SONG || screen == Screen.PROJECT || screen == Screen.FILES -> {
                if ((0..3).all { song[Song.SONG + songRow * 4 + it] == NONE }) say("NOTHING ON THIS ROW")
                engine.playSong(songRow)
            }
            screen == Screen.CHAIN -> {
                if (song[Song.CHAIN + chain * 32] == NONE) say("EMPTY CHAIN")
                engine.playChain(ch, chain)
            }
            screen == Screen.LIST -> list.here?.let { engine.playPhrase(it.ch, it.number, 0) }
            else -> engine.playPhrase(ch, phrase, 0)
        }
    }

    fun toggleMute(c: Int) { engine.mute[c] = !engine.mute[c] }

    override fun solo(c: Int) {
        val already = (0..3).all { engine.mute[it] == (it != c) }
        for (i in 0..3) engine.mute[i] = !already && i != c
    }

    // ================================ touch on the picture ===============================

    /** The channel whose name is at this spot, or -1. */
    override fun channelAt(x: Int, y: Int) =
        if (screen != Screen.HELP && screen != Screen.LIST && x >= 15 * 8 && y in 30 until 110) (y - 30) / 20 else -1

    val drawsWave get() = screen == Screen.WAVE
    override val canScroll get() = screen == Screen.SONG || screen == Screen.LIST

    override fun tap(x: Int, y: Int) {
        if (screen == Screen.HELP) { helpPage = (helpPage + 1) % HELP.size; return }
        if (screen == Screen.LIST) { if (list.tap(x, y)) { press(Btn.A); release(Btn.A) }; return }
        channelAt(x, y).let { if (it >= 0) return toggleMute(it) }
        if (hasButtons && x >= 126 && y in 150 until 180) return button((y - 150) / 10)
        if (y < 10 && x < 140 && (screen == Screen.PHRASE || screen == Screen.SONG)) return nameIt()
        if (screen == Screen.WAVE && y in 160 until 178) { frame = (x / 10).coerceIn(0, 15); return }
        val r = y / Pixels.CH
        val target = if (isGrid) (r - 2 + if (screen == Screen.SONG) songTop else 0).takeIf { r in 2..17 }
            else cells().indexOfFirst { it.first().row == r }.takeIf { it >= 0 && r < 18 }
        if (target == null || target >= rowCount) return
        if (screen == Screen.SONG && x < 18) { songRow = target; return nameIt() }
        val cs = rowCells(target)
        val c = cs.indices.minByOrNull { Math.abs(cs[it].x + (if (cs[it].room > 0) cs[it].room / 2 else cs[it].w * 4) - x) } ?: return
        if (target == row && c == col && markRow < 0) { press(Btn.A); release(Btn.A) }
        else { row = target; col = c; insertAddr = -1 }
    }

    override fun scrollBy(rows: Int) {
        if (screen == Screen.LIST) return list.scroll(rows)
        if (screen != Screen.SONG) return
        songTop = (songTop + rows).coerceIn(0, (song.length() + 16).coerceIn(songTop.coerceAtLeast(240), ChainSong.MANY - 16))
        songRow = songRow.coerceIn(songTop, songTop + 15)
    }

    private var drawX = -1; private var drawV = 0

    override fun drawWave(x: Int, y: Int, start: Boolean) {
        if (start) { before = song.moment(); drawX = -1 }
        val i = ((x - WX) / 4).coerceIn(0, 31)
        val v = (15 - (y - WY) / 6).coerceIn(0, 15)
        val from = if (drawX < 0) i else drawX
        val a = Song.WAVE + (synth * 16 + frame) * 32
        val n = Math.abs(i - from)
        for (k in 0..n) {
            val p = from + (if (i > from) k else -k)
            song[a + p] = if (n == 0) v else Math.round(drawV + (v - drawV) * k / n.toFloat())
        }
        drawX = i; drawV = v; row = 0; col = i
        if (start && engine.mode == Engine.Mode.STOP) { engine.previewSynth(lastNote, synth, frame); previewing = 2 }
    }

    override fun endWave() {
        if (previewing >= 0) { engine.previewOff(previewing); previewing = -1 }
        commit()
    }

    override fun inWave(x: Int, y: Int) = screen == Screen.WAVE && x < WX + 134 && y in WY - 8..WY + 100

    // ================================ drawing ============================================

    override fun draw(p: Pixels) {
        val t = THEMES[theme]
        p.rect(0, 0, Pixels.W, Pixels.H, t.bg)
        if (screen == Screen.HELP) return drawHelp(p, t)
        if (screen == Screen.LIST) { list.draw(p, t); return drawStatus(p, t) }
        val title = when (screen) {
            Screen.SONG -> "SONG"
            Screen.CHAIN -> "CHAIN ${Values.number(chain)}"
            Screen.PHRASE -> "PHRASE ${Values.number(phrase)}"
            Screen.INSTR -> "INSTR ${Values.number(instr)}"
            Screen.TABLE -> "TABLE ${Values.number(table)}"
            Screen.GROOVE -> "GROOVE ${Values.number(groove)}"
            Screen.SYNTH -> "SYNTH ${synth}"
            Screen.WAVE -> "SYNTH ${Values.number(synth)} WAVE ${Values.small(frame)}"
            Screen.PROJECT -> "PROJECT"
            Screen.PRESETS -> "PRESETS"
            else -> "FILES"
        }
        p.text(0, 0, title, t.accent)
        val header = when (screen) {
            Screen.SONG -> song.name.take(14)
            Screen.CHAIN -> "   PH TSP NAME"
            Screen.PHRASE -> ""
            Screen.TABLE -> ""
            Screen.GROOVE -> "    TICKS"
            Screen.PRESETS -> if (presetKind == "synth") "FOR SYNTH ${synth}" else "FOR INSTR ${Values.number(instr)}"
            Screen.INSTR -> "ON " + PLAYS_ON[song.instrType(instr)]
            else -> ""
        }
        p.text(0, 1, header, t.dim)

        if (screen == Screen.PHRASE) for ((x, w) in listOf(22 to "NOTE", 51 to "IN", 75 to "CMD")) p.textAt(x, 10, w, t.dim, 6)
        if (screen == Screen.TABLE) for ((x, w) in listOf(20 to "VL", 42 to "TSP", 63 to "CMD", 92 to "CMD")) p.textAt(x, 10, w, t.dim, 6)
        if (screen == Screen.PHRASE) song.phraseName(phrase).let { p.textAt(title.length * 8 + 6, 0, it.ifEmpty { "+NAME" }, if (it.isEmpty()) t.dim else t.fg, 7) }
        if (hasButtons) {
            look()
            p.text(16, 14, if (screen == Screen.SONG) "CHAIN" else "PHRASE".take(6), t.dim)
            BUTTONS.forEachIndexed { i, b -> p.text(16, 15 + i, b, t.fg) }
        }

        when {
            isGrid -> drawGrid(p, t)
            screen == Screen.WAVE -> drawWaveEditor(p, t)
            else -> {
                if (screen == Screen.SYNTH) {
                    p.text(7, 8, "1ST", t.dim); p.text(11, 8, "16TH", t.dim)
                    listOf(0, 5, 10, 15).forEachIndexed { i, f -> miniWave(p, t, 2 + i * 30, 143, f) }
                    val users = (0 until ChainSong.INSTRS).filter { song.instrType(it) == Song.T_WAVE && song[Song.INSTR + it * 16 + Song.I_SHAPE] == synth }
                    p.text(0, 17, if (Synth.drawnOn(song, synth)) "HAS DRAWN WAVES" else if (users.isEmpty()) "NOT USED YET"
                        else "INSTR " + users.take(4).joinToString(" ") { Values.number(it) }, t.dim)
                }
                if (screen == Screen.SYNTH || screen == Screen.INSTR) p.text(16, 14, "PRESET", t.dim)
                if (screen == Screen.FILES) {
                    p.text(0, 9, if (files.isEmpty()) "NO SAVED SONGS" else "SAVED SONGS", t.dim)
                }
                cells().forEachIndexed { r, cs ->
                    if (screen == Screen.FILES && r >= ACTIONS && cs[0].row !in 10..17) return@forEachIndexed
                    if (screen == Screen.PRESETS && cs[0].row !in 2..17) return@forEachIndexed
                    p.text(1, cs[0].row, cs[0].label, t.fg)
                    cs.forEachIndexed { i, c -> drawField(p, t, c, r == row && i == col) }
                }
            }
        }
        drawSidebar(p, t)
        drawStatus(p, t)
    }

    private fun drawField(p: Pixels, t: Theme, c: Cell, on: Boolean) {
        val s = (c.text ?: valueText(c)).take(14)
        val step = if (c.room == 0) Pixels.CW else Values.spread(s, c.room)
        if (on) p.rect(c.x - 1, c.row * 10, s.length * step + 1, 10, t.accent)
        p.textAt(c.x, c.row * 10, s, if (on) t.bg else t.fg, step)
    }

    private fun drawGrid(p: Pixels, t: Theme) {
        for (i in 0..15) {
            val r = i + if (screen == Screen.SONG) songTop else 0
            val y = i + 2
            if (r % 4 == 0) p.rect(0, y * 10, 118, 10, t.stripe)
            (if (screen == Screen.SONG) Values.number(r) else Values.small(r)).let { p.textAt(0, y * 10, it, if (screen == Screen.SONG && song.rowName(r).isNotEmpty()) t.accent else t.dim, maxOf(5, Values.spread(it, 18))) }
            val marked = markRow >= 0 && r in minOf(markRow, row)..maxOf(markRow, row)
            gridRow(r).forEachIndexed { cI, c ->
                val inMark = marked && cI in minOf(markCol, col)..maxOf(markCol, col)
                val cursor = r == row && cI == col
                val s = valueText(c)
                val step = maxOf(5, Values.spread(s, c.room))
                if (cursor || inMark) p.rect(c.x - 1, y * 10, maxOf(s.length, 1) * step + 1, 10, if (cursor) t.accent else t.fg)
                p.textAt(c.x, y * 10, s, if (cursor || inMark) t.bg else if (isEmpty(c) || c.kind == Kind.VALUE && song[c.addr - 1] == 0 || (c.kind == Kind.HEX || c.kind == Kind.SIGNED || c.kind == Kind.NUM) && song[c.addr] == 0) t.dim else t.fg, step)
            }
            if (screen == Screen.CHAIN) song[chainAt(r)].let { if (it != NONE) p.textAt(72, y * 10, song.phraseName(it), t.dim, 6) }
            if (engine.mode != Engine.Mode.STOP) for (v in engine.voices) if (v.playing) {
                val here = when (screen) {
                    Screen.SONG -> engine.mode == Engine.Mode.SONG && v.songRow == r
                    Screen.CHAIN -> engine.mode != Engine.Mode.PHRASE && v.chain == chain && v.chainRow == r
                    Screen.PHRASE -> v.phrase == phrase && v.phraseRow == r
                    else -> false
                }
                if (here) arrow(p, if (screen == Screen.SONG) 18 + v.ch * 24 else 17, y * 10 + 1, t.accent)
            }
        }
    }

    private fun arrow(p: Pixels, x: Int, y: Int, c: Int) { for (i in 0..3) p.rect(x + i, y + i, 1, 7 - i * 2, c) }

    private fun miniWave(p: Pixels, t: Theme, x: Int, y: Int, f: Int) {
        p.rect(x, y, 28, 24, t.stripe)
        for (i in 0 until 28) {
            val v = song[Song.WAVE + (synth * 16 + f) * 32 + i * 32 / 28]
            p.rect(x + i, y + 22 - v * 22 / 15, 1, 2, t.fg)
        }
    }

    private fun drawWaveEditor(p: Pixels, t: Theme) {
        p.rect(WX, WY, 128, 96, t.stripe)
        p.rect(WX, WY + 48, 128, 1, t.dim)
        for (i in 0..31) {
            val v = song[Song.WAVE + (synth * 16 + frame) * 32 + i]
            val cur = row == 0 && i == col
            if (cur) p.rect(WX + i * 4, WY, 4, 96, t.dim)
            p.rect(WX + i * 4, WY + (15 - v) * 6, 4, 6, if (cur) t.accent else t.fg)
        }
        waveCells().forEachIndexed { r, cs ->
            if (r > 0) { p.text(0, cs[0].row, cs[0].label, t.fg); cs.forEachIndexed { i, c -> drawField(p, t, c, r == row && i == col) } }
        }
        // All 16 waves in small, with the open one lit. Tapping one opens it.
        for (f in 0..15) {
            p.rect(f * 10, 162, 9, 14, if (f == frame) t.accent else t.stripe)
            for (i in 0..7) p.rect(f * 10 + i, 174 - song[Song.WAVE + (synth * 16 + f) * 32 + i * 4] * 11 / 15, 1, 1, if (f == frame) t.bg else t.fg)
        }
    }

    private fun drawSidebar(p: Pixels, t: Theme) {
        p.textAt(SIDE_X, 0, "T${song.bpm}", t.dim)
        if (screen == Screen.WAVE) return
        for (c in 0..3) {
            val v = engine.voices[c]
            val y = 3 + c * 2
            val color = if (engine.mute[c]) t.dim else if (c == ch) t.accent else t.fg
            p.textAt(NOTE_X, y * Pixels.CH, v.soundingNote(), t.accent)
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
        p.textAt(SIDE_X, 12 * Pixels.CH, playing, if (engine.mode == Engine.Mode.STOP) t.dim else t.accent)
    }

    private fun drawStatus(p: Pixels, t: Theme) {
        val c = cursorCell()
        val help = when {
            screen == Screen.LIST -> "A:OPEN START:HEAR IT"
            c == null -> ""
            isGrid && (c.kind == Kind.CMD || c.kind == Kind.VALUE) -> {
                val cmd = song[if (c.kind == Kind.CMD) c.addr else c.addr - 1]
                if (cmd == 0) "COMMAND" else Values.help(letter(if (c.kind == Kind.CMD) c.addr else c.addr - 1), song[if (c.kind == Kind.CMD) c.addr + 1 else c.addr], Cmd.HELP[cmd])
            }
            screen == Screen.PHRASE && c.kind == Kind.INSTR && song[c.addr] != NONE ->
                TYPES[song[Song.INSTR + song[c.addr] * 16] and 3] + " " + song.instrName(song[c.addr])
            else -> c.help
        }
        p.text(0, 18, help.take(20), t.dim)
        if (message.isNotEmpty() && clock() - messageTime < 1800) p.text(0, 19, message.take(20), t.accent)
        else if (screen == Screen.PHRASE && silentHere()) p.text(0, 19, "SILENT ON ${CHANNELS[ch]}: " + TYPES[song.instrType(instrAtCursor())], t.accent)
        else if (markRow >= 0) p.text(0, 19, "B COPY   B+A CUT", t.accent)
        else if (screen == Screen.LIST) p.text(0, 19, if (list.onSpare) "B+A: EMPTY IT" else "B: TAKE ITS NUMBER", t.dim)
        else if (hasButtons) p.text(0, 19, place.take(22), if (uses > 1 && screen != Screen.SONG) t.accent else t.dim)
    }

    /** Whether the row under the cursor has an instrument that this channel can't play. */
    private fun silentHere() = song[Song.PHRASE + (phrase * 16 + row) * 4 + 1].let { it != NONE && !Song.plays(ch, song.instrType(it)) }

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
                if (v != 0 && i != NONE && song[Song.INSTR + i * 16] == Song.T_KIT) Kit.NAMES[(v - 1) % 16]
                else Song.noteName(v)
            }
            Kind.CMD -> Cmd.LETTERS[v.coerceIn(0, Cmd.LETTERS.length - 1)].toString()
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
        private const val WAVE_HELP = 7
        private const val WX = 2
        private const val SIDE_X = 146 // pixel where the channel names and meters start
        private const val NOTE_X = 120 // pixel where the sounding notes start
        private const val WY = 24

        val CHANNELS = arrayOf("PU1", "PU2", "WAV", "NOI")
        private val TYPES = arrayOf("PULSE", "WAVE", "KIT", "NOISE")
        private val PLAYS_ON = arrayOf("PU1, PU2", "WAV", "WAV", "NOI")
        private val PLAY_HELP = arrayOf("ALL 16, STAY ON LAST", "ALL 16, AGAIN, AGAIN", "FORWARD, THEN BACK", "ONLY THE FIRST WAVE")
        private val FILTER_HELP = arrayOf("CUTS THE BRIGHT PART", "CUTS THE LOW PART", "KEEPS THE MIDDLE", "CUTS NOTHING")
        private val DUTIES = arrayOf("12.5%", "25%", "50%", "75%")
        private val VOLS = arrayOf("0", "1", "2", "3")
        private val PLAYS = arrayOf("ONCE", "LOOP", "PING", "HOLD")
        private val PANS = arrayOf("NONE", "LEFT", "RIGHT", "BOTH")
        private val OFFON = arrayOf("OFF", "ON")
        private val VIBS = arrayOf("TRI", "SAW", "SQUAR")

        private fun rgb(v: Int) = v or (0xFF shl 24)
        val THEMES = arrayOf(
            Theme("DMG", rgb(0x0F1A10), rgb(0xC4DE8C), rgb(0x5E7F52), rgb(0x1B2B1B), rgb(0xF2FFB0), rgb(0x272B29)),
            Theme("PAPER", rgb(0xE8EBD8), rgb(0x23302B), rgb(0x8B9A85), rgb(0xD6DCC2), rgb(0xB3261E), rgb(0xBDBFB4)),
            Theme("NIGHT", rgb(0x0B1020), rgb(0xD5DCF5), rgb(0x5B668F), rgb(0x161D36), rgb(0xFFB84D), rgb(0x1C2238)),
            Theme("BERRY", rgb(0x1D0F1E), rgb(0xF5D9E8), rgb(0x86597B), rgb(0x2D1A2F), rgb(0x67E8C3), rgb(0x3A2140)),
        )

        internal val HELP = arrayOf(
            arrayOf("BASICS",
                "!D-PAD OR TAP", "MOVE THE CURSOR", "!A", "PUT IN LAST VALUE", "!A, A (EMPTY SPOT)", "USE A NEW NUMBER",
                "!HOLD A + D-PAD", "CHANGE THE VALUE", "!HOLD B + A", "DELETE", "!START", "PLAY / STOP",
                "!SELECT + START", "PLAY WHOLE SONG"),
            arrayOf("MOVING AROUND",
                "!TABS", "OPEN A SCREEN", "!SELECT + D-PAD", "SAME, BY BUTTON", "!B + D-PAD",
                "NEXT PHRASE, CHAIN,", "CHANNEL OR NUMBER", "!TAP PU1 PU2 WAV NOI", "MUTE. HOLD: SOLO",
                "!DRAG ON SONG", "SCROLL", "!DRAG ON WAVE", "DRAW IT"),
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
            arrayOf("MAKING A SONG",
                "!1 SONG", "A,A MAKES A CHAIN.", "4 COLUMNS PLAY AS", "4 CHANNELS", "!2 CHAIN",
                "A,A MAKES A PHRASE.", "PLAYS TOP TO BOTTOM", "!3 PHRASE", "PUT IN NOTES.", "4 ROWS = ONE BEAT",
                "!4 INST", "SHAPE THE SOUND.", "A,A ON NUMBER: NEW", "!5 TABL", "TINY SEQUENCE THAT", "RUNS IN EACH NOTE"),
            arrayOf("WAVE SOUNDS",
                "!1 PUT A NOTE ON WAV", "PU1, PU2 = SQUARES,", "NOI = NOISE, WAV =", "WAVES OR DRUM KITS",
                "!2 INST, TYPE WAVE", "SYNTH PICKS ONE OF", "THE SETS OF 16. A", "NOTE RUNS THROUGH",
                "!3 SYNT", "MAKES THE 16 WAVES,", "FROM 1ST TO 16TH.", "HOLD A TO HEAR IT", "!TRY: CUTOFF 1ST FF,", "16TH 20 = \"BWOW\""),
            arrayOf("DRAWING WAVES",
                "!1 WAVE", "DRAW WITH A FINGER.", "YOU HEAR IT AS YOU", "DRAW", "!2 COPY TO ALL 16", "ONE STEADY SOUND.",
                "OR TAP THE SMALL", "WAVES AND DRAW EACH", "!3 INST, PLAY", "ONCE, LOOP, PING OR", "HOLD (FIRST ONLY)", "!CAREFUL",
                "CHANGING SYNT WIPES", "DRAWN WAVES. UNDO", "BRINGS THEM BACK"),
            arrayOf("COMMANDS 1",
                "!A TABLE", "!B MAYBE PLAY NOTE", "!C CHORD / ARPEGGIO", "!D DELAY NOTE", "!E ENVELOPE", "!F FINETUNE / FRAME",
                "!G GROOVE", "!H HOP TO ROW, OR END", "!K KILL NOTE", "!L SLIDE TO NOTE"),
            arrayOf("COMMANDS 2",
                "!M MASTER VOLUME", "!O OUTPUT LEFT/RIGHT", "!P PITCH BEND", "!R RETRIGGER", "!S SWEEP", "!T TEMPO",
                "!V VIBRATO", "!W PULSE WIDTH/WAVE", "!Z RANDOMIZE"),
        )
    }
}
