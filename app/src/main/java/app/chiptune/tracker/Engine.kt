package app.chiptune.tracker

import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Sequencer and Game Boy style sound chip. It has no Android code, so it also renders WAV files
 * and runs in plain unit tests. [render] is called from one thread only; other threads talk to it
 * with [post].
 */
class Engine(val song: Song, private val rate: Int, seed: Long = System.nanoTime()) : Sound {
    enum class Mode { STOP, SONG, CHAIN, PHRASE }

    val voices = Array(4) { Voice(it) }
    @Volatile var mode = Mode.STOP; private set
    override val playing get() = mode != Mode.STOP
    /** True once every playing channel has wrapped around, which marks the end of a song. */
    @Volatile var finished = false; private set
    val mute = BooleanArray(4)
    private var stopAtEnd = false

    private val events = ConcurrentLinkedQueue<() -> Unit>()
    private val rnd = java.util.Random(seed)
    private var bpm = 128
    private var masterL = 7
    private var masterR = 7
    private var toTick = 0.0
    private var toCtl = 0.0
    private var ctlCount = 0

    // The sound is made at [OVER] times the output rate, and this filter leaves out what is too high for the output.
    private val taps = DoubleArray(TAPS) {
        val x = it - TAPS / 2
        val sinc = if (x == 0) CUT else sin(PI * x * CUT) / (PI * x)
        sinc * (0.54 + 0.46 * cos(2 * PI * x / (TAPS - 1)))
    }
    private val histL = DoubleArray(TAPS)
    private val histR = DoubleArray(TAPS)
    private var histPos = 0
    private var dcL = 0.0; private var dcR = 0.0
    private var inL = 0.0; private var inR = 0.0
    // The capacitor behind the output of the first Game Boy, which takes some of the lowest bass away.
    private val dcCoef = 0.999958.pow(4194304.0 / rate)

    init { resetSettings() }

    fun post(e: () -> Unit) { events.add(e) }

    private fun resetSettings() {
        bpm = song.bpm
        masterL = song[Song.MASTER]; masterR = masterL
    }

    // ---- transport ----------------------------------------------------------------------

    fun playSong(row: Int) = post {
        begin(Mode.SONG)
        for (v in voices) {
            v.songRow = row
            v.playing = song[Song.SONG + row * 4 + v.ch] != Song.NONE && v.enterSongRow(row)
        }
        if (voices.none { it.playing }) halt()
    }

    fun playChain(ch: Int, chain: Int) = post {
        begin(Mode.CHAIN)
        val v = voices[ch]
        v.chain = chain; v.chainRow = 0
        v.playing = v.loadPhrase()
        if (!v.playing) halt()
    }

    fun playPhrase(ch: Int, phrase: Int, transpose: Int) = post {
        begin(Mode.PHRASE)
        val v = voices[ch]
        v.phrase = phrase; v.chainTsp = transpose; v.playing = true
    }

    override fun stop() = post { halt() }

    private fun begin(m: Mode) {
        halt()
        resetSettings()
        for (v in voices) v.resetSequence()
        finished = false
        toTick = 0.0
        mode = m
    }

    private fun halt() {
        mode = Mode.STOP
        for (v in voices) { v.playing = false; v.silence() }
    }

    /** Plays one phrase row by itself, for hearing notes while editing. */
    fun preview(ch: Int, note: Int, instr: Int) = post {
        if (mode == Mode.STOP) {
            resetSettings()
            voices[ch].preview(note, instr)
            // The next tick may be a while off, and a note can't sound without a pitch.
            voices[ch].updatePitch()
        }
    }

    /** Plays a synth bank without an instrument: all its waves in turn, or only [frame]. */
    fun previewSynth(note: Int, bank: Int, frame: Int = -1) = post {
        if (mode == Mode.STOP) {
            resetSettings()
            voices[2].previewSynth(note, bank, frame)
            voices[2].updatePitch()
        }
    }

    fun previewOff(ch: Int) = post { if (mode == Mode.STOP) voices[ch].silence() }

    // ---- audio --------------------------------------------------------------------------

    /** Fills [out] with [frames] interleaved stereo frames. */
    override fun render(out: ShortArray, frames: Int) {
        while (true) (events.poll() ?: break)()
        var i = 0
        while (i < frames) {
            if (toTick <= 0) { tick(); toTick += rate * 2.5 / bpm }
            if (toCtl <= 0) { control(); toCtl += rate / CTL }
            val n = minOf(frames - i, minOf(toTick, toCtl).toInt() + 1)
            for (k in 0 until n) {
                var l = 0.0; var r = 0.0
                for (sub in 0 until OVER) {
                    l = 0.0; r = 0.0
                    for (v in voices) {
                        val s = v.sample(rate * OVER.toDouble())
                        if (v.pan and 1 != 0) l += s
                        if (v.pan and 2 != 0) r += s
                    }
                    histL[histPos] = l; histR[histPos] = r
                    histPos = (histPos + 1) % TAPS
                }
                l = 0.0; r = 0.0
                var p = histPos
                for (t in 0 until TAPS) {
                    l += histL[p] * taps[t]; r += histR[p] * taps[t]
                    if (++p == TAPS) p = 0
                }
                l *= (masterL + 1) / 8.0; r *= (masterR + 1) / 8.0
                dcL = l - inL + dcCoef * dcL; inL = l
                dcR = r - inR + dcCoef * dcR; inR = r
                out[(i + k) * 2] = toShort(dcL)
                out[(i + k) * 2 + 1] = toShort(dcR)
            }
            i += n; toTick -= n; toCtl -= n
        }
    }

    private fun toShort(x: Double): Short {
        // Straight up to 0.8, then rounded off so that loud mixes do not crackle.
        val a = abs(x)
        val y = if (a < 0.8) a else 0.8 + 0.2 * (1 - 1 / (1 + (a - 0.8) * 5))
        return ((if (x < 0) -y else y) * 32000).roundToInt().toShort()
    }

    private fun tick() {
        if (mode != Mode.STOP) {
            for (v in voices) if (v.playing) v.sequenceTick()
            if (mode != Mode.STOP) {
                if (voices.none { it.playing }) { finished = true; halt() }
                else if (voices.all { !it.playing || it.wrapped }) {
                    finished = true
                    if (stopAtEnd) halt()
                }
            }
        }
        // Set the pitch right away, so that no note starts on the pitch of the one before.
        for (v in voices) { v.soundTick(); v.updatePitch() }
    }

    private fun control() {
        ctlCount++
        for (v in voices) v.control(ctlCount % (CTL / 64) == 0)
    }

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
            level <= 0f || mute[ch] || shownNote == 0 -> ""
            type == Song.T_KIT -> Kit.NAMES[(shownNote - 1).mod(16)]
            type == Song.T_NOISE -> Song.noteName(shownNote)
            else -> Song.noteName(heard)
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
        private var type = 0
        private var ia = Song.INSTR
        private var curInstr = Song.NONE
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
        private var sweep = 0
        private var sweepCount = 0
        private var shapeShift = 0
        private var vol = 0
        private var env = 0
        private var envCount = 0
        private var duty = 2
        var pan = 3; private set
        private var kill = -1
        private var length = 0
        private var retrig = 0
        private var retrigCount = 0
        private var retrigVol = 0

        // Table
        private var table = Song.NONE
        private var tableRow = 0
        private var tableCount = 0
        private var tableTsp = 0
        private var tableGroove = -1
        private var tableGroovePos = 0
        private val hops = IntArray(16)
        private var stepRow = 0

        // Wave
        private var bank = 0
        private var frame = 0
        private var frameDir = 1
        private var frameCount = 0
        private var frameShift = 0
        private var waveSpeed = 1
        private var waveLen = 15
        private var wavePlay = 0

        // Oscillators
        private var phase = 0.0
        private var hz = 0.0
        private var lfsr = 0x7FFF
        private var kitPos = 0.0
        private var kitData = Kit.samples[0]
        private var gain = 0.0
        private var lost = 0                // bits that the wave channel's volume leaves out
        private var restartWave = false
        private var was = 0.0; private var seam = 0.0

        fun resetSequence() {
            wrapped = false; nextRow = 0; ticksLeft = 0; groove = 0; groovePos = 0
            delay = -1; chainTsp = 0; chainRow = 0; phraseRow = 0; lastCmd = 0
            curInstr = Song.NONE; note = 0.0; shownNote = 0; stepRow = 0; pan = 3
        }

        fun silence() { on = false; level = 0f; kill = -1; retrig = 0; delay = -1; table = Song.NONE }

        // ---- sequencer ------------------------------------------------------------------

        fun loadPhrase(): Boolean {
            if (chain == Song.NONE || chainRow > 15) return false
            val a = Song.CHAIN + (chain * 16 + chainRow) * 2
            val p = song[a]
            if (p == Song.NONE) return false
            phrase = p; chainTsp = song.signed(a + 1)
            return true
        }

        /** Enters the first playable chain at or after [row], looping back at the end of a block. */
        fun enterSongRow(row: Int): Boolean {
            var r = row
            for (guard in 0..ChainSong.MANY) {
                if (r >= ChainSong.MANY || song[Song.SONG + r * 4 + ch] == Song.NONE) {
                    wrapped = true
                    r--
                    while (r >= 0 && song[Song.SONG + r * 4 + ch] != Song.NONE) r--
                    r++
                    if (r >= ChainSong.MANY || song[Song.SONG + r * 4 + ch] == Song.NONE) return false
                }
                songRow = r; chainRow = 0; chain = song[Song.SONG + r * 4 + ch]
                if (loadPhrase()) return true
                r++
            }
            return false
        }

        private fun nextPhrase(): Boolean {
            if (mode == Mode.PHRASE) { wrapped = true; return true }
            chainRow++
            if (loadPhrase()) return true
            chainRow = 0
            if (mode == Mode.CHAIN) { wrapped = true; return loadPhrase() }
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
                a = Song.PHRASE + (phrase * 16 + nextRow) * 4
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
                DELAY -> if (v > 0 && (n != 0 || ins != Song.NONE)) {
                    delay = v; delayNote = n; delayInstr = ins; return
                }
                MAYBE -> if (rnd.nextInt(16) >= (v shr 4) + (if (v shr 4 == 15) 1 else 0)) return
                SLIDE -> if (n != 0 && on) {
                    val from = pitchNow()
                    note = transposed(n)
                    shownNote = n
                    if (ins != Song.NONE) curInstr = ins
                    slide(from, v)
                    remember(cmd, v)
                    return
                }
            }
            if (n != 0) trigger(n, if (ins == Song.NONE) curInstr else ins)
            else if (ins != Song.NONE && ins != curInstr) curInstr = ins
            command(cmd, v, false)
        }

        private fun grooveTicks(): Int {
            val g = Song.GROOVE + groove * 16
            if (groovePos > 15 || song[g + groovePos] == 0) groovePos = 0
            return song[g + groovePos++].coerceAtLeast(1)
        }

        private fun transposed(n: Int): Double {
            val follows = song[ia + Song.I_TSP] != 0
            return (n + if (follows) chainTsp + song.signed(Song.TRANSPOSE) else 0).toDouble()
        }

        fun preview(n: Int, ins: Int) {
            chainTsp = 0; pan = 3
            trigger(n, ins)
        }

        fun previewSynth(n: Int, synth: Int, only: Int) {
            preview(n, (0..63).firstOrNull { song.instrType(it) == Song.T_WAVE } ?: 0)
            type = Song.T_WAVE; on = true; note = n.toDouble(); shownNote = n
            fine = 0.0; vibDepth = 0; table = Song.NONE; length = 0; pan = 3; sweep = 0
            vol = 15; lost = 0; env = 0
            bank = synth; waveLen = 15; waveSpeed = 4; frameCount = 0; frameDir = 1; frameShift = 0
            frame = only.coerceAtLeast(0); wavePlay = if (only >= 0) 3 else 0
        }

        private fun trigger(n: Int, ins: Int) {
            val i = if (ins == Song.NONE) 0 else ins
            // An instrument made for another channel stays silent, as the channel can't make its sound.
            if (!Song.plays(ch, song.instrType(i))) { curInstr = i; shownNote = n; silence(); return }
            curInstr = i
            ia = Song.INSTR + i * 16
            type = song[ia + Song.I_TYPE] and 3
            note = transposed(n)
            shownNote = n
            on = true
            slidePos = 1.0; bend = 0.0; bendRate = 0.0; chord = 0; chordStep = -1
            fine = song.signed(ia + Song.I_FINE) / 128.0
            vibSpeed = song[ia + Song.I_VIB] shr 4; vibDepth = song[ia + Song.I_VIB] and 15; vibPhase = 0.0
            sweep = if (type == Song.T_PULSE) song[ia + Song.I_SWEEP] else 0
            sweepCount = 0; shapeShift = 0
            kill = -1; retrig = 0
            length = song[ia + Song.I_LEN].let { if (it == 0) 0 else it + 1 }
            pan = song[ia + Song.I_PAN] and 3
            duty = song[ia + Song.I_SHAPE] and 3
            startEnvelope(song[ia + Song.I_ENV])
            restartSound()

            table = song[ia + Song.I_TABLE]
            tableCount = 0; tableTsp = 0; tableGroove = -1
            hops.fill(0)
            // Table speed 0 moves the table one row for each note instead of over time.
            tableRow = if (song[ia + Song.I_TBLSPD] == 0) stepRow++ and 15 else 0
        }

        private fun restartSound() {
            when (type) {
                Song.T_WAVE -> {
                    restartWave = true
                    bank = song[ia + Song.I_SHAPE] and 15
                    frame = 0; frameDir = 1; frameCount = 0; frameShift = 0
                    waveSpeed = song[ia + Song.I_WSPD].coerceAtLeast(1)
                    waveLen = song[ia + Song.I_WLEN] and 15
                    wavePlay = song[ia + Song.I_WPLAY] and 3
                }
                Song.T_KIT -> {
                    restartWave = true
                    kitPos = 0.0
                    kitData = Kit.samples[(note.toInt() - 1).mod(16)]
                }
                Song.T_NOISE -> lfsr = 0x7FFF
            }
        }

        private fun startEnvelope(e: Int) {
            if (type == Song.T_WAVE || type == Song.T_KIT) { vol = WAVE_VOL[e and 3]; lost = WAVE_LOST[e and 3]; env = 0 }
            else { vol = e shr 4; env = e and 15 }
            envCount = 0
        }

        private fun slide(from: Double, ticks: Int) {
            slideFrom = from; slidePos = 0.0; bend = 0.0; bendRate = 0.0
            // The slide length is in ticks; control() runs at CTL per second.
            slideStep = 1.0 / (ticks.coerceAtLeast(1) * 2.5 / bpm * CTL)
        }

        private fun remember(c: Int, v: Int) { lastCmd = c; lastVal = v }

        private fun command(c: Int, value: Int, inTable: Boolean) {
            // Most values are one or two digits. A table, a groove and a tempo are whole numbers.
            val v = if (c == TABLE || c == GROOVE_CMD || c == TEMPO) value else value and 0xFF
            val x = v shr 4; val y = v and 15
            if (c != 0 && c != RANDOM) remember(c, v)
            when (c) {
                TABLE -> if (v < ChainSong.TABLES) { table = v; tableRow = 0; tableCount = 0; hops.fill(0) }
                    else { table = Song.NONE; tableTsp = 0 }
                CHORD -> { chord = v; chordStep = -1 }
                ENV -> startEnvelope(v)
                FINE -> if (type == Song.T_WAVE) frameShift += v.toByte() else fine = v.toByte() / 128.0
                GROOVE_CMD -> if (inTable) { tableGroove = v.coerceAtMost(ChainSong.GROOVES - 1); tableGroovePos = 0 }
                    else { groove = v.coerceAtMost(ChainSong.GROOVES - 1); groovePos = 0; ticksLeft = grooveTicks() }
                KILL -> if (v == 0) on = false else kill = v
                SLIDE -> {}
                MASTER -> { masterL = relative(masterL, x); masterR = relative(masterR, y) }
                OUT -> pan = v and 3
                PITCH -> { bendRate = v.toByte() / 2.0; }
                RETRIG -> { retrig = y; retrigVol = if (x < 8) x else x - 16; retrigCount = y }
                SWEEP -> if (type == Song.T_NOISE) shapeShift += v.toByte()
                    else { sweep = v; sweepCount = 0 }
                TEMPO -> bpm = v.coerceIn(ChainSong.SLOWEST, ChainSong.FASTEST)
                VIB -> { vibSpeed = x; vibDepth = y }
                WAVE -> if (type == Song.T_WAVE) {
                    if (x > 0) waveSpeed = x
                    if (y > 0) waveLen = y
                } else duty = v and 3
                RANDOM -> if (lastCmd != 0) {
                    val base = lastVal
                    val r = if (base > 255) base + rnd.nextInt(x + 1) * 16 + rnd.nextInt(y + 1) else (((base shr 4) + rnd.nextInt(x + 1)) and 15 shl 4) or ((base + rnd.nextInt(y + 1)) and 15)
                    command(lastCmd, r, inTable)
                    lastVal = base
                }
            }
        }

        private fun relative(now: Int, x: Int) = when {
            x < 8 -> x
            x == 8 -> now
            x < 12 -> (now + x - 8).coerceAtMost(7)
            else -> (now + x - 16).coerceAtLeast(0)
        }

        // ---- once per tick --------------------------------------------------------------

        fun soundTick() {
            if (delay >= 0 && delay-- == 0) {
                if (delayNote != 0) trigger(delayNote, if (delayInstr == Song.NONE) curInstr else delayInstr)
                else curInstr = delayInstr
            }
            if (!on) { level = 0f; return }
            if (kill >= 0 && kill-- == 0) { on = false; return }
            if (length > 0 && --length == 0) { on = false; return }
            if (retrig > 0 && --retrigCount < 0) {
                retrigCount = retrig - 1
                if (type == Song.T_PULSE || type == Song.T_NOISE) {
                    val start = (song[ia + Song.I_ENV] shr 4)
                    vol = ((if (retrigVol == 0) start else vol) + retrigVol).coerceIn(0, 15)
                    envCount = 0
                }
                restartSound()
            }
            if (table != Song.NONE) tableTick()
            chordStep++
            if (type == Song.T_WAVE) {
                if (++frameCount > waveSpeed) { frameCount = 1; advanceFrame() }
            }
        }

        private fun advanceFrame() {
            when (wavePlay) {
                0 -> if (frame < waveLen) frame++
                1 -> frame = if (frame >= waveLen) 0 else frame + 1
                2 -> {
                    if (frame >= waveLen) frameDir = -1
                    if (frame <= 0) frameDir = 1
                    if (waveLen > 0) frame = (frame + frameDir).coerceIn(0, waveLen)
                }
            }
        }

        private fun tableTick() {
            if (tableCount > 0) { tableCount--; return }
            var a = 0
            for (guard in 0..32) {
                a = Song.TABLE + (table * 16 + tableRow) * 6
                val hop = when {
                    song[a + 2] == HOP -> song[a + 3]
                    song[a + 4] == HOP -> song[a + 5]
                    else -> break
                }
                val times = hop shr 4
                if (times == 0) { if (hop == tableRow) return; tableRow = hop }
                else if (hops[tableRow] < times) { hops[tableRow]++; tableRow = hop and 15 }
                else { hops[tableRow] = 0; tableRow = (tableRow + 1) and 15; break }
                a = Song.TABLE + (table * 16 + tableRow) * 6
            }
            val v = song[a]
            if (v != 0) startEnvelope(v)
            tableTsp = song.signed(a + 1)
            val playingTable = table
            val row = tableRow
            val speed = song[ia + Song.I_TBLSPD]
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
                val g = Song.GROOVE + tableGroove * 16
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
            if (!on) return
            if (envelopeStep) {
                val pace = env and 7
                if (pace != 0 && ++envCount >= pace) {
                    envCount = 0
                    vol = (if (env < 8) vol - 1 else vol + 1).coerceIn(0, 15)
                }
            }
            if (slidePos < 1) slidePos = (slidePos + slideStep).coerceAtMost(1.0)
            bend = (bend + bendRate / CTL).coerceIn(-120.0, 120.0)
            if (vibDepth > 0) vibPhase = (vibPhase + (vibSpeed + 1) * 0.9 / CTL) % 1.0
            // The sweep of the first pulse: x is the time between steps in 1/128 s, and y the shift (9-F goes up). Each step
            // moves the pitch register by a part of itself, so a small shift goes far.
            if (sweep != 0 && ch == 0) {
                val pace = (sweep shr 4) and 7
                val shift = sweep and 7
                if (pace != 0 && shift != 0 && ++sweepCount >= pace * 2) {
                    sweepCount = 0
                    val x = register(pitchNow() + fine + tableTsp)
                    val to = if (sweep and 8 != 0) x + (x shr shift) else x - (x shr shift)
                    // The chip looks one step ahead for a pitch that is too high.
                    if (sweep and 8 != 0 && to + (to shr shift) > 2047) { on = false; return }
                    bend += 12 * log2((2048.0 - x) / (2048 - to))
                }
            }
            updatePitch()
        }

        /** A pitch in the coarse steps of the Game Boy's 11-bit pitch register. */
        private fun register(p: Double) = (2048 - 131072 / (440 * 2.0.pow((p + 35 - 69) / 12))).roundToInt().coerceIn(0, 2047)

        fun updatePitch() {
            if (!on) return
            heard = pitchNow().roundToInt().coerceIn(1, Song.NOTE_MAX)
            var p = pitchNow() + fine + tableTsp
            if (chord != 0) {
                val x = chord shr 4; val y = chord and 15
                p += if (y == 0) (if (chordStep % 2 == 1) x else 0)
                    else when (chordStep % 3) { 1 -> x; 2 -> y; else -> 0 }
            }
            if (vibDepth > 0) {
                val t = vibPhase
                p += vibDepth / 12.0 * when (song[ia + Song.I_VIBTYPE]) {
                    0 -> if (t < .25) t * 4 else if (t < .75) 2 - t * 4 else t * 4 - 4
                    1 -> 1 - 2 * t
                    else -> if (t < .5) 1.0 else 0.0
                }
            }
            when (type) {
                Song.T_PULSE, Song.T_WAVE -> {
                    hz = 131072.0 / (2048 - register(p)) / (if (type == Song.T_WAVE) 2 else 1)
                }
                Song.T_NOISE -> {
                    val want = 1024 * 2.0.pow((p + shapeShift - 1) / 12)
                    hz = NOISE_RATES.minByOrNull { abs(it / want - 1) }!!
                }
                Song.T_KIT -> hz = Kit.RATE * 2.0.pow((p - note) / 12)
            }
            level = vol / 15f
        }

        // ---- oscillators ----------------------------------------------------------------

        /**
         * One output sample: the average of the stepped waveform over the sample's length, which
         * is what keeps high notes from turning harsh.
         */
        fun sample(fs: Double): Double {
            val target = if (on && !mute[ch]) vol / 15.0 * 0.22 else 0.0
            gain += (target - gain) * GAIN_SMOOTH
            if (hz <= 0 || gain < 1e-5 && target == 0.0) return 0.0
            if (type == Song.T_WAVE || type == Song.T_KIT) return waves(fs)
            return gain * when (type) {
                Song.T_PULSE -> stepped(hz * 8 / fs, 8) { if (DUTY[duty][it]) 1.0 else -1.0 }
                else -> noise(hz / fs)
            }
        }

        /**
         * The wave channel, as loud as the others. Its volume drops the lowest bits of each step, so a quiet wave is coarser.
         * A new note starts its wave from the beginning, and the jump that this makes is smoothed out.
         */
        private fun waves(fs: Double): Double {
            if (restartWave) { restartWave = false; phase = 0.0; seam = was }
            val full = 15 shr lost; val scale = 15.0 / full
            var x = when {
                type == Song.T_WAVE -> {
                    val w = Song.WAVE + (bank * 16 + ((frame + frameShift) and 15)) * 32
                    stepped(hz * 32 / fs, 32) { ((song[w + it] shr lost) - full / 2.0) / 7.5 * scale }
                }
                kitPos < kitData.size -> {
                    val v = ((kitData[kitPos.toInt()] + 1) * 7.5).roundToInt() shr lost
                    kitPos += hz / fs
                    (v - full / 2.0) / 7.5 * scale
                }
                else -> { on = false; 0.0 }
            } * gain
            if (seam != 0.0) { x += seam; seam = if (abs(seam) < 1e-5) 0.0 else seam * (1 - GAIN_SMOOTH) }
            was = x
            return x
        }

        private inline fun stepped(inc: Double, steps: Int, value: (Int) -> Double): Double {
            if (phase >= steps) phase %= steps.toDouble()
            var left = inc; var sum = 0.0
            var i = phase.toInt()
            while (true) {
                val room = i + 1 - phase
                if (left < room) { sum += value(i) * left; phase += left; break }
                sum += value(i) * room
                left -= room
                i++
                if (i >= steps) i = 0
                phase = i.toDouble()
            }
            return sum / inc
        }

        private fun noise(inc: Double): Double {
            phase %= 1.0
            var left = inc; var sum = 0.0
            while (true) {
                val room = 1 - phase
                val bit = if (lfsr and 1 == 0) 1.0 else -1.0
                if (left < room) { sum += bit * left; phase += left; break }
                sum += bit * room
                left -= room; phase = 0.0
                val fb = (lfsr xor (lfsr shr 1)) and 1
                lfsr = (lfsr shr 1) or (fb shl 14)
                if (song[ia + Song.I_SHAPE] and 1 != 0) lfsr = (lfsr and 0x40.inv()) or (fb shl 6)
            }
            return sum / inc
        }
    }

    companion object {
        const val CTL = 256
        private const val OVER = 4
        private const val TAPS = 63
        private const val CUT = 0.92 / OVER
        private const val GAIN_SMOOTH = 0.06 / OVER
        // The wave channel's volumes are a quarter (of 0-15, so 0-3), half (0-7) and full.
        private val WAVE_VOL = intArrayOf(0, 3, 7, 15)
        private val WAVE_LOST = intArrayOf(0, 2, 1, 0)
        private val DUTY = arrayOf(
            booleanArrayOf(false, false, false, false, false, false, false, true),
            booleanArrayOf(true, false, false, false, false, false, false, true),
            booleanArrayOf(true, false, false, false, false, true, true, true),
            booleanArrayOf(false, true, true, true, true, true, true, false),
        )
        /** Every clock rate that the noise channel's divider and shift can make. */
        val NOISE_RATES: DoubleArray = (0..7).flatMap { r ->
            (0..13).map { s -> 524288.0 / (if (r == 0) 0.5 else r.toDouble()) / (1 shl (s + 1)) }
        }.distinct().sorted().toDoubleArray()

        private val TABLE = Cmd.id('A'); private val MAYBE = Cmd.id('B'); private val CHORD = Cmd.id('C')
        private val DELAY = Cmd.id('D'); private val ENV = Cmd.id('E'); private val FINE = Cmd.id('F')
        private val GROOVE_CMD = Cmd.id('G'); private val HOP = Cmd.id('H'); private val KILL = Cmd.id('K')
        private val SLIDE = Cmd.id('L'); private val MASTER = Cmd.id('M'); private val OUT = Cmd.id('O')
        private val PITCH = Cmd.id('P'); private val RETRIG = Cmd.id('R'); private val SWEEP = Cmd.id('S')
        private val TEMPO = Cmd.id('T'); private val VIB = Cmd.id('V'); private val WAVE = Cmd.id('W')
        private val RANDOM = Cmd.id('Z')

        /** Renders the song once through and calls [write] with blocks of stereo samples. */
        fun export(song: Song, rate: Int, fromRow: Int = 0, write: (ShortArray, Int) -> Unit): Int {
            val copy = Song().also { it.back(song.moment()) }
            val e = Engine(copy, rate, 1)
            e.stopAtEnd = true
            e.playSong(fromRow)
            val block = 64
            val buf = ShortArray(block * 2)
            var total = 0
            do {
                e.render(buf, block)
                write(buf, block); total += block
            } while (e.mode != Mode.STOP && total < rate * 60 * 180)
            e.stop()
            for (i in 0 until rate / 2 / block) { e.render(buf, block); write(buf, block); total += block }
            return total
        }
    }
}
