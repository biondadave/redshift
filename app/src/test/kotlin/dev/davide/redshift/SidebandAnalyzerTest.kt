package dev.davide.redshift

import dev.davide.redshift.dsp.SidebandAnalyzer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

/**
 * The analyser is fed synthetic air: a strong carrier plus one weak tone offset from it, which is
 * exactly what a single hand moving at a constant speed produces.
 *
 * The carrier sits on a bin centre throughout. Off-centre it would scallop by up to 3 dB and smear
 * across the guard band, which is a real effect on a phone but not one worth folding into an
 * assertion about whether the arithmetic is right.
 */
class SidebandAnalyzerTest {

    private val binHz = SidebandAnalyzer.SAMPLE_RATE.toDouble() / SidebandAnalyzer.FRAME_SIZE
    private val carrierBin = 3413
    private val carrierHz = carrierBin * binHz  // 19998.05 Hz

    private fun scene(reflectionOffsetBins: Int, reflectionDbc: Double): FloatArray {
        val amplitude = Math.pow(10.0, reflectionDbc / 20.0)
        val reflectionHz = carrierHz + reflectionOffsetBins * binHz
        return FloatArray(SidebandAnalyzer.FRAME_SIZE) { n ->
            val t = n.toDouble() / SidebandAnalyzer.SAMPLE_RATE
            (0.5 * sin(2.0 * PI * carrierHz * t) +
                0.5 * amplitude * sin(2.0 * PI * reflectionHz * t)).toFloat()
        }
    }

    @Test
    fun `finds the carrier and reports it near full scale`() {
        val frame = analyzer().analyze(scene(reflectionOffsetBins = 0, reflectionDbc = -200.0))

        assertEquals(carrierHz, frame.carrierHz, binHz / 2)
        assertEquals(-6.0, frame.carrierDbfs, 0.5)  // amplitude 0.5 is -6 dBFS
        assertTrue(frame.hasCarrier)
    }

    @Test
    fun `an approaching reflection lands on the upper sideband`() {
        val frame = analyzer().analyze(scene(reflectionOffsetBins = 20, reflectionDbc = -60.0))

        assertEquals(-60.0, frame.approachDbc, 1.0)
        assertTrue(
            "receding side should be empty, was ${frame.recedeDbc}",
            frame.recedeDbc < frame.approachDbc - 25.0,
        )
        assertEquals(20 * binHz, frame.peakShiftHz, binHz / 2)
        assertTrue(frame.peakVelocity > 0)
    }

    @Test
    fun `a receding reflection lands on the lower sideband`() {
        val frame = analyzer().analyze(scene(reflectionOffsetBins = -20, reflectionDbc = -60.0))

        assertEquals(-60.0, frame.recedeDbc, 1.0)
        assertTrue(frame.approachDbc < frame.recedeDbc - 25.0)
        assertTrue(frame.peakVelocity < 0)
    }

    @Test
    fun `motion inside the guard band is not reported`() {
        val frame = analyzer().analyze(
            scene(reflectionOffsetBins = SidebandAnalyzer.GUARD_BINS - 3, reflectionDbc = -50.0)
        )

        assertTrue(
            "a reflection under the guard leaked out as ${frame.approachDbc} dBc",
            frame.approachDbc < -75.0,
        )
    }

    @Test
    fun `reads the carrier back after the clock has drifted`() {
        // A carrier ten bins from where it was asked for: the ADC and DAC do not share a clock.
        val drifted = carrierHz + 10 * binHz
        val samples = FloatArray(SidebandAnalyzer.FRAME_SIZE) { n ->
            (0.5 * sin(2.0 * PI * drifted * n / SidebandAnalyzer.SAMPLE_RATE)).toFloat()
        }

        val frame = analyzer().analyze(samples)

        assertEquals(drifted, frame.carrierHz, binHz / 2)
    }

    @Test
    fun `silence has no carrier`() {
        val frame = analyzer().analyze(FloatArray(SidebandAnalyzer.FRAME_SIZE))

        assertFalse(frame.hasCarrier)
    }

    @Test
    fun `a reflection that never changes becomes scenery`() {
        val analyzer = analyzer()
        val scene = scene(reflectionOffsetBins = 20, reflectionDbc = -60.0)

        val first = analyzer.analyze(scene)
        assertFalse("the first frame is still learning", first.settled)
        assertEquals(-60.0, first.approachDbc, 1.0)

        repeat(200) { analyzer.analyze(scene) }
        val later = analyzer.analyze(scene)

        assertTrue(later.settled)
        assertTrue(
            "a reflector standing still should fade out, was ${later.approachDbc} dBc",
            later.approachDbc < -85.0,
        )
    }

    @Test
    fun `something new is still seen against learned clutter`() {
        val analyzer = analyzer()
        val standing = scene(reflectionOffsetBins = 20, reflectionDbc = -60.0)
        repeat(200) { analyzer.analyze(standing) }

        // Same standing reflection, plus a hand coming the other way.
        val moving = scene(reflectionOffsetBins = -30, reflectionDbc = -55.0)
        val frame = analyzer.analyze(moving)

        assertEquals(-55.0, frame.recedeDbc, 1.5)
        assertTrue(frame.peakVelocity < 0)
    }

    @Test
    fun `a hand stands clear of the band, an empty room does not`() {
        val hand = analyzer().analyze(scene(reflectionOffsetBins = 20, reflectionDbc = -60.0))
        assertTrue("a reflection should tower over the median, was ${hand.peakSnrDb} dB",
            hand.peakSnrDb > 30.0)
        assertTrue("and it should read as approaching, net was ${hand.net}", hand.net > 0.9)

        // Broadband hiss at the same total power: spread evenly, it lifts the median as much as
        // the peak, which is exactly the case the summed-power detector used to fire on.
        val random = Random(7)
        val noisy = FloatArray(SidebandAnalyzer.FRAME_SIZE) { n ->
            val t = n.toDouble() / SidebandAnalyzer.SAMPLE_RATE
            (0.5 * sin(2.0 * PI * carrierHz * t) +
                random.nextDouble(-2e-4, 2e-4)).toFloat()
        }
        val hiss = analyzer().analyze(noisy)
        assertTrue("noise should not stand clear, was ${hiss.peakSnrDb} dB", hiss.peakSnrDb < 20.0)
    }

    @Test
    fun `the doppler conversion round-trips`() {
        for (velocity in listOf(-2.5, -0.4, 0.0, 0.75, 3.0)) {
            val shift = SidebandAnalyzer.shiftFor(velocity, 20_000.0)
            assertEquals(velocity, SidebandAnalyzer.velocityFor(shift, 20_000.0), 1e-9)
        }
        // A metre per second is about 117 Hz at 20 kHz. If this ever stops being true, the guard
        // band and the spectrum width are both aimed at the wrong place.
        assertTrue(abs(SidebandAnalyzer.shiftFor(1.0, 20_000.0) - 116.6) < 0.5)
    }

    private fun analyzer() = SidebandAnalyzer(nominalCarrierHz = carrierHz)
}
