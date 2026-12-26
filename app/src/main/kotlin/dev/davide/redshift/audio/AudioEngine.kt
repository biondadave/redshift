package dev.davide.redshift.audio

import android.Manifest
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import androidx.annotation.RequiresPermission
import dev.davide.redshift.dsp.SidebandAnalyzer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Holds a tone out of the speaker and hands back overlapping frames of what the microphone hears.
 *
 * Two decisions here are not obvious and both are load-bearing:
 *
 * The tone plays through a MODE_STATIC buffer holding a whole number of cycles, looped by the
 * hardware. Streaming it would mean stitching buffers in software, and every seam that lands
 * mid-cycle is a discontinuity — which is a click, which is broadband, which lands directly in the
 * sidebands being measured.
 *
 * Every piece of voice processing on the capture session is explicitly switched off. Acoustic echo
 * cancellation in particular exists to remove the speaker's output from the microphone signal,
 * which is to say it exists to delete exactly what this app is trying to measure.
 */
class AudioEngine(private val capabilities: AudioCapabilities) {

    /**
     * Emits a [SidebandAnalyzer.FRAME_SIZE]-sample frame every [SidebandAnalyzer.HOP_SIZE] samples,
     * so consecutive frames overlap by 75%. Collecting starts the audio; cancelling stops it.
     */
    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    fun frames(carrierHz: Double, amplitude: Float): Flow<FloatArray> = flow {
        val track = buildTrack(carrierHz, amplitude)
        val record = buildRecord()
        val effects = disableVoiceProcessing(record.audioSessionId)

        try {
            track.play()
            record.startRecording()
            check(record.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                "microphone did not start"
            }

            val ring = FloatArray(SidebandAnalyzer.FRAME_SIZE)
            val hop = FloatArray(SidebandAnalyzer.HOP_SIZE)
            var filled = 0

            while (currentCoroutineContext().isActive) {
                var got = 0
                while (got < hop.size) {
                    val n = record.read(hop, got, hop.size - got, AudioRecord.READ_BLOCKING)
                    if (n <= 0) return@flow  // the session was taken away; end the flow quietly
                    got += n
                }

                System.arraycopy(ring, hop.size, ring, 0, ring.size - hop.size)
                System.arraycopy(hop, 0, ring, ring.size - hop.size, hop.size)

                // Nothing is emitted until the ring holds real samples all the way back, or the
                // first three frames would be analysing the silence it was allocated with.
                if (filled < ring.size) {
                    filled += hop.size
                    if (filled < ring.size) continue
                }
                emit(ring.copyOf())
            }
        } finally {
            runCatching { record.stop() }
            record.release()
            runCatching { track.stop() }
            track.release()
            effects.forEach { runCatching { it.release() } }
        }
    }.flowOn(Dispatchers.IO)

    private fun buildTrack(carrierHz: Double, amplitude: Float): AudioTrack {
        val pcm = FloatArray(LOOP_SAMPLES) { n ->
            (amplitude * sin(2.0 * PI * carrierHz * n / SidebandAnalyzer.SAMPLE_RATE)).toFloat()
        }

        val track = AudioTrack.Builder()
            // MEDIA, which is what actually reaches the speaker. The tidier-looking choice —
            // USAGE_ASSISTANCE_SONIFICATION — routes to STREAM_SYSTEM, and a phone whose system
            // sounds are off then emits nothing at all while reporting success at every layer.
            // Nothing is ducked by this: ducking follows an audio focus request, and this app
            // never makes one, so it mixes in underneath whatever is already playing.
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(SidebandAnalyzer.SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(pcm.size * Float.SIZE_BYTES)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()

        track.write(pcm, 0, pcm.size, AudioTrack.WRITE_BLOCKING)
        track.setLoopPoints(0, pcm.size, -1)
        return track
    }

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    private fun buildRecord(): AudioRecord {
        val minimum = AudioRecord.getMinBufferSize(
            SidebandAnalyzer.SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_FLOAT,
        )
        // Four frames of slack. A garbage collection pause mid-analysis must not cost samples,
        // because a dropped block is a phase jump and a phase jump looks like a gesture.
        val bufferBytes = maxOf(minimum, SidebandAnalyzer.FRAME_SIZE * 4 * Float.SIZE_BYTES)

        return AudioRecord.Builder()
            .setAudioSource(capabilities.source)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(SidebandAnalyzer.SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .build()
            )
            .setBufferSizeInBytes(bufferBytes)
            .build()
    }

    private fun disableVoiceProcessing(sessionId: Int): List<AudioEffect> {
        val effects = mutableListOf<AudioEffect>()
        if (AcousticEchoCanceler.isAvailable()) {
            AcousticEchoCanceler.create(sessionId)?.let { effects += it }
        }
        if (NoiseSuppressor.isAvailable()) {
            NoiseSuppressor.create(sessionId)?.let { effects += it }
        }
        if (AutomaticGainControl.isAvailable()) {
            AutomaticGainControl.create(sessionId)?.let { effects += it }
        }
        effects.forEach { runCatching { it.enabled = false } }
        return effects
    }

    companion object {
        /**
         * 0.1 s of tone, looped forever. Every carrier that is a multiple of [CARRIER_STEP_HZ]
         * fits a whole number of cycles into it, so the loop point is silent.
         */
        const val LOOP_SAMPLES = SidebandAnalyzer.SAMPLE_RATE / 10

        /** Carriers are quantised to this so [LOOP_SAMPLES] stays seamless. */
        const val CARRIER_STEP_HZ = 10.0

        const val MIN_CARRIER_HZ = 17_000.0

        /** Nyquist is 24 kHz; leave the sidebands somewhere to live. */
        const val MAX_CARRIER_HZ = 21_500.0

        const val DEFAULT_CARRIER_HZ = 20_000.0

        /** Loud enough to hear over the room, quiet enough that the speaker stays linear. */
        const val DEFAULT_AMPLITUDE = 0.6f

        fun quantiseCarrier(hz: Double): Double =
            (hz / CARRIER_STEP_HZ).roundToInt() * CARRIER_STEP_HZ
    }
}
