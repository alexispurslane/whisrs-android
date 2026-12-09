package dev.alexispurslane.whisrs

import android.content.Context
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext

private val FallbackDarkColors = darkColorScheme(
    primary = Color(0xFF72BAFF),
    onPrimary = Color(0xFF002447),
    primaryContainer = Color(0xFF173D63),
    onPrimaryContainer = Color(0xFFD8EBFF),
    secondary = Color(0xFFA3BBD4),
    onSecondary = Color(0xFF132638),
    secondaryContainer = Color(0xFF25374B),
    onSecondaryContainer = Color(0xFFDCE7F3),
    background = Color(0xFF101318),
    onBackground = Color(0xFFE7ECF2),
    surface = Color(0xFF13171D),
    onSurface = Color(0xFFE7ECF2),
    surfaceVariant = Color(0xFF1E2530),
    onSurfaceVariant = Color(0xFFAEBAC9),
    surfaceContainerLowest = Color(0xFF0B0E12),
    surfaceContainerLow = Color(0xFF161B23),
    surfaceContainer = Color(0xFF1B212B),
    surfaceContainerHigh = Color(0xFF222936),
    surfaceContainerHighest = Color(0xFF2B3444),
    outline = Color(0xFF5F6D82),
    outlineVariant = Color(0xFF354052),
    error = Color(0xFFF58282),
    onError = Color(0xFF470808),
    errorContainer = Color(0xFF541F1F),
    onErrorContainer = Color(0xFFFFDAD9),
)

private val FallbackLightColors = lightColorScheme(
    primary = Color(0xFF1565C0),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD7E8FF),
    onPrimaryContainer = Color(0xFF001E42),
    secondary = Color(0xFF4B6078),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFDCE6F2),
    onSecondaryContainer = Color(0xFF142536),
    background = Color(0xFFF6F8FB),
    onBackground = Color(0xFF151A21),
    surface = Color(0xFFF3F6FA),
    onSurface = Color(0xFF151A21),
    surfaceVariant = Color(0xFFE3E9F1),
    onSurfaceVariant = Color(0xFF445063),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFEEF2F7),
    surfaceContainer = Color(0xFFE7ECF3),
    surfaceContainerHigh = Color(0xFFDFE6EF),
    surfaceContainerHighest = Color(0xFFD6DFEB),
    outline = Color(0xFF697689),
    outlineVariant = Color(0xFFC4CFD9),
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

/** Resolves the theme's `surfaceContainerLow` ARGB color for matching the IME navigation bar. */
internal fun whisrsSurfaceContainerLowArgb(context: Context, darkTheme: Boolean): Int {
    val scheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && darkTheme -> dynamicDarkColorScheme(context)
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !darkTheme -> dynamicLightColorScheme(context)
        darkTheme -> FallbackDarkColors
        else -> FallbackLightColors
    }
    return scheme.surfaceContainerLow.toArgb()
}
