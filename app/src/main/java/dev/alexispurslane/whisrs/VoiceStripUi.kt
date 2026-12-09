package dev.alexispurslane.whisrs

import android.content.res.Configuration
import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.focusable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.alexispurslane.whisrs.core.CursorDirection
import dev.alexispurslane.whisrs.core.FailureKind
import dev.alexispurslane.whisrs.core.SessionState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

sealed interface VoiceStripUiState {
    data object PermissionRequired : VoiceStripUiState
    data class Active(val session: SessionState) : VoiceStripUiState
}

/** Active panel inside [VoiceStripUi]: live dictation strip or cursor editor pad. */
sealed interface StripPanel {
    data object Voice : StripPanel
    data class Editor(val selectMode: Boolean = false) : StripPanel
}

private data class PunctuationSpec(val mark: String, val spokenLabel: String)

private val PUNCTUATION_KEYS = listOf(
    PunctuationSpec(",", "Comma"),
    PunctuationSpec(".", "Period"),
    PunctuationSpec("?", "Question mark"),
    PunctuationSpec("!", "Exclamation mark"),
    PunctuationSpec("-", "Hyphen"),
)

private val VOICE_WAVEFORM_LEFT_WEIGHTS = floatArrayOf(0.32f, 0.56f, 0.78f, 1.0f, 0.84f)
private val VOICE_WAVEFORM_RIGHT_WEIGHTS = floatArrayOf(0.84f, 1.0f, 0.78f, 0.56f, 0.32f)

private val MIN_API35_IME_BAR_HEIGHT = 48.dp
private val EXTRA_BOTTOM_CLEARANCE = 8.dp
private const val REPEAT_INITIAL_DELAY_MS = 380L
private const val REPEAT_INTERVAL_MS = 65L
private const val REPEAT_FAST_INTERVAL_MS = 40L
private const val REPEAT_ACCEL_AFTER_TICKS = 10

@Composable
fun VoiceStripUi(
    uiState: VoiceStripUiState,
    feedbackMessage: String?,
    onStop: () -> Unit,
    onRetry: () -> Unit,
    onSwitchFallbackVoice: () -> Unit,
    onBackToKeyboard: () -> Unit,
    onCut: () -> Unit = {},
    onCopy: () -> Unit,
    onPaste: () -> Unit,
    onUndoLastClause: () -> Unit,
    onRedo: () -> Unit = {},
    onSelectAll: () -> Unit = {},
    onToggleSelectMode: () -> Unit = {},
    onMoveCursor: (CursorDirection) -> Unit = {},
    onDelete: () -> Unit,
    onPunctuation: (String) -> Unit,
    onEnter: () -> Unit,
    onOpenSettings: () -> Unit,
    onGrantMicPermission: () -> Unit = onOpenSettings,
    onToggleMode: () -> Unit = {},
    onPauseOrResume: () -> Unit = {},
    onSpace: () -> Unit = {},
    audioLevelProvider: () -> Float = { 0f },
    enterAction: ImeEnterAction = ImeEnterAction.Newline,
    panel: StripPanel = StripPanel.Voice,
) {
    val reduceMotion = rememberReduceMotion()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val sysBottom = WindowInsets.systemBars.asPaddingValues().calculateBottomPadding()
    val cutoutBottom = WindowInsets.displayCutout.asPaddingValues().calculateBottomPadding()
    // On Android 15+ edge-to-edge IME windows, guard against zero-reported bottom chrome so keys
    // never collide with the system switcher strip; on Android 10–14 avoid wasting 64 dp blank space.
    val floorBottom = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
        MIN_API35_IME_BAR_HEIGHT
    } else {
        0.dp
    }
    val safeBottomPadding = maxOf(navBottom, sysBottom, cutoutBottom, floorBottom) + EXTRA_BOTTOM_CLEARANCE

    Surface(
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(
                    WindowInsets.displayCutout
                        .union(WindowInsets.navigationBars)
                        .only(WindowInsetsSides.Horizontal),
                )
                .padding(bottom = safeBottomPadding),
        ) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            when (uiState) {
                is VoiceStripUiState.PermissionRequired -> PermissionContent(
                    onGrantPermission = onGrantMicPermission,
                    onBackToKeyboard = onBackToKeyboard,
                )
                is VoiceStripUiState.Active -> when (panel) {
                    is StripPanel.Voice -> {
                        VoicePanelContent(
                            session = uiState.session,
                            feedbackMessage = feedbackMessage,
                            reduceMotion = reduceMotion,
                            audioLevelProvider = audioLevelProvider,
                            enterAction = enterAction,
                            onStop = onStop,
                            onPauseOrResume = onPauseOrResume,
                            onRetry = onRetry,
                            onSwitchFallbackVoice = onSwitchFallbackVoice,
                            onOpenSettings = onOpenSettings,
                            onPunctuation = onPunctuation,
                            onEnter = onEnter,
                            onBackToKeyboard = onBackToKeyboard,
                            onToggleMode = onToggleMode,
                            onSpace = onSpace,
                            onUndoLastClause = onUndoLastClause,
                            onDelete = onDelete,
                        )
                    }
                    is StripPanel.Editor -> {
                        TextEditorModeContent(
                            session = uiState.session,
                            feedbackMessage = feedbackMessage,
                            selectMode = panel.selectMode,
                            reduceMotion = reduceMotion,
                            onToggleMode = onToggleMode,
                            onOpenSettings = onOpenSettings,
                            onMoveCursor = onMoveCursor,
                            onCut = onCut,
                            onCopy = onCopy,
                            onPaste = onPaste,
                            onBackToKeyboard = onBackToKeyboard,
                            onSelectAll = onSelectAll,
                            onToggleSelectMode = onToggleSelectMode,
                            onUndo = onUndoLastClause,
                            onRedo = onRedo,
                            onDelete = onDelete,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PermissionContent(
    onGrantPermission: () -> Unit,
    onBackToKeyboard: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 148.dp)
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "Microphone access required",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Allow microphone access to dictate directly into any app.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(12.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(onClick = onGrantPermission) {
                Icon(painterResource(R.drawable.ic_mic), contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Grant microphone")
            }
            OutlinedButton(onClick = onBackToKeyboard) {
                Text("Keyboard")
            }
        }
    }
}

@Composable
private fun VoicePanelContent(
    session: SessionState,
    feedbackMessage: String?,
    reduceMotion: Boolean,
    audioLevelProvider: () -> Float,
    enterAction: ImeEnterAction,
    onStop: () -> Unit,
    onPauseOrResume: () -> Unit,
    onRetry: () -> Unit,
    onSwitchFallbackVoice: () -> Unit,
    onOpenSettings: () -> Unit,
    onPunctuation: (String) -> Unit,
    onEnter: () -> Unit,
    onBackToKeyboard: () -> Unit,
    onToggleMode: () -> Unit,
    onSpace: () -> Unit,
    onUndoLastClause: () -> Unit,
    onDelete: () -> Unit,
) {
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = if (isLandscape) 6.dp else 8.dp),
        verticalArrangement = Arrangement.spacedBy(if (isLandscape) 6.dp else 8.dp),
    ) {
        StatusHeader(
            session = session,
            panel = StripPanel.Voice,
            feedbackMessage = feedbackMessage,
            reduceMotion = reduceMotion,
            onToggleMode = onToggleMode,
            onOpenSettings = onOpenSettings,
        )

        when (session) {
            is SessionState.Failed -> FailureRecoveryRow(
                failure = session,
                onRetry = onRetry,
                onSwitchFallbackVoice = onSwitchFallbackVoice,
                onOpenSettings = onOpenSettings,
            )
            else -> CenterMicControl(
                session = session,
                reduceMotion = reduceMotion,
                compact = isLandscape,
                audioLevelProvider = audioLevelProvider,
                onStop = onStop,
                onPauseOrResume = onPauseOrResume,
            )
        }

        if (!isLandscape) {
            PunctuationRow(
                enterAction = enterAction,
                onPunctuation = onPunctuation,
                onEnter = onEnter,
            )
        }

        VoiceBottomActionRow(
            enterAction = enterAction,
            showEnterKey = isLandscape,
            onBackToKeyboard = onBackToKeyboard,
            onToggleEditor = onToggleMode,
            onSpace = onSpace,
            onUndo = onUndoLastClause,
            onDelete = onDelete,
            onEnter = onEnter,
        )
    }
}

@Composable
private fun TextEditorModeContent(
    session: SessionState,
    feedbackMessage: String?,
    selectMode: Boolean,
    reduceMotion: Boolean,
    onToggleMode: () -> Unit,
    onOpenSettings: () -> Unit,
    onMoveCursor: (CursorDirection) -> Unit,
    onCut: () -> Unit,
    onCopy: () -> Unit,
    onPaste: () -> Unit,
    onBackToKeyboard: () -> Unit,
    onSelectAll: () -> Unit,
    onToggleSelectMode: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onDelete: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    val arrowContainer = if (selectMode) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val arrowContent = if (selectMode) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    val arrowBorder = if (selectMode) {
        BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
    } else {
        BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    }

    val editorBanner = feedbackMessage ?: if (selectMode) "Select mode · tap arrows to highlight" else null

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = if (isLandscape) 6.dp else 8.dp),
        verticalArrangement = Arrangement.spacedBy(if (isLandscape) 6.dp else 8.dp),
    ) {
        StatusHeader(
            session = session,
            panel = StripPanel.Editor(selectMode),
            feedbackMessage = editorBanner,
            reduceMotion = reduceMotion,
            onToggleMode = onToggleMode,
            onOpenSettings = onOpenSettings,
        )

        if (isLandscape) {
            // Landscape: place Cut/Copy + Paste beside the 3-column arrow grid inside a single
            // compact 104 dp band so every key stays >= 49 dp tall without crowding the host app.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(104.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                EditorArrowGrid(
                    selectMode = selectMode,
                    containerColor = arrowContainer,
                    contentColor = arrowContent,
                    border = arrowBorder,
                    onMoveCursor = onMoveCursor,
                    modifier = Modifier.weight(2.6f).fillMaxHeight(),
                )
                Column(
                    modifier = Modifier.weight(1.6f).fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        EditorClipboardTile(
                            iconRes = R.drawable.ic_cut,
                            label = "Cut",
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onCut()
                            },
                        )
                        EditorClipboardTile(
                            iconRes = R.drawable.ic_copy,
                            label = "Copy",
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onCopy()
                            },
                        )
                    }
                    EditorClipboardTile(
                        iconRes = R.drawable.ic_paste,
                        label = "Paste",
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onPaste()
                        },
                    )
                }
            }
        } else {
            // Portrait: 4-column FUTO-inspired cursor pad (156 dp tall so each stacked clipboard
            // tile is exactly (156 - 12) / 3 = 48 dp tall!).
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(156.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                EditorArrowGrid(
                    selectMode = selectMode,
                    containerColor = arrowContainer,
                    contentColor = arrowContent,
                    border = arrowBorder,
                    onMoveCursor = onMoveCursor,
                    modifier = Modifier.weight(3f).fillMaxHeight(),
                )
                Column(
                    modifier = Modifier.weight(1.1f).fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    EditorClipboardTile(
                        iconRes = R.drawable.ic_cut,
                        label = "Cut",
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onCut()
                        },
                    )
                    EditorClipboardTile(
                        iconRes = R.drawable.ic_copy,
                        label = "Copy",
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onCopy()
                        },
                    )
                    EditorClipboardTile(
                        iconRes = R.drawable.ic_paste,
                        label = "Paste",
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onPaste()
                        },
                    )
                }
            }
        }

        EditorBottomActionRow(
            selectMode = selectMode,
            onBackToKeyboard = onBackToKeyboard,
            onToggleSelectMode = onToggleSelectMode,
            onSelectAll = onSelectAll,
            onUndo = onUndo,
            onRedo = onRedo,
            onDelete = onDelete,
        )
    }
}

@Composable
private fun EditorArrowGrid(
    selectMode: Boolean,
    containerColor: Color,
    contentColor: Color,
    border: BorderStroke,
    onMoveCursor: (CursorDirection) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        EditorArrowKey(
            iconRes = R.drawable.ic_arrow_left,
            contentDescription = if (selectMode) "Select left" else "Move cursor left",
            containerColor = containerColor,
            contentColor = contentColor,
            border = border,
            modifier = Modifier.weight(1f).fillMaxHeight(),
            onStep = { onMoveCursor(CursorDirection.LEFT) },
        )
        Column(
            modifier = Modifier.weight(1f).fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            EditorArrowKey(
                iconRes = R.drawable.ic_arrow_up,
                contentDescription = if (selectMode) "Select up" else "Move cursor up",
                containerColor = containerColor,
                contentColor = contentColor,
                border = border,
                modifier = Modifier.fillMaxWidth().weight(1f),
                onStep = { onMoveCursor(CursorDirection.UP) },
            )
            EditorArrowKey(
                iconRes = R.drawable.ic_arrow_down,
                contentDescription = if (selectMode) "Select down" else "Move cursor down",
                containerColor = containerColor,
                contentColor = contentColor,
                border = border,
                modifier = Modifier.fillMaxWidth().weight(1f),
                onStep = { onMoveCursor(CursorDirection.DOWN) },
            )
        }
        EditorArrowKey(
            iconRes = R.drawable.ic_arrow_right,
            contentDescription = if (selectMode) "Select right" else "Move cursor right",
            containerColor = containerColor,
            contentColor = contentColor,
            border = border,
            modifier = Modifier.weight(1f).fillMaxHeight(),
            onStep = { onMoveCursor(CursorDirection.RIGHT) },
        )
    }
}

@Composable
private fun StatusHeader(
    session: SessionState,
    panel: StripPanel,
    feedbackMessage: String?,
    reduceMotion: Boolean,
    onToggleMode: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val dotColor = when (session) {
        is SessionState.Listening -> MaterialTheme.colorScheme.primary
        is SessionState.Connecting, is SessionState.Stopping -> MaterialTheme.colorScheme.secondary
        is SessionState.Failed -> MaterialTheme.colorScheme.error
        is SessionState.Paused, is SessionState.Idle -> MaterialTheme.colorScheme.outline
    }
    val statusText = when {
        feedbackMessage != null -> feedbackMessage
        session is SessionState.Connecting -> "Connecting…"
        session is SessionState.Listening -> "Listening"
        session is SessionState.Paused -> if (panel is StripPanel.Editor) "Cursor editor · mic paused" else "Paused"
        session is SessionState.Stopping -> "Finishing…"
        session is SessionState.Failed -> shortFailureLabel(session.kind)
        else -> "Ready"
    }
    val statusColor = when {
        feedbackMessage != null -> MaterialTheme.colorScheme.primary
        session is SessionState.Failed -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurface
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusPulseDot(
            color = dotColor,
            pulsing = session is SessionState.Connecting,
            reduceMotion = reduceMotion,
            size = 8.dp,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = statusText,
            style = MaterialTheme.typography.labelLarge,
            color = statusColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .then(
                    if (feedbackMessage != null) {
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                    } else {
                        Modifier
                    },
                ),
        )

        if (panel is StripPanel.Editor) {
            Surface(
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onToggleMode()
                },
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .semantics {
                        role = Role.Button
                        contentDescription = "Resume voice dictation"
                    },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_mic),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "Voice",
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                    )
                }
            }
            Spacer(Modifier.width(4.dp))
        }

        // Settings gear lives alone in the corner so nothing frequent sits adjacent to it.
        IconButton(
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onOpenSettings()
            },
            modifier = Modifier.size(48.dp),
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

@Composable
private fun CenterMicControl(
    session: SessionState,
    reduceMotion: Boolean,
    compact: Boolean,
    audioLevelProvider: () -> Float,
    onStop: () -> Unit,
    onPauseOrResume: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val isConnecting = session is SessionState.Connecting
    val isListening = session is SessionState.Listening
    val isPaused = session is SessionState.Paused || session is SessionState.Idle
    val isStopping = session is SessionState.Stopping

    val barActiveColor = if (isConnecting) {
        MaterialTheme.colorScheme.secondary
    } else {
        MaterialTheme.colorScheme.primary
    }
    val barIdleColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f)
    val rowHeight = if (compact) 56.dp else 66.dp
    val buttonSize = if (compact) 52.dp else 60.dp
    val maxWaveformWidth = if (compact) 54.dp else 62.dp
    val waveformHeight = if (compact) 30.dp else 36.dp

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(rowHeight),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Equal-weight flanking slots guarantee the primary button stays dead-center while letting
        // waveforms flex on 360 dp phones without ever compressing the 48 dp Pause button.
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.CenterEnd,
        ) {
            if (isListening || isConnecting) {
                WaveformBars(
                    levelProvider = audioLevelProvider,
                    weights = VOICE_WAVEFORM_LEFT_WEIGHTS,
                    activeColor = barActiveColor,
                    idleColor = barIdleColor,
                    barWidth = 4.5.dp,
                    minBarHeight = 6.dp,
                    reduceMotion = reduceMotion,
                    modifier = Modifier
                        .padding(end = 14.dp)
                        .widthIn(min = 36.dp, max = maxWaveformWidth)
                        .fillMaxWidth()
                        .height(waveformHeight),
                )
            }
        }

        val primaryColor = when {
            isConnecting -> MaterialTheme.colorScheme.surfaceContainerHigh
            isStopping -> MaterialTheme.colorScheme.secondaryContainer
            isPaused -> MaterialTheme.colorScheme.primaryContainer
            else -> MaterialTheme.colorScheme.primary
        }
        val primaryContentColor = when {
            isConnecting -> MaterialTheme.colorScheme.onSurface
            isStopping -> MaterialTheme.colorScheme.onSecondaryContainer
            isPaused -> MaterialTheme.colorScheme.onPrimaryContainer
            else -> MaterialTheme.colorScheme.onPrimary
        }
        val primaryDescription = when {
            isConnecting -> "Cancel connection"
            isStopping -> "Finish immediately"
            isPaused -> "Resume dictation"
            else -> "Done dictating and return to keyboard"
        }

        Surface(
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                if (isPaused) onPauseOrResume() else onStop()
            },
            shape = CircleShape,
            color = primaryColor,
            contentColor = primaryContentColor,
            border = if (isConnecting) BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant) else null,
            modifier = Modifier
                .size(buttonSize)
                .semantics {
                    role = Role.Button
                    contentDescription = primaryDescription
                },
        ) {
            Box(contentAlignment = Alignment.Center) {
                when {
                    isStopping -> StateWaitIndicator(
                        color = primaryContentColor,
                        reduceMotion = reduceMotion,
                        size = 24.dp,
                    )
                    isConnecting -> Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = null,
                        modifier = Modifier.size(26.dp),
                    )
                    isPaused -> Icon(
                        painter = painterResource(R.drawable.ic_mic),
                        contentDescription = null,
                        modifier = Modifier.size(26.dp),
                    )
                    else -> Icon(
                        painter = painterResource(R.drawable.ic_check),
                        contentDescription = null,
                        modifier = Modifier.size(26.dp),
                    )
                }
            }
        }

        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Start,
        ) {
            if (isListening || isConnecting) {
                Spacer(Modifier.width(14.dp))
                WaveformBars(
                    levelProvider = audioLevelProvider,
                    weights = VOICE_WAVEFORM_RIGHT_WEIGHTS,
                    activeColor = barActiveColor,
                    idleColor = barIdleColor,
                    barWidth = 4.5.dp,
                    minBarHeight = 6.dp,
                    reduceMotion = reduceMotion,
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .widthIn(min = 36.dp, max = maxWaveformWidth)
                        .fillMaxWidth()
                        .height(waveformHeight),
                )
                if (isListening) {
                    Spacer(Modifier.width(8.dp))
                    Surface(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onPauseOrResume()
                        },
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .size(48.dp)
                            .semantics {
                                role = Role.Button
                                contentDescription = "Pause dictation without leaving Whisrs"
                            },
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                painter = painterResource(R.drawable.ic_pause),
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FailureRecoveryRow(
    failure: SessionState.Failed,
    onRetry: () -> Unit,
    onSwitchFallbackVoice: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val needsSettings = failure.kind == FailureKind.InvalidConfig ||
        failure.kind == FailureKind.CleartextBlocked ||
        failure.kind == FailureKind.MicError

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = failure.message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .padding(horizontal = 8.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onRetry()
                },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Retry")
            }
            if (needsSettings) {
                OutlinedButton(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onOpenSettings()
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(Icons.Rounded.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Settings")
                }
            } else {
                OutlinedButton(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSwitchFallbackVoice()
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(painterResource(R.drawable.ic_swap_horiz), contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Switch voice")
                }
            }
        }
    }
}

@Composable
private fun PunctuationRow(
    enterAction: ImeEnterAction,
    onPunctuation: (String) -> Unit,
    onEnter: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val enterIconRes = when (enterAction) {
        ImeEnterAction.Send -> R.drawable.ic_send
        ImeEnterAction.Search -> R.drawable.ic_search
        ImeEnterAction.Done -> R.drawable.ic_check
        else -> R.drawable.ic_return
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (spec in PUNCTUATION_KEYS) {
            Surface(
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onPunctuation(spec.mark)
                },
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .clearAndSetSemantics {
                        role = Role.Button
                        contentDescription = spec.spokenLabel
                    },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = spec.mark,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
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
            color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier
                .weight(1.35f)
                .heightIn(min = 48.dp)
                .semantics {
                    role = Role.Button
                    contentDescription = enterAction.label
                },
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    painter = painterResource(enterIconRes),
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun VoiceBottomActionRow(
    enterAction: ImeEnterAction,
    showEnterKey: Boolean,
    onBackToKeyboard: () -> Unit,
    onToggleEditor: () -> Unit,
    onSpace: () -> Unit,
    onUndo: () -> Unit,
    onDelete: () -> Unit,
    onEnter: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val enterIconRes = when (enterAction) {
        ImeEnterAction.Send -> R.drawable.ic_send
        ImeEnterAction.Search -> R.drawable.ic_search
        ImeEnterAction.Done -> R.drawable.ic_check
        else -> R.drawable.ic_return
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ImeActionKey(
            iconRes = R.drawable.ic_keyboard,
            label = "Keyboard",
            contentDescription = "Back to keyboard",
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.weight(1.1f),
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onBackToKeyboard()
            },
        )
        ImeActionKey(
            iconRes = R.drawable.ic_text_editor,
            label = "Edit",
            contentDescription = "Open cursor and text editor",
            modifier = Modifier.weight(1.0f),
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onToggleEditor()
            },
        )
        ImeActionKey(
            iconRes = R.drawable.ic_space_bar,
            label = "Space",
            contentDescription = "Insert space",
            modifier = Modifier.weight(if (showEnterKey) 1.35f else 1.65f),
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onSpace()
            },
        )
        ImeActionKey(
            iconRes = R.drawable.ic_undo,
            label = "Undo",
            contentDescription = "Undo last phrase or edit",
            modifier = Modifier.weight(1.0f),
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onUndo()
            },
        )
        RepeatingActionSurface(
            contentDescription = "Delete",
            shape = RoundedCornerShape(10.dp),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .weight(1.05f)
                .heightIn(min = 48.dp),
            onStep = onDelete,
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_backspace),
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = "Del",
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                )
            }
        }
        if (showEnterKey) {
            ImeActionKey(
                iconRes = enterIconRes,
                label = enterAction.label,
                contentDescription = enterAction.label,
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.weight(1.1f),
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onEnter()
                },
            )
        }
    }
}

@Composable
private fun EditorBottomActionRow(
    selectMode: Boolean,
    onBackToKeyboard: () -> Unit,
    onToggleSelectMode: () -> Unit,
    onSelectAll: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onDelete: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ImeActionKey(
            iconRes = R.drawable.ic_keyboard,
            label = "Keys",
            contentDescription = "Back to keyboard",
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.weight(1.0f),
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onBackToKeyboard()
            },
        )
        ImeActionKey(
            iconRes = R.drawable.ic_select_mode,
            label = "Select",
            contentDescription = if (selectMode) "Turn off select mode" else "Turn on select mode",
            containerColor = if (selectMode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = if (selectMode) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
            selectedState = selectMode,
            modifier = Modifier.weight(1.1f),
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onToggleSelectMode()
            },
        )
        ImeActionKey(
            iconRes = R.drawable.ic_select_all,
            label = "All",
            contentDescription = "Select all text",
            modifier = Modifier.weight(0.95f),
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onSelectAll()
            },
        )
        ImeActionKey(
            iconRes = R.drawable.ic_undo,
            label = "Undo",
            contentDescription = "Undo",
            modifier = Modifier.weight(0.95f),
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onUndo()
            },
        )
        ImeActionKey(
            iconRes = R.drawable.ic_redo,
            label = "Redo",
            contentDescription = "Redo",
            modifier = Modifier.weight(0.95f),
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onRedo()
            },
        )
        RepeatingActionSurface(
            contentDescription = "Delete",
            shape = RoundedCornerShape(10.dp),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .weight(1.05f)
                .heightIn(min = 48.dp),
            onStep = onDelete,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_backspace),
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun ImeActionKey(
    iconRes: Int,
    label: String,
    contentDescription: String,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    selectedState: Boolean? = null,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = containerColor,
        contentColor = contentColor,
        modifier = modifier
            .heightIn(min = 48.dp)
            .clearAndSetSemantics {
                role = Role.Button
                this.contentDescription = contentDescription
                if (selectedState != null) {
                    selected = selectedState
                }
            },
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 5.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                modifier = Modifier.size(17.dp),
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun EditorArrowKey(
    iconRes: Int,
    contentDescription: String,
    containerColor: Color,
    contentColor: Color,
    border: BorderStroke,
    modifier: Modifier = Modifier,
    onStep: () -> Unit,
) {
    RepeatingActionSurface(
        contentDescription = contentDescription,
        shape = RoundedCornerShape(12.dp),
        containerColor = containerColor,
        contentColor = contentColor,
        border = border,
        modifier = modifier,
        onStep = onStep,
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            modifier = Modifier.size(26.dp),
        )
    }
}

@Composable
private fun EditorClipboardTile(
    iconRes: Int,
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = modifier.clearAndSetSemantics {
            role = Role.Button
            contentDescription = label
        },
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Tactile hold-to-repeat key surface with clipped ripple press feedback, pointer-bounds
 * cancellation (dragging off the key stops repeating immediately), smooth repeat acceleration,
 * and throttled haptics during long holds.
 */
@Composable
private fun RepeatingActionSurface(
    contentDescription: String,
    shape: RoundedCornerShape,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
    border: BorderStroke? = null,
    onStep: () -> Unit,
    content: @Composable () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val currentStep by rememberUpdatedState(onStep)
    val interactionSource = remember { MutableInteractionSource() }

    Surface(
        shape = shape,
        color = containerColor,
        contentColor = contentColor,
        border = border,
        modifier = modifier
            .clip(shape)
            .focusable(interactionSource = interactionSource)
            .indication(interactionSource, ripple())
            .clearAndSetSemantics {
                role = Role.Button
                this.contentDescription = contentDescription
                onClick(label = contentDescription) {
                    currentStep()
                    true
                }
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = true)
                    down.consume()
                    val press = PressInteraction.Press(down.position)
                    scope.launch { interactionSource.emit(press) }
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    currentStep()

                    val repeatJob = scope.launch {
                        delay(REPEAT_INITIAL_DELAY_MS)
                        var ticks = 0
                        while (true) {
                            ticks++
                            if (ticks % 2 == 1) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            currentStep()
                            delay(if (ticks >= REPEAT_ACCEL_AFTER_TICKS) REPEAT_FAST_INTERVAL_MS else REPEAT_INTERVAL_MS)
                        }
                    }

                    var cancelled = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (change.isConsumed) {
                                cancelled = true
                                break
                            }
                            if (!change.pressed) {
                                change.consume()
                                break
                            }
                            if (!isInsideBounds(change.position.x, change.position.y, size)) {
                                cancelled = true
                                break
                            }
                            change.consume()
                        }
                    } finally {
                        repeatJob.cancel()
                        scope.launch {
                            interactionSource.emit(
                                if (cancelled) PressInteraction.Cancel(press) else PressInteraction.Release(press),
                            )
                        }
                    }
                }
            },
    ) {
        Box(contentAlignment = Alignment.Center) {
            content()
        }
    }
}

private fun isInsideBounds(x: Float, y: Float, size: IntSize): Boolean {
    val xi = x.roundToInt()
    val yi = y.roundToInt()
    return xi in 0..size.width && yi in 0..size.height
}
