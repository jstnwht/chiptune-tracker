package app.chiptune.tracker

import app.chiptune.tracker.Song.Companion.NONE
import app.chiptune.tracker.Tracker.Cell
import app.chiptune.tracker.Tracker.Kind
import app.chiptune.tracker.Tracker.Theme
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt
import app.chiptune.tracker.SidSong.Companion as S

/** The Commodore 64 tracker. Screens, buttons and editing are those of [Tracker], for the SID chip's voices and its filter. */
class SidTracker(val song: SidSong, private val engine: SidEngine, private val host: Host) : Deck {
    enum class Page(val tab: String) {
        PROJECT("PROJ"), FILES("FILE"), GROOVE("GROV"), SHAPE("SYNT"), FILTER("FILT"),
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
        val copy = SidSong().also { it.back(song.moment()) }
        return { f -> Wav.write(f, 48000) { SidEngine.export(copy, 48000, write = it) } }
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
    private val lastVal = IntArray(32).also { for ((c, v) in listOf('T' to 120, 'N' to 128, 'Q' to 128, 'M' to 15, 'W' to 4, 'J' to 0x17, 'E' to 0x96)) it[SidCmd.id(c)] = v }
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
        get() = if (screen == Page.SONG) ch else curCol[screen.ordinal]
        set(v) { if (screen == Page.SONG) ch = v else curCol[screen.ordinal] = v }

    private val rowCount get() = when (screen) {
        Page.SONG -> ChainSong.MANY
        Page.CHAIN, Page.PHRASE, Page.TABLE, Page.GROOVE -> 16
        Page.HELP, Page.LIST -> 0
        else -> cells().size
    }

    private fun grid(r: Int, x: Int, room: Int, kind: Kind, addr: Int, help: String = "") = Cell(x / 8, r, kind, addr, help = help, x = x, room = room)

    /** The cells of row [r] on a grid screen. */
    private fun gridRow(r: Int): List<Cell> = when (screen) {
        Page.SONG -> List(4) { grid(2 + r - songTop, 24 + it * 24, 18, Kind.CHAIN, S.SONG + r * S.CHANNELS + it, "CHAIN") }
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
        Page.FILTER -> filterCells()
        Page.PRESETS -> presetCells()
        else -> emptyList()
    }

    private fun field(r: Int, label: String, kind: Kind, addr: Int, max: Int = 255, choices: Array<String>? = null,
                      help: String = "", onEdit: ((Int) -> Unit)? = null) =
        Cell(9, r, kind, addr, label, if (choices != null) choices.size - 1 else max, choices, w = 5, help = help, onEdit = onEdit)

    private fun instrCells(): List<List<Cell>> {
        val a = S.INSTR + instr * S.ISIZE
        val type = song[a] and 1
        val l = ArrayList<Cell>()
        fun add(label: String, kind: Kind, at: Int, max: Int = 255, choices: Array<String>? = null, help: String = "") {
            l += field(2 + l.size, label, kind, a + at, max, choices, help)
        }
        l += Cell(9, 2, Kind.ACTION, label = "NAME", text = song.instrName(instr).ifEmpty { "-----" }, w = 5,
            help = "A: TYPE A NAME", action = {
                val i = instr
                host.askText("Instrument name", song.instrName(i), 5) { change { song.setInstrName(i, it) } }
            })
        l += Cell(9, 3, Kind.CHOICE, a, "TYPE", 1, TYPES, w = 5, help = "PLAYS ON " + PLAYS_ON[type], onEdit = { song.resetInstr(instr, it) })
        if (type == S.T_VOICE) {
            l += waveCell(9, l.size + 2, "WAVE", 5)
            for (k in 0..3) add(ADSR[k], Kind.NUM, S.I_ATTACK + k, 15, help = adsrHelp(k))
        } else {
            add("VOLUME", Kind.NUM, S.I_VOLUME, 15, help = "OF THE DRUMS")
            add("SPEED", Kind.NUM, S.I_SPEED, 15, help = "HOW FAST DRUMS PLAY")
        }
        add("KILL", Kind.NUM, S.I_LEN, help = "TICKS TO PLAY, 0=ALL")
        add("FINE", Kind.SIGNED, S.I_FINE, help = "FINETUNE")
        add("TRANSP", Kind.CHOICE, S.I_TSP, choices = OFFON, help = "FOLLOW TRANSPOSE")
        if (type == S.T_VOICE) {
            add("VIB", Kind.HEX, S.I_VIB, help = "SPEED X, DEPTH Y")
            add("VIB.TY", Kind.CHOICE, S.I_VIBTYPE, choices = VIBS)
        }
        add("TABLE", Kind.TABLEREF, S.I_TABLE, help = "A,A: NEW TABLE")
        add("TB.SPD", Kind.NUM, S.I_TBLSPD, help = "TICKS/ROW 0=PER NOTE")
        if (type == S.T_VOICE) add("RESET", Kind.CHOICE, S.I_HARD, choices = OFFON, help = "NOTES START ON TIME")
        val rows = l.mapTo(ArrayList()) { listOf(it) }
        if (type == S.T_VOICE) rows += listOf(
            Cell(1, 17, Kind.ACTION, text = "SYNTH>", w = 6, help = "A: WAVE AND ENVELOPE", action = { goTo(Page.SHAPE) }),
            Cell(9, 17, Kind.ACTION, text = "FILTER>", w = 7, help = "A: SET THE FILTER", action = { goTo(Page.FILTER) }))
        for (c in listOf(saveButton(16, 15), loadButton(16, 16))) {
            val at = rows.indexOfFirst { it[0].row == c.row }
            if (at < 0) rows += listOf(c) else rows[at] = rows[at] + c
        }
        return rows
    }

    private fun saveButton(col: Int, r: Int) = Cell(col, r, Kind.ACTION, text = "SAVE>", w = 5, help = "A: SAVE AS PRESET", action = { savePreset() })
    private fun loadButton(col: Int, r: Int) = Cell(col, r, Kind.ACTION, text = "LOAD>", w = 5, help = "A: PICK A PRESET", action = { goTo(Page.PRESETS) })

    private fun ia(i: Int) = S.INSTR + instr * S.ISIZE + i
    private fun set(i: Int) = song[ia(i)]
    private val isVoice get() = song.instrType(instr) == S.T_VOICE
    /** Whether the screen is one with pictures, which take the whole width. */
    private val pictures get() = (screen == Page.SHAPE || screen == Page.FILTER) && isVoice

    private fun waveCell(col: Int, r: Int, label: String, w: Int) = Cell(col, r, Kind.CHOICE, ia(S.I_WAVE), label, 8, WAVES, w = w, min = 1, help = WAVE_HELP[set(S.I_WAVE).coerceIn(0, 8)])
    private fun adsrHelp(k: Int): String {
        val v = set(S.I_ATTACK + k)
        fun ms(n: Int) = if (n < 1000) "$n MS" else "${n / 1000}.${n / 100 % 10} S"
        return when (k) { 0 -> "RISES IN ${ms(RISE[v])}"; 1 -> "FALLS IN ${ms(RISE[v] * 3)}"; 2 -> "HOLDS AT THIS LEVEL"; else -> "LET GO: ${ms(RISE[v] * 3)}" }
    }

    private fun num(col: Int, r: Int, label: String, at: Int, max: Int, help: String) = Cell(col, r, Kind.NUM, ia(at), label, max, room = 30, help = help)
    private fun pick(col: Int, r: Int, label: String, at: Int, names: Array<String>, help: String) = Cell(col, r, Kind.CHOICE, ia(at), label, names.size - 1, names, room = 32, help = help)

    private fun notVoice() = listOf(listOf(Cell(1, 2, Kind.ACTION, text = "NOT FOR DRUMS", w = 15, help = "A: BACK TO INST", action = { goTo(Page.INSTR) })))

    /** The wave and the envelope, with a picture of each. */
    private fun shapeCells(): List<List<Cell>> {
        if (!isVoice) return notVoice()
        val from = "V" + "312"[ch.coerceAtMost(2)]
        return listOf(
            listOf(waveCell(6, 11, "WAVE", 5), num(18, 11, "WIDTH", S.I_WIDTH, 255, "OF PULSE. 80=HALF")),
            listOf(num(6, 12, "MOVE", S.I_PWM, 15, "HOW FAST WIDTH MOVES"), num(18, 12, "BY", S.I_PWDEPTH, 255, "HOW FAR IT MOVES")),
            listOf(pick(6, 13, "RING", S.I_RING, OFFON, "TRI RINGS WITH $from"), pick(18, 13, "SYNC", S.I_SYNC, OFFON, "RESTARTS WITH $from")),
            listOf(num(6, 14, "ATTK", S.I_ATTACK, 15, adsrHelp(0)), num(18, 14, "DECAY", S.I_DECAY, 15, adsrHelp(1))),
            listOf(num(6, 15, "SUST", S.I_SUSTAIN, 15, adsrHelp(2)), num(18, 15, "REL", S.I_RELEASE, 15, adsrHelp(3))),
            listOf(saveButton(6, 17), loadButton(12, 17)))
    }

    /** The filter. The chip has one, and the last note with FILTER on sets it. */
    private fun filterCells(): List<List<Cell>> {
        if (!isVoice) return notVoice()
        return listOf(
            listOf(pick(6, 11, "FILT", S.I_FILTER, OFFON, "ONE FOR ALL VOICES"), Cell(18, 11, Kind.CHOICE, ia(S.I_FTYPE), "TYPE", 7, FILTERS, room = 32, min = 1, help = FILTER_HELP[set(S.I_FTYPE).coerceIn(0, 7)])),
            listOf(num(6, 12, "CUT", S.I_CUTOFF, 255, "WHERE IT STARTS"), num(18, 12, "RESO", S.I_RESO, 15, "MORE = MORE SQUELCHY")),
            listOf(num(6, 13, "TO", S.I_FEND, 255, "CUTOFF IT MOVES TO"), num(18, 13, "TIME", S.I_FTIME, 255, "TICKS, 0=DOESN'T MOVE")),
            listOf(pick(6, 14, "THEN", S.I_FLOOP, arrayOf("STAY", "BACK"), "BACK: TO AND FRO")),
            listOf(saveButton(6, 17), loadButton(12, 17)))
    }

    private fun projectCells(): List<List<Cell>> = listOf(
        listOf(Cell(9, 2, Kind.NUM, S.TEMPO, "TEMPO", ChainSong.FASTEST, min = ChainSong.SLOWEST, w = 5, help = "BEATS PER MINUTE")),
        listOf(field(3, "TRANSP", Kind.SIGNED, S.TRANSPOSE, help = "WHOLE SONG, SEMITONES")),
        listOf(field(4, "VOLUME", Kind.NUM, S.VOLUME, 15, help = "OF THE WHOLE SONG")),
        listOf(field(5, "CHIP", Kind.CHOICE, S.MODEL, choices = MODELS, help = if (song[S.MODEL] == 0) "BROWN C64, WARM" else "LATER C64, CLEAN")),
        listOf(Cell(9, 7, Kind.CHOICE, label = "COLOR", max = Tracker.THEMES.size - 1, text = Tracker.THEMES[theme].name, w = 5,
            onEdit = { theme = (theme + it).mod(Tracker.THEMES.size); host.themeChanged() })),
        listOf(Cell(1, 9, Kind.ACTION, text = "HELP: CONTROLS", w = 14, help = "A: OPEN", action = { goTo(Page.HELP) })),
        listOf(Cell(1, 10, Kind.ACTION, text = "HELP: SID", w = 14, help = "A: OPEN", action = { goTo(Page.HELP); helpPage = SID_HELP })),
        listOf(Cell(1, 12, Kind.ACTION, text = "LICENSES", w = 14, help = "A: SHOW", action = { host.showLicenses() })),
        listOf(Cell(1, 14, Kind.ACTION, text = "SYSTEM: C64", w = 15, help = "A: CHANGE", action = { host.pickSystem() })),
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
            act(8, "DEMO SONG", "A: OPEN THE DEMO") { replaceSong { SidDemo.fill(song) } },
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
        val b = SidPreset.of(song, instr)
        host.askText("Save preset as", song.instrName(instr), 14) { n ->
            val name = n.trim().uppercase()
            if (name.isNotEmpty()) {
                val go = { say(if (host.savePreset(KIND, name, b)) "PRESET SAVED" else "SAVING FAILED") }
                if (name in host.listPresets(KIND)) host.confirm("Replace your preset “$name”?", go) else go()
            }
        }
    }

    private fun presetBytes(name: String) = host.loadPreset(KIND, name) ?: SidPreset.builtIn(name)

    /** The user's presets and then the app's, but only those that the instrument's channel can play. */
    private fun listPresets() {
        fun fits(n: String): Boolean {
            val type = presetBytes(n)?.let { SidPreset.typeOf(it) } ?: return n in mine
            return (0 until S.CHANNELS).any { S.plays(it, type) && S.plays(it, song.instrType(instr)) }
        }
        mine = host.listPresets(KIND)
        presets = (mine + SidPreset.NAMES.filter { it !in mine }).filter { fits(it) }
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
            (b != null && SidPreset.load(song, instr, b)).also { if (it) { beforeLoad = clean; afterLoad = song.moment() } }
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
        val s = SidSong()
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
        chain = song[S.SONG].let { if (it == NONE) 0 else it }
        phrase = song[S.CHAIN + chain * 32].let { if (it == NONE) 0 else it }
        instr = 0; table = 0; groove = 0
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
        ch = q.ch; phrase = q.number; lastPhrase = phrase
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
                if (song[a + 2] == SidCmd.id('A') && song[a + 3] != NONE) table = song[a + 3]
                else if (t != NONE) table = t
            }
            screen == Page.PHRASE && s == Page.GROOVE -> {
                val a = S.phrase(phrase, row)
                if (song[a + 2] == SidCmd.id('G')) groove = song[a + 3]
            }
            screen == Page.INSTR && s == Page.TABLE ->
                song[S.INSTR + instr * S.ISIZE + S.I_TABLE].let { if (it != NONE) table = it }
            screen == Page.PHRASE && (s == Page.SHAPE || s == Page.FILTER) -> instr = instrAtCursor()
        }
        if (s == Page.FILES) files = host.listSongs()
        if (s == Page.LIST) list.open(ch, if (screen == Page.SONG) song[songAt()].let { if (it == NONE) -1 else song[S.CHAIN + it * 32] } else phrase, songRow)
        if (s == Page.PRESETS) { presetsFrom = screen; listPresets() }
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
            songRow = (songRow + dy).coerceIn(0, ChainSong.MANY - 1); ch = (ch + dx).coerceIn(0, S.CHANNELS - 1)
        } else {
            row = (row + dy).mod(rowCount)
            col = (col + dx).coerceIn(0, rowCells(row).size - 1)
        }
        scroll()
    }

    private fun scroll() {
        if (screen == Page.SONG) songTop = songTop.coerceIn((songRow - 15).coerceAtLeast(0), songRow)
        if (screen == Page.PRESETS) presetTop = presetTop.coerceIn((row - 15).coerceAtLeast(0), row)
        if (screen == Page.FILES) fileTop = if (row < ACTIONS) 0 else fileTop.coerceIn((row - ACTIONS - 7).coerceAtLeast(0), row - ACTIONS)
    }

    /** B with a direction: jump to neighboring chains, phrases, channels or numbers. */
    private fun browse(dx: Int, dy: Int) {
        when (screen) {
            Page.SONG -> { songRow = (songRow + dy * 16).coerceIn(0, ChainSong.MANY - 1); ch = (ch + dx).coerceIn(0, S.CHANNELS - 1); scroll() }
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
            Page.SHAPE, Page.FILTER -> instr = (instr + dx - dy * 16).coerceIn(0, ChainSong.INSTRS - 1)
            else -> move(dx, dy)
        }
        if (screen == Page.INSTR || screen == Page.SHAPE || screen == Page.FILTER) { row = row.coerceAtMost(rowCount - 1); col = col.coerceIn(0, rowCells(row).size - 1) }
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
                Kind.CMD -> (v + step).mod(SidCmd.LETTERS.length)
                Kind.CHOICE -> (v - c.min + step).mod(c.max - c.min + 1) + c.min
                Kind.NUM, Kind.WAVE -> (v + step).coerceIn(c.min, c.max)
                Kind.VALUE -> letter(c.addr - 1).let { Values.step(it, v, dx, -dy, most = when (it) { 'X', 'Y' -> 15; else -> 255 }) }
                else -> (v + step) and 255
            }
            if (c.kind == Kind.CMD) song[c.addr + 1] = lastVal[song[c.addr]]
        }
        c.onEdit?.invoke(song[c.addr])
        remember(c)
        hear(c)
    }

    /** The letter of the command at an address. */
    private fun letter(a: Int) = SidCmd.LETTERS[song[a].coerceIn(0, SidCmd.LETTERS.length - 1)]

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
        if (markRow < 0) { markRow = row; markCol = col; markStage = 0; return say("MARK: B COPY") }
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

    /** The channel whose name is at this spot, or -1. */
    override fun channelAt(x: Int, y: Int) =
        if (screen != Page.HELP && screen != Page.LIST && !pictures && x >= 15 * 8 && y in 30 until 110) (y - 30) / 20 else -1

    override val canScroll get() = screen == Page.SONG || screen == Page.LIST
    override fun tap(x: Int, y: Int) {
        if (screen == Page.HELP) { helpPage = (helpPage + 1) % HELP.size; return }
        if (screen == Page.LIST) { if (list.tap(x, y)) { press(Btn.A); release(Btn.A) }; return }
        channelAt(x, y).let { if (it >= 0) return toggleMute(it) }
        if (hasButtons && x >= 126 && y in 150 until 180) return button((y - 150) / 10)
        if (y < 10 && x < 140 && (screen == Page.PHRASE || screen == Page.SONG)) return nameIt()
        if (inWave(x, y)) return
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

    // The corners of the envelope: the end of its attack, of its decay and of its hold, and silence.
    private fun corners(): List<Pair<Int, Int>> {
        val low = (15 - set(S.I_SUSTAIN)) * EH / 15
        val x1 = set(S.I_ATTACK) * 5 / 2 + 1; val x2 = x1 + set(S.I_DECAY) * 5 / 2 + 2; val x3 = x2 + 28
        return listOf(x1 to 0, x2 to low, x3 to low, x3 + set(S.I_RELEASE) * 5 / 2 + 2 to EH)
    }

    private var corner = -1
    private var onWave = false

    /** A finger sets the pulse width on the wave, moves the corner of the envelope that it landed next to, or moves the filter. */
    override fun drawWave(x: Int, y: Int, start: Boolean) {
        val px = x - PX
        if (start) before = song.moment()
        if (screen == Page.FILTER) {
            if (start) song[ia(S.I_FILTER)] = 1
            song[ia(S.I_CUTOFF)] = (px * 256 / PW).coerceIn(0, 255)
            song[ia(S.I_RESO)] = ((FY + FH - y) * 15 / FH).coerceIn(0, 15)
            if (start) hearInstr()
            return
        }
        val c = corners(); val py = y - EY
        if (start) { onWave = y < EY - 4; corner = c.indices.minByOrNull { Math.abs(c[it].first - px) * 2 + Math.abs(c[it].second - py) }!! }
        val level = (15 - py * 15 / EH).coerceIn(0, 15)
        if (onWave) { if (set(S.I_WAVE) and 4 != 0) song[ia(S.I_WIDTH)] = (px * 256 / PW).coerceIn(1, 255) }
        else when (corner) {
            0 -> song[ia(S.I_ATTACK)] = ((px - 1) * 2 / 5).coerceIn(0, 15)
            1 -> { song[ia(S.I_DECAY)] = ((px - c[0].first - 2) * 2 / 5).coerceIn(0, 15); song[ia(S.I_SUSTAIN)] = level }
            2 -> song[ia(S.I_SUSTAIN)] = level
            3 -> song[ia(S.I_RELEASE)] = ((px - c[2].first - 2) * 2 / 5).coerceIn(0, 15)
        }
        if (start) hearInstr()
    }

    override fun endWave() {
        if (previewing >= 0) { engine.previewOff(previewing); previewing = -1 }
        commit()
    }

    override fun inWave(x: Int, y: Int) = pictures && y in FY - 4..FY + FH + 4

    /** Joins points, one for each column, with upright strokes, so that steep parts have no holes. */
    private fun line(p: Pixels, x0: Int, n: Int, thick: Int, color: Int, y: (Int) -> Int) {
        var last = y(0)
        for (i in 0 until n) { val v = y(i); p.rect(x0 + i, minOf(last, v), thick, Math.abs(v - last) + thick, color); last = v }
    }

    /** One turn of the wave, as the chip makes it. */
    private fun waveAt(x: Int): Int {
        val w = set(S.I_WAVE); val i = x * 4095 / (PW - 1)
        if (w == 8) return (x / 3 * 7919 + 1) * 104729 / 7 and 0xFFF
        val m = SidModel.get(song[S.MODEL] == 0)
        val v = m.waves[w and 3][i] and (if (w and 4 == 0 || i shr 4 >= set(S.I_WIDTH)) 0xFFF else 0)
        return when (w) { 3 -> m.mixed[0][v]; 5 -> m.mixed[1][v]; 6 -> m.mixed[2][v]; 7 -> m.mixed[3][v]; else -> v }
    }

    private fun drawPictures(p: Pixels, t: Theme) {
        if (screen == Page.SHAPE) {
            p.rect(PX - 2, FY, PW + 4, WH + 2, t.stripe); p.rect(PX - 2, EY, PW + 4, EH + 2, t.stripe)
            line(p, PX, PW, 1, t.fg) { FY + 1 + (WH - 2) - waveAt(it) * (WH - 2) / 4095 }
            val c = listOf(0 to EH) + corners()
            for (i in 1 until c.size) { val (xa, ya) = c[i - 1]; val (xb, yb) = c[i]; line(p, PX + xa, xb - xa + 1, 2, t.fg) { EY + ya + (yb - ya) * it / maxOf(1, xb - xa) } }
            for ((x, y) in corners()) p.rect(PX + x - 2, EY + y - 2, 6, 6, t.accent)
        } else {
            p.rect(PX - 2, FY, PW + 4, FH + 2, t.stripe)
            if (set(S.I_FTIME) > 0) line(p, PX, PW, 1, t.dim) { response(it, set(S.I_FEND)) }
            line(p, PX, PW, 2, if (set(S.I_FILTER) != 0) t.fg else t.dim) { response(it, set(S.I_CUTOFF)) }
            if (set(S.I_FILTER) != 0) p.rect(PX + set(S.I_CUTOFF) * PW / 256 - 2, FY + FH - set(S.I_RESO) * FH / 15 - 2, 6, 6, t.accent)
        }
        cells().forEachIndexed { r, cs -> cs.forEachIndexed { i, c ->
            p.text(if (i == 0) 0 else 12, c.row, c.label, t.fg); drawField(p, t, c, r == row && i == col)
        } }
    }

    /** Roughly how much of each pitch the filter lets through, low ones on the left. */
    private fun response(x: Int, cut: Int): Int {
        val w = 2.0.pow((x - cut * PW / 256.0) / 16); val q = 0.7 + set(S.I_RESO) * 0.12; val type = set(S.I_FTYPE)
        val re = (if (type and 1 != 0) 1.0 else 0.0) - (if (type and 4 != 0) w * w else 0.0); val im = if (type and 2 != 0) w / q else 0.0
        val gain = sqrt((re * re + im * im) / ((1 - w * w) * (1 - w * w) + w * w / q / q))
        return (FY + FH * 0.5 - 30 * log10(gain.coerceAtLeast(1e-3))).toInt().coerceIn(FY + 1, FY + FH)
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
            Page.SHAPE, Page.FILTER -> "INSTR ${Values.number(instr)} ${song.instrName(instr)}"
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
            pictures -> drawPictures(p, t)
            else -> {
                if (screen == Page.INSTR) p.text(16, 14, "PRESET", t.dim)
                if (screen == Page.FILES) {
                    p.text(0, 9, if (files.isEmpty()) "NO SAVED SONGS" else "SAVED SONGS", t.dim)
                }
                cells().forEachIndexed { r, cs ->
                    if (screen == Page.FILES && r >= ACTIONS && cs[0].row !in 10..17) return@forEachIndexed
                    if (screen == Page.PRESETS && cs[0].row !in 2..17) return@forEachIndexed
                    p.text(1, cs[0].row, cs[0].label, t.fg)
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
        if (screen == Page.SONG) for (i in 0..3) p.text(3 + i * 3, 1, SHORT[i], if (i == ch) t.accent else t.dim)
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
                if (here) arrow(p, if (screen == Page.SONG) 18 + v.ch * 24 else 17, y * 10 + 1, t.accent)
            }
        }
    }

    private fun arrow(p: Pixels, x: Int, y: Int, c: Int) { for (i in 0..3) p.rect(x + i, y + i, 1, 7 - i * 2, c) }

    private fun drawSidebar(p: Pixels, t: Theme) {
        p.textAt(SIDE_X, 0, "T${song.bpm}", t.dim)
        if (pictures) return
        for (c in 0 until S.CHANNELS) {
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
        p.textAt(SIDE_X, 13 * Pixels.CH, playing, if (engine.mode == Engine.Mode.STOP) t.dim else t.accent)
    }

    private fun drawStatus(p: Pixels, t: Theme) {
        val c = cursorCell()
        val help = when {
            screen == Page.LIST -> "A:OPEN START:HEAR IT"
            c == null -> ""
            isGrid && (c.kind == Kind.CMD || c.kind == Kind.VALUE) -> {
                val cmd = song[if (c.kind == Kind.CMD) c.addr else c.addr - 1]
                if (cmd == 0) "COMMAND" else Values.help(letter(if (c.kind == Kind.CMD) c.addr else c.addr - 1), song[if (c.kind == Kind.CMD) c.addr + 1 else c.addr], SidCmd.HELP[cmd])
            }
            screen == Page.PHRASE && c.kind == Kind.INSTR && song[c.addr] != NONE ->
                TYPES[song[S.INSTR + song[c.addr] * S.ISIZE] and 1] + " " + song.instrName(song[c.addr])
            else -> c.help
        }
        p.text(0, 18, help.take(20), t.dim)
        if (message.isNotEmpty() && clock() - messageTime < 1800) p.text(0, 19, message.take(20), t.accent)
        else if (screen == Page.PHRASE && silentHere()) p.text(0, 19, "SILENT ON ${CHANNELS[ch]}: " + TYPES[song.instrType(instrAtCursor())], t.accent)
        else if (screen == Page.PHRASE && ch < S.DIGI && song[S.phrase(phrase, row)] > 95) p.text(0, 19, "HIGHEST PITCH IS A#8", t.accent)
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
            Kind.CMD -> SidCmd.LETTERS[v.coerceIn(0, SidCmd.LETTERS.length - 1)].toString()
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
        private const val SID_HELP = 7
        private const val SIDE_X = 146 // pixel where the channel names and meters start
        private const val NOTE_X = 120 // pixel where the sounding notes start
        // The pictures: the wave above the envelope, or the filter
        private const val PX = 4
        private const val PW = 166
        private const val FY = 13
        private const val FH = 92
        private const val WH = 40
        private const val EY = 60
        private const val EH = 44
        /** The kind of preset that this tracker's are kept as. */
        const val KIND = "instr-c64"

        private val SOUND_PAGES = setOf(Page.INSTR, Page.SHAPE, Page.FILTER)
        val CHANNELS = arrayOf("VO1", "VO2", "VO3", "DIG")
        private val SHORT = arrayOf("V1", "V2", "V3", "DI")
        private val TYPES = arrayOf("VOICE", "KIT")
        private val PLAYS_ON = arrayOf("VO1, 2, 3", "DIG")
        private val OFFON = arrayOf("OFF", "ON")
        private val VIBS = arrayOf("TRI", "SAW", "SQUAR")
        private val MODELS = arrayOf("6581", "8580")
        /** By the chip's own numbers, which W uses too. */
        private val WAVES = arrayOf("-", "TRI", "SAW", "TR+SA", "PULSE", "TR+PU", "SA+PU", "ALL 3", "NOISE")
        private val WAVE_HELP = arrayOf("", "1: SOFT", "2: BRIGHT", "3: THIN", "4: HOLLOW TO NASAL", "5: METALLIC", "6: CLEAREST ON 8580", "7: VERY THIN", "8: DRUMS AND WIND")
        private val FILTERS = arrayOf("-", "LOW", "BAND", "LO+BA", "HIGH", "NOTCH", "BA+HI", "ALL")
        private val FILTER_HELP = arrayOf("", "KEEPS WHAT IS BELOW", "KEEPS THE MIDDLE", "LOW AND THE MIDDLE", "KEEPS WHAT IS ABOVE", "TAKES OUT THE MIDDLE", "HIGH AND THE MIDDLE", "ALL THREE TOGETHER")
        private val ADSR = arrayOf("ATTACK", "DECAY", "SUSTN", "RELEAS")
        /** How long the chip takes to rise, in milliseconds. It falls three times as slowly. */
        private val RISE = intArrayOf(2, 8, 16, 24, 38, 56, 68, 80, 100, 250, 500, 800, 1000, 3000, 5000, 8000)

        internal val HELP = arrayOf(
            arrayOf("BASICS",
                "!D-PAD OR TAP", "MOVE THE CURSOR", "!A", "PUT IN LAST VALUE", "!A, A (EMPTY SPOT)", "USE A NEW NUMBER",
                "!HOLD A + D-PAD", "CHANGE THE VALUE", "!HOLD B + A", "DELETE", "!START", "PLAY / STOP",
                "!SELECT + START", "PLAY WHOLE SONG"),
            arrayOf("MOVING AROUND",
                "!TABS", "OPEN A SCREEN", "!SELECT + D-PAD", "SAME, BY BUTTON", "!B + D-PAD",
                "NEXT PHRASE, CHAIN,", "CHANNEL OR NUMBER", "!TAP VO1 ... DIG", "MUTE. HOLD: SOLO",
                "!DRAG ON SONG", "SCROLL", "!DRAG ON SYNT, FILT", "PULSE WIDTH, ENVELOPE", "AND FILTER"),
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
                "!VO1 VO2 VO3", "EACH CAN BE ANY WAVE:", "TRIANGLE, SAW, PULSE,", "NOISE OR A MIX", "!DIG", "DRUM SAMPLES, PLAYED", "WITH THE VOLUME AS IN",
                "GAMES. THE VOICES DIP", "MEANWHILE", "!PROJ, CHIP", "6581 IS WARM AND", "ROUGH, 8580 CLEAN"),
            arrayOf("SID SOUNDS",
                "!1 INST, LOAD>", "START FROM A PRESET", "!2 SYNT", "DRAG THE WIDTH AND", "THE ENVELOPE", "!MOVE, BY", "THE WIDTH GOES TO AND",
                "FRO: A FAT SOUND", "!SYNC, RING", "MIX WITH THE VOICE", "BEFORE: VO1 WITH VO3,", "VO2 WITH VO1..."),
            arrayOf("THE FILTER",
                "!FILT", "ONE FILTER, SHARED.", "THE LAST NOTE WITH", "FILT ON SETS IT", "!CUT, TO, TIME", "IT GOES FROM CUT TO", "TO IN SO MANY TICKS",
                "!J, N, U, X", "SET TYPE, CUTOFF AND", "RESONANCE FROM NOTES", "OR A TABLE"),
            arrayOf("TICK TRICKS",
                "!TABLES", "ONE WAVE FOR A TICK,", "THEN ANOTHER, MAKES", "DRUMS. SEE THE SNARE", "PRESET'S TABLE: W 08", "IS NOISE, W 04 PULSE",
                "!RESET", "THE CHIP CAN START A", "NOTE LATE. ON FIXES", "THAT WITH A SHORT GAP", "BEFORE EACH NOTE"),
            arrayOf("COMMANDS 1",
                "!A TABLE", "!B MAYBE PLAY NOTE", "!C CHORD / ARPEGGIO", "!D DELAY NOTE", "!E SUSTAIN, RELEASE", "!F FINETUNE",
                "!G GROOVE", "!H HOP TO ROW, FF: END", "!K KILL NOTE", "!L SLIDE TO NOTE", "!M MASTER VOLUME", "!P PITCH BEND",
                "!R RETRIGGER", "!T TEMPO", "!V VIBRATO", "!Z RANDOMIZE"),
            arrayOf("COMMANDS 2",
                "!W WAVE Y: 1 TRI 2 SAW", "4 PULSE 8 NOISE. X: 1", "SYNC, 2 RING, 3 BOTH", "!Q PULSE WIDTH", "!S WIDTH SWEEP", "!I ATTACK X, DECAY Y", "!J FILTER TYPE X, ON",
                "VOICES Y (7=ALL)", "!N CUTOFF", "!U CUTOFF, + OR -", "!X RESONANCE", "!Y SAMPLE SPEED"),
        )
    }
}
