package app.chiptune.tracker

import app.chiptune.tracker.NesSong.Companion as S
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * Sequencer and sound chips of the NES: two pulses, triangle, noise and delta samples, and the two pulses and sawtooth of
 * Konami's VRC6 cartridge chip. Everything moves in ticks, 60 a second, as in games. [render] is called from one thread;
 * others talk to it with [post].
 */
class NesEngine(val song: NesSong, private val rate: Int) : Sound {
    val voices = Array(8) { Voice(it) }
    val mute = BooleanArray(8)
    @Volatile var mode = Engine.Mode.STOP; private set
    override val playing get() = mode != Engine.Mode.STOP

    private val events = ConcurrentLinkedQueue<() -> Unit>()
    @Volatile var speed = 6; private set
    @Volatile var tempo = 150; private set
    private var toTick = 0.0
    private var wait = 0            // how far away the next row is, in 1/150 ticks at tempo 1
    private var jump = -1           // the song row that J asked for
    private var stopAtEnd = false
    private val been = HashSet<Int>() // the song rows played so far
    private val rnd = Random(7)

    fun post(e: () -> Unit) { events.add(e) }

    fun playSong(row: Int) = post {
        begin(Engine.Mode.SONG)
        for (v in voices) v.playing = has(row, v.ch) && v.enterSongRow(row)
        startOrHalt()
    }

    fun playChain(ch: Int, chain: Int) = post {
        begin(Engine.Mode.CHAIN)
        voices[ch].let { it.chain = chain; it.playing = it.loadPhrase() }
        startOrHalt()
    }

    fun playPhrase(ch: Int, phrase: Int) = post {
        begin(Engine.Mode.PHRASE)
        voices[ch].let { it.phrase = phrase; it.playing = true }
    }

    override fun stop() = post { halt() }

    private fun has(row: Int, ch: Int) = row < ChainSong.MANY && song[S.SONG + row * 8 + ch] != S.NONE
    private fun anyone() = voices.any { it.playing && it.ch < song.active }
    private fun startOrHalt() { if (!anyone()) halt() }

    private fun begin(m: Engine.Mode) {
        halt()
        speed = song[S.SPEED].coerceAtLeast(1); tempo = song[S.TEMPO]
        been.clear()
        jump = -1; wait = 0; toTick = 0.0
        mode = m
    }

    private fun halt() {
        mode = Engine.Mode.STOP
        for (v in voices) v.reset()
    }

    /** Lets one note sound while the song stands still. */
    fun preview(ch: Int, note: Int, instr: Int) = post { if (mode == Engine.Mode.STOP) voices[ch].let { it.reset(); it.start(note, instr, 15) } }
    fun previewOff(ch: Int) = post { if (mode == Engine.Mode.STOP) voices[ch].letGo() }

    // ---- sequencer ----------------------------------------------------------------------

    private fun tick() {
        if (mode != Engine.Mode.STOP) {
            if (wait <= 0) { wait += speed * 150; nextRow() }
            wait -= tempo
        }
        for (v in voices) if (v.ch < song.active) v.tick() else v.still()
    }

    private fun nextRow() {
        val to = jump; jump = -1
        if (to >= 0 && mode == Engine.Mode.SONG) {
            // Every channel goes along. Where the song has nothing, it starts again.
            val row = if ((0..7).any { has(to, it) }) to else 0
            val again = row in been
            for (v in voices) { v.playing = has(row, v.ch) && v.enterSongRow(row); if (again) v.wrapped = true }
        }
        // Channels that are switched off move along, so that they are in the right place when they come back.
        for (v in voices) if (v.playing) v.advance()
        if (!anyone() || stopAtEnd && voices.all { !it.playing || it.ch >= song.active || it.wrapped }) return halt()
        for (ch in 0 until song.active) {
            val v = voices[ch]; if (!v.playing) continue
            val at = v.phrase * 16 + v.phraseRow
            // The whole song listens to these, whichever channel they are on.
            for (k in 0..1) {
                val a = fx(at, k); val x = song[a + 1]
                when (Fx.LETTERS[song[a]]) {
                    'J' -> jump = x
                    'N' -> speed = x.coerceIn(1, 31)
                    'T' -> tempo = x.coerceAtLeast(32)
                }
            }
            v.row(at)
        }
    }

    /** Where one of the two commands of a phrase row is. Rows are counted through all phrases. */
    private fun fx(at: Int, k: Int) = if (k == 0) S.PHRASE + at * 4 + 2 else S.MORE + at * 3 + 1

    // ---- audio --------------------------------------------------------------------------

    // The sound is made at [OVER] times the output rate, and this filter leaves out what is too high for the output.
    private val taps = DoubleArray(TAPS) {
        val x = it - TAPS / 2
        val sinc = if (x == 0) CUT else sin(PI * x * CUT) / (PI * x)
        sinc * (0.54 + 0.46 * cos(2 * PI * x / (TAPS - 1)))
    }
    private val hist = DoubleArray(TAPS)
    private var histPos = 0
    private var dc = 0.0; private var last = 0.0; private var soft = 0.0
    private var fresh = true
    // What the console does to the sound on its way out. The NES takes away some bass and the highest treble. The VRC6 only
    // worked in the Japanese Famicom, which keeps more of both.
    private val nesBass = exp(-2 * PI * 90 / rate)
    private val famicomBass = exp(-2 * PI * 37 / rate)
    private val nesTreble = 1 - exp(-2 * PI * 14000 / (rate * OVER))

    /** The triangle, noise and samples together. */
    private fun mixed(x: Double) = if (x > 0) REST / (1 / x + 100) else 0.0

    override fun render(out: ShortArray, frames: Int) {
        while (true) (events.poll() ?: break)()
        val chip = song.vrc6
        val clocks = CPU / rate / OVER
        val bass = if (chip) famicomBass else nesBass
        for (i in 0 until frames) {
            if (toTick <= 0) { tick(); toTick += rate / 60.0 }
            toTick -= 1
            for (sub in 0 until OVER) {
                // The NES mixes its own channels in two groups, and loud ones press the others in their group down a little.
                val pulses = voices[0].sample(clocks) + voices[1].sample(clocks)
                val rest = voices[2].sample(clocks) / 8227 + voices[3].sample(clocks) / 12241 + voices[4].sample(clocks) / 22638
                var x = if (pulses > 0) 95.88 / (8128 / pulses + 100) else 0.0
                x += mixed(rest)
                val base = voices[4].base
                if (base > 0) { val m = voices[2].middle / 8227; x -= mixed(m + base / 22638) - mixed(m) }
                // The VRC6 adds its channels up evenly, and upside down. Its pulses are as loud as those of the NES.
                if (chip) x -= (voices[5].sample(clocks) + voices[6].sample(clocks) + voices[7].sample(clocks)) * VRC6_STEP
                if (fresh) { fresh = false; soft = x; last = x; hist.fill(x) } // no thump when the sound starts
                soft += (x - soft) * (if (chip) 1.0 else nesTreble)
                hist[histPos] = soft
                histPos = (histPos + 1) % TAPS
            }
            var x = 0.0; var p = histPos
            for (t in 0 until TAPS) { x += hist[p] * taps[t]; if (++p == TAPS) p = 0 }
            dc = x - last + bass * dc; last = x
            val a = abs(dc * GAIN)
            val y = if (a < 0.8) a else 0.8 + 0.2 * (1 - 1 / (1 + (a - 0.8) * 5))
            val s = ((if (dc < 0) -y else y) * 32000).roundToInt().toShort()
            out[i * 2] = s; out[i * 2 + 1] = s
        }
    }

    inner class Voice(val ch: Int) {
        // Where the sequencer is. The screen reads these to draw the play markers.
        @Volatile var playing = false
        @Volatile var songRow = 0
        @Volatile var chain = 0
        @Volatile var chainRow = 0
        @Volatile var phrase = 0
        @Volatile var phraseRow = 0
        var wrapped = false
        private var nextRow = 0
        private var chainTsp = 0

        private var on = false
        private var held = false           // false once the note has been let go
        private var note = 0
        private var instr = 0
        private var vol = 15 * 8            // eighths, so that slow volume slides work
        private var bend = 0.0              // how far slides have moved the pitch, in steps of the chip's own period
        private var glideFrom = 0.0         // what is left of a glide to this note
        private val at = IntArray(NesSong.MACROS)
        private val now = IntArray(NesSong.MACROS)
        private var macroBend = 0

        // Commands that go on until they are changed
        private var glide = 0
        private var trem = 0; private var tremPhase = 0
        private var volSlide = 0
        // Commands for one note, as in the Game Boy tracker
        private var chord = 0; private var chordStep = 0
        private var slide = 0
        private var vib = 0; private var vibPhase = 0
        private var fine = 0
        private var width = -1              // the pulse width that takes the place of the instrument's
        private var env = -1; private var fade = 0; private var fadeCount = 0 // in eighths, or -1 to use the volume column
        private var sweep = 0; private var sweepCount = 0
        private var repeat = 0; private var repeatCount = 0; private var repeatVol = 0
        private var sampleRate = 15
        private var glideRate = 0.0         // of the glide under way
        private var lastCmd = 0; private var lastVal = 0
        private var cutIn = -1
        private var delayed = -1; private var delay = 0

        // The oscillator
        private var period = 0; private var level = 0; private var duty = 0
        private var pos = 0.0
        private var begun = false
        private var lfsr = 1
        private var bits: BooleanArray? = null
        private var delta = 0               // rests at 0, since a high level here makes the triangle and noise quieter
        private var ready = false           // whether it has reached the middle, where samples start
        private var rest = 0
        /** Where the triangle is, or its average while it moves. */
        val middle get() = if (mute[ch]) 0.0 else if (level > 0) 7.5 else hold.toDouble()
        /** How far the level has moved to get ready, or back to rest. It is left out of the sound, where it would be a thump. */
        val base get() = if (mute[ch]) 0.0 else rest.toDouble()
        private var hold = 15               // where the triangle stands still. A new console starts at the top

        /** How loud it is, 0 to 1, and the note that sounds. For the screen. */
        @Volatile var loud = 0f; private set
        @Volatile var shown = 0; private set

        fun loadPhrase(): Boolean {
            if (chainRow > 15) return false
            val a = S.CHAIN + (chain * 16 + chainRow) * 2
            if (song[a] == S.NONE) return false
            phrase = song[a]; chainTsp = song.signed(a + 1)
            return true
        }

        /** Goes to a row of the song. Past the last one it goes back to the top of its block, which marks the end of the song. */
        fun enterSongRow(row: Int): Boolean {
            var r = row
            nextRow = 0
            for (guard in 0..ChainSong.MANY) {
                if (!has(r, ch)) {
                    wrapped = true
                    r--
                    while (r >= 0 && has(r, ch)) r--
                    r++
                    if (!has(r, ch)) return false
                }
                songRow = r; chainRow = 0; chain = song[S.SONG + r * 8 + ch]
                been += r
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

        /** Goes on to the row that plays next. */
        fun advance() {
            for (guard in 0..16) {
                if (nextRow > 15) { nextRow = 0; if (!nextPhrase()) return end() }
                val at = phrase * 16 + nextRow
                val k = (0..1).firstOrNull { song[fx(at, it)] == HOP } ?: break
                val x = song[fx(at, k) + 1]
                if (x == 0xFF) return end()
                // A hop takes no time of its own: x=0 goes on to the next phrase.
                if (x < 16 && !nextPhrase()) return end()
                nextRow = x and 15
            }
            phraseRow = nextRow++
        }

        private fun end() { still(); playing = false }

        /** Stops playing and goes back to the start. */
        fun reset() {
            playing = false; wrapped = false; nextRow = 0; chainTsp = 0; chainRow = 0; phraseRow = 0
            still()
        }

        /** Ends the sound and forgets every command. */
        fun still() {
            on = false; held = false; vol = 15 * 8; bend = 0.0; glideFrom = 0.0
            glide = 0; trem = 0; tremPhase = 0; volSlide = 0; lastCmd = 0
            freshNote()
            delayed = -1; bits = null; delta = 0; rest = 0; level = 0; loud = 0f; shown = 0
        }

        private fun freshNote() {
            chord = 0; chordStep = 0; slide = 0; vib = 0; vibPhase = 0; fine = 0; width = -1; env = -1; fade = 0
            sweep = 0; repeat = 0; sampleRate = 15; cutIn = -1
        }

        /** Plays a row, counted through all phrases. */
        fun row(a: Int) {
            if (delayed >= 0) { val d = delayed; delayed = -1; play(d) } // a wait that is longer than its row
            for (k in 0..1) if (song[fx(a, k)] == Fx.id('D')) {
                delay = song[fx(a, k) + 1]
                if (delay > 0) { delayed = a; return }
            }
            play(a)
        }

        private fun play(a: Int) {
            val n = transposed(song[S.PHRASE + a * 4]); val i = song[S.PHRASE + a * 4 + 1]; val v = song[S.MORE + a * 3]
            var ticks = 0
            for (k in 0..1) {
                val x = song[fx(a, k) + 1] and 255
                when (Fx.LETTERS[song[fx(a, k)]]) {
                    'B' -> if (rnd.nextInt(16) >= (x shr 4) + x / 0xF0) return
                    'L' -> ticks = x.coerceAtLeast(1)
                    '3' -> glide = x
                }
            }
            if (i != NesSong.NONE) instr = i
            if (v != NesSong.NONE) { vol = v * 8; env = -1 }
            when (n) {
                0 -> {}
                NesSong.CUT -> { on = false; bits = null }
                NesSong.RELEASE -> letGo()
                else -> if ((ticks > 0 || glide > 0) && on && ch != NesSong.NOI && ch != NesSong.DMC) {
                    cutIn = -1; slide = 0; sweep = 0
                    val way = abs(periodOf(note) + bend + glideFrom - periodOf(n))
                    glideTo(n, if (ticks > 0) way / ticks else glide.toDouble())
                    // Without an instrument number, the sound goes on through the glide. With one, it starts again.
                    if (i != NesSong.NONE) startMacros()
                } else start(n, instr, vol / 8)
            }
            for (k in 0..1) command(Fx.LETTERS[song[fx(a, k)]], song[fx(a, k) + 1] and 255)
        }

        /** Noise and samples keep their number, which is a sound more than a pitch. */
        private fun transposed(n: Int) =
            if (n !in 1..NesSong.NOTES || ch == NesSong.NOI || ch == NesSong.DMC) n else (n + chainTsp + song.signed(S.TRANSPOSE)).coerceIn(1, NesSong.NOTES)

        private fun command(c: Char, v: Int) {
            val x = v shr 4; val y = v and 15
            when (c) {
                'C' -> { chord = v; chordStep = 0 }
                'E' -> { env = x * 8; fade = y; fadeCount = 0 }
                'F' -> fine = v.toByte().toInt()
                'K' -> cutIn = v
                'P' -> slide = v.toByte().toInt()
                // A sample has no volume, so there both digits are the time.
                'R' -> { repeat = if (ch == NesSong.DMC) v else y; repeatCount = repeat; repeatVol = if (x < 8) x else x - 16 }
                'S' -> { sweep = if (ch <= NesSong.PU2) v else 0; sweepCount = 0 }
                'V' -> { vib = v; if (v == 0) vibPhase = 0 }
                'W' -> width = v and 7
                '1' -> if (on) glideTo((note + y).coerceAtMost(NesSong.NOTES), x * 2.0 + 1)
                '2' -> if (on) glideTo((note - y).coerceAtLeast(1), x * 2.0 + 1)
                '7' -> { trem = v; if (v == 0) tremPhase = 0 }
                'I' -> volSlide = x - y
                'Y' -> sampleRate = y
                'Z' -> if (lastCmd != 0) {
                    val was = lastVal
                    command(Fx.LETTERS[lastCmd], (((was shr 4) + rnd.nextInt(x + 1)) and 15 shl 4) or ((was + rnd.nextInt(y + 1)) and 15))
                    lastVal = was
                }
            }
            if (c in "CEFKPRSVW127IY") { lastCmd = Fx.id(c); lastVal = v }
        }

        private fun glideTo(n: Int, rate: Double) {
            glideRate = rate
            glideFrom += periodOf(note) + bend - periodOf(n); bend = 0.0; note = n
        }

        fun start(n: Int, i: Int, volume: Int) {
            note = n; instr = i; vol = volume * 8
            on = true; begun = true; bend = 0.0; glideFrom = 0.0
            freshNote()
            if (ch == NesSong.DMC) { bits = Delta.samples[(n - 1) and 15]; pos = 0.0; ready = false }
            startMacros()
        }

        private fun startMacros() {
            held = true; at.fill(0); macroBend = 0
            now[NesSong.VOLUME] = 15; now[NesSong.ARP] = 0; now[NesSong.PITCH] = 0; now[NesSong.DUTY] = 0
        }

        /** Goes on to what an instrument has after its release point. A sound without one stops. */
        fun letGo() {
            if (!on || !held) return
            held = false
            if (ch == NesSong.DMC) { on = false; bits = null; return }
            var any = false
            for (m in 0 until NesSong.MACROS) {
                val r = song[song.macro(instr, m) + NesSong.M_REL]
                if (r != NesSong.NONE && song[song.macro(instr, m)] > 0) { at[m] = r; if (m == NesSong.VOLUME) any = true }
            }
            if (!any) on = false
        }

        /** Takes the next step of a sequence. */
        private fun step(m: Int): Boolean {
            val a = song.macro(instr, m)
            val len = song[a]
            if (at[m] >= len) return false
            now[m] = song.signed(a + NesSong.M_VAL + at[m])
            val loop = song[a + NesSong.M_LOOP]; val rel = song[a + NesSong.M_REL]
            val next = at[m] + 1
            at[m] = when {
                // While the note is held, a sequence stays before its release point.
                held && rel != NesSong.NONE && next >= rel -> if (loop < rel) loop else (rel - 1).coerceAtLeast(0)
                next >= len && loop != NesSong.NONE && loop < len && (held || rel == NesSong.NONE || loop >= rel) -> loop
                else -> next
            }
            return true
        }

        private fun periodOf(n: Int): Double {
            val f = 440 * 2.0.pow((n + 23 - 69) / 12.0)
            return CPU / f / (if (ch == NesSong.TRI) 32 else if (ch == NesSong.SAW) 14 else 16) - 1
        }

        fun tick() {
            if (delayed >= 0 && --delay < 0) { val d = delayed; delayed = -1; play(d) }
            if (cutIn >= 0 && --cutIn < 0) { on = false; bits = null }
            if (ch == NesSong.DMC) {
                if (repeat > 0 && on && --repeatCount < 0) { repeatCount = repeat - 1; bits = Delta.samples[(note - 1) and 15]; pos = 0.0; ready = false }
                period = DMC_RATES[sampleRate]
                if (bits == null) { delta = (delta - 4).coerceAtLeast(0); rest = if (delta == 0) 0 else (rest - 4).coerceAtLeast(0) }
                loud = if (bits != null) .8f else 0f; shown = if (bits != null) note else 0
                return
            }
            if (!on) { level = 0; loud = 0f; shown = 0; return }

            if (repeat > 0 && --repeatCount < 0) {
                repeatCount = repeat - 1
                startMacros()
                if (repeatVol != 0) env = ((if (env >= 0) env else vol) + repeatVol * 8).coerceIn(0, 15 * 8)
            }
            step(NesSong.VOLUME); step(NesSong.ARP); step(NesSong.DUTY)
            if (step(NesSong.PITCH)) macroBend += now[NesSong.PITCH]
            vol = (vol + volSlide).coerceIn(0, 15 * 8)

            // Y of the envelope is the time of one step of volume, in 64ths of a second.
            if (env >= 0 && fade and 7 != 0) {
                fadeCount += 64
                while (fadeCount >= (fade and 7) * 60) { fadeCount -= (fade and 7) * 60; env = (env + if (fade > 7) 8 else -8).coerceIn(0, 15 * 8) }
            }
            // The sweep of the NES's own pulses: each step changes the period by a part of itself.
            if (sweep and 7 != 0) {
                sweepCount += 2
                val pace = sweep shr 4
                while (pace > 0 && sweepCount >= pace) { sweepCount -= pace; bend += (if (sweep and 8 != 0) -period else period) shr (sweep and 7) }
            }
            bend -= slide
            if (glideFrom != 0.0) glideFrom = if (glideFrom > 0) (glideFrom - glideRate).coerceAtLeast(0.0) else (glideFrom + glideRate).coerceAtMost(0.0)

            val fixed = song[song.macro(instr, NesSong.ARP)] > 0 && song[song.macro(instr, NesSong.ARP) + NesSong.M_FIXED] != 0
            var n = if (fixed) now[NesSong.ARP] + 49 else note + now[NesSong.ARP]
            if (chord != 0) { n += when (chordStep) { 1 -> chord shr 4; 2 -> chord and 15; else -> 0 }; chordStep = if (chordStep == 1 && chord and 15 == 0) 0 else (chordStep + 1) % 3 }

            // Volume: the row's times the instrument's, and never nothing unless one of them is.
            val e = now[NesSong.VOLUME].coerceIn(0, 15); val r = (if (env >= 0) env else vol) / 8
            var v = if (e == 0 || r == 0 && (env >= 0 || vol == 0)) 0 else (e * r / 15).coerceAtLeast(1)
            if (trem != 0 && v > 0) {
                tremPhase = (tremPhase + (trem shr 4)) and 63
                v = (v - (sin(tremPhase * PI / 64) * DEPTH[trem and 15] / 2).toInt()).coerceAtLeast(1)
            }
            duty = if (width >= 0) width else now[NesSong.DUTY] and 7

            if (ch == NesSong.NOI) {
                val pitch = if (fixed) now[NesSong.ARP] and 15 else (n - 1 - (bend - macroBend).roundToInt()) and 15
                period = NOISE_PERIODS[15 - pitch]
                shown = pitch + 1
            } else {
                var p = periodOf(n.coerceIn(1, NesSong.NOTES)) + bend + glideFrom - fine - macroBend
                if (vib != 0) {
                    vibPhase = (vibPhase + (vib shr 4)) and 63
                    p -= sin(vibPhase * PI / 32) * DEPTH[vib and 15]
                }
                // The NES has 11 bits for the pitch, the VRC6 has 12.
                val top = if (ch >= NesSong.VP1) 4095 else 2047
                if (sweep != 0 && p > top) v = 0 // a sweep that goes too low ends in silence
                val before = period
                period = p.roundToInt().coerceIn(0, top)
                // A new note starts its wave over: on the NES when the high byte of the pitch changes, on the VRC6 after silence.
                // The NES does that in slides and vibrato too, where it clicks. That is left out on purpose.
                if (begun) { begun = false; if (if (ch >= NesSong.VP1) level == 0 else ch < NesSong.TRI && before shr 8 != period shr 8) pos = 0.0 }
                shown = nearest(period)
                if (ch < NesSong.TRI && period < 8) v = 0 // too high for the chip
            }
            level = when (ch) {
                NesSong.TRI -> if (v > 0) 15 else 0
                NesSong.SAW -> if (v == 0) 0 else v * 2 or ((duty and 1) shl 5) // past 42 it folds over and buzzes
                else -> v
            }
            loud = (if (ch == NesSong.TRI) level else v) / 15f
            if (!held && now[NesSong.VOLUME] == 0 && at[NesSong.VOLUME] >= song[song.macro(instr, NesSong.VOLUME)]) on = false
        }

        private fun nearest(p: Int): Int {
            val f = CPU / ((p + 1) * (if (ch == NesSong.TRI) 32 else if (ch == NesSong.SAW) 14 else 16))
            return (69 - 23 + 12 * kotlin.math.log2(f / 440)).roundToInt().coerceIn(1, NesSong.NOTES)
        }

        // ---- oscillators, in the chip's own steps -------------------------------------------

        /** The average of the channel's stepped output over [clocks] of the processor, which keeps high notes from turning harsh. */
        fun sample(clocks: Double): Double {
            if (ch == NesSong.TRI) {
                if (level == 0 || period < 2) return if (mute[ch]) 0.0 else hold.toDouble() // it stays where it stopped, as on the NES
                return heard(stepped(clocks / (period + 1), 32) { hold = if (it < 16) 15 - it else it - 16; hold })
            }
            if (ch == NesSong.DMC) return samples(clocks)
            if (level == 0) return 0.0
            return heard(when (ch) {
                NesSong.PU1, NesSong.PU2 -> stepped(clocks / (2 * (period + 1)), 8) { if (DUTY[duty and 3] shr it and 1 != 0) level else 0 }
                NesSong.NOI -> noise(clocks / period)
                NesSong.SAW -> stepped(clocks / (2 * (period + 1)), 7) { (it * level and 255) shr 3 }
                else -> stepped(clocks / (period + 1), 16) { if (it >= 15 - duty) level else 0 }
            })
        }

        private fun heard(x: Double) = if (mute[ch]) 0.0 else x

        private inline fun stepped(inc: Double, steps: Int, value: (Int) -> Int): Double {
            if (pos >= steps) pos %= steps.toDouble()
            var left = inc; var sum = 0.0
            var i = pos.toInt()
            while (true) {
                val room = i + 1 - pos
                if (left < room) { sum += value(i) * left; pos += left; break }
                sum += value(i) * room
                left -= room
                i++
                if (i >= steps) i = 0
                pos = i.toDouble()
            }
            return sum / inc
        }

        private fun noise(inc: Double): Double {
            pos %= 1.0
            var left = inc; var sum = 0.0
            while (true) {
                val room = 1 - pos
                val v = if (lfsr and 1 == 0) level else 0
                if (left < room) { sum += v * left; pos += left; break }
                sum += v * room
                left -= room; pos = 0.0
                val other = if (duty and 1 != 0) lfsr shr 6 else lfsr shr 1
                lfsr = (lfsr shr 1) or (((lfsr xor other) and 1) shl 14)
            }
            return sum / inc
        }

        /** A delta sample only says "a step up" or "a step down". */
        private fun samples(clocks: Double): Double {
            val b = bits
            if (b != null) {
                if (!ready) { // a millisecond or two
                    pos += clocks / period
                    while (pos >= 1 && delta != 64) { pos--; delta += if (delta < 64) 1 else -1; rest += if (rest < 64) 1 else 0 }
                    if (delta == 64) { ready = true; rest = 64; pos = 0.0 }
                    return heard(delta.toDouble())
                }
                val was = pos.toInt()
                pos += clocks / period
                for (i in was until pos.toInt()) {
                    if (i >= b.size) { bits = null; break }
                    if (b[i]) { if (delta <= 125) delta += 2 } else if (delta >= 2) delta -= 2
                }
            }
            return heard(delta.toDouble())
        }
    }

    companion object {
        private val HOP = Fx.id('H')
        const val CPU = 1789773.0
        private const val OVER = 4
        private const val TAPS = 63
        private const val CUT = 0.92 / OVER
        private const val GAIN = 1.25
        /** Triangle, noise and samples: 159.79 in the NESdev formula, and 5% less as measured for NSFPlay. */
        private const val REST = 159.79 * 0.95
        private const val VRC6_STEP = 0.00996
        /** How far vibrato bends, in steps of the period. These are FamiTracker's values, so that vibrato sounds the same. */
        private val DEPTH = doubleArrayOf(1.0, 1.5, 2.5, 4.0, 5.0, 7.0, 10.0, 12.0, 14.0, 17.0, 22.0, 30.0, 44.0, 64.0, 96.0, 128.0)
        private val DUTY = intArrayOf(0b00000010, 0b00000110, 0b00011110, 0b11111001)
        private val NOISE_PERIODS = intArrayOf(4, 8, 16, 32, 64, 96, 128, 160, 202, 254, 380, 508, 762, 1016, 2034, 4068)
        private val DMC_RATES = intArrayOf(428, 380, 340, 320, 286, 254, 226, 214, 190, 160, 142, 128, 106, 84, 72, 54)

        /** Renders the song once through and calls [write] with blocks of stereo samples. */
        fun export(song: NesSong, rate: Int, write: (ShortArray, Int) -> Unit): Int {
            val e = NesEngine(NesSong().also { it.back(song.moment()) }, rate)
            e.stopAtEnd = true
            e.playSong(0)
            val block = 64
            val buf = ShortArray(block * 2)
            var total = 0
            do { e.render(buf, block); write(buf, block); total += block } while (e.playing && total < rate * 60 * 180)
            for (i in 0 until rate / 4 / block) { e.render(buf, block); write(buf, block); total += block }
            return total
        }
    }
}

/** The app's drum sounds as delta samples: one bit for each step up or down, 33144 a second. */
object Delta {
    val samples: Array<BooleanArray> by lazy {
        Array(16) { n ->
            val x = Kit.samples[n]
            var level = 64
            BooleanArray((x.size * 33143.9 / Kit.RATE).toInt()) { i ->
                val p = i * Kit.RATE / 33143.9; val k = p.toInt()
                val v = x[k] + ((x.getOrElse(k + 1) { 0f }) - x[k]) * (p - k)
                val up = 64 + v * 56 > level
                level = (level + if (up) 2 else -2).coerceIn(0, 127)
                up
            }
        }
    }
}
