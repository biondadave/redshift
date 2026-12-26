package dev.davide.redshift.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

@Composable
fun RedshiftTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val colors = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = colors, content = content)
}

/**
 * These two do not follow the dynamic scheme, because they are not decoration. Approaching is the
 * blue-shifted side of the carrier and receding is the red-shifted side; that is the whole name of
 * the app, and recolouring it to match a wallpaper would be actively misleading.
 */
object Shift {
    val Approach = Color(0xFF3D8BFF)
    val Recede = Color(0xFFFF5A46)
    val Guard = Color(0xFF9E9E9E)
}
