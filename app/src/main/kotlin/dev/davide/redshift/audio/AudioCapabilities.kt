package dev.davide.redshift.audio

import android.content.Context
import android.media.AudioManager
import android.media.MediaRecorder

/**
 * What this particular phone will let the app do to its microphone.
 *
 * Worth surfacing rather than assuming, because the answer decides whether the app works at all.
 * The capture path an ordinary recorder gets is tuned for speech: high-pass filtered, gain
 * controlled, and on many devices rolled off hard above 16 kHz. A 20 kHz carrier can come back 30 dB
 * down or not at all. UNPROCESSED, where the OEM implements it, is the flat path.
 */
class AudioCapabilities(context: Context) {

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    val unprocessedSupported: Boolean =
        audioManager.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"

    /**
     * UNPROCESSED if the phone claims it. Otherwise VOICE_RECOGNITION, which by convention comes
     * without automatic gain control and noise suppression even where UNPROCESSED is missing —
     * a far better bet than MIC, whose processing chain is whatever the OEM felt like.
     */
    val source: Int =
        if (unprocessedSupported) MediaRecorder.AudioSource.UNPROCESSED
        else MediaRecorder.AudioSource.VOICE_RECOGNITION

    val sourceName: String = if (unprocessedSupported) "UNPROCESSED" else "VOICE_RECOGNITION"

    /** The rate the hardware actually runs at. Anything else costs a resampler in the path. */
    val nativeSampleRate: Int =
        audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull() ?: 48_000
}
