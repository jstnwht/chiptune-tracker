package app.chiptune.tracker

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/** Builds the 16 four-bit frames of a synth bank from its settings, by adding up harmonics. */
object Synth {
    val SHAPES = arrayOf("SAW", "SQUAR", "TRI")
    val FILTERS = arrayOf("LOWP", "HIGHP", "BANDP", "ALLP")
    val DISTS = arrayOf("CLIP", "FOLD", "WRAP")

    /** The settings that a synth starts out with: saw, square and triangle in turn. */
    fun first(bank: Int, i: Int) = when (i) {
        Song.SY_SHAPE -> bank % 3
        Song.SY_START_VOL, Song.SY_END_VOL -> 0x10
        Song.SY_START_CUT -> 0xFF
        Song.SY_END_CUT -> 0x20
        else -> 0
    }

    fun generate(s: Song, bank: Int) = s.put(Song.WAVE + bank * 512, make(s, bank))

    /** True when somebody has drawn on the bank's waves since its settings made them. */
    fun drawnOn(s: Song, bank: Int): Boolean {
        val m = make(s, bank)
        return m.indices.any { m[it].toInt() != s[Song.WAVE + bank * 512 + it] }
    }

    private fun make(s: Song, bank: Int) = make { s[Song.SYNTH + bank * 16 + it] }

    /** The 512 steps of 16 waves, from a function that has the settings. */
    fun make(s: (Int) -> Int): ByteArray {
        val out = ByteArray(512)
        val shape = s(Song.SY_SHAPE) % 3
        val filter = s(Song.SY_FILTER) and 3
        val res = (s(Song.SY_RES) and 15) / 15.0
        val dist = s(Song.SY_DIST) % 3
        for (f in 0 until 16) {
            val t = f / 15.0
            fun mix(x: Int, y: Int) = s(x) * (1 - t) + s(y) * t
            val gain = mix(Song.SY_START_VOL, Song.SY_END_VOL) / 16.0
            // Cutoff 00..FF covers half a harmonic up to all 16, evenly in pitch.
            val cut = 0.5 * Math.pow(2.0, mix(Song.SY_START_CUT, Song.SY_END_CUT) / 255.0 * 5.2)
            val warp = mix(Song.SY_START_WARP, Song.SY_END_WARP) / 255.0
            for (i in 0 until 32) {
                // Warp squeezes the cycle into its first part, for hard-sync style tones.
                var p = (i + 0.5) / 32 * (1 + warp * 3)
                p -= p.toInt()
                var v = 0.0
                for (k in 1..15) {
                    val amp = when (shape) {
                        0 -> 0.6 / k
                        1 -> if (k % 2 == 1) 1.1 / k else 0.0
                        else -> if (k % 2 == 1) 0.81 / (k * k) * (if (k % 4 == 1) 1 else -1) else 0.0
                    }
                    if (amp == 0.0) continue
                    val r = k / cut
                    val low = 1 / (1 + r * r * r * r)
                    val peak = exp(-abs(k - cut) * 1.2)
                    val g = when (filter) {
                        0 -> low
                        1 -> 1 - low
                        2 -> exp(-abs(k - cut) * 0.5)
                        else -> 1.0
                    } + res * 3 * peak
                    v += amp * g * sin(2 * PI * k * p)
                }
                v *= gain
                v = when (dist) {
                    0 -> v.coerceIn(-1.0, 1.0)
                    1 -> { var x = v; while (x > 1 || x < -1) x = if (x > 1) 2 - x else -2 - x; x }
                    else -> { var x = v; while (x > 1) x -= 2; while (x < -1) x += 2; x }
                }
                out[f * 32 + i] = (7.5 + v * 7.5).roundToInt().coerceIn(0, 15).toByte()
            }
        }
        return out
    }
}

/** Sixteen drum sounds, synthesized at start-up and reduced to 4 bits like Game Boy samples. */
object Kit {
    const val RATE = 11468.0
    val NAMES = arrayOf("BD1", "BD2", "SD1", "SD2", "CHH", "OHH", "CYM", "CLP",
        "TOL", "TOM", "TOH", "RIM", "COW", "SHK", "ZAP", "BLP")

    val samples: Array<FloatArray> by lazy { Array(16) { make(it) } }

    /** Drum [n] at another sample rate, in [levels] steps. */
    fun make(n: Int, rate: Double = RATE, levels: Int = 15): FloatArray {
        val len = doubleArrayOf(.28, .4, .2, .28, .05, .3, .7, .22, .3, .26, .22, .05, .25, .09, .2, .1)[n]
        val half = levels / 2.0
        val rnd = java.util.Random(n * 77L + 5)
        val out = FloatArray((len * rate).toInt())
        var ph = 0.0; var ph2 = 0.0; var last = 0.0; var hp = 0.0
        for (i in out.indices) {
            val t = i / rate
            val white = rnd.nextDouble() * 2 - 1
            hp = 0.6 * hp + (white - last) * 0.6; last = white
            fun osc(f: Double): Double { ph += f / rate; return sin(2 * PI * ph) }
            fun sq(f: Double, g: Double): Double {
                ph += f / rate; ph2 += g / rate
                return (if (ph % 1 < .5) .5 else -.5) + (if (ph2 % 1 < .5) .5 else -.5)
            }
            var v = when (n) {
                0 -> osc(48 + 220 * exp(-t * 38)) * exp(-t * 9) * 1.5
                1 -> osc(42 + 130 * exp(-t * 22)) * exp(-t * 6) * 1.7
                2 -> osc(180 + 90 * exp(-t * 40)) * exp(-t * 22) + white * exp(-t * 17) * .8
                3 -> osc(150 + 60 * exp(-t * 30)) * exp(-t * 16) * .7 + hp * exp(-t * 12)
                4 -> hp * exp(-t * 70)
                5 -> hp * exp(-t * 11)
                6 -> (hp + sq(3170.0, 4230.0) * .3) * exp(-t * 5)
                7 -> white * (if (t < .03) exp(-(t % .01) * 220) else exp(-(t - .03) * 22))
                8, 9, 10 -> { val f = 80.0 + (n - 8) * 45; osc(f + f * .7 * exp(-t * 18)) * exp(-t * 10) * 1.4 }
                11 -> sq(1700.0, 2450.0) * exp(-t * 80) * 1.2
                12 -> sq(540.0, 800.0) * exp(-t * 14)
                13 -> hp * sin(PI * t / len) * .8
                14 -> osc(120 + 3200 * exp(-t * 24)) * exp(-t * 9)
                else -> sq(880 + 4000 * t, 1320.0) * exp(-t * 26)
            }
            v *= (1 - t / len).coerceAtMost(.1) * 10
            out[i] = (((v.coerceIn(-1.0, 1.0) * half + half).roundToInt() - half) / half).toFloat()
        }
        return out
    }
}
