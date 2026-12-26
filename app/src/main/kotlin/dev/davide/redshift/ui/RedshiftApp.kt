package dev.davide.redshift.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.davide.redshift.Pipeline
import dev.davide.redshift.Reading
import dev.davide.redshift.audio.AudioCapabilities
import dev.davide.redshift.audio.AudioEngine
import dev.davide.redshift.control.MediaKeys
import dev.davide.redshift.dsp.SidebandAnalyzer
import dev.davide.redshift.gesture.Gesture
import dev.davide.redshift.gesture.GestureRecognizer
import kotlin.math.abs

@Composable
fun RedshiftApp() {
    val context = LocalContext.current
    var granted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted = it }

    LaunchedEffect(Unit) { if (!granted) launcher.launch(Manifest.permission.RECORD_AUDIO) }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        if (granted) {
            DopplerScreen()
        } else {
            Column(
                Modifier.fillMaxSize().padding(32.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    "Redshift listens to its own tone coming back off your hand. " +
                        "It cannot do that without the microphone.",
                    style = MaterialTheme.typography.bodyLarge,
                )
                Spacer(Modifier.height(16.dp))
                Button(onClick = { launcher.launch(Manifest.permission.RECORD_AUDIO) }) {
                    Text("Allow microphone")
                }
            }
        }
    }
}

@SuppressLint("MissingPermission") // Gated on the permission check in RedshiftApp above.
@Composable
private fun DopplerScreen() {
    val context = LocalContext.current
    val capabilities = remember { AudioCapabilities(context) }
    val pipeline = remember { Pipeline(capabilities) }
    val mediaKeys = remember { MediaKeys(context) }
    val lifecycleOwner = LocalLifecycleOwner.current

    var carrierHz by remember { mutableStateOf(AudioEngine.DEFAULT_CARRIER_HZ.toFloat()) }
    var carrierSlider by remember { mutableStateOf(AudioEngine.DEFAULT_CARRIER_HZ.toFloat()) }
    var sensitivity by remember { mutableStateOf(0f) }
    var controlMedia by remember { mutableStateOf(false) }

    var reading by remember { mutableStateOf<Reading?>(null) }
    var lastGesture by remember { mutableStateOf<Gesture?>(null) }
    var gestureCount by remember { mutableIntStateOf(0) }
    val history = remember { mutableStateListOf<Gesture>() }
    val flash = remember { Animatable(0f) }

    // The slider reads as sensitivity; the recogniser wants a threshold offset, which is its
    // negative — sliding right lowers the bar rather than raising it.
    LaunchedEffect(sensitivity) { pipeline.sensitivityDb = -sensitivity.toDouble() }

    LaunchedEffect(carrierHz) {
        // Audio stops with the app: holding the microphone and a 20 kHz tone open in the
        // background would be both rude and, on most launchers, quietly killed anyway.
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            pipeline.readings(carrierHz.toDouble(), AudioEngine.DEFAULT_AMPLITUDE)
                .collect { latest ->
                    reading = latest
                    latest.gesture?.let { gesture ->
                        lastGesture = gesture
                        gestureCount++
                        history.add(0, gesture)
                        while (history.size > 6) history.removeAt(history.lastIndex)
                        if (controlMedia) mediaKeys.send(gesture)
                    }
                }
        }
    }

    LaunchedEffect(gestureCount) {
        if (gestureCount == 0) return@LaunchedEffect
        flash.snapTo(1f)
        flash.animateTo(0f, tween(durationMillis = 1600))
    }

    val frame = reading?.frame
    val motion = reading?.motion

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp)
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Redshift", style = MaterialTheme.typography.headlineMedium)
            Text(
                if (frame?.hasCarrier == true) "%.0f Hz".format(frame.carrierHz) else "no tone",
                style = MaterialTheme.typography.labelLarge,
                color = if (frame?.hasCarrier == true) Shift.Guard
                        else MaterialTheme.colorScheme.error,
            )
        }

        if (frame != null && !frame.hasCarrier) {
            Spacer(Modifier.height(12.dp))
            Card {
                Text(
                    "The tone is not coming back. Turn the media volume up, take the phone off " +
                        "silent, and keep the speaker and the microphone unobstructed.",
                    Modifier.padding(14.dp),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        Spacer(Modifier.height(18.dp))
        GestureBadge(lastGesture, flash.value, controlMedia, mediaKeys)

        Spacer(Modifier.height(18.dp))
        SpectrumChart(frame)

        Spacer(Modifier.height(18.dp))
        DirectionMeter(motion)

        Spacer(Modifier.height(14.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Stat("signal", motion?.let { "%.0f dB".format(it.levelDbc) } ?: "—")
            Stat("shift", frame?.let { "%+.0f Hz".format(it.peakShiftHz) } ?: "—")
            Stat(
                "speed",
                frame?.let {
                    if (abs(it.peakShiftHz) > 0) "%.2f m/s".format(abs(it.peakVelocity)) else "—"
                } ?: "—",
            )
        }

        if (history.isNotEmpty()) {
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                history.forEachIndexed { index, gesture ->
                    Text(
                        gesture.name,
                        style = MaterialTheme.typography.labelSmall,
                        color = tintFor(gesture).copy(alpha = 1f - index * 0.14f),
                    )
                }
            }
        }

        Spacer(Modifier.height(24.dp))
        Card {
            Column(Modifier.padding(16.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Drive the music", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Push to play or pause, wave to skip, pull back to go back.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = controlMedia, onCheckedChange = { controlMedia = it })
                }

                Spacer(Modifier.height(16.dp))
                Text(
                    "Carrier  %.0f Hz".format(carrierSlider),
                    style = MaterialTheme.typography.labelLarge,
                )
                Text(
                    "Higher is more inaudible and more directional; lower survives a speaker " +
                        "that rolls off early. Move it if the room whistles back at you.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Slider(
                    value = carrierSlider,
                    onValueChange = { carrierSlider = it },
                    onValueChangeFinished = {
                        carrierHz = AudioEngine.quantiseCarrier(carrierSlider.toDouble()).toFloat()
                        carrierSlider = carrierHz
                    },
                    valueRange = AudioEngine.MIN_CARRIER_HZ.toFloat()..
                        AudioEngine.MAX_CARRIER_HZ.toFloat(),
                )

                Text(
                    "Sensitivity  %+.0f dB".format(sensitivity),
                    style = MaterialTheme.typography.labelLarge,
                )
                Text(
                    "Right for a quiet room, left if the app is firing at nothing.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Slider(
                    value = sensitivity,
                    onValueChange = { sensitivity = it },
                    valueRange = -8f..8f,
                )
            }
        }

        Spacer(Modifier.height(16.dp))
        Text(
            listOf(
                "source ${capabilities.sourceName}",
                "${SidebandAnalyzer.SAMPLE_RATE / 1000} kHz",
                "${SidebandAnalyzer.FRAME_SIZE} pt",
                "%.1f Hz/bin".format(SidebandAnalyzer.SAMPLE_RATE.toDouble() / SidebandAnalyzer.FRAME_SIZE),
                "%.0f fps".format(GestureRecognizer.FRAMES_PER_SECOND),
                frame?.let { "carrier %.0f dBFS".format(it.carrierDbfs) } ?: "starting",
            ).joinToString(" · "),
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun GestureBadge(
    gesture: Gesture?,
    flash: Float,
    controlMedia: Boolean,
    mediaKeys: MediaKeys,
) {
    val tint = gesture?.let { tintFor(it) } ?: Shift.Guard
    Box(
        Modifier
            .fillMaxWidth()
            .height(120.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(tint.copy(alpha = 0.10f + 0.35f * flash)),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                gesture?.name ?: "WAITING",
                style = MaterialTheme.typography.displaySmall,
                fontWeight = FontWeight.Bold,
                color = tint,
                modifier = Modifier.alpha(0.45f + 0.55f * flash),
            )
            if (gesture != null && controlMedia) {
                Text(
                    mediaKeys.label(gesture),
                    style = MaterialTheme.typography.labelMedium,
                    color = tint.copy(alpha = 0.5f + 0.5f * flash),
                )
            }
        }
    }
}

@Composable
private fun Stat(label: String, value: String) {
    Column {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(value, style = MaterialTheme.typography.titleMedium, fontFamily = FontFamily.Monospace)
    }
}

private fun tintFor(gesture: Gesture): Color = when (gesture) {
    Gesture.PUSH -> Shift.Approach
    Gesture.PULL -> Shift.Recede
    Gesture.WAVE -> Color(0xFF7C5CFF)
}
