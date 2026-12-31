package app.chiptune.tracker

/** The picture that a tracker draws itself on, 178 by 200 pixels unless it asks for another size, with its own 5x7 font. */
class Pixels(val w: Int = W, val h: Int = H) {
    val px = IntArray(w * h)

    fun rect(x: Int, y: Int, width: Int, height: Int, c: Int) {
        for (j in y.coerceAtLeast(0) until (y + height).coerceAtMost(h))
            for (i in x.coerceAtLeast(0) until (x + width).coerceAtMost(w)) px[j * w + i] = c
    }

    /** Draws text at a character cell: 22 columns of 8 pixels, 20 rows of 10 pixels. */
    fun text(col: Int, row: Int, s: String, fg: Int, bg: Int? = null) {
        if (bg != null) rect(col * CW - 1, row * CH, s.length * CW + 1, CH, bg)
        textAt(col * CW, row * CH, s, fg)
    }

    fun textAt(x: Int, y: Int, s: String, fg: Int, step: Int = CW) = s.forEachIndexed { i, c -> glyph(x + i * step + 1, y + 1, c, fg) }

    private fun glyph(x: Int, y: Int, c: Char, fg: Int) {
        val g = c.code - 32
        if (g !in 0..63) return
        for (i in 0 until 5) for (j in 0 until 8)
            if (bit(g, i, j) && x + i < w && y + j < h) px[(y + j) * w + x + i] = fg
    }

    companion object {
        const val W = 178
        const val H = 200
        const val CW = 8
        const val CH = 10

        /**
         * Five column bytes for each character from space to underscore, lowest bit on top. From the Adafruit GFX
         * Library, Copyright (c) 2012 Adafruit Industries, BSD 2-Clause (see licenses/).
         */
        private const val FONT =
            "000000000000005F00000007000700147F147F14242A7F2A12231308646236495620500008070300001C2241000041221C00" +
            "2A1C7F1C2A08083E08080080703000080808080800006060002010080402" +
            "3E5149453E00427F400072494949462141494D331814127F1027454545393C4A49493141211109073649494936464949291E" +
            "0000140000004034000000081422411414141414004122140802015909063E415D594E" +
            "7C1211127C7F494949363E414141227F4141413E7F494949417F090909013E414151737F0808087F00417F41002040413F01" +
            "7F081422417F404040407F021C027F7F0408107F3E4141413E7F090909063E4151215E7F09192946264949493203017F0103" +
            "3F4040403F1F2040201F3F4038403F63140814630304780403615949" + "4D43" +
            "007F4141410204081020004141417F04020102044040404040"

        private val COLUMNS = IntArray(FONT.length / 2) { FONT.substring(it * 2, it * 2 + 2).toInt(16) }

        fun bit(glyph: Int, col: Int, row: Int) = (COLUMNS[glyph * 5 + col] shr row) and 1 != 0
    }
}
