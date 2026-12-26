package dev.davide.redshift.dsp

import kotlin.math.PI
import kotlin.math.cos

/**
 * Analysis windows, as coefficient arrays built once per frame size.
 *
 * The choice of window is the single most consequential decision in this app. A rectangular
 * window's leakage skirt falls off as 1/f and would bury a hand's -55 dBc reflection under the
 * carrier's own spectral spread for hundreds of hertz either side — every gesture would read as
 * carrier. A four-term Blackman-Harris puts its sidelobes at -92 dB, comfortably below anything
 * being measured, and pays for it with a main lobe four bins wide. Those four bins are why
 * [SidebandAnalyzer.GUARD_BINS] exists.
 */
object Windows {

    /** Four-term Blackman-Harris. Sidelobes -92 dB, main lobe half-width 4 bins. */
    fun blackmanHarris(size: Int): DoubleArray {
        val a0 = 0.35875; val a1 = 0.48829; val a2 = 0.14128; val a3 = 0.01168
        return DoubleArray(size) { n ->
            val x = 2.0 * PI * n / (size - 1)
            a0 - a1 * cos(x) + a2 * cos(2 * x) - a3 * cos(3 * x)
        }
    }

    /**
     * Mean of the window, which is the factor by which it shrinks a coherent tone. Dividing a peak
     * bin magnitude by `size * coherentGain / 2` turns it back into the amplitude of the sine that
     * produced it, so full scale reads as 1.0.
     */
    fun coherentGain(window: DoubleArray): Double = window.sum() / window.size
}
