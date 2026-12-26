package dev.davide.redshift.dsp

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * One analysis frame: what the spectrum around the carrier looked like over the last ~170 ms.
 *
 * Everything is relative to the carrier rather than to full scale, because the carrier is the only
 * honest reference here. Turn the volume up, move nearer a wall, cup the phone in a hand — the leak
 * and the reflection both scale together, and a ratio survives all of it where an absolute level
 * would need constant recalibration.
 */
class DopplerFrame(
    /** Where the carrier actually landed, which is not quite where it was asked to go. */
    val carrierHz: Double,
    /** Carrier amplitude in dBFS. Below [SidebandAnalyzer.MIN_CARRIER_DBFS] nothing else means anything. */
    val carrierDbfs: Double,
    /** Upper sideband power against carrier power, in dB. Reflectors moving *towards* the phone. */
    val approachDbc: Double,
    /** Lower sideband power against carrier power, in dB. Reflectors moving *away*. */
    val recedeDbc: Double,
    /** Signed offset of the single strongest sideband bin, Hz. Positive is approaching. */
    val peakShiftHz: Double,
    /**
     * The detection statistic: the strongest sideband bin against the median of the whole band,
     * in dB. A hand piles its energy into a handful of bins at one velocity; noise spreads itself
     * evenly, so it raises the median as much as the peak and this barely moves.
     */
    val peakSnrDb: Double,
    /** -1 fully receding, +1 fully approaching, from the two sides' peaks. */
    val net: Double,
    /** `2 * SPECTRUM_BINS + 1` values in dBc, index 0 being the lowest offset. For the display. */
    val spectrumDbc: FloatArray,
    /** False for the first second, while the clutter background is still being learned. */
    val settled: Boolean = true,
) {
    val hasCarrier: Boolean get() = carrierDbfs > SidebandAnalyzer.MIN_CARRIER_DBFS

    /** Radial speed of whatever produced [peakShiftHz], m/s. Signed the same way. */
    val peakVelocity: Double get() = SidebandAnalyzer.velocityFor(peakShiftHz, carrierHz)
}

/**
 * Turns a frame of microphone samples into the Doppler picture around the emitted tone.
 *
 * The physics is the ordinary two-way shift. The phone emits `f0`; a hand moving at `v` sees it
 * shifted once on the way in and reflects it shifted again on the way back, so what returns is
 * offset by `2 v f0 / c`. At 20 kHz that is about 117 Hz for every metre per second — a hand moving
 * at a lazy 0.4 m/s lands 47 Hz off the carrier, roughly eight bins out at this frame size, which
 * is the whole reason the frame is 8192 samples long and the window is Blackman-Harris.
 *
 * What comes back is deliberately not a decision. Everything about *which gesture that was* lives
 * in [dev.davide.redshift.gesture.GestureRecognizer]; this class only reports what the air did.
 */
class SidebandAnalyzer(
    val sampleRate: Int = SAMPLE_RATE,
    val frameSize: Int = FRAME_SIZE,
    nominalCarrierHz: Double,
) {

    /** Where to look for the carrier. Changing it re-aims the search on the next frame. */
    var nominalCarrierHz: Double = nominalCarrierHz
        set(value) {
            field = value
            nominalBin = (value * frameSize / sampleRate).roundToInt()
            reset()
        }

    val binHz: Double = sampleRate.toDouble() / frameSize

    private val fft = Fft(frameSize)
    private val window = Windows.blackmanHarris(frameSize)
    private val coherentGain = Windows.coherentGain(window)
    private val fullScaleBin = frameSize * coherentGain / 2.0

    private val re = DoubleArray(frameSize)
    private val im = DoubleArray(frameSize)
    private val mag = DoubleArray(frameSize / 2 + 1)

    /**
     * Per-bin power of everything in the room that is not moving: the carrier's own skirt, the
     * standing reflection off the table, the reverberant tail. Indexed by absolute bin so that the
     * carrier wandering a bin or two does not invalidate it.
     */
    private val clutter = DoubleArray(frameSize / 2 + 1)
    private val excess = DoubleArray(frameSize / 2 + 1)

    /** Every sideband bin's excess, gathered each frame so the median can be taken. */
    private val band = DoubleArray(2 * (SPECTRUM_BINS - GUARD_BINS + 1))
    private var framesSeen = 0

    private var nominalBin = (nominalCarrierHz * frameSize / sampleRate).roundToInt()

    fun analyze(samples: FloatArray): DopplerFrame {
        require(samples.size == frameSize) { "expected $frameSize samples, got ${samples.size}" }

        for (i in 0 until frameSize) {
            re[i] = samples[i] * window[i]
            im[i] = 0.0
        }
        fft.transform(re, im)

        // Only the neighbourhood of the carrier is ever read, so only it is converted.
        val lo = (nominalBin - CARRIER_SEARCH_BINS - SPECTRUM_BINS).coerceAtLeast(0)
        val hi = (nominalBin + CARRIER_SEARCH_BINS + SPECTRUM_BINS).coerceAtMost(frameSize / 2)
        for (k in lo..hi) mag[k] = hypot(re[k], im[k])

        // The playback DAC and the capture ADC are not driven off the same clock on most phones, so
        // the tone comes back a few hertz from where it was sent. Find it rather than assume it.
        var carrierBin = nominalBin.coerceIn(lo, hi)
        for (k in (nominalBin - CARRIER_SEARCH_BINS).coerceAtLeast(lo)..
                  (nominalBin + CARRIER_SEARCH_BINS).coerceAtMost(hi)) {
            if (mag[k] > mag[carrierBin]) carrierBin = k
        }
        val carrierMag = mag[carrierBin]

        if (carrierMag <= 0.0) return silentFrame()

        // Clutter subtraction, which is the difference between an app that fires when a hand moves
        // and an app that fires whenever the room breathes. Every bin is judged against its own
        // recent minimum rather than against zero, so a reflection that has been sitting there all
        // along contributes nothing and only the part that just changed survives. The background
        // falls quickly and rises slowly precisely so that a passing hand cannot teach itself in.
        framesSeen++
        val learning = framesSeen <= PRIME_FRAMES
        for (k in lo..hi) {
            val power = mag[k] * mag[k]
            // Signed on purpose. Clamping here would drive more than half the band to exactly
            // zero, and a median of zeros is not a noise estimate — it is a division by nothing,
            // which reads back as a two-hundred-decibel hand that was never there.
            excess[k] = power - clutter[k]
            val rate = when {
                learning -> PRIME_RATE
                power < clutter[k] -> CLUTTER_FALL
                else -> CLUTTER_RISE
            }
            clutter[k] += rate * (power - clutter[k])
        }

        var upPower = 0.0
        var downPower = 0.0
        var peakUp = 0.0
        var peakDown = 0.0
        var peakUpOffset = 0
        var peakDownOffset = 0
        var write = 0

        for (offset in GUARD_BINS..SPECTRUM_BINS) {
            val up = excessAt(carrierBin + offset, lo, hi)
            val down = excessAt(carrierBin - offset, lo, hi)
            upPower += up.coerceAtLeast(0.0)
            downPower += down.coerceAtLeast(0.0)
            if (up > peakUp) { peakUp = up; peakUpOffset = offset }
            if (down > peakDown) { peakDown = down; peakDownOffset = -offset }
            band[write++] = abs(up)
            band[write++] = abs(down)
        }

        // Cell-averaging CFAR, in frequency rather than in time: the band judges itself. The
        // reference is the median of how far the bins are moving either way, which is a scale for
        // the room's own restlessness, and a reflection has to stand clear of that to count. It
        // costs nothing to adapt and cannot be walked into by a noise floor that drifts over the
        // evening.
        java.util.Arrays.sort(band)
        val median = band[band.size / 2]
        val peak = max(peakUp, peakDown)
        val peakSnrDb = 10.0 * log10(max(peak, 1e-30) / max(median, 1e-30))
        val peakTotal = peakUp + peakDown
        val net = if (peakTotal > 0.0) (peakUp - peakDown) / peakTotal else 0.0
        val peakOffset = if (peakUp >= peakDown) peakUpOffset else peakDownOffset

        // Compared lobe against lobe, not lobe against peak. The window scatters a tone across
        // its whole main lobe — for Blackman-Harris the neighbouring bins hold as much power again
        // as the centre one — so measuring total sideband power against a single carrier bin
        // overstates every reflection by a flat 3 dB.
        var carrierPower = 0.0
        for (offset in -MAIN_LOBE_BINS..MAIN_LOBE_BINS) {
            val m = magAt(carrierBin + offset, lo, hi)
            carrierPower += m * m
        }

        // The display shows the moving part too, not the raw spectrum: at rest it is empty, and a
        // hand puts a bump on one side of it. That is the honest picture of what is being measured.
        val spectrum = FloatArray(2 * SPECTRUM_BINS + 1) { i ->
            val offset = i - SPECTRUM_BINS
            val value = excessAt(carrierBin + offset, lo, hi).coerceAtLeast(0.0)
            powerDb(value, carrierPower).toFloat()
        }

        return DopplerFrame(
            carrierHz = carrierBin * binHz,
            carrierDbfs = 20.0 * log10(max(carrierMag / fullScaleBin, 1e-12)),
            approachDbc = powerDb(upPower, carrierPower),
            recedeDbc = powerDb(downPower, carrierPower),
            peakShiftHz = peakOffset * binHz,
            peakSnrDb = peakSnrDb,
            net = net,
            spectrumDbc = spectrum,
            settled = !learning,
        )
    }

    /** Forgets the learned background. Call when the scene changes out from under it. */
    fun reset() {
        java.util.Arrays.fill(clutter, 0.0)
        framesSeen = 0
    }

    private fun excessAt(bin: Int, lo: Int, hi: Int): Double = if (bin in lo..hi) excess[bin] else 0.0

    private fun magAt(bin: Int, lo: Int, hi: Int): Double = if (bin in lo..hi) mag[bin] else 0.0

    private fun powerDb(power: Double, reference: Double): Double =
        max(10.0 * log10(max(power, 1e-24) / reference), FLOOR_DBC)

    private fun silentFrame() = DopplerFrame(
        carrierHz = nominalCarrierHz,
        carrierDbfs = -200.0,
        approachDbc = FLOOR_DBC,
        recedeDbc = FLOOR_DBC,
        peakShiftHz = 0.0,
        peakSnrDb = 0.0,
        net = 0.0,
        spectrumDbc = FloatArray(2 * SPECTRUM_BINS + 1) { FLOOR_DBC.toFloat() },
        settled = false,
    )

    companion object {
        const val SAMPLE_RATE = 48_000

        /**
         * 8192 samples is 171 ms and 5.86 Hz per bin. Shorter frames put a slow hand inside the
         * guard band; longer ones smear a flick of the wrist across the whole burst.
         */
        const val FRAME_SIZE = 8192

        /** Hop between frames: 75% overlap, so a new reading every 43 ms. */
        const val HOP_SIZE = 2048

        const val SPEED_OF_SOUND = 343.0

        /**
         * Bins either side of the carrier that are thrown away. Four of them are the window's main
         * lobe; the rest cover the carrier's real-world smear — room reverb and the slow drift
         * between the two clocks. The cost is a blind spot below about 0.3 m/s.
         */
        const val GUARD_BINS = 6

        /** How far out the sidebands are read: 96 bins is 562 Hz, or 4.8 m/s. Faster than a hand. */
        const val SPECTRUM_BINS = 96

        /**
         * Bins either side of a tone that its own window main lobe spills into. Blackman-Harris
         * nulls at the fourth bin out, so three is the whole lobe and the reference power for a
         * ratio that means what it says.
         */
        const val MAIN_LOBE_BINS = 3

        /** Half-width of the hunt for the real carrier bin, ~140 Hz of tolerable clock offset. */
        const val CARRIER_SEARCH_BINS = 24

        /** Below this the tone is not coming back at all — muted, blocked, or the speaker refused it. */
        const val MIN_CARRIER_DBFS = -60.0

        const val FLOOR_DBC = -120.0

        /** Frames of fast learning before the clutter background is trusted: about a second. */
        const val PRIME_FRAMES = 24
        const val PRIME_RATE = 0.35

        /** A reflector that has gone away should stop being subtracted almost at once. */
        const val CLUTTER_FALL = 0.25

        /**
         * A reflector that has arrived takes about four seconds to become scenery. Slow enough
         * that no gesture can teach itself into the background mid-swing.
         */
        const val CLUTTER_RISE = 0.01

        /** Two-way Doppler, inverted: what radial speed does a shift of this many hertz imply? */
        fun velocityFor(shiftHz: Double, carrierHz: Double): Double =
            shiftHz * SPEED_OF_SOUND / (2.0 * carrierHz)

        /** The forward direction, for tests and for labelling the axis. */
        fun shiftFor(velocity: Double, carrierHz: Double): Double =
            2.0 * velocity * carrierHz / SPEED_OF_SOUND
    }
}
