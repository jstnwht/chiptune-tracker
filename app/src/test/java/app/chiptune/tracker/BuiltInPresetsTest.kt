package app.chiptune.tracker

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.math.abs

/** Makes the presets that come with the app, all from values on the screens. */
class BuiltInPresetsTest {
    private class Made(val kind: String, val name: String, val song: Song)
    private val made = ArrayList<Made>()
    private class Step(val tsp: Int = 0, val vol: Int = 0, val a: String = "", val b: String = "")

    private fun ins(name: String, short: String, type: Int, vararg p: Pair<Int, Int>, table: List<Step> = emptyList(), more: Song.() -> Unit = {}) {
        val s = Song(); s.resetInstr(0, type); s.setInstrName(0, short)
        for ((k, v) in p) s[Song.INSTR + k] = v
        if (table.isNotEmpty()) {
            s[Song.INSTR + Song.I_TABLE] = 0
            fun cmd(at: Int, c: String) { if (c != "") { s[at] = Cmd.id(c[0]); s[at + 1] = c.drop(1).toInt(16) } }
            table.forEachIndexed { r, x -> val t = Song.TABLE + r * 6; s[t] = x.vol; s[t + 1] = x.tsp; cmd(t + 2, x.a); cmd(t + 4, x.b) }
        }
        s.more(); made += Made("instr", name, s)
    }
    /** One transpose a tick, holding the last. */
    private fun drop(vararg t: Int) = t.map { Step(it) } + Step(t.last(), a = "H%02X".format(t.size))
    private fun Song.synth(shape: Int, filter: Int, res: Int, vol: Pair<Int, Int>, cut: Pair<Int, Int>, warp: Pair<Int, Int> = 0 to 0) {
        val y = Song.SYNTH
        this[y + Song.SY_SHAPE] = shape; this[y + Song.SY_FILTER] = filter; this[y + Song.SY_RES] = res
        this[y + Song.SY_START_VOL] = vol.first; this[y + Song.SY_END_VOL] = vol.second; this[y + Song.SY_START_CUT] = cut.first
        this[y + Song.SY_END_CUT] = cut.second; this[y + Song.SY_START_WARP] = warp.first; this[y + Song.SY_END_WARP] = warp.second
        Synth.generate(this, 0)
    }
    // The nearest that the SYNT settings get to the vowels, going from "oo" to "ah".
    private fun Song.vowelSliders() = synth(0, 1, 7, 0x10 to 0x1C, 0x48 to 0xA0)
    // The 16 waves go ah, eh, ee, uh, oh, oo. They have the overtones of those vowels in jstnwht's own singing.
    private fun Song.voice() {
        vowelSliders()
        BuiltInPresetsTest::class.java.getResource("/talk.txt")!!.readText().trim().split(Regex("\\s+"))
            .also { assertEquals(512, it.size) }.forEachIndexed { i, v -> this[Song.WAVE + i] = v.toInt() }
    }

    private fun make() {
        val env = Song.I_ENV; val width = Song.I_SHAPE; val pulse = Song.T_PULSE; val wave = Song.T_WAVE; val noise = Song.T_NOISE
        // They are made to sound right on C-5, the note that comes first in a new song.
        ins("KICK", "KICK", pulse, env to 0xF1, width to 2, table = drop(14, 6, 0, -5, -9, -13, -16, -19, -21, -23, -24))
        ins("TOM HIGH", "TOM H", pulse, env to 0xD2, width to 2, table = drop(8, 4, 1, -1, -2, -3))
        ins("TOM MID", "TOM M", pulse, env to 0xD2, width to 2, table = drop(3, -1, -4, -6, -7, -8))
        ins("TOM LOW", "TOM L", pulse, env to 0xD2, width to 2, table = drop(-2, -6, -9, -11, -12, -13))
        ins("PLUCK", "PLUCK", pulse, env to 0xA2, width to 1)
        ins("LEAD", "LEAD", pulse, env to 0xA7, width to 2, table = listOf(Step(a = "W01"), Step(a = "W02", b = "D12"), Step(a = "V52"), Step(a = "H03")))
        ins("PULSE BASS", "BASS", pulse, env to 0xC4, width to 1, table = listOf(Step(-12), Step(-24), Step(-24, a = "H02")))
        ins("MINOR ARP", "ARP", pulse, env to 0x94, width to 1, table = listOf(Step(0, b = "D01"), Step(3, b = "D01"), Step(7, b = "D01"), Step(12, b = "D01"), Step(a = "H00")))
        ins("LASER", "LASER", pulse, env to 0xB2, width to 0, table = drop(36, 31, 26, 21, 16, 11, 6, 1, -4, -9))

        ins("TALK", "TALK", wave, Song.I_WPLAY to 0, Song.I_WSPD to 3) { voice() }
        ins("TALK CHATTER", "CHAT", wave, Song.I_WPLAY to 3, table = listOf(
            Step(0, 1, "F0F", "D02"), Step(2, 3, "F02", "D08"), Step(2, 0, "F04", "D01"), Step(1, 0, "F02", "D07"), Step(1, 0, "E00", "D03"),   // wah-ee
            Step(3, 3, "F05", "D09"), Step(1, 0, "F03", "D05"), Step(1, 0, "E00", "D03"),                                                      // oh
            Step(4, 3, "F09", "D06"), Step(-1, 0, "F09", "D0A"), Step(-3, 0, "F0C", "D08"), Step(-3, 0, "E00", "D04"), Step(0, 0, "F03", "D01"),   // ee-ah-oh
            Step(a = "H00"))) { voice() }
        ins("TALK SLIDERS", "WOWAH", wave, Song.I_WPLAY to 2, Song.I_WSPD to 2) { vowelSliders() }
        ins("BWOW BASS", "BWOW", wave, Song.I_WSPD to 2, table = drop(-12, -12)) { synth(0, 0, 3, 0x13 to 0x10, 0xE0 to 0x20) }
        ins("SOFT BASS", "SOFT", wave, Song.I_WSPD to 3, table = drop(-12, -12)) { synth(2, 0, 0, 0x14 to 0x12, 0x90 to 0x50) }
        ins("WOBBLE", "WOBBL", wave, Song.I_WPLAY to 2, Song.I_WSPD to 1, table = drop(-12, -12)) { synth(0, 0, 9, 0x10 to 0x10, 0xB0 to 0x30) }
        ins("ORGAN", "ORGAN", wave, env to 2, Song.I_WPLAY to 3, Song.I_VIB to 0x31) {
            synth(2, 0, 0, 0x10 to 0x10, 0xFF to 0xFF)
            for (i in 0 until 512) { val x = (i % 32 + .5) / 32 * 2 * Math.PI
                this[Song.WAVE + i] = Math.round(7.5 + 7.5 * (Math.sin(x) + .7 * Math.sin(2 * x) + .5 * Math.sin(4 * x) + .3 * Math.sin(8 * x)) / 2.05).toInt().coerceIn(0, 15) }
        }
        ins("DRUM KIT", "KIT", Song.T_KIT)

        ins("NOISE KICK", "KICK", noise, env to 0xF1, table = drop(29, 15, 5, -1, -7))
        ins("SNARE", "SNARE", noise, env to 0xD1, table = drop(37, 47, 55))
        ins("CLAP", "CLAP", noise, env to 0xC1, table = listOf(Step(63), Step(63, a = "R02", b = "D05"), Step(63, a = "R00"), Step(63, a = "H02")))
        ins("HAT", "HAT", noise, env to 0x51, Song.I_LEN to 3, table = drop(79, 79))
        ins("OPEN HAT", "OPEN", noise, env to 0x72, table = drop(77, 77))
        ins("CRASH", "CRASH", noise, env to 0xB4, table = drop(69, 69))
        ins("WIND", "WIND", noise, env to 0x6F, table = listOf(Step(40, b = "D05"), Step(44, b = "D05"), Step(48, b = "D05"), Step(52, b = "D05"), Step(48, b = "D05"), Step(44, b = "D05"), Step(a = "H00")))

        fun synth(name: String, f: Song.() -> Unit) { made += Made("synth", name, Song().apply(f)) }
        synth("TALK") { voice() }
        synth("TALK SLIDERS") { vowelSliders() }
        synth("BWOW BASS") { synth(0, 0, 3, 0x13 to 0x10, 0xE0 to 0x20) }
        synth("SQUELCH") { synth(0, 0, 13, 0x10 to 0x10, 0xC0 to 0x30) }
        synth("SYNC SWEEP") { synth(0, 0, 0, 0x12 to 0x12, 0xFF to 0xC0, 0xC0 to 0x00) }
        synth("SOFT TRI") { synth(2, 0, 0, 0x14 to 0x12, 0x90 to 0x50) }
    }

    private fun bytes(m: Made) = if (m.kind == "synth") Preset.ofSynth(m.song, 0) else Preset.ofInstr(m.song, 0)

    @Test fun makeThemAll() {
        make()
        val out = File("build/presets")
        for (m in made) File(out, "${m.kind}/${m.name}").apply { parentFile!!.mkdirs(); writeBytes(bytes(m)) }
        File(out, "list").writeText(made.joinToString("\n") { "${it.kind} ${it.name}" } + "\n")
        for (m in made) {
            assertTrue(m.name.length <= 14)
            // The ones in the app are the ones made here.
            val b = Preset.builtIn(m.kind, m.name); assertNotNull("${m.name}: copy build/presets to src/main/resources", b)
            val x = Song(); val y = Song()
            if (m.kind == "synth") { assertTrue(Preset.loadSynth(x, 0, b!!)); assertTrue(Preset.loadSynth(y, 0, bytes(m))) }
            else { assertTrue(Preset.loadInstr(x, 0, b!!)); assertTrue(Preset.loadInstr(y, 0, bytes(m))) }
            assertTrue(m.name, x.same(y.moment()))
            // Each one is heard when a note is played.
            if (m.kind == "instr") {
                val ch = (0..3).first { Song.plays(it, x.instrType(0)) }
                x[Song.PHRASE] = 25; x[Song.PHRASE + 1] = 0
                val e = Engine(x, 48000, 1); e.playPhrase(ch, 0, 0); val a = ShortArray(96000); e.render(a, 48000)
                val w = File("build/presets/wav/${m.name}.pcm"); w.parentFile!!.mkdirs()
                w.writeBytes(java.nio.ByteBuffer.allocate(192000).order(java.nio.ByteOrder.LITTLE_ENDIAN).also { it.asShortBuffer().put(a) }.array())
                assertTrue(m.name, a.maxOf { abs(it.toInt()) } > 1500)
            }
        }
        assertEquals(made.map { "${it.kind} ${it.name}" }.toSet(), listOf("instr", "synth").flatMap { k -> Preset.builtIns(k).map { "$k $it" } }.toSet())
    }
}
