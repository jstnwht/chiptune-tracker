package app.chiptune.tracker

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln1p
import kotlin.math.pow
import kotlin.math.sqrt

/*
 * The sound chip of the Commodore 64, a MOS 6581 or its successor 8580, one cycle of its clock at a time and driven through its
 * registers. This is reSIDfp, rewritten in Kotlin: oscillators and envelopes as the chip's logic runs them, and the filter as a
 * model of its transistors.
 *
 * Copyright 2011-2026 Leandro Nini, 2007-2010 Antti Lankila, 2004, 2010 Dag Lem. GNU General Public License, version 2 or later.
 */

/** A digital-to-analog converter made of resistors. In the 6581 their sizes are off and the lowest bits leak. */
private class Ladder(private val bits: Int, old: Boolean) {
    private val dac = DoubleArray(bits)
    private val leakage = if (old) 0.0075 else 0.0035

    init {
        val r2 = if (old) 2.2 else 2.0
        for (set in 0 until bits) {
            var v = 1.0
            var rn = if (old) INFINITE else r2
            for (b in 0 until set) rn = if (rn == INFINITE) 1 + r2 else 1 + r2 * rn / (r2 + rn)
            if (rn == INFINITE) rn = r2 else { rn = r2 * rn / (r2 + rn); v = v * rn / r2 }
            for (b in set + 1 until bits) { rn += 1; val i = v / rn; rn = r2 * rn / (r2 + rn); v = rn * i }
            dac[set] = v
        }
        val sum = dac.sum()
        for (i in dac.indices) dac[i] /= sum
    }

    fun output(x: Int, saturate: Boolean = false): Double {
        var v = 0.0
        for (i in 0 until bits) v += if (x shr i and 1 != 0) dac[i] else dac[i] * leakage
        return if (saturate) 1.1 * v + (1 - 1.1) * 1.1 * v * v * v else v
    }

    private companion object { const val INFINITE = 1e6 }
}

/** A smooth curve through points, without overshoot. */
private class Curve(private val x: DoubleArray, y: DoubleArray) {
    private val n = x.size - 1
    private val a = DoubleArray(n); private val b = DoubleArray(n); private val c = DoubleArray(n + 1); private val d = y
    private var at = 0
    var value = 0.0; private set
    var slope = 0.0; private set

    init {
        val dx = DoubleArray(n) { x[it + 1] - x[it] }; val m = DoubleArray(n) { (y[it + 1] - y[it]) / dx[it] }
        c[0] = m[0]; c[n] = m[n - 1]
        for (i in 1 until n) if (m[i - 1] * m[i] > 0) {
            val both = dx[i - 1] + dx[i]
            c[i] = 3 * both / ((both + dx[i]) / m[i - 1] + (both + dx[i - 1]) / m[i])
        }
        for (i in 0 until n) {
            val k = c[i] + c[i + 1] - m[i] - m[i]
            b[i] = (m[i] - c[i] - k) / dx[i]; a[i] = k / dx[i] / dx[i]
        }
    }

    fun at(v: Double) {
        if (v < x[at] || v > x[at + 1] && at < n - 1) { at = 0; while (at < n - 1 && v > x[at + 1]) at++ }
        val t = v - x[at]
        value = ((a[at] * t + b[at]) * t + c[at]) * t + d[at]
        slope = (3 * a[at] * t + 2 * b[at]) * t + c[at]
    }
}

/** What differs between the two chips, worked out once: the filter's amplifiers as tables of 16-bit voltages. */
internal class SidModel private constructor(val old: Boolean) {
    private val points = if (old) OPAMP_6581 else OPAMP_8580
    private val capacitor = if (old) 470e-12 else 22e-9
    private val threshold = if (old) 1.31 else 0.80
    private val ucox = if (old) 20e-6 else 100e-6
    private val top = (if (old) 12 * 1.015 else 9 * 1.01) - threshold
    private val vmin = points[0]
    private val vmax = maxOf(top, points[1])
    private val n16 = 65535 / (vmax - vmin)
    private val current = (vmax - vmin) * (ucox / 2 * 1.0e-6 / capacitor)

    fun norm(v: Double) = (n16 * (v - vmin)).toInt() and 0xFFFF

    val envelope: FloatArray
    val wave: FloatArray
    /** The voltage at which a silent voice rests. In the 6581 it moves with the envelope. */
    private val rest = DoubleArray(256)
    private val swing = if (old) 1.5 else 0.24
    /** Waves side by side: none, triangle, saw and both, and then what they turn into when they are mixed. */
    val waves = Array(4) { w -> IntArray(4096) { i ->
        val tri = (if (i and 0x800 == 0) i else i xor 0xFFF) shl 1
        when (w) { 0 -> 0xFFF; 1 -> tri; 2 -> i; else -> i and (i shl 1) }
    } }
    val mixed: Array<IntArray>

    val summer: CharArray
    val mixer: CharArray
    val volume: CharArray
    val resonance: CharArray
    val opampBack = CharArray(65536)

    // The 6581's voltage controlled resistors
    val nTop = norm(top)
    private val nThreshold = norm(threshold)
    private val nMin = (n16 * vmin).toInt() and 0xFFFF
    val gate: CharArray
    val flow: IntArray
    val cutoff: IntArray
    val kneeAt = nThreshold + nMin
    val snake = (8192 * current / 115).toInt() and 0xFFFF
    /** The 8580's cutoff is a row of transistors that all see this voltage. */
    val nGate = norm(4.75 * 1.01 * (1.8 - 0.5 * 3 / 5) - threshold)

    init {
        Ladder(8, old).let { l ->
            envelope = FloatArray(256) { l.output(it).toFloat() }
            for (i in 0..255) rest[i] = if (old) 5 * 1.015 + 0.2143 * l.output(i) else 4.75 * 1.01
        }
        Ladder(12, old).let { l -> val zero = l.output(if (old) 0x380 else 0x800, old); wave = FloatArray(4096) { (l.output(it, old) - zero).toFloat() } }
        mixed = Array(5) { k -> pulldown((if (old) MIX_6581 else MIX_8580)[k]) }

        // The voltage between an amplifier's output and input, and its input
        val n = points.size / 2
        Curve(DoubleArray(n) { n16 * (points[it * 2] - points[it * 2 + 1]) / 2 + 32768 }, DoubleArray(n) { n16 * (points[it * 2] - vmin) }).let { c ->
            for (x in 0..65535) { c.at(x.toDouble()); opampBack[x] = if (c.value > 0) (c.value.toInt() and 0xFFFF).toChar() else 0.toChar() }
        }
        summer = CharArray(20 shl 16); mixer = CharArray(1 + (28 shl 16)); volume = CharArray(16 shl 16); resonance = CharArray(16 shl 16)
        var at = 0
        for (k in 2..6) { amplifier(k.toDouble(), summer, at, k shl 16, k); at += k shl 16 }
        amplifier(0.0, mixer, 0, 1, 1); at = 1
        for (k in 1..7) { amplifier(k * if (old) 8 / (6 * RATIO) else 8 / 5.0, mixer, at, k shl 16, k); at += k shl 16 }
        for (v in 0..15) amplifier(v / if (old) 12.0 else 16.0, volume, v shl 16, 65536, 1)
        for (r in 0..15) amplifier(if (old) (15 - r) / 8.0 else RESONANCE_8580[r], resonance, r shl 16, 65536, 1)

        if (old) {
            val range = n16 * (top - vmin)
            gate = CharArray(65536) { ((range - sqrt(it * 65536.0)).toInt() and 0xFFFF).toChar() }
            val ut = 1.380649e-23 * (27 + 273.15) / 1.602176634e-19
            val scale = 32767 / (vmax - vmin) * 1.0e-6 / capacitor * 2 * ut * ut * 9
            flow = IntArray(65536) { val l = ln1p(exp((it - 32768) / (n16 * 2 * ut))); (scale * l * l * ucox).toInt() and 0xFFFF }
            val dac = Ladder(11, true)
            cutoff = IntArray(2048) { val vw = nTop - norm(7.15 + dac.output(it) * 2.63); vw * vw ushr 1 }
        } else {
            gate = CharArray(0); flow = IntArray(0)
            cutoff = IntArray(2048) { (131072 * current * (if (it == 0) 0.5 else it.toDouble()) * 0.00615).toInt() and 0xFFFF }
        }
    }

    fun voice(v: Float, env: Int) = norm(v * swing + rest[env])

    /** The output of an amplifier with gain [n] for every input. The curves are smooth, so most points come from their neighbors. */
    private fun amplifier(n: Double, out: CharArray, at: Int, size: Int, inputs: Int) {
        val op = Curve(DoubleArray(points.size / 2) { points[it * 2] }, DoubleArray(points.size / 2) { points[it * 2 + 1] })
        var x = vmin
        fun solve(vi: Double): Double {
            var lo = vmin; var hi = vmax
            val g = n + 1; val c = n * maxOf(top - vi, 0.0).pow(2)
            while (true) {
                val was = x
                op.at(x); val vo = op.value
                val bx = maxOf(top - x, 0.0); val bo = maxOf(top - vo, 0.0)
                val f = g * bx * bx - c - bo * bo
                x -= f / (2 * (bo * op.slope - g * bx))
                if (abs(x - was) < 1e-8) { op.at(x); return n16 * (op.value - vmin) }
                if (f < 0) hi = was else lo = was
                if (x <= lo || x >= hi) x = (lo + hi) / 2
            }
        }
        val step = 1.0 / n16 / inputs
        fun put(i: Int, v: Double) { out[at + i] = (v.toInt() and 0xFFFF).toChar() }
        var last = solve(vmin); put(0, last)
        var i = 0
        while (i < size - 1) {
            val to = minOf(i + STRIDE, size - 1); val half = (i + to) / 2
            val middle = if (half > i) solve(vmin + half * step) else last
            val v = solve(vmin + to * step)
            // Where it bends, every point is worked out.
            val bends = half > i && abs(last + (v - last) * (half - i) / (to - i) - middle) > 0.5
            if (bends) x = vmin + i * step
            for (k in i + 1 until to) put(k, if (bends) solve(vmin + k * step) else last + (v - last) * (k - i) / (to - i))
            put(to, v); last = v; i = to
        }
    }

    /** Two waves at once pull each other's bits down. How strongly was measured on real chips: [m] is the average one. */
    private fun pulldown(m: FloatArray): IntArray {
        fun far(d: Float, i: Int) = when (m[0].toInt()) { 0 -> d.pow(-i); 1 -> 1f / (1f + i * d); else -> 1f / (1f + (i * i) * d) }
        val weight = FloatArray(25)
        weight[12] = 1f
        for (i in 1..12) { weight[12 - i] = far(m[4], i); weight[12 + i] = far(m[5], i) }
        return IntArray(4096) { w ->
            val bit = FloatArray(12) { if (w shr it and 1 != 0) 1f else 0f }; bit[11] *= m[2]
            var v = 0
            for (b in 0..11) if (bit[b] > 0) {
                var sum = 0f; var n = 0f
                for (o in 0..11) if (o != b) { val k = weight[b - o + 12]; sum += (1f - bit[o]) * k; n += k }
                if (1f - (sum - m[3]) / n > m[1]) v = v or (1 shl b)
            }
            v
        }
    }

    companion object {
        const val RATIO = 1.07
        /** Every how many points an amplifier is worked out for real. */
        internal var STRIDE = 16
        private val both = arrayOfNulls<SidModel>(2)
        fun get(old: Boolean): SidModel = synchronized(both) { val i = if (old) 0 else 1; both[i] ?: SidModel(old).also { both[i] = it } }
        internal fun fresh(old: Boolean) = SidModel(old)

        // Input and output voltages of the chips' amplifiers
        private val OPAMP_6581 = doubleArrayOf(0.81, 10.31, 2.40, 10.31, 2.60, 10.30, 2.70, 10.29, 2.80, 10.26, 2.90, 10.17, 3.00, 10.04, 3.10, 9.83,
            3.20, 9.58, 3.30, 9.32, 3.50, 8.69, 3.70, 8.00, 4.00, 6.89, 4.40, 5.21, 4.54, 4.54, 4.60, 4.19, 4.80, 3.00, 4.90, 2.30, 4.95, 2.03, 5.00, 1.88,
            5.05, 1.77, 5.10, 1.69, 5.20, 1.58, 5.40, 1.44, 5.60, 1.33, 5.80, 1.26, 6.00, 1.21, 6.40, 1.12, 7.00, 1.02, 7.50, 0.97, 8.50, 0.89, 10.00, 0.81, 10.31, 0.81)
        private val OPAMP_8580 = doubleArrayOf(1.30, 8.91, 4.76, 8.91, 4.77, 8.90, 4.78, 8.88, 4.785, 8.86, 4.79, 8.80, 4.795, 8.60, 4.80, 8.25, 4.805, 7.50,
            4.81, 6.10, 4.815, 4.05, 4.82, 2.27, 4.825, 1.65, 4.83, 1.55, 4.84, 1.47, 4.85, 1.43, 4.87, 1.37, 4.90, 1.34, 5.00, 1.30, 5.10, 1.30, 8.91, 1.30)
        private val RESONANCE_8580 = DoubleArray(16) {
            fun beside(r: Double) = 1.4 * r / (1.4 + r)
            (when (it and 3) { 0 -> 1.4; 1 -> beside(15.3); 2 -> beside(7.3); else -> beside(4.7) }) / doubleArrayOf(1.0, 1.4, 2.0, 2.8)[it shr 2]
        }
        // For triangle + saw, triangle + pulse, saw + pulse, all three, and pulse + noise: how the pull fades with distance (0 a power,
        // 1 linear, 2 by the square), the threshold, the weight of the top bit, the pulse's strength, and the reach to either side
        private val MIX_6581 = arrayOf(floatArrayOf(0f, 0.79111582f, 1.06053483f, 0f, 1.97922957f, 2.67848182f), floatArrayOf(1f, 0.941692829f, 1f, 1.80072665f, 0.033124879f, 0.232303441f),
            floatArrayOf(1f, 1.09394681f, 1.42332006f, 3.44251633f, 0.0797301158f, 0.102444135f), floatArrayOf(1f, 1.53609717f, 0.0391017497f, 1.67601228f, 1.44580793f, 1.42448807f),
            floatArrayOf(0f, 0.96f, 1f, 2.5f, 1.1f, 1.2f))
        private val MIX_8580 = arrayOf(floatArrayOf(0f, 0.853578329f, 1.09615636f, 0f, 1.8819375f, 6.80794907f), floatArrayOf(0f, 0.929835618f, 1f, 1.12836814f, 1.10453653f, 1.48065746f),
            floatArrayOf(2f, 0.911938608f, 0.996440411f, 1.2278074f, 0.000117214302f, 0.18948476f), floatArrayOf(0f, 0.938004673f, 1.04827631f, 1.21178246f, 0.915959001f, 1.42698038f),
            floatArrayOf(0f, 0.95f, 1f, 1.15f, 1f, 1.45f))
    }
}

/** The chip. Registers 0 to 24 are the real ones. */
class Sid(old: Boolean, lift: Float = if (old) 0f else -0.9f) {
    private val m = SidModel.get(old)
    private val waves = Array(3) { Wave() }
    private val envelopes = Array(3) { Envelope() }
    val mute = BooleanArray(3)

    init { for (i in 0..2) { waves[i].before = waves[(i + 2) % 3]; waves[i].after = waves[(i + 1) % 3] } }

    /** An envelope as it is now, 0 to 255. */
    fun level(v: Int) = envelopes[v].counter

    // ---- filter ---------------------------------------------------------------------------

    private var fc = 0; private var res = 0; private var routed = 0; private var mode = 0; private var vol = 0
    private var sumAt = 0; private var mixAt = 0; private var volAt = 0; private var resAt = 0
    private var hp = 0; private var bp = 0; private var lp = 0
    // The two integrators: the input and the charge of each one's capacitor
    private var x1 = 16384; private var c1 = 16384; private var x2 = 16384; private var c2 = 16384
    /** A steady voltage at the chip's audio input, as with the resistor that people solder in to make samples louder. */
    private val lift = lift

    private fun mixing() {
        val filtered = (0..2).count { routed shr it and 1 != 0 }
        val direct = (0..1).count { routed shr it and 1 == 0 } + (if (routed and 4 == 0 && mode and 8 == 0) 1 else 0) + 1 + Integer.bitCount(mode and 7)
        sumAt = SUMMER[filtered]; mixAt = MIXER[direct]; volAt = vol shl 16; resAt = res shl 16
    }

    fun write(r: Int, value: Int) {
        val v = value and 255
        if (r < 21) {
            val w = waves[r / 7]; val e = envelopes[r / 7]
            when (r % 7) {
                0 -> w.freq = w.freq and 0xFF00 or v
                1 -> w.freq = w.freq and 0xFF or (v shl 8)
                2 -> w.width = w.width and 0xF00 or v
                3 -> w.width = w.width and 0xFF or (v and 15 shl 8)
                4 -> { w.control(v); e.control(v) }
                5 -> e.attackDecay(v)
                6 -> e.sustainRelease(v)
            }
        } else when (r) {
            21 -> fc = fc and 0x7F8 or (v and 7)
            22 -> fc = fc and 7 or (v shl 3)
            23 -> { res = v shr 4; routed = v and 7; mixing() }
            24 -> { vol = v and 15; mode = v shr 4; mixing() }
        }
    }

    private fun solve6581(vi: Int, x: Int, c: Int): Int {
        val top = m.nTop - x; val bottom = m.nTop - vi
        val top2 = top * top; val bottom2 = bottom * bottom // up to 32 bits, without a sign
        val snake = m.snake * (top2 - bottom2 shr 15)
        val vg = m.gate[(m.cutoff[fc] + (bottom2 ushr 1)) ushr 16].code - m.kneeAt
        return c + snake + (m.flow[(vg - x + 32768) and 0xFFFF] shl 15) - (m.flow[(vg - vi + 32768) and 0xFFFF] shl 15)
    }

    private fun solve8580(vi: Int, x: Int, c: Int): Int {
        val top = m.nGate - x; val bottom = if (vi < m.nGate) m.nGate - vi else 0
        return c + (m.cutoff[fc] * (top * top - bottom * bottom shr 15) shr 4)
    }

    private fun filter(): Int {
        var into = 0; var direct = 0
        for (i in 0..2) {
            val raw = m.wave[waves[i].output()]
            val env = envelopes[i].counter; val v = if (mute[i]) 0f else raw * m.envelope[env]
            if (routed shr i and 1 != 0) into += m.voice(v, env)
            else if (i < 2 || mode and 8 == 0) direct += m.voice(if (m.old) v * SidModel.RATIO.toFloat() else v, env)
        }
        hp = m.summer[sumAt + into + lp + m.resonance[resAt + bp].code].code
        c1 = if (m.old) solve6581(hp, x1, c1) else solve8580(hp, x1, c1)
        x1 = m.opampBack[(c1 shr 15) + 32768 and 0xFFFF].code; bp = x1 - (c1 shr 14)
        c2 = if (m.old) solve6581(bp, x2, c2) else solve8580(bp, x2, c2)
        x2 = m.opampBack[(c2 shr 15) + 32768 and 0xFFFF].code; lp = x2 - (c2 shr 14)
        direct += m.voice(if (m.old) lift * SidModel.RATIO.toFloat() else lift, 0)
        if (mode and 1 != 0) direct += lp
        if (mode and 2 != 0) direct += bp
        if (mode and 4 != 0) direct += hp
        return m.volume[volAt + m.mixer[mixAt + direct].code].code - 32768
    }

    // ---- the parts around the chip ----------------------------------------------------------

    private var low = 0; private var high = 0

    /** One cycle. The result is about 16 bits, after the filters on the computer's own board. */
    fun clock(): Int {
        for (w in waves) w.clock()
        for (e in envelopes) e.clock()
        val v = filter() shl 11
        val dl = LOW * (v - low) shr 7; val dh = HIGH * (low - high) shr 17
        low += dl; high += dh
        // An oscillator that comes around starts the next one over, if that one is set to follow it.
        for (w in waves) if (w.rose && w.after.sync && !(w.sync && w.before.rose)) w.after.phase = 0
        return low - high shr 11
    }

    /** Lets the voltages settle, so that switching the chip on makes no thump. */
    fun warmUp() { repeat(20000) { clock() }; high = low }

    private inner class Wave {
        lateinit var before: Wave; lateinit var after: Wave
        var freq = 0; var width = 0
        var phase = 0x555555
        var sync = false; var rose = false
        private var shape = 0; private var test = false
        private var table = m.waves[0]; private var pull: IntArray? = null
        private var ring = 0
        private var noNoise = 0xFFF; private var noPulse = 0xFFF; private var pulse = 0xFFF
        private var register = 0x7FFFFF; private var latch = 0x7FFFFF; private var pipeline = 0; private var testing = true
        private var noise = 0; private var noiseMask = 0xFFF
        private var out = 0
        private var fade = 0; private var refill = 0

        init { shift(0, 0); pipeline = 0 }

        fun control(v: Int) {
            val was = shape; val tested = test
            shape = v shr 4; test = v and 8 != 0; sync = v and 2 != 0
            ring = if (v and 4 != 0 && v and 0x20 == 0) 0x800000 else 0
            if (shape != was) {
                table = m.waves[shape and 3]
                pull = when (shape and 7) { 3 -> m.mixed[0]; 4 -> if (shape and 8 != 0) m.mixed[4] else null; 5 -> m.mixed[1]; 6 -> m.mixed[2]; 7 -> m.mixed[3]; else -> null }
                noNoise = if (shape and 8 != 0) 0 else 0xFFF; noiseMask = noNoise or noise
                noPulse = if (shape and 4 != 0) 0 else 0xFFF
                if (shape == 0) fade = if (m.old) 54000 else 800000
            }
            if (test != tested) {
                if (test) { phase = 0; pipeline = 0; latch = register; refill = if (m.old) 50000 else 986000 }
                else shift(was, shape)
            }
        }

        fun clock() {
            if (test) {
                if (refill != 0 && --refill == 0) {
                    register = register or (register shr 1) or 0x400000
                    if (register != 0x7FFFFF) refill = if (m.old) 15000 else 314300
                    latch = register; hear()
                }
                testing = true; pulse = 0xFFF; rose = false
                return
            }
            val was = phase
            phase = phase + freq and 0xFFFFFF
            val up = was.inv() and phase
            rose = up and 0x800000 != 0
            if (up and 0x080000 != 0) pipeline = 2
            else if (pipeline != 0) { if (--pipeline == 0) shift(shape, shape) else { testing = false; latch = register } }
        }

        fun output(): Int {
            if (shape != 0) {
                out = table[phase xor (before.phase.inv() and ring) shr 12] and (noPulse or pulse) and noiseMask
                pull?.let { out = it[out] }
                // On the 6581 a mixed saw can hold the oscillator's own top bit down.
                if (m.old && shape and 2 != 0 && out and 0x800 == 0) { rose = false; phase = phase and 0x7FFFFF }
                if (shape > 8) {
                    // Noise mixed with other waves is written back into its register, and soon falls silent.
                    if (pipeline != 1 && !test) { register = register and (KEPT or back(out)); noise = noise and out } else noise = out
                    noiseMask = noNoise or noise
                }
            } else if (fade != 0 && --fade == 0) {
                out = out and (out shr 1)
                if (out != 0) fade = if (m.old) 1400 else 50000
            }
            pulse = if (phase shr 12 >= width) 0xFFF else 0
            return out
        }

        private fun shift(was: Int, now: Int) {
            val keeps = was <= 8 || now < 8 || now == 8 && was != 15 || m.old && (was and 3 == 1 && now and 3 == 2 || was and 3 == 2 && now and 3 == 1) || was == 12 || now == 12
            if (!keeps) latch = register and KEPT or back(out)
            val top = ((if (testing) 1 else 0) or latch) shl 22
            register = (latch shr 1) or ((top xor (latch shl 17)) and 0x400000)
            hear()
        }

        private fun hear() {
            val r = register
            noise = (r and 0x4 shl 9) or (r and 0x10 shl 6) or (r and 0x100 shl 1) or (r and 0x800 shr 3) or (r and 0x2000 shr 6) or
                (r and 0x20000 shr 11) or (r and 0x100000 shr 15) or (r and 0x400000 shr 18)
            noiseMask = noNoise or noise
        }

        private fun back(o: Int) = (o and 0x800 shr 9) or (o and 0x400 shr 6) or (o and 0x200 shr 1) or (o and 0x100 shl 3) or (o and 0x80 shl 6) or
            (o and 0x40 shl 11) or (o and 0x20 shl 15) or (o and 0x10 shl 18)
    }

    private class Envelope {
        var counter = 0
        private var timer = 0x7FFF; private var rate = RATES[0]; private var restart = false
        private var slow = 0; private var slowness = 1; private var nextSlowness = 0
        private var stateIn = 0; private var stepIn = 0; private var slowIn = 0
        private var state = RELEASE; private var next = RELEASE
        private var counting = true; private var gate = false
        private var attack = 0; private var decay = 0; private var sustain = 0; private var release = 0

        fun control(v: Int) {
            val on = v and 1 != 0
            if (on == gate) return
            gate = on
            if (on) {
                next = ATTACK; stateIn = 2
                if (restart || slowIn == 2) stepIn = if (slowness == 1 || slowIn == 2) 2 else 4
                else if (slowIn == 1) stateIn = 3
            } else { next = RELEASE; stateIn = if (stepIn > 0) 3 else 2 }
        }
        fun attackDecay(v: Int) {
            attack = v shr 4; decay = v and 15
            if (state == ATTACK) rate = RATES[attack] else if (state == DECAY) rate = RATES[decay]
        }
        fun sustainRelease(v: Int) {
            sustain = (v shr 4) * 17; release = v and 15
            if (state == RELEASE) rate = RATES[release]
        }

        fun clock() {
            if (nextSlowness > 0) { slowness = nextSlowness; nextSlowness = 0 }
            if (stateIn != 0) {
                stateIn--
                when (next) {
                    ATTACK -> if (stateIn == 1) rate = RATES[decay] else if (stateIn == 0) { state = ATTACK; rate = RATES[attack]; counting = true }
                    DECAY -> if (stateIn == 0) { state = DECAY; rate = RATES[decay] }
                    else -> if (state == ATTACK && stateIn == 0 || state == DECAY && stateIn == 1) { state = RELEASE; rate = RATES[release] }
                }
            }
            if (stepIn != 0 && --stepIn == 0) {
                if (counting) {
                    if (state == ATTACK) { counter = counter + 1 and 255; if (counter == 255) { next = DECAY; stateIn = 3 } }
                    else { counter = counter - 1 and 255; if (counter == 0) counting = false }
                    // The fall gets slower in steps, which bends it like a real one.
                    when (counter) { 255, 0 -> nextSlowness = 1; 93 -> nextSlowness = 2; 54 -> nextSlowness = 4; 26 -> nextSlowness = 8; 14 -> nextSlowness = 16; 6 -> nextSlowness = 30 }
                }
            } else if (slowIn != 0 && --slowIn == 0) {
                slow = 0
                if (state == DECAY && counter != sustain || state == RELEASE) stepIn = 1
            } else if (restart) {
                timer = 0x7FFF; restart = false
                if (state == ATTACK) { slow = 0; stepIn = 2 }
                else if (counting && ++slow == slowness) slowIn = if (slowness != 1) 2 else 1
            }
            // The timer is a shift register, so its values come in a scrambled order. It only starts over when it meets the rate.
            if (timer != rate) timer = (timer shr 1) or ((timer shl 14 xor (timer shl 13)) and 0x4000) else restart = true
        }

        private companion object {
            const val ATTACK = 0; const val DECAY = 1; const val RELEASE = 2
            val RATES = intArrayOf(0x007F, 0x3000, 0x1E00, 0x0660, 0x0182, 0x5573, 0x000E, 0x3805, 0x2424, 0x2220, 0x090C, 0x0ECD, 0x010E, 0x23F7, 0x5237, 0x64A8)
        }
    }

    companion object {
        /** The clock of a European C64. */
        const val CLOCK = 985248.0
        private val SUMMER = IntArray(5) { n -> (2 until 2 + n).sum() shl 16 }
        private val MIXER = IntArray(8) { n -> if (n == 0) 0 else 1 + ((1 until n).sum() shl 16) }
        /** The noise register's bits that no output is taken from */
        private const val KEPT = 0x7FFFFF and (0x4 or 0x10 or 0x100 or 0x800 or 0x2000 or 0x20000 or 0x100000 or 0x400000).inv()
        private val LOW = (1 / (1 + 10e3 * 1000e-12 * CLOCK) * 128 + 0.5).toInt()
        private val HIGH = (1 / (1 + 10e3 * 10e-6 * CLOCK) * 131072 + 0.5).toInt()
    }
}
