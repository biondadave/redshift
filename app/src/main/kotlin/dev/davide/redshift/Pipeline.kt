package dev.davide.redshift

import android.Manifest
import androidx.annotation.RequiresPermission
import dev.davide.redshift.audio.AudioCapabilities
import dev.davide.redshift.audio.AudioEngine
import dev.davide.redshift.dsp.DopplerFrame
import dev.davide.redshift.dsp.SidebandAnalyzer
import dev.davide.redshift.gesture.Gesture
import dev.davide.redshift.gesture.GestureRecognizer
import dev.davide.redshift.gesture.MotionState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flowOn

/** One frame's worth of everything the UI cares about. */
class Reading(
    val frame: DopplerFrame,
    val motion: MotionState,
    /** Non-null only on the frame where a gesture was called. */
    val gesture: Gesture?,
)

/**
 * Microphone to verdict: capture, transform, recognise.
 *
 * The whole chain past the audio thread runs on [Dispatchers.Default] — an 8192-point transform
 * every 43 ms is not main-thread work, and dropping frames to a janky recomposition would show up
 * as gestures that mysteriously fail to register.
 */
class Pipeline(capabilities: AudioCapabilities) {

    private val engine = AudioEngine(capabilities)
    private val analyzer = SidebandAnalyzer(nominalCarrierHz = AudioEngine.DEFAULT_CARRIER_HZ)
    private val recognizer = GestureRecognizer()

    var sensitivityDb: Double
        get() = recognizer.sensitivityDb
        set(value) { recognizer.sensitivityDb = value }

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    fun readings(carrierHz: Double, amplitude: Float): Flow<Reading> {
        analyzer.nominalCarrierHz = carrierHz
        recognizer.reset()
        return engine.frames(carrierHz, amplitude)
            .map { samples ->
                val frame = analyzer.analyze(samples)
                val gesture = recognizer.update(frame)
                Reading(frame, recognizer.state, gesture)
            }
            .flowOn(Dispatchers.Default)
    }
}
