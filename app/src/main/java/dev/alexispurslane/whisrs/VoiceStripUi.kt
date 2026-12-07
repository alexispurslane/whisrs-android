package dev.alexispurslane.whisrs

import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.alexispurslane.whisrs.core.SessionState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

sealed interface VoiceStripUiState {
    data object PermissionRequired : VoiceStripUiState
    data class Active(val session: SessionState) : VoiceStripUiState
}

private val PUNCTUATION_KEYS = listOf(",", ".", "?", "!", ":", "-")

private val MIN_SYSTEM_IME_BAR_HEIGHT = 48.dp
private val EXTRA_BOTTOM_CLEARANCE = 16.dp
private const val DELETE_REPEAT_INITIAL_DELAY_MS = 420L
private const val DELETE_REPEAT_INTERVAL_MS = 65L

@Composable
fun VoiceStripUi(
    uiState: VoiceStripUiState,
    feedbackMessage: String?,
    onStop: () -> Unit,
    onRetry: () -> Unit,
    onSwitchFallbackVoice: () -> Unit,
    onBackToKeyboard: () -> Unit,
    onCopy: () -> Unit,
    onPaste: () -> Unit,
    onUndoLastClause: () -> Unit,
    onDelete: () -> Unit,
    onPunctuation: (String) -> Unit,
    onEnter: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    // On Android 15/16 edge-to-edge IME windows, the system renders the 48 dp hide/switcher
    // strip at the bottom of our window. Reserve at least 48 dp + 16 dp clearance so no
    // interactive key overlaps the system keyboard switcher or FUTO's bottom chrome.
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val sysBottom = WindowInsets.systemBars.asPaddingValues().calculateBottomPadding()
    val safeBottomPadding = maxOf(navBottom, sysBottom, MIN_SYSTEM_IME_BAR_HEIGHT) + EXTRA_BOTTOM_CLEARANCE

    Surface(
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = safeBottomPadding),
        ) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            when (uiState) {
                is VoiceStripUiState.PermissionRequired -> PermissionContent(
                    onGrantPermission = onOpenSettings,
                )
                is VoiceStripUiState.Active -> ActiveSessionContent(
                    session = uiState.session,
                    feedbackMessage = feedbackMessage,
                    onStop = onStop,
                    onRetry = onRetry,
                    onSwitchFallbackVoice = onSwitchFallbackVoice,
                    onOpenSettings = onOpenSettings,
                )
            }

            Spacer(Modifier.height(6.dp))

            PunctuationRow(
                onPunctuation = onPunctuation,
                onEnter = onEnter,
            )

            Spacer(Modifier.height(8.dp))

            val canUndo = uiState is VoiceStripUiState.Active &&
                uiState.session is SessionState.Listening &&
                uiState.session.canUndoLastClause

            EditingActionRow(
                canUndo = canUndo,
                onBackToKeyboard = onBackToKeyboard,
                onCopy = onCopy,
                onPaste = onPaste,
                onUndoLastClause = onUndoLastClause,
                onDelete = onDelete,
            )
        }
    }
}

@Composable
private fun PermissionContent(
    onGrantPermission: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(148.dp)
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "Microphone access required",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Grant microphone access in Whisrs Voice settings to start dictation.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))
        Button(onClick = onGrantPermission) {
            Icon(painterResource(R.drawable.ic_mic), contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Grant microphone access")
        }
    }
}

@Composable
private fun ActiveSessionContent(
    session: SessionState,
    feedbackMessage: String?,
    onStop: () -> Unit,
    onRetry: () -> Unit,
    onSwitchFallbackVoice: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        StatusHeader(
            session = session,
            onOpenSettings = onOpenSettings,
        )

        Spacer(Modifier.height(4.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(84.dp),
            contentAlignment = Alignment.Center,
        ) {
            when (session) {
                is SessionState.Failed -> FailureRecoveryRow(
                    message = session.message,
                    onRetry = onRetry,
                    onSwitchFallbackVoice = onSwitchFallbackVoice,
                )
                is SessionState.Connecting -> CenterMicControl(
                    audioLevel = session.audioLevel,
                    isConnecting = true,
                    isStopping = false,
                    onPrimaryAction = onStop,
                    actionDescription = "Cancel connection",
                )
                is SessionState.Listening -> CenterMicControl(
                    audioLevel = session.audioLevel,
                    isConnecting = false,
                    isStopping = false,
                    onPrimaryAction = onStop,
                    actionDescription = "Stop dictation",
                )
                is SessionState.Stopping -> CenterMicControl(
                    audioLevel = 0f,
                    isConnecting = false,
                    isStopping = true,
                    onPrimaryAction = onStop,
                    actionDescription = "Exit dictation immediately",
                )
                is SessionState.Idle -> Button(onClick = onRetry) {
                    Icon(painterResource(R.drawable.ic_mic), contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Start dictation")
                }
            }
        }

        ClausePreviewLine(session = session, feedbackMessage = feedbackMessage)
    }
}

@Composable
private fun StatusHeader(
    session: SessionState,
    onOpenSettings: () -> Unit,
) {
    val dotColor = when (session) {
        is SessionState.Listening -> MaterialTheme.colorScheme.primary
        is SessionState.Connecting -> MaterialTheme.colorScheme.secondary
        is SessionState.Stopping -> MaterialTheme.colorScheme.onSurfaceVariant
        is SessionState.Failed -> MaterialTheme.colorScheme.error
        is SessionState.Idle -> MaterialTheme.colorScheme.outline
    }

    val statusLabel = when (session) {
        is SessionState.Connecting -> "Connecting · ${session.model}"
        is SessionState.Listening -> "Listening · ${session.model}"
        is SessionState.Stopping -> "Finishing final clause..."
        is SessionState.Failed -> "Mac Studio unreachable"
        is SessionState.Idle -> "Ready"
    }

    val clauseCount = when (session) {
        is SessionState.Listening -> session.clausesCommitted
        is SessionState.Stopping -> session.clausesCommitted
        else -> 0
    }

    val pulse = rememberInfiniteTransition(label = "statusPulse")
    val pulseAlpha by pulse.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 700, easing = LinearOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "dotAlpha",
    )
    val effectiveAlpha = if (session is SessionState.Connecting) pulseAlpha else 1f

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(dotColor.copy(alpha = effectiveAlpha)),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = statusLabel,
                style = MaterialTheme.typography.labelLarge,
                color = if (session is SessionState.Failed) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            if (clauseCount > 0) {
                val badge = if (clauseCount == 1) "1 clause" else "$clauseCount clauses"
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                    Text(
                        text = badge,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
                Spacer(Modifier.width(4.dp))
            }

            IconButton(
                onClick = onOpenSettings,
                modifier = Modifier.size(40.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Settings,
                    contentDescription = "Whisrs Voice settings",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun CenterMicControl(
    audioLevel: Float,
    isConnecting: Boolean,
    isStopping: Boolean,
    onPrimaryAction: () -> Unit,
    actionDescription: String,
) {
    val smoothedLevel by animateFloatAsState(
        targetValue = audioLevel.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 110, easing = LinearOutSlowInEasing),
        label = "audioLevel",
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        AudioLevelBars(
            level = smoothedLevel,
            mirrored = true,
            activeColor = MaterialTheme.colorScheme.primary,
            idleColor = MaterialTheme.colorScheme.outlineVariant,
        )

        Spacer(Modifier.width(18.dp))

        FilledIconButton(
            onClick = onPrimaryAction,
            shape = CircleShape,
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = if (isStopping) {
                    MaterialTheme.colorScheme.secondaryContainer
                } else {
                    MaterialTheme.colorScheme.primary
                },
                contentColor = if (isStopping) {
                    MaterialTheme.colorScheme.onSecondaryContainer
                } else {
                    MaterialTheme.colorScheme.onPrimary
                },
            ),
            modifier = Modifier
                .size(64.dp)
                .semantics { contentDescription = actionDescription },
        ) {
            when {
                isStopping -> CircularProgressIndicator(
                    modifier = Modifier.size(24.dp),
                    strokeWidth = 2.6.dp,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
                isConnecting -> Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = null,
                    modifier = Modifier.size(26.dp),
                )
                else -> Icon(
                    painter = painterResource(R.drawable.ic_stop),
                    contentDescription = null,
                    modifier = Modifier.size(28.dp),
                )
            }
        }

        Spacer(Modifier.width(18.dp))

        AudioLevelBars(
            level = smoothedLevel,
            mirrored = false,
            activeColor = MaterialTheme.colorScheme.primary,
            idleColor = MaterialTheme.colorScheme.outlineVariant,
        )
    }
}

@Composable
private fun AudioLevelBars(
    level: Float,
    mirrored: Boolean,
    activeColor: Color,
    idleColor: Color,
) {
    val weights = if (mirrored) {
        floatArrayOf(0.32f, 0.56f, 0.78f, 1.0f, 0.84f)
    } else {
        floatArrayOf(0.84f, 1.0f, 0.78f, 0.56f, 0.32f)
    }

    Canvas(
        modifier = Modifier
            .width(66.dp)
            .height(40.dp),
    ) {
        val count = weights.size
        val barWidth = 5.dp.toPx()
        val gap = (size.width - count * barWidth) / (count - 1)
        val minHeight = 6.dp.toPx()
        val maxHeight = size.height

        for (i in 0 until count) {
            val activeFraction = (level * weights[i]).coerceIn(0f, 1f)
            val barHeight = minHeight + (maxHeight - minHeight) * activeFraction
            val x = i * (barWidth + gap)
            val y = (size.height - barHeight) / 2f
            drawRoundRect(
                color = if (level > 0.03f) activeColor else idleColor,
                topLeft = Offset(x, y),
                size = Size(barWidth, barHeight),
                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
            )
        }
    }
}

@Composable
private fun FailureRecoveryRow(
    message: String,
    onRetry: () -> Unit,
    onSwitchFallbackVoice: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(10.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(onClick = onRetry) {
                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Retry")
            }
            OutlinedButton(onClick = onSwitchFallbackVoice) {
                Icon(painterResource(R.drawable.ic_swap_horiz), contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Switch voice")
            }
        }
    }
}

@Composable
private fun ClausePreviewLine(
    session: SessionState,
    feedbackMessage: String?,
) {
    val previewText = feedbackMessage ?: when (session) {
        is SessionState.Listening -> session.lastClause.ifEmpty { "Pause briefly to commit each clause" }
        is SessionState.Stopping -> session.lastClause.ifEmpty { "Waiting for final transcript..." }
        is SessionState.Connecting -> "Mic is buffering while connecting..."
        is SessionState.Failed -> "Check Tailscale or switch to local voice input"
        is SessionState.Idle -> ""
    }
    Text(
        text = previewText,
        style = MaterialTheme.typography.bodySmall,
        color = if (feedbackMessage != null) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
    )
}

@Composable
private fun PunctuationRow(
    onPunctuation: (String) -> Unit,
    onEnter: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (mark in PUNCTUATION_KEYS) {
            Surface(
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onPunctuation(mark)
                },
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                contentColor = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .weight(1f)
                    .height(44.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = mark,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                    )
                }
            }
        }

        Surface(
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onEnter()
            },
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier
                .weight(1.25f)
                .height(44.dp)
                .semantics { contentDescription = "Enter" },
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    painter = painterResource(R.drawable.ic_return),
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun EditingActionRow(
    canUndo: Boolean,
    onBackToKeyboard: () -> Unit,
    onCopy: () -> Unit,
    onPaste: () -> Unit,
    onUndoLastClause: () -> Unit,
    onDelete: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ActionKeyButton(
            iconRes = R.drawable.ic_keyboard,
            label = "Keys",
            description = "Return to keyboard",
            enabled = true,
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
            contentColor = MaterialTheme.colorScheme.onSurface,
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onBackToKeyboard()
            },
            modifier = Modifier.weight(1f),
        )

        ActionKeyButton(
            iconRes = R.drawable.ic_copy,
            label = "Copy",
            description = "Copy selected text",
            enabled = true,
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
            contentColor = MaterialTheme.colorScheme.onSurface,
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onCopy()
            },
            modifier = Modifier.weight(1f),
        )

        ActionKeyButton(
            iconRes = R.drawable.ic_paste,
            label = "Paste",
            description = "Paste from clipboard",
            enabled = true,
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
            contentColor = MaterialTheme.colorScheme.onSurface,
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onPaste()
            },
            modifier = Modifier.weight(1f),
        )

        ActionKeyButton(
            iconRes = R.drawable.ic_undo,
            label = "Undo",
            description = "Undo last dictated clause",
            enabled = canUndo,
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
            contentColor = MaterialTheme.colorScheme.onSurface,
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onUndoLastClause()
            },
            modifier = Modifier.weight(1f),
        )

        RepeatingDeleteKeyButton(
            onDelete = onDelete,
            modifier = Modifier.weight(1.15f),
        )
    }
}

@Composable
private fun ActionKeyButton(
    iconRes: Int,
    label: String,
    description: String,
    enabled: Boolean,
    containerColor: Color,
    contentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val alpha = if (enabled) 1f else 0.38f
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(10.dp),
        color = containerColor.copy(alpha = if (enabled) 1f else 0.5f),
        contentColor = contentColor.copy(alpha = alpha),
        modifier = modifier
            .height(50.dp)
            .semantics { contentDescription = description },
    ) {
        Column(
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun RepeatingDeleteKeyButton(
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val currentOnDelete by rememberUpdatedState(onDelete)

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = modifier
            .height(50.dp)
            .semantics {
                contentDescription = "Delete"
                role = Role.Button
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    currentOnDelete()
                    val repeatJob = scope.launch {
                        delay(DELETE_REPEAT_INITIAL_DELAY_MS)
                        while (true) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            currentOnDelete()
                            delay(DELETE_REPEAT_INTERVAL_MS)
                        }
                    }
                    try {
                        waitForUpOrCancellation()
                    } finally {
                        repeatJob.cancel()
                    }
                }
            },
    ) {
        Column(
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_backspace),
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = "Delete",
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
            )
        }
    }
}
