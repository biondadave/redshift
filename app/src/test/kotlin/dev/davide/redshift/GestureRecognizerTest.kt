package dev.davide.redshift

import dev.davide.redshift.dsp.DopplerFrame
import dev.davide.redshift.gesture.Gesture
import dev.davide.redshift.gesture.GestureRecognizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Bursts are assembled by hand here rather than synthesised from audio, because what is under test
 * is the judgement, not the transform: given this shape of energy over time, what was that?
 */
class GestureRecognizerTest {

    /** A room with nothing moving in it: the peak bin barely clears the median. */
    private val still = 6.0

    /** A hand: energy piled into a few bins, well clear of the band's median. */
    private val moving = 25.0

    private val towards = 0.9
    private val away = -0.9

    private fun frame(snrDb: Double, net: Double) = DopplerFrame(
        carrierHz = 20_000.0,
        carrierDbfs = -20.0,
        approachDbc = -50.0,
        recedeDbc = -50.0,
        peakShiftHz = 100.0 * net,
        peakSnrDb = snrDb,
        net = net,
        spectrumDbc = FloatArray(1),
    )

    /** Runs frames through and returns the single gesture emitted, failing if there are two. */
    private fun GestureRecognizer.feed(count: Int, snrDb: Double, net: Double): Gesture? {
        var seen: Gesture? = null
        repeat(count) {
            update(frame(snrDb, net))?.let {
                check(seen == null) { "expected at most one gesture, got $seen then $it" }
                seen = it
            }
        }
        return seen
    }

    private fun settled(): GestureRecognizer =
        GestureRecognizer().apply { feed(30, still, 0.0) }

    @Test
    fun `a hand driven in reads as a push`() {
        val recognizer = settled()
        assertNull(recognizer.feed(8, moving, towards))
        assertEquals(Gesture.PUSH, recognizer.feed(4, still, 0.0))
    }

    @Test
    fun `a hand drawn back reads as a pull`() {
        val recognizer = settled()
        assertNull(recognizer.feed(8, moving, away))
        assertEquals(Gesture.PULL, recognizer.feed(4, still, 0.0))
    }

    @Test
    fun `the withdrawal after a push does not change the verdict`() {
        // The half of a gesture nobody means to make: the hand has to come back.
        val recognizer = settled()
        assertNull(recognizer.feed(6, moving, towards))
        assertNull(recognizer.feed(5, moving, away))
        assertEquals(Gesture.PUSH, recognizer.feed(4, still, 0.0))
    }

    @Test
    fun `three runs of alternating direction read as a wave`() {
        val recognizer = settled()
        assertNull(recognizer.feed(4, moving, towards))
        assertNull(recognizer.feed(4, moving, away))
        assertNull(recognizer.feed(4, moving, towards))
        assertEquals(Gesture.WAVE, recognizer.feed(4, still, 0.0))
    }

    @Test
    fun `a burst that never clears the threshold is ignored`() {
        val recognizer = settled()
        assertNull(recognizer.feed(12, still + 7.0, towards))
        assertNull(recognizer.feed(6, still, 0.0))
    }

    @Test
    fun `a flick too short to be deliberate is discarded`() {
        val recognizer = settled()
        assertNull(recognizer.feed(2, moving, towards))
        assertNull(recognizer.feed(6, still, 0.0))
    }

    @Test
    fun `the refractory period swallows the rebound`() {
        val recognizer = settled()
        recognizer.feed(8, moving, towards)
        assertEquals(Gesture.PUSH, recognizer.feed(4, still, 0.0))

        // Straight into another burst, inside the refractory window: nothing should fire.
        assertNull(recognizer.feed(6, moving, away))
    }

    @Test
    fun `the floor follows a room that has got noisier`() {
        val recognizer = GestureRecognizer()
        recognizer.feed(60, 3.0, 0.0)
        val quietFloor = recognizer.state.floorDbc

        recognizer.feed(400, 20.0, 0.0)
        val noisyFloor = recognizer.state.floorDbc

        // Only the slow rise is available while the level is up, so this takes a while — but it
        // has to get there, or a noisy room latches the recogniser permanently on.
        assertEquals(20.0, noisyFloor, 2.0)
        assertEquals(3.0, quietFloor, 1.0)
    }

    @Test
    fun `a frame with no carrier resets rather than accumulating`() {
        val recognizer = settled()
        recognizer.feed(6, moving, towards)
        recognizer.update(
            DopplerFrame(20_000.0, -200.0, -120.0, -120.0, 0.0, 0.0, 0.0, FloatArray(1))
        )
        assertNull(recognizer.feed(6, still, 0.0))
    }
}
