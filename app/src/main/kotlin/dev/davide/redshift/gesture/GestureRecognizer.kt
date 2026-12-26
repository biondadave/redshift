package dev.davide.redshift.gesture

import dev.davide.redshift.dsp.DopplerFrame
import dev.davide.redshift.dsp.SidebandAnalyzer
import kotlin.math.max

enum class Gesture {
    /** Hand driven towards the phone. The burst opens on the approaching side. */
    PUSH,

    /** Hand drawn away from it. The burst opens on the receding side. */
    PULL,

    /** Hand crossing back and forth: three or more solid runs of alternating direction. */
    WAVE,
}

/** What the recogniser is seeing right now, for the meters and the spectrum tint. */
class MotionState(
    /** The frame's peak-over-median statistic, dB. */
    val levelDbc: Double,
    /** The adaptive quiet baseline it is being compared against. */
    val floorDbc: Double,
    /** -1 fully receding, +1 fully approaching, 0 balanced or silent. */
    val net: Double,
    /** True while a burst is being accumulated. */
    val active: Boolean,
)

/**
 * Watches successive [DopplerFrame]s and calls the gestures.
 *
 * The hard part is not detecting motion — a hand anywhere near the phone lights up the sidebands
 * by 20 dB. It is that no real gesture is one-directional. Push a hand at the phone and it has to
 * come back, so the burst reads approach-then-recede; the naive "which side had more energy"
 * classifier gets it right about as often as a coin. So the burst is segmented into runs of stable
 * direction, short ones discarded as noise, and the verdict comes from the *leading* run — the part
 * the hand did on purpose — with three or more runs meaning it never settled, which is a wave.
 *
 * A refractory period after each call stops the withdrawal from being read as its own gesture.
 */
class GestureRecognizer(
    /** Raised in a noisy room, lowered for a twitchier demo. Added to every threshold, in dB. */
    var sensitivityDb: Double = 0.0,
) {

    var state: MotionState = MotionState(0.0, INITIAL_FLOOR_DBC, 0.0, false)
        private set

    private var floor = INITIAL_FLOOR_DBC
    private var inBurst = false
    private var quietFrames = 0
    private var refractory = 0

    private val levels = ArrayList<Double>()
    private val nets = ArrayList<Double>()

    /**
     * Folds one frame in. Returns a gesture on the frame where a burst is judged complete, and
     * null on every other frame.
     */
    fun update(frame: DopplerFrame): Gesture? {
        if (!frame.hasCarrier) {
            reset()
            state = MotionState(0.0, floor, 0.0, false)
            return null
        }

        if (!frame.settled) {
            // The analyser is still learning what the room looks like standing still. Anything
            // read off it now is the learning, not a hand.
            state = MotionState(0.0, floor, 0.0, false)
            return null
        }

        val level = frame.peakSnrDb
        val net = frame.net

        if (refractory > 0) {
            refractory--
            state = MotionState(level, floor, net, false)
            return null
        }

        var gesture: Gesture? = null

        if (!inBurst) {
            trackFloor(level)
            if (level > floor + ENTER_DB + sensitivityDb) {
                inBurst = true
                quietFrames = 0
                levels.clear()
                nets.clear()
                record(level, net)
            }
        } else {
            record(level, net)
            if (level > floor + EXIT_DB + sensitivityDb) {
                quietFrames = 0
            } else {
                quietFrames++
            }
            gesture = when {
                quietFrames >= HANG_FRAMES -> finish(overran = false)
                levels.size >= MAX_FRAMES -> finish(overran = true)
                else -> null
            }
        }

        state = MotionState(level, floor, net, inBurst)
        return gesture
    }

    fun reset() {
        floor = INITIAL_FLOOR_DBC
        inBurst = false
        quietFrames = 0
        refractory = 0
        levels.clear()
        nets.clear()
    }

    private fun record(level: Double, net: Double) {
        levels.add(level)
        nets.add(net)
    }

    /**
     * Baseline tracking: drop to a new quiet level quickly, climb back slowly. The asymmetry
     * matters — a floor that rose as fast as it fell would chase the first half of a slow gesture
     * upwards and swallow the second half.
     */
    private fun trackFloor(level: Double) {
        val rate = if (level < floor) FLOOR_FALL else FLOOR_RISE
        floor += rate * (level - floor)
    }

    /**
     * Closes a burst. [overran] means it ran past [MAX_FRAMES] without ever going quiet, which no
     * gesture does — that is a fan, a road outside, someone else's conversation. Beyond throwing
     * the burst away, it is the only chance the floor gets to notice that the room has changed:
     * while a burst is open the baseline is deliberately frozen, so without this a room that got
     * noisier would hold the recogniser open forever and it would never fire again.
     */
    private fun finish(overran: Boolean): Gesture? {
        // The trailing frames that fell below the exit threshold are the silence after the gesture.
        val kept = levels.size - quietFrames
        val burstLevels = levels.take(max(kept, 0))
        val burstNets = nets.take(max(kept, 0))

        inBurst = false
        quietFrames = 0
        levels.clear()
        nets.clear()
        refractory = REFRACTORY_FRAMES

        if (overran) {
            val median = burstLevels.sorted().getOrNull(burstLevels.size / 2)
            if (median != null) floor += OVERRUN_RECOVERY * (median - floor)
            return null
        }

        return classify(burstLevels, burstNets)
    }

    private fun classify(levels: List<Double>, nets: List<Double>): Gesture? {
        if (levels.size < MIN_FRAMES) return null
        if (levels.max() < floor + STRONG_DB + sensitivityDb) return null

        // Hysteresis: a frame near balance holds whatever direction was last committed to, so a
        // hand pausing mid-gesture does not manufacture a run boundary.
        var sign = 0
        val runs = ArrayList<IntArray>() // [sign, length]
        for (n in nets) {
            sign = when {
                n > NET_HYSTERESIS -> 1
                n < -NET_HYSTERESIS -> -1
                else -> sign
            }
            if (sign == 0) continue
            val last = runs.lastOrNull()
            if (last != null && last[0] == sign) last[1]++ else runs.add(intArrayOf(sign, 1))
        }

        val solid = runs.filter { it[1] >= MIN_RUN_FRAMES }
        if (solid.isEmpty()) return null

        return when {
            solid.size >= 3 -> Gesture.WAVE
            solid.first()[0] > 0 -> Gesture.PUSH
            else -> Gesture.PULL
        }
    }

    companion object {
        /** Frames arrive every HOP_SIZE samples: 23.4 per second at 48 kHz. */
        const val FRAMES_PER_SECOND =
            SidebandAnalyzer.SAMPLE_RATE.toDouble() / SidebandAnalyzer.HOP_SIZE

        /**
         * Starting baseline for the peak-over-median statistic. A quiet room settles around
         * 10.5 dB; starting above that means the first moments cannot fire on nothing.
         */
        const val INITIAL_FLOOR_DBC = 12.0

        /**
         * Measured, not guessed. An undisturbed room on a desk runs a peak-over-median of
         * 10.5 dB mean, 1.4 dB deviation, and over nearly a minute of frames never once broke
         * 16.3 dB — close to the `ln(bins)/ln(2)` the theory gives for 182 bins of noise. Nine
         * decibels over the tracked floor puts the trigger three-odd dB clear of that worst frame,
         * and a hand at arm's length arrives 15 dB higher again.
         */
        const val ENTER_DB = 9.0
        const val EXIT_DB = 5.0

        /** A burst has to peak this far over the floor somewhere, or it was drift. */
        const val STRONG_DB = 12.0

        const val FLOOR_FALL = 0.30
        const val FLOOR_RISE = 0.02

        /** How far the floor jumps towards a burst that turned out to be the room, not a hand. */
        const val OVERRUN_RECOVERY = 0.50

        /** Frames below the exit threshold before a burst is called done: ~130 ms. */
        const val HANG_FRAMES = 3

        /**
         * Frames overlap by 75%, so one instantaneous click — a door, a keyboard, a knock on the
         * table — lands in exactly four consecutive frames and can look like a burst in every one
         * of them. Requiring one more than that is what makes an impulse structurally unable to
         * pass, rather than merely unlikely to.
         */
        const val MIN_FRAMES = SidebandAnalyzer.FRAME_SIZE / SidebandAnalyzer.HOP_SIZE + 1
        const val MAX_FRAMES = 40         // ~1.7 s, after which it is someone walking past
        const val MIN_RUN_FRAMES = 2      // ~85 ms of one direction to count as deliberate
        const val REFRACTORY_FRAMES = 10  // ~430 ms of deafness while the hand comes back

        const val NET_HYSTERESIS = 0.30
    }
}
