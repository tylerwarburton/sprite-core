package dev.opencoms.phone

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Every sound in here is 16 kHz mono. */
internal const val SOUND_RATE = 16_000

/**
 * What the voice model listens to: 80 mel bands every 10 ms, computed the way Kaldi does (25 ms Hamming windows), with each
 * band's average taken out. The model was trained on exactly this, so the numbers have to agree.
 */
internal object VoiceBands {
    const val BANDS = 80
    private const val FRAME = 400
    private const val STEP = 160
    private const val FFT = 512
    private val window = FloatArray(FRAME) { (0.54 - 0.46 * cos(2 * PI * it / (FRAME - 1))).toFloat() }
    private fun mel(hz: Double) = 1127.0 * ln(1.0 + hz / 700.0)

    /** For each band the first bin it hears, and how well it hears each bin from there. */
    private val filters: List<Pair<Int, FloatArray>> = run {
        val low = mel(20.0)
        val step = (mel(SOUND_RATE / 2.0) - low) / (BANDS + 1)
        (0 until BANDS).map { b ->
            val left = low + b * step
            val weights = (0 until FFT / 2).map { i ->
                val m = mel(i * SOUND_RATE / FFT.toDouble())
                if (m <= left || m >= left + 2 * step) 0.0 else if (m <= left + step) (m - left) / step else (left + 2 * step - m) / step
            }
            val from = weights.indexOfFirst { it > 0 }.coerceAtLeast(0)
            from to weights.subList(from, max(from, weights.indexOfLast { it > 0 } + 1)).map { it.toFloat() }.toFloatArray()
        }
    }

    /** Row after row; empty when the sound is shorter than one window. */
    fun of(pcm: ShortArray): FloatArray {
        val rows = if (pcm.size < FRAME) 0 else 1 + (pcm.size - FRAME) / STEP
        val out = FloatArray(rows * BANDS)
        val re = FloatArray(FFT)
        val im = FloatArray(FFT)
        for (r in 0 until rows) {
            val at = r * STEP
            var mean = 0f
            for (i in 0 until FRAME) mean += pcm[at + i]
            mean /= FRAME
            re.fill(0f)
            im.fill(0f)
            for (i in FRAME - 1 downTo 0) {
                val x = pcm[at + i] - mean
                val before = pcm[at + max(i - 1, 0)] - mean
                re[i] = (x - 0.97f * before) * window[i]
            }
            fft(re, im)
            for ((b, f) in filters.withIndex()) {
                var sum = 0f
                for ((i, w) in f.second.withIndex()) sum += w * (re[f.first + i] * re[f.first + i] + im[f.first + i] * im[f.first + i])
                out[r * BANDS + b] = ln(max(sum, 1.1920929e-7f))
            }
        }
        for (b in 0 until BANDS) {
            var mean = 0f
            for (r in 0 until rows) mean += out[r * BANDS + b]
            mean /= max(rows, 1)
            for (r in 0 until rows) out[r * BANDS + b] -= mean
        }
        return out
    }

    private fun fft(re: FloatArray, im: FloatArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) {
                re[i] = re[j].also { re[j] = re[i] }
                im[i] = im[j].also { im[j] = im[i] }
            }
        }
        var len = 2
        while (len <= n) {
            val half = len / 2
            for (k in 0 until half) {
                val c = turnRe[k * (n / len)]
                val s = turnIm[k * (n / len)]
                var i = k
                while (i < n) {
                    val r = re[i + half] * c - im[i + half] * s
                    val m = re[i + half] * s + im[i + half] * c
                    re[i + half] = re[i] - r
                    im[i + half] = im[i] - m
                    re[i] += r
                    im[i] += m
                    i += len
                }
            }
            len *= 2
        }
    }

    private val turnRe = FloatArray(FFT / 2) { cos(-2 * PI * it / FFT).toFloat() }
    private val turnIm = FloatArray(FFT / 2) { sin(-2 * PI * it / FFT).toFloat() }
}

/** How alike two voices are: 1 the same, around 0 strangers. Both have length 1. */
internal fun alike(a: FloatArray, b: FloatArray): Float = if (a.size != b.size) 0f else a.indices.sumOf { (a[it] * b[it]).toDouble() }.toFloat()

internal fun FloatArray.toLengthOne(): FloatArray {
    val l = sqrt(sumOf { (it * it).toDouble() }).toFloat()
    return if (l == 0f) this else FloatArray(size) { this[it] / l }
}

/** Loudness in dB below the loudest possible, pitch in Hz (null in whispers and noise). */
internal data class Heard(val db: Float, val hz: Float?)

/** Listens to one line as its sound comes by, in windows of 40 ms. */
internal class ToneMeter {
    private val buf = FloatArray(SOUND_RATE / 25)
    private var n = 0
    private val loud = mutableListOf<Float>()
    private val pitch = mutableListOf<Pair<Float, Float>>()

    fun hear(pcm: ShortArray, from: Int, to: Int) {
        for (i in from until to) {
            buf[n++] = pcm[i] / 32768f
            if (n == buf.size) {
                window()
                n = 0
            }
        }
    }

    private fun window() {
        val power = buf.sumOf { (it * it).toDouble() } / buf.size
        val db = (10 * log10(max(power, 1e-10))).toFloat()
        loud += db
        pitchOf(buf)?.let { pitch += db to it }
    }

    /** From the louder half: the quieter one is gaps between words. Null when there was next to nothing to hear. */
    fun result(): Heard? {
        if (loud.size < MIN_WINDOWS) return null
        val half = loud.sorted().let { it.subList(it.size / 2, it.size) }
        val hz = pitch.filter { it.first >= half.first() }.map { it.second }
        return Heard(half.average().toFloat(), if (hz.size >= MIN_WINDOWS / 2) median(hz) else null)
    }

    companion object {
        private const val MIN_WINDOWS = 12
        private const val LOW_HZ = 70
        private const val HIGH_HZ = 400

        /** Finds the shift at which the sound best repeats itself. At half the rate, which is plenty for a voice. */
        internal fun pitchOf(x: FloatArray): Float? {
            val n = x.size / 2
            val y = FloatArray(n) { (x[2 * it] + x[2 * it + 1]) / 2 }
            val mean = y.average().toFloat()
            for (i in y.indices) y[i] -= mean
            val rate = SOUND_RATE / 2
            val lags = rate / HIGH_HZ..min(rate / LOW_HZ, n - n / 3)
            val score = FloatArray(lags.last + 2)
            for (lag in lags.first - 1..lags.last + 1) {
                var a = 0f; var b = 0f; var c = 0f
                for (i in 0 until n - lag) { a += y[i] * y[i + lag]; b += y[i] * y[i]; c += y[i + lag] * y[i + lag] }
                score[lag] = if (b <= 1e-7f || c <= 1e-7f) 0f else a / sqrt(b * c)
            }
            val best = lags.maxOf { score[it] }
            if (best < 0.6f) return null
            // Every double of the right shift fits as well, so take the first good peak.
            val lag = lags.first { score[it] >= best * 0.92f && score[it] >= score[it - 1] && score[it] >= score[it + 1] || score[it] == best }
            return rate.toFloat() / lag
        }
    }
}

internal fun median(x: List<Float>): Float = x.sorted().let { if (it.size % 2 == 1) it[it.size / 2] else (it[it.size / 2 - 1] + it[it.size / 2]) / 2 }

/**
 * Sets each line against how the same person usually sounds in the same recording: louder, faster, higher. It measures
 * and never says what somebody feels.
 */
internal object Tones {
    /** [heard] by line; [level] = its loudness can be trusted. Lines too short to say anything are left out. */
    fun of(lines: List<TranscriptLine>, heard: Map<Int, Heard>, level: Boolean = true): Map<Int, LineTone> {
        val pace = lines.mapIndexedNotNull { i, l ->
            val s = ((l.end ?: return@mapIndexedNotNull null) - l.at) / 1000f
            val letters = l.text.count { it.isLetterOrDigit() }
            if (s < 1f || letters < 8) null else i to letters / s
        }.toMap()
        fun usual(who: Int, of: (Int) -> Float?): Pair<Float, Float>? {
            val all = lines.indices.filter { lines[it].who == who }.mapNotNull(of)
            if (all.size < ENOUGH) return null
            val m = median(all)
            return m to median(all.map { abs(it - m) }) * 1.48f
        }
        val people = lines.map { it.who }.distinct()
        val db = people.associateWith { usual(it) { i -> heard[i]?.db } }
        val high = people.associateWith { usual(it) { i -> heard[i]?.hz?.let(::log2) } }
        val fast = people.associateWith { usual(it) { i -> pace[i]?.let(::log2) } }
        return lines.indices.mapNotNull { i ->
            val h = heard[i] ?: return@mapNotNull null
            val who = lines[i].who
            /** Far enough to hear, and far for this person. */
            fun off(x: Float?, usual: Pair<Float, Float>?, least: Float): Int {
                if (x == null || usual == null) return 0
                val d = x - usual.first
                return if (abs(d) < least || abs(d) < 2 * usual.second) 0 else if (d > 0) 1 else -1
            }
            val notes = buildList {
                if (level) when (off(h.db, db[who], 5f)) { 1 -> add("louder"); -1 -> add("quieter") }
                when (off(h.hz?.let(::log2), high[who], 3f / 12)) { 1 -> add("higher"); -1 -> add("lower") }
                when (off(pace[i]?.let(::log2), fast[who], 0.45f)) { 1 -> add("faster"); -1 -> add("slower") }
            }
            i to LineTone(h.db, h.hz, pace[i], notes)
        }.toMap()
    }

    /** Fewer lines than this, and there is no "usual". */
    private const val ENOUGH = 5
}
