package dev.alexispurslane.whisrs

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

private val FallbackDarkColors = darkColorScheme(
    primary = Color(0xFF6BB5FF),
    onPrimary = Color(0xFF002447),
    primaryContainer = Color(0xFF15385C),
    onPrimaryContainer = Color(0xFFD6E9FF),
    secondary = Color(0xFF9CB4CE),
    onSecondary = Color(0xFF132638),
    secondaryContainer = Color(0xFF212834),
    onSecondaryContainer = Color(0xFFD5E1EE),
    background = Color(0xFF111419),
    onBackground = Color(0xFFE6EBF2),
    surface = Color(0xFF14181F),
    onSurface = Color(0xFFE6EBF2),
    surfaceVariant = Color(0xFF1D232E),
    onSurfaceVariant = Color(0xFFA7B3C2),
    outline = Color(0xFF394354),
    outlineVariant = Color(0xFF272F3C),
    error = Color(0xFFF27B7B),
    onError = Color(0xFF470808),
    errorContainer = Color(0xFF4E1B1B),
    onErrorContainer = Color(0xFFFFDAD9),
)

private val FallbackLightColors = lightColorScheme(
    primary = Color(0xFF1565C0),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD7E8FF),
    onPrimaryContainer = Color(0xFF001E42),
    secondary = Color(0xFF4B6078),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE7EEF6),
    onSecondaryContainer = Color(0xFF162738),
    background = Color(0xFFF7F9FC),
    onBackground = Color(0xFF161B22),
    surface = Color(0xFFF4F6FA),
    onSurface = Color(0xFF161B22),
    surfaceVariant = Color(0xFFE5EAF2),
    onSurfaceVariant = Color(0xFF4A5568),
    outline = Color(0xFF8C98A9),
    outlineVariant = Color(0xFFD2DAE5),
    error = Color(0xFFC62828),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
)

@Composable
fun WhisrsTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val colors = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && darkTheme -> dynamicDarkColorScheme(context)
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !darkTheme -> dynamicLightColorScheme(context)
        darkTheme -> FallbackDarkColors
        else -> FallbackLightColors
    }
    MaterialTheme(
        colorScheme = colors,
        content = content,
    )
}
