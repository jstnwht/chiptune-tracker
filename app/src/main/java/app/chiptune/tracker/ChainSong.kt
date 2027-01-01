package app.chiptune.tracker

/** A phrase where it is first heard: on channel [ch], in song row [row] and step [step] of its chain. */
class Part(val number: Int, val ch: Int, val row: Int, val step: Int, val chain: Int, var uses: Int)

/** What all trackers have in common: a song of chains, chains of phrases, tables and grooves. */
abstract class ChainSong(size: Int, val channels: Int, private val instrSize: Int, private val tableCell: Int, private val letters: String) : Cells(size) {
    var name: String
        get() = readText(NAME, 16)
        set(v) = writeText(NAME, 16, v)

    val bpm get() = this[TEMPO]

    open fun instrName(i: Int) = readText(INSTR_NAME + i * 8, 5)
    open fun setInstrName(i: Int, v: String) = writeText(INSTR_NAME + i * 8, 5, v)
    fun phraseName(p: Int) = readText(PHRASE_NAME + p * 8, 8)
    fun setPhraseName(p: Int, v: String) = writeText(PHRASE_NAME + p * 8, 8, v)
    /** The part of the song that starts at a row, such as VERSE. */
    fun rowName(r: Int) = readText(ROW_NAME + r * 8, 8)
    fun setRowName(r: Int, v: String) = writeText(ROW_NAME + r * 8, 8, v)
    /** The part that a row is in: the last name at or above it. */
    fun partName(r: Int): String { for (i in r downTo 0) rowName(i).let { if (it.isNotEmpty()) return it }; return "" }

    abstract fun plays(ch: Int, type: Int): Boolean
    abstract fun defaultInstr(type: Int): ByteArray
    fun resetInstr(i: Int, type: Int) = putInstr(i, defaultInstr(type))
    /** An instrument as bytes, as presets keep it. There, 255 stands for no table. */
    open fun instrBytes(i: Int) = bytes(INSTR + i * instrSize, instrSize).also { if (this[INSTR + i * instrSize + tableCell] == NONE) it[tableCell] = -1 }
    open fun putInstr(i: Int, b: ByteArray) {
        put(INSTR + i * instrSize, b)
        if (b[tableCell].toInt() == -1) this[INSTR + i * instrSize + tableCell] = NONE
    }
    open fun instrType(i: Int) = this[INSTR + i.coerceAtMost(INSTRS - 1) * instrSize] and 3

    override fun blank(a: Int) = when {
        a >= SONG -> NONE
        a >= INSTR_NAME -> 0
        a >= GROOVE -> if ((a - GROOVE) % 16 < 2) 6 else 0
        a >= TABLE -> 0
        a >= PHRASE_NAME -> 0
        a >= PHRASE -> if ((a - PHRASE) % 4 == 1) NONE else 0
        a >= CHAIN -> if ((a - CHAIN) % 2 == 0) NONE else 0
        else -> 0
    }

    override fun clean(a: Int, v: Int): Int = when {
        a >= SONG -> if (v < MANY) v else NONE
        a >= INSTR_NAME -> v and 127
        a >= GROOVE -> v and 255
        a >= TABLE -> when ((a - TABLE) % 6) { 0, 1 -> v and 255; 2, 4 -> if (v < letters.length) v else 0; else -> cleanValue(a, v) }
        a >= PHRASE_NAME -> v and 127
        a >= PHRASE -> when ((a - PHRASE) % 4) { 0 -> if (v > NOTE_MAX) 0 else v; 1 -> if (v < INSTRS) v else NONE; 2 -> if (v < letters.length) v else 0; else -> cleanValue(a, v) }
        a >= CHAIN -> if ((a - CHAIN) % 2 == 1) v and 255 else if (v < MANY) v else NONE
        a >= ROW_NAME || a >= NAME -> v and 127
        a == TEMPO -> v.coerceIn(SLOWEST, FASTEST)
        else -> v and 255
    }

    /** Only the values of these commands are more than a byte. The command itself stands just before its value. */
    protected open fun cleanValue(a: Int, v: Int) = when (letters[this[a - 1]]) { 'A' -> if (v < TABLES) v else STOP; 'G' -> if (v < GROOVES) v else 0; 'T' -> v; else -> v and 255 }

    // ---- finding free slots -------------------------------------------------------------

    fun chainEmpty(c: Int) = (0 until 16).all { this[CHAIN + (c * 16 + it) * 2] == NONE }
    /** Where phrases are, and how many cells each has there. The NES keeps more about a row in a second place. */
    protected open val phrasePlaces = listOf(PHRASE to 64)

    open fun phraseEmpty(p: Int) = (0 until 16).all {
        val a = PHRASE + (p * 16 + it) * 4
        this[a] == 0 && this[a + 1] == NONE && this[a + 2] == 0
    }

    private fun numbers(from: Int, to: Int, every: Int, at: Int, count: Int): BooleanArray {
        val used = BooleanArray(count)
        each(from, to) { a, v -> if ((a - from) % every == at && v < count) used[v] = true }
        return used
    }

    /** The first number from [from] on that nothing uses, or else the first one at all. */
    private inline fun free(count: Int, from: Int, ok: (Int) -> Boolean): Int {
        for (i in 0 until count) { val n = (from + i) % count; if (ok(n)) return n }
        return -1
    }

    fun freeChain(from: Int = 0): Int { val used = numbers(SONG, size, 1, 0, MANY); return free(MANY, from) { !used[it] && chainEmpty(it) } }
    fun freePhrase(from: Int = 0): Int { val used = numbers(CHAIN, PHRASE, 2, 0, MANY); return free(MANY, from) { !used[it] && phraseEmpty(it) } }

    fun freeInstr(except: Int = -1): Int {
        val used = numbers(PHRASE, PHRASE_NAME, 4, 1, INSTRS)
        return free(INSTRS, 0) { it != except && !used[it] && instrUntouched(it) }
    }

    /** Whether an instrument has no name and still has the settings that its type starts with. */
    fun instrUntouched(i: Int) = instrName(i).isEmpty() && instrBytes(i).contentEquals(defaultInstr(instrType(i)))

    /** The numbers that a command has in phrases and tables. */
    private fun mentioned(letter: Char): Set<Int> {
        val c = letters.indexOf(letter); val out = HashSet<Int>()
        each(PHRASE, PHRASE_NAME) { a, v -> if ((a - PHRASE) % 4 == 2 && v == c) out += this[a + 1] }
        each(TABLE, GROOVE) { a, v -> if (((a - TABLE) % 6 == 2 || (a - TABLE) % 6 == 4) && v == c) out += this[a + 1] }
        return out
    }

    fun freeGroove(): Int {
        val used = mentioned('G')
        for (g in 1 until GROOVES) if (g !in used && (0 until 16).all { this[GROOVE + g * 16 + it] == if (it < 2) 6 else 0 }) return g
        return -1
    }

    fun freeTable(except: List<Int> = emptyList()): Int {
        val used = mentioned('A') + except
        val named = numbers(INSTR, INSTR + INSTRS * instrSize, instrSize, tableCell, TABLES)
        return free(TABLES, 0) { t -> t !in used && !named[t] && (0 until 96).all { this[TABLE + t * 96 + it] == 0 } }
    }

    // ---- where things are ---------------------------------------------------------------

    /** The number of song rows up to the last one that has a chain. */
    fun length(): Int { var last = -1; each(SONG, size) { a, v -> if (v != NONE) last = (a - SONG) / channels }; return last + 1 }

    /** The phrases of a channel in the order they are first heard, each with how often the whole song plays it. */
    fun parts(ch: Int): List<Part> {
        val times = HashMap<Int, Int>()
        each(SONG, size) { _, c -> if (c != NONE) for (p in steps(c)) times[p] = (times[p] ?: 0) + 1 }
        return heard().values.filter { it.ch == ch }.onEach { it.uses = times[it.number] ?: 0 }
    }

    private fun heard(): Map<Int, Part> {
        // A phrase that several channels play is listed on each of them.
        val out = LinkedHashMap<Int, Part>()
        val rows = length()
        for (c in 0 until channels) for (r in 0 until rows) {
            val chain = this[SONG + r * channels + c]; if (chain == NONE) continue
            for (k in 0..15) {
                val p = this[CHAIN + (chain * 16 + k) * 2]; if (p == NONE) break
                if (p * 16 + c !in out) out[p * 16 + c] = Part(p, c, r, k, chain, 0)
            }
        }
        return out
    }

    /** How many times the song plays a phrase. */
    fun uses(p: Int): Int {
        val times = HashMap<Int, Int>(); var n = 0
        each(SONG, size) { _, c -> if (c != NONE) n += times.getOrPut(c) { steps(c).count { it == p } } }
        return n
    }

    fun chainUses(chain: Int): Int { var n = 0; each(SONG, size) { _, c -> if (c == chain) n++ }; return n }

    /** The step of a chain before or after the one where a phrase stands, or -1 if there is none. The phrase stands at [at] if it can. */
    fun stepBeside(chain: Int, at: Int, phrase: Int, by: Int): Int {
        val steps = steps(chain)
        val here = if (steps.getOrNull(at) == phrase) at else steps.indexOf(phrase)
        val r = here + by
        return if (here >= 0 && r in steps.indices) r else -1
    }

    /** The phrases of a chain, up to its first empty step. */
    fun steps(chain: Int): List<Int> = (0..15).map { this[CHAIN + (chain * 16 + it) * 2] }.takeWhile { it != NONE }

    /** Phrases that have something in them and that the song doesn't play. */
    fun spare(): List<Part> {
        val used = heard().values.map { it.number }.toSet(); val out = ArrayList<Part>()
        for (p in written()) if (p !in used && !phraseEmpty(p)) {
            val type = (0..15).map { this[PHRASE + (p * 16 + it) * 4 + 1] }.firstOrNull { it != NONE }?.let { instrType(it) }
            out += Part(p, (0 until channels).firstOrNull { type != null && plays(it, type) } ?: 0, -1, -1, NONE, 0)
        }
        return out
    }

    /** The numbers of the things in a region that anything was ever written to. */
    private fun filled(from: Int, every: Int, to: Int): Set<Int> { val s = LinkedHashSet<Int>(); each(from, to) { a, _ -> s += (a - from) / every }; return s }

    private fun written(): Set<Int> = phrasePlaces.flatMap { (a, n) -> filled(a, n, a + MANY * n) }.toSortedSet()

    /** Empties a phrase and takes its name away. */
    fun clearPhrase(p: Int) { for ((a, n) in phrasePlaces) for (i in 0 until n) this[a + p * n + i] = blank(a + i); setPhraseName(p, "") }

    /** Where the song first plays a chain at or after [row], looking at channel [ch] first. */
    fun rowOf(chain: Int, ch: Int, row: Int): Pair<Int, Int>? {
        val rows = length()
        for (c in listOf(ch) + (0 until channels)) for (i in 0 until rows) { val r = (row + i) % rows; if (this[SONG + r * channels + c] == chain) return r to c }
        return null
    }

    // ---- adding ----------------------------------------------------------------------------

    /** The number to start from when a new one goes below song row [row], so that the numbers of a channel stay together. */
    private fun chainAbove(row: Int, ch: Int): Int { for (r in row - 1 downTo 0) this[SONG + r * channels + ch].let { if (it != NONE) return it }; return NONE }

    /** Puts a new chain with a new phrase in it on an empty spot of the song. */
    fun newChain(row: Int, ch: Int): Int {
        val above = chainAbove(row, ch)
        val c = freeChain(if (above == NONE) 0 else above + 1)
        val p = freePhrase(if (above == NONE) 0 else (steps(above).lastOrNull() ?: 0) + 1)
        if (c < 0 || p < 0) return -1
        this[SONG + row * channels + ch] = c
        this[CHAIN + c * 32] = p
        return c
    }

    /** Puts a new phrase in a chain at [step], or at its end if that comes first, and moves the ones after it down. Gives its step, or -1 if the chain is full. */
    fun newPhrase(chain: Int, step: Int): Int {
        val had = steps(chain); val at = minOf(step, had.size)
        if (had.size == 16) return -1
        val p = freePhrase((had.getOrNull(at - 1) ?: had.lastOrNull() ?: -1) + 1); if (p < 0) return -1
        copy(CHAIN + (chain * 16 + at) * 2, CHAIN + (chain * 16 + at + 1) * 2, (15 - at) * 2)
        this[CHAIN + (chain * 16 + at) * 2] = p; this[CHAIN + (chain * 16 + at) * 2 + 1] = 0
        return at
    }

    /** Copies a phrase to a free number after its own, and gives that number. */
    fun copyPhrase(p: Int): Int {
        val to = freePhrase(p + 1); if (to < 0) return -1
        for ((a, n) in phrasePlaces) copy(a + p * n, a + to * n, n)
        setPhraseName(to, phraseName(p))
        return to
    }

    /** Copies a chain to a free number after its own. The copy plays the same phrases. */
    fun copyChain(c: Int): Int {
        val to = freeChain(c + 1); if (to < 0) return -1
        copy(CHAIN + c * 32, CHAIN + to * 32, 32)
        return to
    }

    /**
     * Gives chains and phrases new numbers in the order the song plays them. Each channel starts at a round hundred (in hexadecimal), so that a number
     * tells its channel. Nothing sounds different, and ones that the song doesn't play come last.
     */
    fun sortNumbers() {
        val rows = length()
        val chains = LinkedHashMap<Int, Int>(); val phrases = LinkedHashMap<Int, Int>()
        fun number(m: HashMap<Int, Int>, old: Int, from: Int) = m.getOrPut(old) { from }
        var nextChain = 0; var nextPhrase = 0
        fun chain(c: Int) {
            if (c !in chains) number(chains, c, nextChain++)
            for (k in 0..15) this[CHAIN + (c * 16 + k) * 2].let { if (it != NONE && it !in phrases) number(phrases, it, nextPhrase++) }
        }
        fun round(n: Int) = (n + 255) / 256 * 256
        for (c in 0 until channels) {
            nextChain = round(nextChain); nextPhrase = round(nextPhrase)
            for (r in 0 until rows) this[SONG + r * channels + c].let { if (it != NONE) chain(it) }
        }
        nextChain = round(nextChain); nextPhrase = round(nextPhrase)
        for (c in filled(CHAIN, 32, PHRASE)) if (c !in chains && !chainEmpty(c)) chain(c)
        for (p in written()) if (p !in phrases && !phraseEmpty(p)) number(phrases, p, nextPhrase++)
        if (nextChain > MANY || nextPhrase > MANY) return
        // Everything is read before anything is written.
        val oldChains = chains.keys.associateWith { c -> IntArray(32) { this[CHAIN + c * 32 + it] } }
        val oldPhrases = phrases.keys.associateWith { p -> phrasePlaces.map { (a, n) -> IntArray(n) { this[a + p * n + it] } } }
        val names = phrases.keys.associateWith { phraseName(it) }
        for (c in chains.keys) for (i in 0..31) this[CHAIN + c * 32 + i] = blank(CHAIN + i)
        for (p in phrases.keys) clearPhrase(p)
        for ((c, v) in oldChains) for (i in 0..31) this[CHAIN + chains[c]!! * 32 + i] = if (i % 2 == 0 && v[i] != NONE) phrases[v[i]]!! else v[i]
        for ((p, v) in oldPhrases) {
            val to = phrases[p]!!
            phrasePlaces.forEachIndexed { k, (a, n) -> for (i in 0 until n) this[a + to * n + i] = v[k][i] }
            setPhraseName(to, names[p]!!)
        }
        for (r in 0 until rows) for (c in 0 until channels) { val a = SONG + r * channels + c; if (this[a] != NONE) this[a] = chains[this[a]]!! }
    }

    // ---- files from before there was room for everything --------------------------------

    /** Puts a phrase or table command from an older file at [a]. There, 32 and more stopped a table, and tempos past 255 started again at 0. */
    protected fun oldCommand(a: Int, cmd: Int, v: Int) {
        if (cmd >= letters.length) return
        this[a] = cmd
        this[a + 1] = when (letters[cmd]) { 'A' -> if (v < 32) v else NONE; 'G' -> v and 31; 'T' -> if (v < 40) v + 256 else v; else -> v }
    }

    protected fun oldPhrase(p: Int, b: ByteArray, at: Int) {
        for (r in 0..15) {
            val a = PHRASE + (p * 16 + r) * 4; fun u(i: Int) = b[at + r * 4 + i].toInt() and 0xFF
            this[a] = u(0).let { if (it > NOTE_MAX) 0 else it }; this[a + 1] = u(1).let { if (it < 64) it else NONE }
            oldCommand(a + 2, u(2), u(3))
        }
    }

    protected fun oldTables(b: ByteArray, names: Int, tables: Int, grooves: Int) {
        fun u(i: Int) = b[i].toInt() and 0xFF
        for (i in 0 until 64) for (k in 0..4) this[INSTR_NAME + i * 8 + k] = u(names + i * 8 + k) and 127
        for (i in 0 until 32 * 16) {
            val a = TABLE + i * 6; val f = tables + i * 6
            this[a] = u(f); this[a + 1] = u(f + 1); oldCommand(a + 2, u(f + 2), u(f + 3)); oldCommand(a + 4, u(f + 4), u(f + 5))
        }
        for (i in 0 until 32 * 16) this[GROOVE + i] = u(grooves + i)
    }

    companion object {
        const val NONE = Cells.NONE
        const val MANY = Cells.MANY
        const val NOTE_MAX = 108
        /** How many instruments, tables and grooves there can be. */
        const val INSTRS = 1000
        const val TABLES = 1000
        const val GROOVES = 1000
        const val SLOWEST = 40
        const val FASTEST = 999

        const val TEMPO = 0
        const val TRANSPOSE = 1
        const val NAME = 16
        const val ROW_NAME = 256
        /** 16 steps of a phrase and how many semitones it moves. */
        const val CHAIN = ROW_NAME + MANY * 8
        /** 16 rows of a note, an instrument, a command and its value. */
        const val PHRASE = CHAIN + MANY * 32
        const val PHRASE_NAME = PHRASE + MANY * 64
        /** 16 rows of a volume, a transpose, and two commands with their values. */
        const val TABLE = PHRASE_NAME + MANY * 8
        const val GROOVE = TABLE + TABLES * 96
        const val INSTR_NAME = GROOVE + GROOVES * 16
        /** Up to here everything is the same for each system. Then come the instruments and what else one has, and last the song's rows. */
        const val INSTR = INSTR_NAME + INSTRS * 8
        /** Where the song's rows start. Each has a chain for every channel. */
        const val SONG = INSTR + 2_000_000

        /** What A holds when it stops a table. */
        const val STOP = NONE
    }
}
