package dev.alexispurslane.whisrs

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.alexispurslane.whisrs.core.FailureKind

/** Returns `true` when Android's "Remove animations" setting sets animator scale to 0. */
internal fun isReduceMotionEnabled(context: Context): Boolean =
    try {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        ) == 0f
    } catch (_: Exception) {
        false
    }

/** Reactively observes Android's system "Remove animations" setting while composed. */
@Composable
internal fun rememberReduceMotion(): Boolean {
    val context = LocalContext.current
    var reduced by remember(context) { mutableStateOf(isReduceMotionEnabled(context)) }
    DisposableEffect(context) {
        val resolver = context.contentResolver
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                reduced = isReduceMotionEnabled(context)
            }
        }
        try {
            resolver.registerContentObserver(
                Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),
                false,
                observer,
            )
        } catch (_: Exception) {
        }
        onDispose {
            try {
                resolver.unregisterContentObserver(observer)
            } catch (_: Exception) {
            }
        }
    }
    return reduced
}

/** Unified short failure headline shared across Voice IME and Floating Bubble. */
internal fun shortFailureLabel(kind: FailureKind): String = when (kind) {
    FailureKind.Offline -> "Server offline"
    FailureKind.CleartextBlocked -> "ws:// blocked"
    FailureKind.ServerError -> "Server error"
    FailureKind.MicError -> "Mic unavailable"
    FailureKind.InvalidConfig -> "Check settings"
}

/**
 * Status dot that only allocates an infinite pulse transition while actively connecting
 * and when system animations are enabled.
 */
@Composable
internal fun StatusPulseDot(
    color: Color,
    pulsing: Boolean,
    reduceMotion: Boolean,
    size: Dp = 8.dp,
) {
    val alpha = if (pulsing && !reduceMotion) {
        val pulse = rememberInfiniteTransition(label = "statusDotPulse")
        val animated by pulse.animateFloat(
            initialValue = 0.35f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 680, easing = LinearOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "statusDotAlpha",
        )
        animated
    } else {
        1f
    }
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(color.copy(alpha = alpha)),
    )
}

/**
 * Progress indicator that respects Android's Remove Animations setting by substituting a static
 * 3-dot indicator when [reduceMotion] is `true`.
 */
@Composable
internal fun StateWaitIndicator(
    color: Color,
    reduceMotion: Boolean,
    size: Dp = 20.dp,
    strokeWidth: Dp = 2.4.dp,
) {
    if (reduceMotion) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            repeat(3) {
                Box(
                    modifier = Modifier
                        .size(4.dp)
                        .clip(CircleShape)
                        .background(color),
                )
            }
        }
    } else {
        CircularProgressIndicator(
            modifier = Modifier.size(size),
            strokeWidth = strokeWidth,
            color = color,
        )
    }
}

/**
 * Shared live audio level bars used by both the voice IME strip and floating overlay pill.
 *
 * Accepts a deferred [levelProvider] lambda so 15–25 Hz audio RMS updates only invalidate this
 * leaf composable rather than recomposing parent keyboard or overlay trees.
 */
@Composable
internal fun WaveformBars(
    levelProvider: () -> Float,
    weights: FloatArray,
    activeColor: Color,
    idleColor: Color,
    barWidth: Dp,
    minBarHeight: Dp,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier,
    description: String? = null,
) {
    val canvasModifier = if (description != null) {
        modifier.semantics { contentDescription = description }
    } else {
        modifier
    }

    if (reduceMotion) {
        // When Android's "Remove animations" is enabled, render calm static balanced bars rather
        // than jumping abruptly on every 15–25 Hz audio RMS update.
        Canvas(modifier = canvasModifier) {
            val count = weights.size
            if (count == 0) return@Canvas
            val barWidthPx = barWidth.toPx()
            val gap = if (count > 1) (size.width - count * barWidthPx) / (count - 1) else 0f
            val minHeightPx = minBarHeight.toPx()
            val maxHeightPx = size.height

            for (i in 0 until count) {
                val staticFraction = (0.32f + 0.52f * weights[i]).coerceIn(0f, 1f)
                val barHeight = minHeightPx + (maxHeightPx - minHeightPx) * staticFraction
                val x = i * (barWidthPx + gap)
                val y = (size.height - barHeight) / 2f
                drawRoundRect(
                    color = activeColor,
                    topLeft = Offset(x, y),
                    size = Size(barWidthPx, barHeight),
                    cornerRadius = CornerRadius(barWidthPx / 2f, barWidthPx / 2f),
                )
            }
        }
        return
    }

    val rawLevel = levelProvider().coerceIn(0f, 1f)
    val smoothed by animateFloatAsState(
        targetValue = rawLevel,
        animationSpec = tween(durationMillis = 90, easing = LinearOutSlowInEasing),
        label = "waveformAudioLevel",
    )

    Canvas(modifier = canvasModifier) {
        val count = weights.size
        if (count == 0) return@Canvas
        val barWidthPx = barWidth.toPx()
        val gap = if (count > 1) (size.width - count * barWidthPx) / (count - 1) else 0f
        val minHeightPx = minBarHeight.toPx()
        val maxHeightPx = size.height

        for (i in 0 until count) {
            val activeFraction = (smoothed * weights[i]).coerceIn(0f, 1f)
            val barHeight = minHeightPx + (maxHeightPx - minHeightPx) * activeFraction
            val x = i * (barWidthPx + gap)
            val y = (size.height - barHeight) / 2f
            drawRoundRect(
                color = if (smoothed > 0.03f) activeColor else idleColor,
                topLeft = Offset(x, y),
                size = Size(barWidthPx, barHeight),
                cornerRadius = CornerRadius(barWidthPx / 2f, barWidthPx / 2f),
            )
        }
    }
}
