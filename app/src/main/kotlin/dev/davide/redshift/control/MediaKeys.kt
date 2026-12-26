package dev.davide.redshift.control

import android.content.Context
import android.media.AudioManager
import android.view.KeyEvent
import dev.davide.redshift.gesture.Gesture

/**
 * Turns gestures into media transport commands.
 *
 * `dispatchMediaKeyEvent` hands the event to whichever app currently owns the media session, which
 * is why this needs no permission and no notification listener: it is the same path the buttons on
 * a pair of headphones take. It is also why the tone is emitted as sonification and audio focus is
 * never requested — this app has to stay out of the session it is trying to drive.
 */
class MediaKeys(context: Context) {

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    fun send(gesture: Gesture) {
        val keyCode = when (gesture) {
            Gesture.PUSH -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            Gesture.WAVE -> KeyEvent.KEYCODE_MEDIA_NEXT
            Gesture.PULL -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
        }
        audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    }

    fun label(gesture: Gesture): String = when (gesture) {
        Gesture.PUSH -> "play / pause"
        Gesture.WAVE -> "next track"
        Gesture.PULL -> "previous track"
    }
}
