package app.chiptune.tracker

import app.chiptune.tracker.Cells.Companion.NONE

/** The list of a song's phrases, or patterns on the NES, one channel at a time. All trackers show the same one. */
class PhraseList(private val from: Source) {
    interface Source {
        val channelNames: Array<String>
        /** What the list holds: PHRASES or PATTERNS. */
        val title: String
        /** What a row of the song is called: ROW or FRAME. */
        val rowWord: String
        fun parts(ch: Int): List<Part>
        /** The ones that the song doesn't play. */
        fun spare(): List<Part>
        fun partName(row: Int): String
        fun nameOf(p: Part): String
        /** The notes of 16 rows, 0 for none, for the small picture. */
        fun notes(p: Part): IntArray
        fun sounding(p: Part): Boolean
    }

    private class Line(val part: Part?, val text: String, val right: String)

    var ch = 0; private set
    private var lines: List<Line> = emptyList()
    private var at = 0
    private var top = 0
    private var total = 0
    private val pages get() = from.channelNames.size + 1
    val here: Part? get() = lines.getOrNull(at)?.part
    val onSpare get() = ch == from.channelNames.size

    /** Shows a channel, with the cursor on phrase [number] where song row [row] plays it, if it is there. */
    fun open(channel: Int, number: Int = -1, row: Int = -1) {
        ch = channel.mod(pages)
        val parts = if (onSpare) from.spare() else from.parts(ch)
        total = parts.size
        val l = ArrayList<Line>(); var last = -2
        for (p in parts) {
            if (p.row != last) {
                last = p.row
                if (p.row >= 0) l += Line(null, "${from.rowWord} ${Values.number(p.row)} ${from.partName(p.row)}", if (p.chain != NONE) "CHAIN ${Values.number(p.chain)}" else "")
            }
            l += Line(p, "", "")
        }
        lines = l
        at = l.indices.filter { l[it].part?.number == number }.minByOrNull { Math.abs(l[it].part!!.row - row) } ?: l.indexOfFirst { it.part != null }.coerceAtLeast(0)
        top = (at - 7).coerceIn(0, (l.size - ROWS).coerceAtLeast(0))
    }

    fun move(dx: Int, dy: Int) {
        if (dx != 0) return open(ch + dx)
        if (dy == 0) return
        var i = at + dy
        while (i in lines.indices && lines[i].part == null) i += dy
        if (i in lines.indices) at = i
        show()
    }

    private fun show() {
        // The line above a first phrase says where it is, so it stays in sight.
        top = top.coerceIn((at - ROWS + 1).coerceAtLeast(0), if (at > 0 && lines[at - 1].part == null) at - 1 else at)
    }

    /** To the next place in the song. */
    fun jump(dx: Int, dy: Int) {
        if (dy == 0) return move(dx, 0)
        var i = at + dy
        if (dy < 0) while (i > 0 && lines[i].part != null) i--
        while (i in lines.indices && lines[i].part != null) i += dy
        if (dy < 0) { i--; while (i > 0 && lines[i].part != null) i-- }
        i = i.coerceIn(0, (lines.size - 1).coerceAtLeast(0))
        while (i < lines.size - 1 && lines[i].part == null) i++
        if (lines.getOrNull(i)?.part != null) at = i
        show()
    }

    fun scroll(rows: Int) {
        top = (top + rows).coerceIn(0, (lines.size - ROWS).coerceAtLeast(0))
        while (at < top || lines.getOrNull(at)?.part == null) { if (at >= lines.size - 1) break; at++ }
        while (at > top + ROWS - 1) at--
        if (lines.getOrNull(at)?.part == null && at > top) at--
    }

    /** True when the tap was on the phrase that the cursor is on already. */
    fun tap(x: Int, y: Int): Boolean {
        val r = y / Pixels.CH
        if (r == 1) { open(x * pages / Pixels.W); return false }
        val i = top + r - 2
        if (r !in 2 until 2 + ROWS || lines.getOrNull(i)?.part == null) return false
        if (i == at) return true
        at = i
        return false
    }

    fun draw(p: Pixels, t: Tracker.Theme) {
        p.text(0, 0, if (onSpare) "NOT IN THE SONG" else from.title, t.accent)
        "$total".let { p.textAt(Pixels.W - it.length * 8 - 2, 0, it, t.dim) }
        val wide = Pixels.W / pages
        for (i in 0 until pages) {
            val s = if (i == pages - 1) (if (wide < 20) "--" else "REST") else from.channelNames[i].let { if (wide < 20) it.take(1) + it.takeLast(if (it.last().isDigit()) 1 else 0) + (if (it.last().isDigit()) "" else it.drop(1).take(1)) else it }
            if (i == ch) p.rect(i * wide, 10, wide - 1, 10, t.accent)
            p.textAt(i * wide + 1, 10, s, if (i == ch) t.bg else t.dim, Values.spread(s, wide - 2))
        }
        if (lines.isEmpty()) p.text(0, 4, if (onSpare) "EVERYTHING IS IN USE" else "NOTHING HERE YET", t.dim)
        for (i in 0 until ROWS) {
            val l = lines.getOrNull(top + i) ?: break; val y = (i + 2) * 10
            val q = l.part
            if (q == null) {
                p.rect(0, y, Pixels.W, 10, t.stripe)
                p.textAt(0, y, l.text, t.fg, Values.spread(l.text, 118)); p.textAt(Pixels.W - l.right.length * 6 - 2, y, l.right, t.dim, 6)
                continue
            }
            val on = top + i == at
            val n = Values.number(q.number)
            if (on) p.rect(7, y, 32, 10, t.accent)
            p.textAt(8, y, n, if (on) t.bg else t.fg, Values.spread(n, 30))
            if (from.sounding(q)) for (k in 0..3) p.rect(1 + k, y + 1 + k, 1, 7 - k * 2, t.accent)
            picture(p, t, 44, y + 1, from.notes(q))
            from.nameOf(q).let { p.textAt(98, y, it, t.fg, 7) }
            if (q.uses > 1) "${q.uses}X".let { p.textAt(Pixels.W - it.length * 6 - 2, y, it, t.dim, 6) }
        }
    }

    /** The notes as strokes, high ones above low ones. */
    private fun picture(p: Pixels, t: Tracker.Theme, x: Int, y: Int, notes: IntArray) {
        p.rect(x, y, 48, 8, t.stripe)
        val heard = notes.filter { it > 0 }; if (heard.isEmpty()) return
        val low = heard.min(); val high = heard.max()
        notes.forEachIndexed { i, n -> if (n > 0) p.rect(x + i * 3, y + if (high == low) 3 else 6 - (n - low) * 6 / (high - low), 3, 2, t.fg) }
    }

    companion object { private const val ROWS = 16 }
}

/** The phrases of a song made of chains. */
class ChainPhrases(private val song: ChainSong, override val channelNames: Array<String>, private val playing: (Part) -> Boolean) : PhraseList.Source {
    override val title = "PHRASES"
    override val rowWord = "ROW"
    override fun parts(ch: Int) = song.parts(ch)
    override fun spare() = song.spare()
    override fun partName(row: Int) = song.partName(row)
    override fun nameOf(p: Part) = song.phraseName(p.number)
    override fun notes(p: Part) = IntArray(16) { song[ChainSong.PHRASE + (p.number * 16 + it) * 4] }
    override fun sounding(p: Part) = playing(p)
}
