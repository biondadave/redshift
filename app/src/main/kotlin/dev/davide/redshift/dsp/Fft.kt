package dev.davide.redshift.dsp

import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.PI

/**
 * Iterative radix-2 Cooley-Tukey FFT, in place, with the twiddles precomputed once.
 *
 * Doubles rather than floats because of what this is pointed at: the carrier leaking straight from
 * the speaker into the mic sits 50-70 dB above the sidebands the whole app is trying to read, and
 * arithmetic noise from the transform itself has to stay well under that gap.
 *
 * One instance is not safe to share across threads — [transform] writes into the arrays it is
 * handed and nothing else, but the scratch-free design assumes a single caller.
 */
class Fft(val size: Int) {

    init {
        require(size >= 2 && size and (size - 1) == 0) { "size must be a power of two, was $size" }
    }

    private val cosTable = DoubleArray(size / 2) { cos(2.0 * PI * it / size) }
    private val sinTable = DoubleArray(size / 2) { sin(2.0 * PI * it / size) }

    /** Bit-reversal permutation index, precomputed so the hot path is a swap loop. */
    private val reversed = IntArray(size).also { table ->
        val bits = Integer.numberOfTrailingZeros(size)
        for (i in 0 until size) table[i] = Integer.reverse(i) ushr (32 - bits)
    }

    /**
     * Replaces [re]/[im] with their forward DFT. Both arrays must be [size] long.
     *
     * Unnormalised: a full-scale complex exponential comes back with magnitude [size]. Callers
     * that care about absolute level divide by the window's coherent gain — see [Windows].
     */
    fun transform(re: DoubleArray, im: DoubleArray) {
        require(re.size == size && im.size == size) { "arrays must be $size long" }

        for (i in 0 until size) {
            val j = reversed[i]
            if (j > i) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }

        var span = 2
        while (span <= size) {
            val half = span / 2
            val step = size / span
            var start = 0
            while (start < size) {
                var k = 0
                for (i in start until start + half) {
                    val j = i + half
                    val wr = cosTable[k]
                    val wi = -sinTable[k]
                    val tr = re[j] * wr - im[j] * wi
                    val ti = re[j] * wi + im[j] * wr
                    re[j] = re[i] - tr
                    im[j] = im[i] - ti
                    re[i] += tr
                    im[i] += ti
                    k += step
                }
                start += span
            }
            span = span shl 1
        }
    }
}
