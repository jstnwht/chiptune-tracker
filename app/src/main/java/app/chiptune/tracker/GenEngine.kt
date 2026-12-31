package app.chiptune.tracker

import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import app.chiptune.tracker.GenSong.Companion as S

/** The Genesis's second chip, an SN76489 as Sega built it: three squares and a noise, one tick of its clock / 16 at a time. */
class Psg {
    private val period = IntArray(4) { 1023 }
    private val count = IntArray(4)
    private val high = BooleanArray(4)
    private val volume = DoubleArray(4)
    private val gain = DoubleArray(4)
    private var lfsr = 0x8000
    private var white = true
    private var follow = false // the noise runs at the third square's pitch

    fun tone(c: Int, p: Int) { period[c] = p; if (c == 2 && follow) period[3] = p }
    /** [v] is 0 to 15, in steps of 2 dB. */
    fun volume(c: Int, v: Int) { volume[c] = if (v == 0) 0.0 else 10.0.pow(-(15 - v) / 10.0) }
    /** Rates 0 to 2 are the chip's own, from fast to slow, and 3 is the pitch of the third square. */
    fun noise(white: Boolean, rate: Int) {
        this.white = white; follow = rate == 3
        period[3] = if (follow) period[2] else 0x10 shl rate
    }
    /** The chip starts its noise over whenever its noise register is written. */
    fun restartNoise() { lfsr = 0x8000 }

    fun clock(): Double {
        var sum = 0.0
        for (c in 0..3) {
            if (--count[c] <= 0) {
                count[c] = period[c]
                high[c] = !high[c]
                if (c == 3 && high[c]) {
                    val fb = if (white) (lfsr xor (lfsr shr 3)) and 1 else lfsr and 1
                    lfsr = (lfsr shr 1) or (fb shl 15)
                }
            }
            gain[c] += (volume[c] - gain[c]) * SMOOTH
            // A period of 0 or 1 holds the output still.
            sum += if (if (c == 3) lfsr and 1 != 0 else high[c] || period[c] < 2) gain[c] else -gain[c]
        }
        return sum
    }

    companion object {
        const val RATE = Ym2612.CLOCK * 7 / 15 / 16
        /** Rounds off the click of a volume change, in about a third of a millisecond. */
        private const val SMOOTH = 0.013
    }
}

/**
 * Brings a chip's own sample rate to the phone's. [hold] adds the slight loss of highs that comes from the chip holding
 * each sample until the next.
 */
class Resampler(from: Double, to: Double, hold: Boolean) {
    private val step = from / to
    private val half = (10 * maxOf(1.0, step)).toInt() + 1
    private val taps = half * 2
    private val kernel = Array(PHASES + 1) { ph ->
        val cut = 0.95 * minOf(1.0, 1 / step)
        fun h(x: Double): Double {
            if (abs(x) >= half) return 0.0
            val s = if (abs(x) < 1e-9) cut else sin(PI * x * cut) / (PI * x)
            val w = x / half
            return s * (0.42 + 0.5 * kotlin.math.cos(PI * w) + 0.08 * kotlin.math.cos(2 * PI * w))
        }
        val k = DoubleArray(taps) { val x = it - half + 1 - ph / PHASES.toDouble(); if (hold) (h(x - 0.4) + h(x - 0.2) + h(x) + h(x + 0.2) + h(x + 0.4)) / 5 else h(x) }
        val sum = k.sum(); DoubleArray(taps) { k[it] / sum }
    }
    private val buf = DoubleArray(taps * 2)
    private var at = 0
    private var pos = 0.0

    /** How many samples to [push] before the next [pull]. */
    fun need(): Int { pos += step; val n = pos.toInt(); pos -= n; return n }
    fun push(x: Double) { buf[at] = x; buf[at + taps] = x; if (++at == taps) at = 0 }
    fun pull(): Double {
        val k = kernel[(pos * PHASES).roundToInt()]; var s = 0.0
        for (i in 0 until taps) s += buf[at + i] * k[i]
        return s
    }

    private companion object { const val PHASES = 256 }
}

/** Sequencer of the Genesis tracker and its two sound chips. The sequencer works like the one in [Engine]. */
class GenEngine(val song: GenSong, private val rate: Int, seed: Long = System.nanoTime()) : Sound {
    val voices = Array(S.CHANNELS) { Voice(it) }
    @Volatile var mode = Engine.Mode.STOP; private set
    override val playing get() = mode != Engine.Mode.STOP
    /** True once every playing channel has wrapped around, which marks the end of a song. */
    @Volatile var finished = false; private set
    val mute = BooleanArray(S.CHANNELS)
    private var stopAtEnd = false

    private val events = ConcurrentLinkedQueue<() -> Unit>()
    private val rnd = java.util.Random(seed)
    private var bpm = 128
    private var toTick = 0.0
    private var toCtl = 0.0
    private var ctlCount = 0

    private val fm = Ym2612()
    private val psg = Psg()
    private val fmL = Resampler(Ym2612.RATE, rate.toDouble(), true)
    private val fmR = Resampler(Ym2612.RATE, rate.toDouble(), true)
    private val psgOut = Resampler(Psg.RATE, rate.toDouble(), false)
    private val shadow = IntArray(0x200) { -1 }
    private var keysOn = 0 // channels whose key goes down one sample from now

    // Drum samples go into the FM chip's converter in place of its sixth channel.
    private var sample: FloatArray? = null
    private var samplePos = 0.0
    private var sampleStep = 0.0
    private var sampleVol = 15

    private val dcCoef = 1 - 2 * PI * 12 / rate
    private val softness = 1 - exp(-2 * PI * 3390 / rate)
    private var dcL = 0.0; private var dcR = 0.0
    private var inL = 0.0; private var inR = 0.0
    private var lowL = 0.0; private var lowR = 0.0

    init {
        for (c in 0..5) { pan(c, 3, 0, 0); for (o in 0..3) { op(c, o, 0x40, 127); op(c, o, 0x80, 0xFF) } }
        resetSettings()
    }

    fun post(e: () -> Unit) { events.add(e) }

    private fun resetSettings() { bpm = song.bpm; lfo(song[S.LFO]) }

    // ---- the FM chip's registers ---------------------------------------------------------

    private fun write(port: Int, r: Int, v: Int) {
        if (shadow[port * 256 + r] == v) return
        shadow[port * 256 + r] = v
        fm.write(port, r, v)
    }
    private fun op(c: Int, o: Int, r: Int, v: Int) = write(c / 3, r + Ym2612.SLOT[o] + c % 3, v)
    private fun pan(c: Int, sides: Int, ams: Int, pms: Int) =
        write(c / 3, 0xB4 + c % 3, (sides and 1 shl 7) or (sides and 2 shl 5) or (ams shl 4) or pms)
    private fun key(c: Int, on: Boolean) { fm.write(0, 0x28, (if (on) 0xF0 else 0) or (c / 3 shl 2) or c % 3) }
    private fun lfo(v: Int) = write(0, 0x22, if (v in 1..8) 7 + v else 0)

    /** Sets a channel's pitch. The chip knows eight octaves with 2048 steps in each. */
    private fun pitch(c: Int, hz: Double) {
        var n = hz * (1 shl 21) / Ym2612.RATE; var block = 0
        while (n > 1287 && block < 7) { n /= 2; block++ }
        val f = n.roundToInt().coerceIn(0, 2047)
        val hi = (block shl 3) or (f shr 8); val at = c / 3 * 256 + 0xA0 + c % 3
        if (shadow[at] == f and 255 && shadow[at + 4] == hi) return
        shadow[at] = f and 255; shadow[at + 4] = hi
        fm.write(c / 3, 0xA4 + c % 3, hi); fm.write(c / 3, 0xA0 + c % 3, f and 255)
    }

    // ---- transport ----------------------------------------------------------------------

    fun playSong(row: Int) = post {
        begin(Engine.Mode.SONG)
        for (v in voices) {
            v.songRow = row
            v.playing = song[S.SONG + row * S.CHANNELS + v.ch] != S.NONE && v.enterSongRow(row)
        }
        if (voices.none { it.playing }) halt()
    }

    fun playChain(ch: Int, chain: Int) = post {
        begin(Engine.Mode.CHAIN)
        val v = voices[ch]
        v.chain = chain; v.chainRow = 0
        v.playing = v.loadPhrase()
        if (!v.playing) halt()
    }

    fun playPhrase(ch: Int, phrase: Int, transpose: Int) = post {
        begin(Engine.Mode.PHRASE)
        val v = voices[ch]
        v.phrase = phrase; v.chainTsp = transpose; v.playing = true
    }

    override fun stop() = post { halt() }

    private fun begin(m: Engine.Mode) {
        halt()
        resetSettings()
        for (v in voices) v.resetSequence()
        finished = false
        toTick = 0.0
        mode = m
    }

    private fun halt() {
        mode = Engine.Mode.STOP
        for (v in voices) { v.playing = false; v.silence() }
    }

    /** Plays one phrase row by itself, for hearing notes while editing. */
    fun preview(ch: Int, note: Int, instr: Int) = post {
        if (mode == Engine.Mode.STOP) {
            resetSettings()
            voices[ch].preview(note, instr)
            voices[ch].apply()
        }
    }

    fun previewOff(ch: Int) = post { if (mode == Engine.Mode.STOP) voices[ch].noteOff() }

    // ---- audio --------------------------------------------------------------------------

    override fun render(out: ShortArray, frames: Int) {
        while (true) (events.poll() ?: break)()
        for (i in 0 until frames) {
            if (toTick <= 0) { tick(); toTick += rate * 2.5 / bpm }
            if (toCtl <= 0) { control(); toCtl += rate / Engine.CTL.toDouble() }
            toTick--; toCtl--
            for (k in 0 until fmL.need()) chipSample()
            fmR.need()
            for (k in 0 until psgOut.need()) psgOut.push(psg.clock())
            val p = psgOut.pull() * PSG_GAIN
            var l = fmL.pull() * FM_GAIN + p; var r = fmR.pull() * FM_GAIN + p
            if (song[S.MODEL] == 1) { lowL += (l - lowL) * softness; lowR += (r - lowR) * softness; l = lowL; r = lowR }
            else { lowL = l; lowR = r }
            dcL = l - inL + dcCoef * dcL; inL = l
            dcR = r - inR + dcCoef * dcR; inR = r
            out[i * 2] = toShort(dcL); out[i * 2 + 1] = toShort(dcR)
        }
    }

    private fun chipSample() {
        sample?.let { s ->
            val i = samplePos.toInt()
            samplePos += sampleStep
            if (i < s.size) fm.write(0, 0x2A, 128 + (s[i] * VOLUME[sampleVol] * 127).roundToInt())
            else { fm.write(0, 0x2A, 128); sample = null; voices[5].ended() }
        }
        fm.clock()
        if (keysOn != 0) { for (c in 0..5) if (keysOn shr c and 1 != 0) key(c, true); keysOn = 0 }
        var l = 0; var r = 0
        for (c in 0..5) if (mute[c]) { l += 4; r += 4 } else { l += fm.heard(c, fm.left[c]); r += fm.heard(c, fm.right[c]) }
        fmL.push(l.toDouble()); fmR.push(r.toDouble())
    }

    private fun toShort(x: Double): Short {
        // Straight up to 0.8, then rounded off so that loud mixes do not crackle.
        val a = abs(x)
        val y = if (a < 0.8) a else 0.8 + 0.2 * (1 - 1 / (1 + (a - 0.8) * 5))
        return ((if (x < 0) -y else y) * 32000).roundToInt().toShort()
    }

    private fun tick() {
        if (mode != Engine.Mode.STOP) {
            for (v in voices) if (v.playing) v.sequenceTick()
            if (mode != Engine.Mode.STOP) {
                if (voices.none { it.playing }) { finished = true; halt() }
                else if (voices.all { !it.playing || it.wrapped }) {
                    finished = true
                    if (stopAtEnd) halt()
                }
            }
        }
        for (v in voices) { v.soundTick(); v.apply() }
    }

    private fun control() {
        ctlCount++
        for (v in voices) v.control(ctlCount % (Engine.CTL / 64) == 0)
    }

    /** For tests: how loud the chip's operator is now, 0 to 1. */
    internal fun operatorLevel(c: Int, o: Int) = 10.0.pow(-fm.attenuation(c * 4 + o) * 0.09375 / 20)

    inner class Voice(val ch: Int) {
        // Where the sequencer is. The UI reads these to draw the play markers.
        @Volatile var playing = false
        @Volatile var songRow = 0
        @Volatile var chain = 0
        @Volatile var chainRow = 0
        @Volatile var phrase = 0
        @Volatile var phraseRow = 0
        @Volatile var shownNote = 0
        @Volatile var level = 0f
        @Volatile private var heard = 0

        /** The name of the note that sounds right now, slides and bends included, or nothing in silence. */
        fun soundingNote(): String = when {
            level <= 0.02f || mute[ch] || shownNote == 0 -> ""
            type == S.T_KIT -> Kit.NAMES[(shownNote - 1).mod(16)]
            else -> S.noteName(heard)
        }

        var chainTsp = 0
        var wrapped = false
        private var nextRow = 0
        private var ticksLeft = 0
        private var groove = 0
        private var groovePos = 0
        private var delay = -1
        private var delayNote = 0
        private var delayInstr = 0
        private var lastCmd = 0
        private var lastVal = 0

        // The sounding note.
        private var type = S.channelType(ch)
        private var ia = S.INSTR
        private var curInstr = S.NONE
        private var on = false
        private var note = 0.0
        private var slideFrom = 0.0
        private var slidePos = 1.0
        private var slideStep = 0.0
        private var bend = 0.0
        private var bendRate = 0.0
        private var fine = 0.0
        private var vibSpeed = 0
        private var vibDepth = 0
        private var vibPhase = 0.0
        private var chord = 0
        private var chordStep = 0
        private var vol = 0
        private var env = 0
        private var envCount = 0
        private var pan = 3
        private var kill = -1
        private var length = 0
        private var retrig = 0
        private var retrigCount = 0
        private var retrigVol = 0

        // What commands have changed on the instrument, until the next note
        private var alg = 0
        private var fb = 0
        private var ams = 0
        private var pms = 0
        private var bright = 0
        private val opLevel = IntArray(4)
        private val opMult = IntArray(4)
        private var metal = false
        private var speed = 8

        // Table
        private var table = S.NONE
        private var tableRow = 0
        private var tableCount = 0
        private var tableTsp = 0
        private var tableGroove = -1
        private var tableGroovePos = 0
        private val hops = IntArray(16)
        private var stepRow = 0

        fun resetSequence() {
            wrapped = false; nextRow = 0; ticksLeft = 0; groove = 0; groovePos = 0
            delay = -1; chainTsp = 0; chainRow = 0; phraseRow = 0; lastCmd = 0
            curInstr = S.NONE; note = 0.0; shownNote = 0; stepRow = 0; pan = 3
        }

        /** Lets go of the note. On FM its release still sounds. */
        fun noteOff() {
            on = false; kill = -1; retrig = 0; delay = -1; table = S.NONE
            if (ch < 6) { key(ch, false); keysOn = keysOn and (1 shl ch).inv(); if (type == S.T_KIT) { sample = null; fm.write(0, 0x2A, 128) } }
            else psg.volume(ch - 6, 0)
            if (type != S.T_FM) level = 0f
        }

        /** Ends the note and its release. */
        fun silence() {
            noteOff()
            if (ch < 6) for (o in 0..3) op(ch, o, 0x80, 0xFF)
            level = 0f
        }

        /** The drum sample has run out. */
        fun ended() { on = false; level = 0f }

        // ---- sequencer ------------------------------------------------------------------

        fun loadPhrase(): Boolean {
            if (chain == S.NONE || chainRow > 15) return false
            val a = S.CHAIN + (chain * 16 + chainRow) * 2
            val p = song[a]
            if (p == S.NONE) return false
            phrase = p; chainTsp = song.signed(a + 1)
            return true
        }

        /** Enters the first playable chain at or after [row], looping back at the end of a block. */
        fun enterSongRow(row: Int): Boolean {
            var r = row
            for (guard in 0..ChainSong.MANY) {
                if (r >= ChainSong.MANY || song[S.SONG + r * S.CHANNELS + ch] == S.NONE) {
                    wrapped = true
                    r--
                    while (r >= 0 && song[S.SONG + r * S.CHANNELS + ch] != S.NONE) r--
                    r++
                    if (r >= ChainSong.MANY || song[S.SONG + r * S.CHANNELS + ch] == S.NONE) return false
                }
                songRow = r; chainRow = 0; chain = song[S.SONG + r * S.CHANNELS + ch]
                if (loadPhrase()) return true
                r++
            }
            return false
        }

        private fun nextPhrase(): Boolean {
            if (mode == Engine.Mode.PHRASE) { wrapped = true; return true }
            chainRow++
            if (loadPhrase()) return true
            chainRow = 0
            if (mode == Engine.Mode.CHAIN) { wrapped = true; return loadPhrase() }
            return enterSongRow(songRow + 1)
        }

        fun sequenceTick() {
            if (ticksLeft <= 0) stepRow()
            ticksLeft--
        }

        private fun stepRow() {
            var a = 0
            for (guard in 0..16) {
                if (nextRow > 15) {
                    nextRow = 0
                    if (!nextPhrase()) { playing = false; silence(); return }
                }
                a = S.phrase(phrase, nextRow)
                if (song[a + 2] != HOP) break
                val x = song[a + 3]
                if (x == 0xFF) { playing = false; silence(); return }
                // A hop takes no time of its own: x=0 goes on to the next phrase.
                if (x < 16 && !nextPhrase()) { playing = false; silence(); return }
                nextRow = x and 15
            }
            phraseRow = nextRow++
            ticksLeft = grooveTicks()

            val n = song[a]; val ins = song[a + 1]; val cmd = song[a + 2]; val v = song[a + 3]
            delay = -1
            when (cmd) {
                DELAY -> if (v > 0 && (n != 0 || ins != S.NONE)) {
                    delay = v; delayNote = n; delayInstr = ins; return
                }
                MAYBE -> if (rnd.nextInt(16) >= (v shr 4) + (if (v shr 4 == 15) 1 else 0)) return
                SLIDE -> if (n != 0 && on) {
                    val from = pitchNow()
                    note = transposed(n)
                    shownNote = n
                    if (ins != S.NONE) curInstr = ins
                    slide(from, v)
                    remember(cmd, v)
                    return
                }
            }
            if (n != 0) trigger(n, if (ins == S.NONE) curInstr else ins)
            else if (ins != S.NONE && ins != curInstr) curInstr = ins
            command(cmd, v, false)
        }

        private fun grooveTicks(): Int {
            val g = S.GROOVE + groove * 16
            if (groovePos > 15 || song[g + groovePos] == 0) groovePos = 0
            return song[g + groovePos++].coerceAtLeast(1)
        }

        private fun transposed(n: Int): Double {
            val follows = song[ia + S.I_TSP] != 0
            return (n + if (follows) chainTsp + song.signed(S.TRANSPOSE) else 0).toDouble()
        }

        fun preview(n: Int, ins: Int) {
            chainTsp = 0; pan = 3
            trigger(n, ins)
        }

        private fun trigger(n: Int, ins: Int) {
            val i = if (ins == S.NONE) 0 else ins
            // An instrument made for another channel stays silent, as the channel can't make its sound.
            if (!S.plays(ch, song.instrType(i))) { curInstr = i; shownNote = n; silence(); return }
            curInstr = i
            ia = S.INSTR + i * S.ISIZE
            type = song[ia + S.I_TYPE] and 3
            note = transposed(n)
            shownNote = n
            on = true
            slidePos = 1.0; bend = 0.0; bendRate = 0.0; chord = 0; chordStep = -1
            fine = song.signed(ia + S.I_FINE) / 128.0
            vibSpeed = song[ia + S.I_VIB] shr 4; vibDepth = song[ia + S.I_VIB] and 15; vibPhase = 0.0
            kill = -1; retrig = 0
            length = song[ia + S.I_LEN].let { if (it == 0) 0 else it + 1 }
            pan = song[ia + S.I_PAN] and 3
            alg = song[ia + S.I_ALG] and 7; fb = song[ia + S.I_FB] and 7
            ams = song[ia + S.I_AMS] and 3; pms = song[ia + S.I_PMS] and 7
            bright = 0
            for (o in 0..3) { opLevel[o] = song[ia + S.I_OP + o * S.OSIZE + S.O_LEVEL]; opMult[o] = song[ia + S.I_OP + o * S.OSIZE + S.O_MULT] }
            metal = song[ia + S.I_METAL] != 0; speed = song[ia + S.I_SPEED]
            startEnvelope(song[ia + S.I_ENV])
            restartSound()

            table = song[ia + S.I_TABLE]
            tableCount = 0; tableTsp = 0; tableGroove = -1
            hops.fill(0)
            // Table speed 0 moves the table one row for each note instead of over time.
            tableRow = if (song[ia + S.I_TBLSPD] == 0) stepRow++ and 15 else 0
        }

        private fun restartSound() {
            when (type) {
                S.T_FM -> {
                    if (ch == 5) { fm.write(0, 0x2B, 0); sample = null }
                    key(ch, false)
                    for (o in 0..3) {
                        val a = ia + S.I_OP + o * S.OSIZE
                        op(ch, o, 0x50, (song[a + S.O_KEY] and 3 shl 6) or (song[a + S.O_ATTACK] and 31))
                        op(ch, o, 0x60, (song[a + S.O_TREM] and 1 shl 7) or (song[a + S.O_DECAY] and 31))
                        op(ch, o, 0x70, song[a + S.O_FADE] and 31)
                        op(ch, o, 0x80, (15 - (song[a + S.O_SUSTAIN] and 15) shl 4) or (song[a + S.O_RELEASE] and 15))
                        op(ch, o, 0x90, song[a + S.O_LOOP].let { if (it == 0) 0 else 7 + it and 15 })
                    }
                    keysOn = keysOn or (1 shl ch)
                }
                S.T_KIT -> { fm.write(0, 0x2B, 0x80); samplePos = 0.0; sample = DRUMS[(note.toInt() - 1).mod(16)] }
                S.T_NOISE -> psg.restartNoise()
            }
        }

        private fun startEnvelope(e: Int) { vol = e shr 4; env = e and 15; envCount = 0 }

        private fun slide(from: Double, ticks: Int) {
            slideFrom = from; slidePos = 0.0; bend = 0.0; bendRate = 0.0
            // The slide length is in ticks; control() runs at CTL per second.
            slideStep = 1.0 / (ticks.coerceAtLeast(1) * 2.5 / bpm * Engine.CTL)
        }

        private fun remember(c: Int, v: Int) { lastCmd = c; lastVal = v }

        private fun command(c: Int, value: Int, inTable: Boolean) {
            // Most values are one or two digits. A table, a groove and a tempo are whole numbers.
            val v = if (c == TABLE || c == GROOVE_CMD || c == TEMPO) value else value and 0xFF
            val x = v shr 4; val y = v and 15
            if (c != 0 && c != RANDOM) remember(c, v)
            when (c) {
                TABLE -> if (v < ChainSong.TABLES) { table = v; tableRow = 0; tableCount = 0; hops.fill(0) }
                    else { table = S.NONE; tableTsp = 0 }
                CHORD -> { chord = v; chordStep = -1 }
                ENV -> startEnvelope(v)
                FINE -> fine = v.toByte() / 128.0
                GROOVE_CMD -> if (inTable) { tableGroove = v.coerceAtMost(ChainSong.GROOVES - 1); tableGroovePos = 0 }
                    else { groove = v.coerceAtMost(ChainSong.GROOVES - 1); groovePos = 0; ticksLeft = grooveTicks() }
                KILL -> if (v == 0) noteOff() else kill = v
                OUT -> pan = v and 3
                PITCH -> bendRate = v.toByte() / 2.0
                RETRIG -> { retrig = y; retrigVol = if (x < 8) x else x - 16; retrigCount = y }
                TEMPO -> bpm = v.coerceIn(ChainSong.SLOWEST, ChainSong.FASTEST)
                VIB -> { vibSpeed = x; vibDepth = y }
                WAVE -> { alg = v and 7; metal = v and 1 != 0 }
                LEVEL -> if (x in 1..4) opLevel[x - 1] = if (y == 15) 127 else 7 + y * 8
                WOBBLE -> { ams = x and 3; pms = y and 7 }
                LFO -> lfo(v)
                MULT -> if (x in 1..4) opMult[x - 1] = y
                BRIGHT -> bright += v.toByte()
                FEEDBACK -> fb = v and 7
                SPEED -> speed = v and 15
                RANDOM -> if (lastCmd != 0) {
                    val base = lastVal
                    val r = if (base > 255) base + rnd.nextInt(x + 1) * 16 + rnd.nextInt(y + 1) else (((base shr 4) + rnd.nextInt(x + 1)) and 15 shl 4) or ((base + rnd.nextInt(y + 1)) and 15)
                    command(lastCmd, r, inTable)
                    lastVal = base
                }
            }
        }

        // ---- once per tick --------------------------------------------------------------

        fun soundTick() {
            if (delay >= 0 && delay-- == 0) {
                if (delayNote != 0) trigger(delayNote, if (delayInstr == S.NONE) curInstr else delayInstr)
                else curInstr = delayInstr
            }
            if (!on) return
            if (kill >= 0 && kill-- == 0 || length > 0 && --length == 0) return noteOff()
            if (retrig > 0 && --retrigCount < 0) {
                retrigCount = retrig - 1
                vol = ((if (retrigVol == 0) song[ia + S.I_ENV] shr 4 else vol) + retrigVol).coerceIn(0, 15)
                envCount = 0
                restartSound()
            }
            if (table != S.NONE) tableTick()
            chordStep++
        }

        private fun tableTick() {
            if (tableCount > 0) { tableCount--; return }
            var a = 0
            for (guard in 0..32) {
                a = S.TABLE + (table * 16 + tableRow) * 6
                val hop = when {
                    song[a + 2] == HOP -> song[a + 3]
                    song[a + 4] == HOP -> song[a + 5]
                    else -> break
                }
                val times = hop shr 4
                if (times == 0) { if (hop == tableRow) return; tableRow = hop }
                else if (hops[tableRow] < times) { hops[tableRow]++; tableRow = hop and 15 }
                else { hops[tableRow] = 0; tableRow = (tableRow + 1) and 15; break }
                a = S.TABLE + (table * 16 + tableRow) * 6
            }
            val v = song[a]
            if (v != 0) startEnvelope(v)
            tableTsp = song.signed(a + 1)
            val playingTable = table
            val row = tableRow
            val speed = song[ia + S.I_TBLSPD]
            for (i in intArrayOf(2, 4)) {
                val c = song[a + i]
                val value = song[a + i + 1]
                if (c == MAYBE) { if (rnd.nextInt(16) < value shr 4) { tableRow = (value - 1) and 15 } }
                else if (c == DELAY) tableCount = value
                else if (c != HOP) command(c, value, true)
            }
            if (table != playingTable) return
            if (speed == 0) { tableCount = Int.MAX_VALUE; return }
            if (tableRow == row || song[a + 2] == MAYBE || song[a + 4] == MAYBE) tableRow = (tableRow + 1) and 15
            tableCount += if (tableGroove >= 0) {
                val g = S.GROOVE + tableGroove * 16
                if (tableGroovePos > 15 || song[g + tableGroovePos] == 0) tableGroovePos = 0
                song[g + tableGroovePos++].coerceAtLeast(1) - 1
            } else speed - 1
        }

        // ---- CTL times per second -------------------------------------------------------

        private fun pitchNow(): Double {
            var p = note
            if (slidePos < 1) p = slideFrom + (note - slideFrom) * slidePos
            return p + bend
        }

        fun control(envelopeStep: Boolean) {
            if (on) {
                if (envelopeStep) {
                    val pace = env and 7
                    if (pace != 0 && ++envCount >= pace) {
                        envCount = 0
                        vol = (if (env < 8) vol - 1 else vol + 1).coerceIn(0, 15)
                    }
                }
                if (slidePos < 1) slidePos = (slidePos + slideStep).coerceAtMost(1.0)
                bend = (bend + bendRate / Engine.CTL).coerceIn(-120.0, 120.0)
                if (vibDepth > 0) vibPhase = (vibPhase + (vibSpeed + 1) * 0.9 / Engine.CTL) % 1.0
                apply()
            }
            if (type == S.T_FM) {
                // The loudest operator that is heard, 48 dB down to nothing
                var least = 1023
                for (o in 0..3) if (S.CARRIERS[alg][o]) least = minOf(least, fm.attenuation(ch * 4 + o))
                level = (1 - least / 512f).coerceAtLeast(0f)
            }
        }

        /** Puts the note as it is now into the chips' registers. */
        fun apply() {
            if (!on) return
            var p = pitchNow()
            heard = p.roundToInt().coerceIn(1, S.NOTE_MAX)
            p += fine + tableTsp
            if (chord != 0) {
                val x = chord shr 4; val y = chord and 15
                p += if (y == 0) (if (chordStep % 2 == 1) x else 0)
                    else when (chordStep % 3) { 1 -> x; 2 -> y; else -> 0 }
            }
            if (vibDepth > 0) {
                val t = vibPhase
                p += vibDepth / 12.0 * when (song[ia + S.I_VIBTYPE]) {
                    0 -> if (t < .25) t * 4 else if (t < .75) 2 - t * 4 else t * 4 - 4
                    1 -> 1 - 2 * t
                    else -> if (t < .5) 1.0 else 0.0
                }
            }
            val hz = 440 * 2.0.pow((p + 11 - 69) / 12)
            when (type) {
                S.T_FM -> {
                    pitch(ch, hz)
                    write(ch / 3, 0xB0 + ch % 3, (fb shl 3) or alg)
                    pan(ch, pan, ams, pms)
                    for (o in 0..3) {
                        val a = ia + S.I_OP + o * S.OSIZE
                        op(ch, o, 0x30, (DETUNE[song[a + S.O_DETUNE].coerceAtMost(6)] shl 4) or (opMult[o] and 15))
                        // The volume turns down the operators that are heard, in steps of about 2 dB like the other chip's.
                        val level = if (!S.CARRIERS[alg][o]) opLevel[o] + bright else if (vol == 0) 0 else opLevel[o] - (15 - vol) * 8 / 3
                        op(ch, o, 0x40, 127 - level.coerceIn(0, 127))
                    }
                }
                S.T_KIT -> {
                    pan(ch, pan, 0, 0)
                    sampleVol = vol; sampleStep = drumRate(speed) * 2.0.pow((p - note) / 12) / Ym2612.RATE
                    level = vol / 15f
                }
                S.T_SQUARE -> {
                    // When the noise plays a pitch of its own, it takes the third square's, which then has to rest.
                    if (ch != 8 || !voices[9].takesSquare()) { psg.tone(ch - 6, period(hz)); psg.volume(ch - 6, if (mute[ch]) 0 else vol) }
                    level = vol / 15f
                }
                else -> {
                    when (song[ia + S.I_RATE]) {
                        0 -> { psg.volume(2, 0); psg.noise(!metal, 3); psg.tone(2, period(hz * 16)) }
                        1 -> psg.noise(!metal, (2 - log2(hz * 16 / 1747.8).roundToInt()).coerceIn(0, 2))
                        else -> psg.noise(!metal, 3)
                    }
                    psg.volume(3, if (mute[ch]) 0 else vol)
                    level = vol / 15f
                }
            }
        }

        fun takesSquare() = on && type == S.T_NOISE && song[ia + S.I_RATE] == 0
    }

    companion object {
        /** One channel at full volume is this loud. */
        private const val FM_GAIN = 0.30 / 256
        /** A square is a quarter as tall as the loudest FM channel, as in a Genesis. */
        private const val PSG_GAIN = 0.30 * 0.256
        private val VOLUME = DoubleArray(16) { if (it == 0) 0.0 else 10.0.pow(-(15 - it) / 10.0) }
        private val DETUNE = intArrayOf(7, 6, 5, 0, 1, 2, 3)
        /** The app's drums again, in the 8 bits that this console's converter has. */
        private val DRUMS by lazy { Array(16) { Kit.make(it, drumRate(8), 255) } }

        /** The squares count this far for each half of a wave, from 109 Hz up. */
        fun period(hz: Double) = (Psg.RATE / 2 / hz).roundToInt().coerceIn(1, 1023)
        fun drumRate(speed: Int) = 16000 * 2.0.pow((speed - 8) / 6.0)

        private val TABLE = GenCmd.id('A'); private val MAYBE = GenCmd.id('B'); private val CHORD = GenCmd.id('C')
        private val DELAY = GenCmd.id('D'); private val ENV = GenCmd.id('E'); private val FINE = GenCmd.id('F')
        private val GROOVE_CMD = GenCmd.id('G'); private val HOP = GenCmd.id('H'); private val KILL = GenCmd.id('K')
        private val SLIDE = GenCmd.id('L'); private val OUT = GenCmd.id('O'); private val PITCH = GenCmd.id('P')
        private val RETRIG = GenCmd.id('R'); private val TEMPO = GenCmd.id('T'); private val VIB = GenCmd.id('V')
        private val WAVE = GenCmd.id('W'); private val RANDOM = GenCmd.id('Z'); private val LEVEL = GenCmd.id('I')
        private val WOBBLE = GenCmd.id('J'); private val LFO = GenCmd.id('N'); private val MULT = GenCmd.id('Q')
        private val BRIGHT = GenCmd.id('U'); private val FEEDBACK = GenCmd.id('X'); private val SPEED = GenCmd.id('Y')

        /** Renders the song once through and calls [write] with blocks of stereo samples. */
        fun export(song: GenSong, rate: Int, fromRow: Int = 0, write: (ShortArray, Int) -> Unit): Int {
            val copy = GenSong().also { it.back(song.moment()) }
            val e = GenEngine(copy, rate, 1)
            e.stopAtEnd = true
            e.playSong(fromRow)
            val block = 64
            val buf = ShortArray(block * 2)
            var total = 0
            do {
                e.render(buf, block)
                write(buf, block); total += block
            } while (e.mode != Engine.Mode.STOP && total < rate * 60 * 180)
            for (i in 0 until rate / 2 / block) { e.render(buf, block); write(buf, block); total += block }
            return total
        }
    }
}
