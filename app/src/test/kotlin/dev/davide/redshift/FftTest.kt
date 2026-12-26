package dev.davide.redshift

import dev.davide.redshift.dsp.Fft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

class FftTest {

    @Test
    fun `matches a naive DFT`() {
        val n = 64
        val random = Random(20000)
        val re = DoubleArray(n) { random.nextDouble(-1.0, 1.0) }
        val im = DoubleArray(n) { random.nextDouble(-1.0, 1.0) }
        val expectedRe = DoubleArray(n)
        val expectedIm = DoubleArray(n)

        for (k in 0 until n) {
            for (t in 0 until n) {
                val angle = -2.0 * PI * k * t / n
                expectedRe[k] += re[t] * cos(angle) - im[t] * sin(angle)
                expectedIm[k] += re[t] * sin(angle) + im[t] * cos(angle)
            }
        }

        Fft(n).transform(re, im)

        for (k in 0 until n) {
            assertEquals("bin $k real", expectedRe[k], re[k], 1e-9)
            assertEquals("bin $k imag", expectedIm[k], im[k], 1e-9)
        }
    }

    @Test
    fun `puts a bin-centred cosine in exactly one bin`() {
        val n = 1024
        val bin = 37
        val re = DoubleArray(n) { cos(2.0 * PI * bin * it / n) }
        val im = DoubleArray(n)

        Fft(n).transform(re, im)

        val magnitudes = DoubleArray(n / 2 + 1) { hypot(re[it], im[it]) }
        assertEquals(n / 2.0, magnitudes[bin], 1e-6)
        for (k in magnitudes.indices) {
            if (k != bin) assertTrue("bin $k leaked ${magnitudes[k]}", magnitudes[k] < 1e-6)
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun `rejects a size that is not a power of two`() {
        Fft(1000)
    }
}
