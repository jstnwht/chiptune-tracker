package app.chiptune.tracker

import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import app.chiptune.tracker.SidSong.Companion as S

/** Sequencer of the Commodore 64 tracker, and what drives its sound chip. The sequencer works like the one in [Engine]. */
class SidEngine(val song: SidSong, private val rate: Int, seed: Long = System.nanoTime()) : Sound {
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

    /** The chip and its way to the phone's sample rate. They are only made when the first sound is due, as other trackers don't need them. */
    private class Output(val old: Boolean, rate: Int) { val chip = Sid(old); val resampler = Resampler(Sid.CLOCK, rate.toDouble(), false) }
    private var made: Output? = null
    private val shadow = IntArray(25) { -1 }
    private var gates = 0 // voices whose gate opens one sample from now

    // The one filter, which all voices share. The last note with FILTER on sets it.
    private var filterType = 1
    private var resonance = 0
    private var cutoff = 0.0
    private var cutoffFrom = 0.0
    private var cutoffTo = 0.0
    private var cutoffMove = 0.0 // how much of the way it goes in each control step
    private var cutoffAt = 0.0
    private var cutoffLoops = false
    private var bright = 0
    private val filtered = BooleanArray(3)
    private var master = 15

    // Samples are played by changing the volume control very quickly, as games did.
    private var sample: FloatArray? = null
    private var samplePos = 0.0
    private var sampleStep = 0.0
    private var sampleVol = 15

    private val dcCoef = 1 - 2 * PI * 12 / rate
    private var dc = 0.0; private var last = 0.0

    init { resetSettings() }

    fun post(e: () -> Unit) { events.add(e) }

    private fun resetSettings() {
        bpm = song.bpm; master = song[S.VOLUME]
        filtered.fill(false); bright = 0; cutoffMove = 0.0
    }

    // ---- the chip's registers ---------------------------------------------------------------

    private fun output(): Output {
        val old = song[S.MODEL] == 0
        made?.let { if (it.old == old) return it }
        return Output(old, rate).also { o ->
            made = o
            shadow.fill(-1); shadow[24] = 15; o.chip.write(24, 15); o.chip.warmUp()
        }
    }

    private fun write(r: Int, v: Int) {
        if (shadow[r] == v) return
        shadow[r] = v
        output().chip.write(r, v)
    }

    private fun filter() {
        val c = ((cutoff + bright) * 8).toInt().coerceIn(0, 2047)
        write(21, c and 7); write(22, c shr 3)
        write(23, (resonance shl 4) or (if (filtered[0]) 1 else 0) or (if (filtered[1]) 2 else 0) or (if (filtered[2]) 4 else 0))
        if (sample == null) volume(master)
    }
    private fun volume(v: Int) = write(24, (filterType shl 4) or v)

    /** Sets where the filter goes: from one cutoff to another in some ticks, then it stays there or turns around. */
    private fun sweep(from: Int, to: Int, ticks: Int, loops: Boolean) {
        cutoff = from.toDouble(); cutoffFrom = cutoff; cutoffTo = to.toDouble(); cutoffAt = 0.0; cutoffLoops = loops
        cutoffMove = if (ticks == 0) 0.0 else 1.0 / (ticks * 2.5 / bpm * Engine.CTL)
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
        master = song[S.VOLUME]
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
            val o = output()
            digi()
            for (k in 0 until o.resampler.need()) o.resampler.push(o.chip.clock().toDouble())
            if (gates != 0) { for (c in 0..2) if (gates shr c and 1 != 0) write(c * 7 + 4, shadow[c * 7 + 4] and 8.inv() or 1); gates = 0 }
            val x = o.resampler.pull() * if (o.old) GAIN_6581 else GAIN_8580
            dc = x - last + dcCoef * dc; last = x
            val y = toShort(dc)
            out[i * 2] = y; out[i * 2 + 1] = y
        }
    }

    /** Turns the volume to where the drum sample is now. The control has 16 steps, and everything else gets softer meanwhile, as on a C64. */
    private fun digi() {
        val s = sample ?: return
        val i = samplePos.toInt()
        samplePos += sampleStep
        if (i >= s.size) { sample = null; volume(master); voices[S.DIGI].ended(); return }
        // The middle of the sample sits below the usual volume, and gets there without a jump.
        val deep = sampleVol * master / 30.0 * minOf(1.0, i / 24.0, (s.size - i) / 60.0)
        volume((master - deep + deep * s[i]).roundToInt().coerceIn(0, 15))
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
        for (v in voices) v.control()
        if (cutoffMove > 0) {
            cutoffAt += cutoffMove
            if (cutoffAt >= 1) { if (cutoffLoops) { cutoffAt -= 1; val t = cutoffFrom; cutoffFrom = cutoffTo; cutoffTo = t } else { cutoffAt = 1.0; cutoffMove = 0.0 } }
            cutoff = cutoffFrom + (cutoffTo - cutoffFrom) * cutoffAt.coerceAtMost(1.0)
        }
        filter()
    }

    /** For tests: what a register was last set to. */
    internal fun register(r: Int) = shadow[r]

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
        private var kill = -1
        private var length = 0
        private var retrig = 0
        private var retrigCount = 0
        private var retrigVol = 0

        // What the instrument starts with and commands change, until the next note
        private var wave = 4
        private var ringSync = 0
        private var sustain = 0
        private var width = 0.0 // 0 to 256
        private var widthMove = 0.0
        private var pwm = 0
        private var pwmDepth = 0
        private var pwmPhase = 0.0
        private var speed = 8
        private var rowTicks = 0
        private var resting = false // the envelope's timer is made to run fast, so that the next note starts at once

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
            curInstr = S.NONE; note = 0.0; shownNote = 0; stepRow = 0
        }

        /** Lets go of the note. Its release still sounds. */
        fun noteOff() {
            on = false; kill = -1; retrig = 0; delay = -1; table = S.NONE
            if (ch < S.DIGI) gate(false) else { if (sample != null) { sample = null; volume(master) }; level = 0f }
        }

        private fun gate(open: Boolean) {
            gates = gates and (1 shl ch).inv()
            if (open) gates = gates or (1 shl ch) else if (shadow[ch * 7 + 4] > 0) write(ch * 7 + 4, shadow[ch * 7 + 4] and 1.inv())
        }

        /** Ends the note and its release. */
        fun silence() { noteOff(); rest() }

        /**
         * Brings the envelope down and its timer around. The chip's timer has to pass through its longest round when a rate gets
         * shorter, so a note that begins without this can start up to 33 ms late. Players on the C64 do it before each note.
         */
        private fun rest() {
            if (ch == S.DIGI || made == null) return
            gate(false); write(ch * 7 + 5, 0); write(ch * 7 + 6, 0)
            resting = true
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
            if (ticksLeft <= 0) { stepRow(); rowTicks = ticksLeft }
            ticksLeft--
            if (ticksLeft == minOf(early(), rowTicks / 2) - 1 && noteComes()) rest()
        }

        /** How many ticks before a note the voice is made ready, at least 34 ms. */
        private fun early() = kotlin.math.ceil(0.034 * bpm / 2.5).toInt()

        private fun wantsRest(ins: Int) = ch < S.DIGI && ins != S.NONE && song.instrType(ins) == S.T_VOICE && song[S.INSTR + ins * S.ISIZE + S.I_HARD] != 0

        /** Whether the next row starts a note that wants the voice to be ready. */
        private fun noteComes(): Boolean {
            var r = nextRow; var p = phrase
            if (r > 15) { p = peek(); r = 0 }
            if (p == S.NONE) return false
            var a = S.phrase(p, r)
            if (song[a + 2] == HOP) {
                val x = song[a + 3]; if (x == 0xFF) return false
                if (x < 16) { p = peek(); if (p == S.NONE) return false }
                a = S.phrase(p, x and 15)
            }
            val c = song[a + 2]
            return song[a] != 0 && c != DELAY && c != MAYBE && (c != SLIDE || !on) && wantsRest(song[a + 1].let { if (it == S.NONE) curInstr else it })
        }

        /** The phrase after this one. */
        private fun peek(): Int {
            if (mode == Engine.Mode.PHRASE) return phrase
            if (chainRow < 15) song[S.CHAIN + (chain * 16 + chainRow + 1) * 2].let { if (it != S.NONE) return it }
            if (mode == Engine.Mode.CHAIN) return song[S.CHAIN + chain * 32]
            fun at(r: Int) = if (r in 0 until ChainSong.MANY) song[S.SONG + r * S.CHANNELS + ch] else S.NONE
            var r = songRow + 1
            if (at(r) == S.NONE) { r = songRow; while (at(r - 1) != S.NONE) r-- }
            return at(r).let { if (it == S.NONE) it else song[S.CHAIN + it * 32] }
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
            chainTsp = 0
            trigger(n, ins)
        }

        private fun trigger(n: Int, ins: Int) {
            val i = if (ins == S.NONE) 0 else ins
            // An instrument made for another channel stays silent, as the channel can't make its sound.
            if (!S.plays(ch, song.instrType(i))) { curInstr = i; shownNote = n; silence(); return }
            curInstr = i
            ia = S.INSTR + i * S.ISIZE
            type = song[ia + S.I_TYPE] and 1
            note = transposed(n)
            shownNote = n
            on = true
            slidePos = 1.0; bend = 0.0; bendRate = 0.0; chord = 0; chordStep = -1
            fine = song.signed(ia + S.I_FINE) / 128.0
            vibSpeed = song[ia + S.I_VIB] shr 4; vibDepth = song[ia + S.I_VIB] and 15; vibPhase = 0.0
            kill = -1; retrig = 0
            length = song[ia + S.I_LEN].let { if (it == 0) 0 else it + 1 }
            wave = song[ia + S.I_WAVE]; ringSync = (if (song[ia + S.I_SYNC] != 0) 2 else 0) or (if (song[ia + S.I_RING] != 0) 4 else 0)
            width = song[ia + S.I_WIDTH].toDouble(); widthMove = 0.0; pwm = song[ia + S.I_PWM]; pwmDepth = song[ia + S.I_PWDEPTH]; pwmPhase = 0.0
            speed = song[ia + S.I_SPEED]; vol = song[ia + S.I_VOLUME]
            if (ch < S.DIGI) {
                filtered[ch] = song[ia + S.I_FILTER] != 0
                if (filtered[ch]) {
                    filterType = song[ia + S.I_FTYPE]; resonance = song[ia + S.I_RESO]; bright = 0
                    sweep(song[ia + S.I_CUTOFF], song[ia + S.I_FEND], song[ia + S.I_FTIME], song[ia + S.I_FLOOP] != 0)
                }
                filter()
            }
            sustain = song[ia + S.I_SUSTAIN]
            restartSound()

            table = song[ia + S.I_TABLE]
            tableCount = 0; tableTsp = 0; tableGroove = -1
            hops.fill(0)
            // Table speed 0 moves the table one row for each note instead of over time.
            tableRow = if (song[ia + S.I_TBLSPD] == 0) stepRow++ and 15 else 0
        }

        private fun restartSound() {
            resting = false
            if (type == S.T_KIT) { samplePos = 0.0; sample = if (mute[ch]) null else DRUMS[(note.toInt() - 1).mod(16)]; return }
            write(ch * 7 + 5, (song[ia + S.I_ATTACK] shl 4) or song[ia + S.I_DECAY])
            write(ch * 7 + 6, (sustain shl 4) or song[ia + S.I_RELEASE])
            // For a moment the test bit holds the wave at its start, so that each note begins the same way.
            write(ch * 7 + 4, (wave shl 4) or ringSync or 8)
            gate(true)
        }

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
                ENV -> if (type == S.T_KIT) vol = x else { sustain = x; if (!resting) write(ch * 7 + 6, v) }
                FINE -> fine = v.toByte() / 128.0
                GROOVE_CMD -> if (inTable) { tableGroove = v.coerceAtMost(ChainSong.GROOVES - 1); tableGroovePos = 0 }
                    else { groove = v.coerceAtMost(ChainSong.GROOVES - 1); groovePos = 0; ticksLeft = grooveTicks() }
                KILL -> if (v == 0) noteOff() else kill = v
                MASTER -> master = y
                PITCH -> bendRate = v.toByte() / 2.0
                RETRIG -> { retrig = y; retrigVol = if (x < 8) x else x - 16; retrigCount = y }
                SWEEP -> widthMove = if (y == 0) 0.0 else (if (y < 8) -(8 - y) else 16 - y) * 24.0 / (x + 1)
                TEMPO -> bpm = v.coerceIn(ChainSong.SLOWEST, ChainSong.FASTEST)
                VIB -> { vibSpeed = x; vibDepth = y }
                WAVE -> { if (y != 0) wave = y.coerceAtMost(8); ringSync = (x and 3) shl 1 }
                ATTACK -> if (ch < S.DIGI && !resting) write(ch * 7 + 5, v)
                FILTER -> { filterType = x and 7; for (i in 0..2) filtered[i] = y shr i and 1 != 0 }
                CUTOFF -> { cutoff = v.toDouble(); cutoffMove = 0.0; bright = 0 }
                WIDTH -> { width = v.toDouble(); widthMove = 0.0 }
                BRIGHT -> bright = (bright + v.toByte()).coerceIn(-255, 255)
                RESONANCE -> resonance = v and 15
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
            if (delay in 1..early() && !resting && delayNote != 0 && wantsRest(if (delayInstr == S.NONE) curInstr else delayInstr)) rest()
            if (delay >= 0 && delay-- == 0) {
                if (delayNote != 0) trigger(delayNote, if (delayInstr == S.NONE) curInstr else delayInstr)
                else curInstr = delayInstr
            }
            if (!on) return
            if (kill >= 0 && kill-- == 0 || length > 0 && --length == 0) return noteOff()
            if (retrig > 0 && --retrigCount < 0) {
                retrigCount = retrig - 1
                if (type == S.T_KIT) vol = (vol + retrigVol).coerceIn(0, 15) else sustain = (sustain + retrigVol).coerceIn(0, 15)
                restartSound()
            } else if (retrig > 2 && retrigCount < early() && ch < S.DIGI && !resting) rest()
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
            if (v != 0) command(ENV, v, true)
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

        fun control() {
            if (on) {
                if (slidePos < 1) slidePos = (slidePos + slideStep).coerceAtMost(1.0)
                bend = (bend + bendRate / Engine.CTL).coerceIn(-120.0, 120.0)
                if (vibDepth > 0) vibPhase = (vibPhase + (vibSpeed + 1) * 0.9 / Engine.CTL) % 1.0
                if (pwmDepth > 0) pwmPhase = (pwmPhase + (pwm + 1) * 0.25 / Engine.CTL) % 1.0
                width = (width + widthMove / Engine.CTL * 4).coerceIn(4.0, 252.0)
                apply()
            }
            if (ch < S.DIGI) made?.let {
                level = it.chip.level(ch) / 255f
                it.chip.mute[ch] = mute[ch]
                if (!on && !resting && level == 0f) rest()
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
            if (type == S.T_KIT) {
                sampleVol = vol; sampleStep = drumRate(speed) * 2.0.pow((p - note) / 12) / rate
                level = vol / 15f
                return
            }
            val f = (hz * (1 shl 24) / Sid.CLOCK).roundToInt().coerceIn(0, 65535)
            write(ch * 7, f and 255); write(ch * 7 + 1, f shr 8)
            // The width goes to and fro in a triangle around where it stands.
            val w = (width + pwmDepth / 2.0 * (if (pwmPhase < .25) pwmPhase * 4 else if (pwmPhase < .75) 2 - pwmPhase * 4 else pwmPhase * 4 - 4)).coerceIn(4.0, 252.0)
            val pw = (w * 16).toInt()
            write(ch * 7 + 2, pw and 255); write(ch * 7 + 3, pw shr 8)
            write(ch * 7 + 4, (wave shl 4) or ringSync or (shadow[ch * 7 + 4] and 9))
        }
    }

    companion object {
        /** Three voices together fill most of the range. */
        private const val GAIN_6581 = 1.0 / 16000
        private const val GAIN_8580 = 1.0 / 8200
        private const val DRUM_RATE = 8000.0
        private val DRUMS by lazy { Array(16) { Kit.make(it, DRUM_RATE, 255) } }
        fun drumRate(speed: Int) = DRUM_RATE * 2.0.pow((speed - 8) / 6.0)

        private val TABLE = SidCmd.id('A'); private val MAYBE = SidCmd.id('B'); private val CHORD = SidCmd.id('C')
        private val DELAY = SidCmd.id('D'); private val ENV = SidCmd.id('E'); private val FINE = SidCmd.id('F')
        private val GROOVE_CMD = SidCmd.id('G'); private val HOP = SidCmd.id('H'); private val KILL = SidCmd.id('K')
        private val SLIDE = SidCmd.id('L'); private val MASTER = SidCmd.id('M'); private val PITCH = SidCmd.id('P')
        private val RETRIG = SidCmd.id('R'); private val SWEEP = SidCmd.id('S'); private val TEMPO = SidCmd.id('T')
        private val VIB = SidCmd.id('V'); private val WAVE = SidCmd.id('W'); private val RANDOM = SidCmd.id('Z')
        private val ATTACK = SidCmd.id('I'); private val FILTER = SidCmd.id('J'); private val CUTOFF = SidCmd.id('N')
        private val WIDTH = SidCmd.id('Q'); private val BRIGHT = SidCmd.id('U'); private val RESONANCE = SidCmd.id('X'); private val SPEED = SidCmd.id('Y')

        /** Renders the song once through and calls [write] with blocks of stereo samples. */
        fun export(song: SidSong, rate: Int, fromRow: Int = 0, write: (ShortArray, Int) -> Unit): Int {
            val copy = SidSong().also { it.back(song.moment()) }
            val e = SidEngine(copy, rate, 1)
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
