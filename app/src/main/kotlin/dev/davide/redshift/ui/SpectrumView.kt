package dev.davide.redshift.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.davide.redshift.dsp.DopplerFrame
import dev.davide.redshift.dsp.SidebandAnalyzer
import dev.davide.redshift.gesture.MotionState
import kotlin.math.abs

private const val TOP_DBC = -15.0
private const val BOTTOM_DBC = -90.0

/**
 * The spectrum either side of the carrier, which is the picture the whole app is built around.
 *
 * The carrier sits dead centre and is pinned off the top of the scale — it is 50-plus dB above
 * everything else and plotting it honestly would flatten the interesting part into the floor. What
 * matters is the skirts: a hand coming in raises the right-hand side, a hand going out raises the
 * left, and the distance from the centre is how fast it is moving.
 */
@Composable
fun SpectrumChart(
    frame: DopplerFrame?,
    modifier: Modifier = Modifier,
) {
    val surface = MaterialTheme.colorScheme.surfaceVariant
    val grid = MaterialTheme.colorScheme.outlineVariant

    Column(modifier) {
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(190.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(surface)
        ) {
            val spectrum = frame?.spectrumDbc
            val bins = spectrum?.size ?: (2 * SidebandAnalyzer.SPECTRUM_BINS + 1)
            val centre = bins / 2
            val step = size.width / bins

            for (line in listOf(-30.0, -50.0, -70.0)) {
                val y = yFor(line, size.height)
                drawLine(grid, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
            }

            // The guard band, drawn as a shaded gutter so it is obvious that the region either
            // side of the carrier is being ignored rather than merely quiet.
            val guardHalf = SidebandAnalyzer.GUARD_BINS * step
            drawRect(
                color = Shift.Guard.copy(alpha = 0.14f),
                topLeft = Offset(size.width / 2 - guardHalf, 0f),
                size = androidx.compose.ui.geometry.Size(guardHalf * 2, size.height),
            )

            if (spectrum != null) {
                for (i in spectrum.indices) {
                    val offset = i - centre
                    if (abs(offset) < SidebandAnalyzer.GUARD_BINS) continue
                    val y = yFor(spectrum[i].toDouble(), size.height)
                    if (y >= size.height) continue
                    val colour = if (offset > 0) Shift.Approach else Shift.Recede
                    drawLine(
                        color = colour.copy(alpha = 0.85f),
                        start = Offset(i * step + step / 2, size.height),
                        end = Offset(i * step + step / 2, y),
                        strokeWidth = step.coerceAtLeast(1.5f),
                    )
                }
            }

            drawLine(
                color = Shift.Guard,
                start = Offset(size.width / 2, 0f),
                end = Offset(size.width / 2, size.height),
                strokeWidth = 2f,
            )
        }

        val carrier = frame?.carrierHz ?: SidebandAnalyzer.SAMPLE_RATE / 2.0
        val edgeHz = SidebandAnalyzer.SPECTRUM_BINS *
            (SidebandAnalyzer.SAMPLE_RATE.toDouble() / SidebandAnalyzer.FRAME_SIZE)
        val edgeVelocity = SidebandAnalyzer.velocityFor(edgeHz, carrier)

        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            AxisLabel("−%.0f Hz · away %.1f m/s".format(edgeHz, edgeVelocity), Shift.Recede)
            AxisLabel("carrier", Shift.Guard)
            AxisLabel("+%.0f Hz · in %.1f m/s".format(edgeHz, edgeVelocity), Shift.Approach)
        }
    }
}

@Composable
private fun AxisLabel(text: String, colour: Color) {
    Text(text, style = MaterialTheme.typography.labelSmall, color = colour)
}

private fun yFor(dbc: Double, height: Float): Float {
    val norm = ((dbc - BOTTOM_DBC) / (TOP_DBC - BOTTOM_DBC)).coerceIn(0.0, 1.0)
    return (height * (1.0 - norm)).toFloat()
}

/**
 * Which way the air is moving, right now: a bar that fills out from the centre, blue towards the
 * phone and red away from it. Its length is how one-sided the burst is, not how loud — a strong
 * push and a gentle one both read as fully blue, which is the point.
 */
@Composable
fun DirectionMeter(motion: MotionState?, modifier: Modifier = Modifier) {
    val surface = MaterialTheme.colorScheme.surfaceVariant
    val grid = MaterialTheme.colorScheme.outline

    Canvas(
        modifier
            .fillMaxWidth()
            .height(26.dp)
            .clip(RoundedCornerShape(13.dp))
            .background(surface)
    ) {
        val centre = size.width / 2
        val net = motion?.net ?: 0.0
        val strength = if (motion?.active == true) 1f else 0.35f
        val extent = (abs(net) * centre).toFloat()

        if (extent > 1f) {
            val colour = if (net > 0) Shift.Approach else Shift.Recede
            drawRect(
                color = colour.copy(alpha = strength),
                topLeft = Offset(if (net > 0) centre else centre - extent, 0f),
                size = androidx.compose.ui.geometry.Size(extent, size.height),
            )
        }
        drawLine(grid, Offset(centre, 0f), Offset(centre, size.height), strokeWidth = 2f)
    }
}
