package app.chiptune.tracker

/**
 * The FM chip of the Sega Genesis, one output sample at a time, driven through its registers. It follows ymfm by Aaron
 * Giles (BSD 3-Clause, see licenses/): the same tables, envelopes, LFO and 9-bit output with its step around zero. Unlike
 * ymfm, operator 1 starts and operator 3 hears its inputs one sample late, as on the chip. Nuked-OPN2, which copies the
 * chip's circuits, was the check for this.
 */
class Ym2612 {
    private val reg = IntArray(0x200)
    private val latch = IntArray(2)

    // For each operator: channel * 4 + the operator's number, 0 to 3.
    private val phase = IntArray(24)
    private val env = IntArray(24) { 0x3FF }
    private val state = IntArray(24) { RELEASE }
    private val inverted = BooleanArray(24)
    private val key = BooleanArray(24)
    private val wantKey = BooleanArray(24)
    private val late = BooleanArray(6)
    private val step = IntArray(24)
    private val detune = IntArray(24)
    private val multiple = IntArray(24)
    private val level = IntArray(24)
    private val sustain = IntArray(24)
    private val rates = IntArray(24 * 4)
    private val ssg = IntArray(24)
    private val trem = BooleanArray(24)

    // For each channel
    private val freq = IntArray(6) // block and frequency number
    private val algorithm = IntArray(6)
    private val feedback = IntArray(6)
    private val pms = IntArray(6)
    private val amShift = IntArray(6)
    private val last = IntArray(12) // what operator 1 put out, for its feedback
    private val op1 = IntArray(6)
    private val op2 = IntArray(6)
    private val changed = BooleanArray(6) { true }
    val left = BooleanArray(6) { true }
    val right = BooleanArray(6) { true }
    /** Each channel's output, 9 bits. */
    val out = IntArray(6)

    private var envCounter = 0
    private var lfoCounter = 0
    private var lfoAm = 0x3F
    var dacOn = false; private set
    private var dac = 0

    fun write(port: Int, r: Int, v: Int) {
        val at = port * 0x100 + r
        when {
            r in 0x20..0x2F -> if (port == 0) {
                reg[r] = v
                when (r) {
                    0x22 -> changed.fill(true)
                    0x28 -> if (v and 3 != 3) {
                        val c = (v and 3) + (if (v and 4 != 0) 3 else 0)
                        for (o in 0..3) wantKey[c * 4 + o] = v shr (4 + o) and 1 != 0
                    }
                    0x2A -> dac = ((v xor 0x80) shl 24 shr 24) * 2
                    0x2B -> dacOn = v and 0x80 != 0
                }
            }
            r and 3 == 3 -> {}
            r in 0xA0..0xA2 -> { reg[at] = v; reg[at + 4] = latch[port]; changed[port * 3 + (r and 3)] = true }
            r in 0xA4..0xA6 -> latch[port] = v and 0x3F
            r in 0x30..0x9F || r in 0xB0..0xB6 -> { reg[at] = v; changed[port * 3 + (r and 3)] = true }
        }
    }

    /** Works out what the registers mean for channel [c]. */
    private fun refresh(c: Int) {
        val base = (if (c > 2) 0x100 else 0) + c % 3
        val fb = reg[base + 0xB0]; val pan = reg[base + 0xB4]
        algorithm[c] = fb and 7; feedback[c] = fb shr 3 and 7
        left[c] = pan and 0x80 != 0; right[c] = pan and 0x40 != 0
        amShift[c] = (1 shl (pan shr 4 and 3 xor 3)) - 1
        pms[c] = pan and 7
        val f = (reg[base + 0xA4] and 0x3F shl 8) or reg[base + 0xA0]
        freq[c] = f
        val code = (f shr 10 and 15 shl 1) or (0xFE80 shr (f shr 7 and 15) and 1)
        for (o in 0..3) {
            val i = c * 4 + o; val a = base + SLOT[o]
            val x = reg[a + 0x30]
            val d = DETUNE[code * 4 + (x shr 4 and 3)]
            detune[i] = if (x and 0x40 != 0) -d else d
            multiple[i] = if (x and 15 == 0) 1 else (x and 15) * 2
            level[i] = reg[a + 0x40] and 127 shl 3
            val sl = reg[a + 0x80] shr 4
            sustain[i] = (if (sl == 15) 31 else sl) shl 5
            val scale = code shr (reg[a + 0x50] shr 6 xor 3)
            fun rate(raw: Int) = if (raw == 0) 0 else minOf(raw + scale, 63)
            rates[i * 4 + ATTACK] = rate((reg[a + 0x50] and 31) * 2)
            rates[i * 4 + DECAY] = rate((reg[a + 0x60] and 31) * 2)
            rates[i * 4 + SUSTAIN] = rate((reg[a + 0x70] and 31) * 2)
            rates[i * 4 + RELEASE] = rate((reg[a + 0x80] and 15) * 4 + 2)
            trem[i] = reg[a + 0x60] and 0x80 != 0
            ssg[i] = reg[a + 0x90] and 15
            step[i] = stepOf(c, i, 0)
        }
    }

    private fun stepOf(c: Int, i: Int, pm: Int): Int {
        val f = freq[c]
        var n = f and 0x7FF shl 1
        if (pms[c] != 0 && pm != 0) {
            val abs = if (pm < 0) -pm else pm
            val shifts = PM_SHIFTS[pms[c] * 8 + (abs and 7)]
            val bits = f shr 4 and 127
            var adjust = (bits shr (shifts and 15)) + (bits shr (shifts shr 4))
            if (pms[c] > 5) adjust = adjust shl (pms[c] - 5)
            adjust = adjust shr 2
            n = (n + if (pm < 0) -adjust else adjust) and 0xFFF
        }
        val s = ((n shl (f shr 11 and 7) shr 2) + detune[i]) and 0x1FFFF
        return s * multiple[i] shr 1
    }

    /** Runs the chip for one sample, 24 of its own cycles. */
    fun clock() {
        for (c in 0..5) if (changed[c]) { changed[c] = false; refresh(c) }
        for (i in 0..23) {
            var want = wantKey[i]
            // The chip has passed operator 1 when it notices a key, and gets to it a sample after the others.
            if (i and 3 == 0) { val now = want; want = late[i shr 2]; late[i shr 2] = now }
            if (want == key[i]) continue
            key[i] = want
            if (want) startAttack(i, false)
            else if (state[i] != RELEASE) {
                state[i] = RELEASE
                if (inverted[i]) { env[i] = (0x200 - env[i]) and 0x3FF; inverted[i] = false }
            }
        }
        if (++envCounter and 3 == 3) envCounter++
        val pm = clockLfo()
        for (c in 0..5) {
            val moving = pm != 0 && pms[c] != 0
            for (o in 0..3) {
                val i = c * 4 + o
                if (ssg[i] and 8 != 0) clockSsg(i) else inverted[i] = false
                if (envCounter and 3 == 0) clockEnvelope(i, envCounter ushr 2)
                phase[i] += if (moving) stepOf(c, i, pm) else step[i]
            }
            out[c] = mix(c)
        }
    }

    private fun clockLfo(): Int {
        if (reg[0x22] and 8 == 0) { lfoCounter = 0; lfoAm = 0x3F; return 0 }
        val sub = lfoCounter++ and 0xFF
        val max = LFO_COUNT[reg[0x22] and 7]
        if (sub >= max) lfoCounter += 0x101 - sub
        lfoAm = lfoCounter shr 8 and 0x3F
        if (lfoCounter shr 14 and 1 == 0) lfoAm = lfoAm xor 0x3F
        var pm = lfoCounter shr 10 and 7
        if (lfoCounter shr 13 and 1 != 0) pm = pm xor 7
        return if (lfoCounter shr 14 and 1 != 0) -pm else pm
    }

    private fun startAttack(i: Int, again: Boolean) {
        if (state[i] == ATTACK) return
        state[i] = ATTACK
        if (!again) { inverted[i] = ssg[i] and 12 == 12; phase[i] = 0 }
        if (rates[i * 4 + ATTACK] >= 62) env[i] = 0
    }

    /** The envelopes that repeat or turn around when they have run out. */
    private fun clockSsg(i: Int) {
        if (env[i] and 0x200 == 0) return
        val mode = ssg[i] and 7
        if (mode and 1 != 0) {
            inverted[i] = (mode shr 2 xor (mode shr 1)) and 1 != 0
            if (state[i] != ATTACK) env[i] = if (inverted[i]) 0x200 else 0x3FF
        } else {
            if (mode and 2 != 0) inverted[i] = !inverted[i]
            if (state[i] == DECAY || state[i] == SUSTAIN) startAttack(i, true)
            if (mode and 2 == 0) phase[i] = 0
        }
        if (state[i] == RELEASE) env[i] = 0x3FF
    }

    private fun clockEnvelope(i: Int, count: Int) {
        if (state[i] == ATTACK && env[i] == 0) state[i] = DECAY
        if (state[i] == DECAY && env[i] >= sustain[i]) state[i] = SUSTAIN
        val rate = rates[i * 4 + state[i]]
        val shift = rate shr 2
        val n = count shl shift
        if (n and 0x7FF != 0) return
        val add = INCREMENT[rate] ushr ((n ushr (if (shift <= 11) 11 else shift) and 7) * 4) and 15
        if (state[i] == ATTACK) { if (rate < 62) env[i] += (env[i].inv() * add) shr 4 }
        else {
            if (ssg[i] and 8 == 0) env[i] += add else if (env[i] < 0x200) env[i] += 4 * add
            if (env[i] >= 0x400) env[i] = 0x3FF
        }
    }

    /** How far operator [i] is turned down now, 0 to 1023 in steps of 3/32 dB. */
    fun attenuation(i: Int, am: Int = 0): Int {
        var a = env[i]
        if (inverted[i]) a = (0x200 - a) and 0x3FF
        if (trem[i]) a += am
        return minOf(a + level[i], 0x3FF)
    }

    private fun volume(i: Int, mod: Int, am: Int): Int {
        val p = (phase[i] shr 10) + mod
        val a = SIN[p and 0x1FF] + (attenuation(i, am) shl 2)
        val v = POWER[a and 0xFF] shr (a shr 8)
        return if (p and 0x200 != 0) -v else v
    }

    private fun mix(c: Int): Int {
        val i = c * 4
        val am = lfoAm shl 1 shr amShift[c]
        val fb = feedback[c]
        val self = if (fb == 0) 0 else (last[c * 2] + last[c * 2 + 1]) shr (10 - fb)
        val was1 = op1[c]; val was2 = op2[c]
        val o1 = volume(i, self, am)
        last[c * 2] = last[c * 2 + 1]; last[c * 2 + 1] = o1
        // The chip works out operator 3 before operator 2, so what goes into 3 is a sample old.
        val alg = algorithm[c]
        val o3 = volume(i + 2, when (alg) { 0, 2 -> was2; 1 -> was1 + was2; 5 -> was1; else -> 0 } shr 1, am)
        val o2 = volume(i + 1, if (alg == 0 || alg in 3..6) o1 shr 1 else 0, am)
        val o4 = volume(i + 3, when (alg) { 0, 1, 4 -> o3; 2 -> o1 + o3; 3 -> was2 + o3; 5 -> o1; else -> 0 } shr 1, am)
        op1[c] = o1; op2[c] = o2
        var s = o4 shr 5
        if (alg == 7) s = clip(s + (o1 shr 5))
        if (alg >= 4) s = clip(s + (o2 shr 5))
        if (alg >= 5) s = clip(s + (o3 shr 5))
        return s
    }

    private fun clip(v: Int) = if (v > 255) 255 else if (v < -256) -256 else v

    /**
     * What channel [c] adds to a side. The chip's converter has a step around zero, which roughens quiet sounds, and on
     * a side where the channel is off it still lets the sign through.
     */
    fun heard(c: Int, on: Boolean): Int {
        val v = if (c == 5 && dacOn) dac else out[c]
        return if (on) (if (v < 0) v - 3 else v + 4) else if (v < 0) -4 else 4
    }

    companion object {
        /** The clock of a Genesis in America and Japan, divided as the chip does. */
        const val CLOCK = 7670454.0
        const val RATE = CLOCK / 144
        private const val ATTACK = 0
        private const val DECAY = 1
        private const val SUSTAIN = 2
        private const val RELEASE = 3
        /** Where operators 1 to 4 have their registers. */
        val SLOT = intArrayOf(0, 8, 4, 12)
        private val LFO_COUNT = intArrayOf(109, 78, 72, 68, 63, 45, 9, 6)

        // Both tables follow from the formulas behind the chip's ROMs.
        private val SIN = IntArray(512) {
            val x = if (it > 255) 511 - it else it
            Math.round(-Math.log(Math.sin((x * 2 + 1) * Math.PI / 1024)) / Math.log(2.0) * 256).toInt()
        }
        private val POWER = IntArray(256) { (Math.round((Math.pow(2.0, (255 - it) / 256.0) - 1) * 1024).toInt() or 0x400) shl 2 }

        private val DETUNE = intArrayOf(0, 0, 1, 2, 0, 0, 1, 2, 0, 0, 1, 2, 0, 0, 1, 2, 0, 1, 2, 2, 0, 1, 2, 3, 0, 1, 2, 3, 0, 1, 2, 3,
            0, 1, 2, 4, 0, 1, 3, 4, 0, 1, 3, 4, 0, 1, 3, 5, 0, 2, 4, 5, 0, 2, 4, 6, 0, 2, 4, 6, 0, 2, 5, 7,
            0, 2, 5, 8, 0, 3, 6, 8, 0, 3, 6, 9, 0, 3, 7, 10, 0, 4, 8, 11, 0, 4, 8, 12, 0, 4, 9, 13, 0, 5, 10, 14,
            0, 5, 11, 16, 0, 6, 12, 17, 0, 6, 13, 19, 0, 7, 14, 20, 0, 8, 16, 22, 0, 8, 16, 22, 0, 8, 16, 22, 0, 8, 16, 22)

        private val PM_SHIFTS = intArrayOf(
            0x77, 0x77, 0x77, 0x77, 0x77, 0x77, 0x77, 0x77, 0x77, 0x77, 0x77, 0x77, 0x72, 0x72, 0x72, 0x72,
            0x77, 0x77, 0x77, 0x72, 0x72, 0x72, 0x17, 0x17, 0x77, 0x77, 0x72, 0x72, 0x17, 0x17, 0x12, 0x12,
            0x77, 0x77, 0x72, 0x17, 0x17, 0x17, 0x12, 0x07, 0x77, 0x77, 0x17, 0x12, 0x07, 0x07, 0x02, 0x01,
            0x77, 0x77, 0x17, 0x12, 0x07, 0x07, 0x02, 0x01, 0x77, 0x77, 0x17, 0x12, 0x07, 0x07, 0x02, 0x01)

        /** How much an envelope moves in each of eight steps, one hex digit for a step, for each rate. */
        private val INCREMENT = IntArray(64) {
            val s = when {
                it < 2 -> "00000000"
                it < 4 -> "10101010"
                it < 6 -> "10101010"
                it < 8 -> "11101110"
                it < 48 -> arrayOf("10101010", "10111010", "11101110", "11111110")[it and 3]
                it < 60 -> {
                    val lo = 1 shl (it / 4 - 12); val hi = lo * 2
                    arrayOf("LLLLLLLL", "HLLLHLLL", "HLHLHLHL", "HHHLHHHL")[it and 3].replace("L", "$lo").replace("H", "$hi")
                }
                else -> "88888888"
            }
            s.toLong(16).toInt()
        }
    }
}
