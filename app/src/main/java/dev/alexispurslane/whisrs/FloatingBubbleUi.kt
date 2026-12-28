package dev.alexispurslane.whisrs

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.alexispurslane.whisrs.core.BubbleOverlayState
import dev.alexispurslane.whisrs.core.DockedEdge
import dev.alexispurslane.whisrs.core.PushToTalkGesture
import dev.alexispurslane.whisrs.core.SessionState
import dev.alexispurslane.whisrs.core.SnoozeDuration

/** Overlay dimensions shared between [FloatingBubbleUi] and [FloatingDictationService]. */
internal object OverlayMetrics {
    const val SHADOW_HORIZONTAL_DP = 16
    const val SHADOW_TOP_DP = 16
    const val SHADOW_BOTTOM_DP = 22

    /** Side length of the idle bubble's touch target: at least 48 dp, even around a smaller squircle. */
    fun idleTouchTargetDp(size: BubbleSize): Int = maxOf(48, size.visualDp)
}

private const val COLLAPSE_MS = 220

private val FLOATING_WAVEFORM_WEIGHTS = floatArrayOf(
    0.34f, 0.60f, 0.86f, 1.0f, 0.74f, 1.0f, 0.84f, 0.56f, 0.34f,
)

/**
 * Floating overlay bubble, active recording pill (with optional live tail preview and push-to-talk),
 * and transient undoable notice rendered inside [FloatingDictationService].
 */
@Composable
fun FloatingBubbleUi(
    state: BubbleOverlayState,
    dockedEdge: DockedEdge,
    isDragging: Boolean,
    pushToTalkGesture: PushToTalkGesture = PushToTalkGesture.Send,
    reduceMotion: Boolean = rememberReduceMotion(),
    idleOpacity: Float = BubbleAppearancePrefs.DEFAULT_IDLE_OPACITY,
    bubbleSize: BubbleSize = BubbleSize.Default,
    showLivePreview: Boolean = true,
    audioLevelProvider: () -> Float = { 0f },
    onStart: () -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    onPauseOrResume: () -> Unit = {},
    onRetry: () -> Unit,
    onDismissNotice: () -> Unit,
    onUndoNotice: () -> Unit = {},
    onToggleEdge: () -> Unit = {},
    onSnooze: () -> Unit = {},
) {
    val haptics = LocalHapticFeedback.current
    // The window is anchored by its docked bottom corner, so everything inside lines up with it too.
    val dockedCorner = if (dockedEdge == DockedEdge.RIGHT) Alignment.BottomEnd else Alignment.BottomStart
    // Which side of the pill Confirm is on. Stays as it was when the pill opened, even if that gets
    // dropped by the other edge: buttons must not swap places while someone is reaching for one.
    val confirmEdge = remember(state is BubbleOverlayState.Ready) { dockedEdge }
    val collapse = rememberCollapse(state, confirmEdge, reduceMotion)

    // Cap drag scale tightly on wide recording bars so elevated shadows stay inside the 16 dp buffer.
    val targetDragScale = when {
        !isDragging || reduceMotion -> 1f
        state is BubbleOverlayState.Ready -> 1.06f
        else -> 1.02f
    }
    val dragScale by animateFloatAsState(
        targetValue = targetDragScale,
        animationSpec = if (reduceMotion) {
            snap()
        } else {
            spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessMedium,
            )
        },
        label = "overlayDragScale",
    )
    // Rows inside the pill have different widths. They glide over when it is dropped by the other edge.
    val towardDockedEdge by animateFloatAsState(
        targetValue = if (dockedEdge == DockedEdge.RIGHT) 1f else -1f,
        animationSpec = if (reduceMotion) snap() else spring(stiffness = Spring.StiffnessMediumLow),
        label = "overlayRowAlignment",
    )
    val elevation by animateDpAsState(
        targetValue = if (isDragging) 10.dp else 4.dp,
        animationSpec = if (reduceMotion) snap() else spring(stiffness = Spring.StiffnessMediumLow),
        label = "overlayElevation",
    )
    val targetAlpha = if (state is BubbleOverlayState.Ready && !isDragging) {
        idleOpacity.coerceIn(BubbleAppearancePrefs.MIN_IDLE_OPACITY, 1f)
    } else {
        1f
    }
    val overlayAlpha by animateFloatAsState(
        targetValue = targetAlpha,
        animationSpec = if (reduceMotion) snap() else tween(durationMillis = 180),
        label = "overlayIdleAlpha",
    )

    // Physical screen-edge anchoring & slide directions stay LTR even under RTL system locales so
    // DockedEdge.LEFT / RIGHT always align with physical screen coordinates and raw touch dx.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        // Keep graphicsLayer BEFORE padding so when resting alpha < 1f triggers an offscreen
        // hardware layer, the layer bounds encompass the full transparent shadow margin instead of
        // slicing the elevated surface's shadow into a sharp square bounding box.
        Box(
            contentAlignment = dockedCorner,
            modifier = Modifier
                .graphicsLayer {
                    clip = false
                    alpha = overlayAlpha
                    transformOrigin = TransformOrigin.Center
                    scaleX = dragScale
                    scaleY = dragScale
                }
                .padding(
                    start = OverlayMetrics.SHADOW_HORIZONTAL_DP.dp,
                    end = OverlayMetrics.SHADOW_HORIZONTAL_DP.dp,
                    top = OverlayMetrics.SHADOW_TOP_DP.dp,
                    bottom = OverlayMetrics.SHADOW_BOTTOM_DP.dp,
                ),
        ) {
            val content: @Composable (BubbleOverlayState, DockedEdge) -> Unit = { shown, pillConfirmEdge ->
                when (shown) {
                    is BubbleOverlayState.Ready -> IdleBubbleButton(
                        dockedEdge = dockedEdge,
                        elevation = elevation,
                        bubbleSize = bubbleSize,
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onStart()
                        },
                        onToggleEdge = onToggleEdge,
                        onSnooze = onSnooze,
                    )
                    is BubbleOverlayState.Recording -> ActiveRecordingOverlay(
                        recording = shown,
                        dockedEdge = pillConfirmEdge,
                        horizontalAlignment = BiasAlignment.Horizontal(towardDockedEdge),
                        elevation = elevation,
                        pushToTalkGesture = pushToTalkGesture,
                        reduceMotion = reduceMotion,
                        showLivePreview = showLivePreview,
                        audioLevelProvider = audioLevelProvider,
                        onConfirm = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onConfirm()
                        },
                        onCancel = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onCancel()
                        },
                        onPauseOrResume = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onPauseOrResume()
                        },
                        onRetry = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onRetry()
                        },
                    )
                    is BubbleOverlayState.Notice -> NoticePill(
                        notice = shown,
                        elevation = elevation,
                        onDismiss = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onDismissNotice()
                        },
                        onUndo = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onUndoNotice()
                        },
                    )
                    is BubbleOverlayState.Hidden -> Unit
                }
            }
            if (collapse != null) {
                Box(Modifier.shrinkingInto(dockedEdge, bubbleSize, collapse.remaining).inert()) {
                    content(collapse.from, collapse.confirmEdge)
                }
            }
            content(state, confirmEdge)
        }
    }
}

/** What the overlay showed just before it went idle, while that is still shrinking away. */
private class Collapse(
    val from: BubbleOverlayState,
    val confirmEdge: DockedEdge,
    /** 1 when the collapse starts, 0 once nothing is left. */
    val remaining: State<Float>,
)

/**
 * Tracks the overlay going from something wide (the recording pill or a notice) to the idle bubble.
 *
 * The outgoing content keeps its measured size until it is gone, so the window is resized once, at
 * the end, when only the bubble in its anchored corner is left to see.
 */
@Composable
private fun rememberCollapse(
    state: BubbleOverlayState,
    confirmEdge: DockedEdge,
    reduceMotion: Boolean,
): Collapse? {
    val isIdle = state is BubbleOverlayState.Ready
    val transition = updateTransition(targetState = isIdle, label = "overlayCollapse")
    val remaining = transition.animateFloat(
        transitionSpec = {
            if (targetState && !reduceMotion) {
                tween(durationMillis = COLLAPSE_MS, easing = FastOutSlowInEasing)
            } else {
                snap()
            }
        },
        label = "overlayCollapseRemaining",
    ) { idle -> if (idle) 0f else 1f }

    // A plain holder, not snapshot state: nothing should recompose just because this was noted down.
    val lastWide = remember { arrayOfNulls<Collapse>(1) }
    if (!isIdle) {
        lastWide[0] = Collapse(state, confirmEdge, remaining)
        return null
    }
    // Compares states because isRunning only turns true a frame after the target changes.
    val collapsing = transition.currentState != transition.targetState && !reduceMotion
    return if (collapsing) lastWide[0] else null
}

/** Shrinks content toward the center of the idle bubble in the docked bottom corner. */
private fun Modifier.shrinkingInto(edge: DockedEdge, bubbleSize: BubbleSize, remaining: State<Float>): Modifier =
    graphicsLayer {
        clip = false
        val bubbleCenter = OverlayMetrics.idleTouchTargetDp(bubbleSize).dp.toPx() / 2f
        val centerX = if (edge == DockedEdge.RIGHT) size.width - bubbleCenter else bubbleCenter
        transformOrigin = TransformOrigin(
            pivotFractionX = centerX / size.width.coerceAtLeast(1f),
            pivotFractionY = (size.height - bubbleCenter) / size.height.coerceAtLeast(1f),
        )
        scaleX = remaining.value
        scaleY = remaining.value
    }

/** Visible, but out of reach of touch and accessibility services. */
private fun Modifier.inert(): Modifier = clearAndSetSemantics {}
    .pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
        }
    }

/**
 * Bottom 3-slot snooze bar shown only while dragging the idle floating bubble.
 *
 * Each slot displays its configured [SnoozeDuration] and highlights magnetically when the
 * dragged bubble hovers over its third of the screen.
 */
@Composable
fun SnoozeDropZoneUi(
    slots: List<SnoozeDuration>,
    hoveredIndex: Int?,
    reduceMotion: Boolean = rememberReduceMotion(),
) {
    val activeSlots = if (slots.size == SnoozeDuration.SLOT_COUNT) slots else SnoozeDuration.DEFAULT_SLOTS
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 22.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            activeSlots.forEachIndexed { index, duration ->
                val hovered = hoveredIndex == index
                val scale by animateFloatAsState(
                    targetValue = if (hovered && !reduceMotion) 1.07f else 1f,
                    animationSpec = if (reduceMotion) snap() else spring(stiffness = Spring.StiffnessMedium),
                    label = "snoozeSlotScale_$index",
                )
                val containerColor = if (hovered) {
                    MaterialTheme.colorScheme.errorContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                }
                val contentColor = if (hovered) {
                    MaterialTheme.colorScheme.onErrorContainer
                } else {
                    MaterialTheme.colorScheme.onSurface
                }
                val borderColor = if (hovered) {
                    MaterialTheme.colorScheme.error.copy(alpha = 0.7f)
                } else {
                    MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .graphicsLayer {
                            clip = false
                            scaleX = scale
                            scaleY = scale
                        },
                ) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = containerColor,
                        contentColor = contentColor,
                        shadowElevation = if (hovered) 10.dp else 4.dp,
                        border = BorderStroke(1.dp, borderColor),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_snooze),
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = duration.shortLabel,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (hovered) FontWeight.SemiBold else FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun IdleBubbleButton(
    dockedEdge: DockedEdge,
    elevation: Dp,
    bubbleSize: BubbleSize,
    onClick: () -> Unit,
    onToggleEdge: () -> Unit,
    onSnooze: () -> Unit,
) {
    val hitTargetSize = OverlayMetrics.idleTouchTargetDp(bubbleSize).dp
    val visualSize = bubbleSize.visualDp.dp
    val iconSize = bubbleSize.iconDp.dp
    val cornerShape = RoundedCornerShape(if (bubbleSize == BubbleSize.Compact) 14.dp else 16.dp)
    val interactionSource = remember { MutableInteractionSource() }
    val moveLabel = if (dockedEdge == DockedEdge.RIGHT) "Move bubble to left edge" else "Move bubble to right edge"

    // Outer box always guarantees a >= 48 dp touch target even when Compact renders a 42 dp squircle.
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(hitTargetSize)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics {
                contentDescription = "Whisrs Voice dictation. Tap to record, hold for push-to-talk."
                customActions = listOf(
                    CustomAccessibilityAction(moveLabel) {
                        onToggleEdge()
                        true
                    },
                    CustomAccessibilityAction("Snooze bubble") {
                        onSnooze()
                        true
                    },
                )
            },
    ) {
        Surface(
            shape = cornerShape,
            color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            shadowElevation = elevation,
            tonalElevation = 2.dp,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)),
            modifier = Modifier
                .size(visualSize)
                .clip(cornerShape)
                .indication(interactionSource, ripple()),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    painter = painterResource(R.drawable.ic_mic),
                    contentDescription = null,
                    modifier = Modifier.size(iconSize),
                )
            }
        }
    }
}

@Composable
private fun ActiveRecordingOverlay(
    recording: BubbleOverlayState.Recording,
    dockedEdge: DockedEdge,
    horizontalAlignment: Alignment.Horizontal,
    elevation: Dp,
    pushToTalkGesture: PushToTalkGesture,
    reduceMotion: Boolean,
    showLivePreview: Boolean,
    audioLevelProvider: () -> Float,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    onPauseOrResume: () -> Unit,
    onRetry: () -> Unit,
) {
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    // Give the live clause strip generous horizontal room (screen width minus outer window margins).
    val previewMaxWidth = (screenWidthDp - 40).coerceAtLeast(200).dp

    Column(
        horizontalAlignment = horizontalAlignment,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (showLivePreview &&
            recording.previewText.isNotEmpty() &&
            !recording.cancelConfirmPending &&
            !(recording.isPushToTalk && recording.session is SessionState.Stopping)
        ) {
            LiveTailPreviewChip(
                text = recording.previewText,
                elevation = elevation,
                maxWidth = previewMaxWidth,
            )
        }

        if (recording.isPushToTalk && recording.session !is SessionState.Failed) {
            PushToTalkOverlay(
                recording = recording,
                dockedEdge = dockedEdge,
                horizontalAlignment = horizontalAlignment,
                gesture = pushToTalkGesture,
                elevation = elevation,
                reduceMotion = reduceMotion,
                audioLevelProvider = audioLevelProvider,
                onConfirm = onConfirm,
            )
        } else {
            ActiveRecordingBar(
                recording = recording,
                dockedEdge = dockedEdge,
                elevation = elevation,
                reduceMotion = reduceMotion,
                audioLevelProvider = audioLevelProvider,
                onConfirm = onConfirm,
                onCancel = onCancel,
                onPauseOrResume = onPauseOrResume,
                onRetry = onRetry,
            )
        }
    }
}

@Composable
private fun LiveTailPreviewChip(
    text: String,
    elevation: Dp,
    maxWidth: Dp,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shadowElevation = elevation,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)),
        modifier = Modifier.widthIn(max = maxWidth),
    ) {
        // Prefix-only truncation keeps the newest spoken words at the tail fully visible.
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.StartEllipsis,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

/**
 * Dedicated Push-to-Talk overlay:
 * - While holding (`Connecting` / `Listening`), shows subtle edge-mirrored Lock (slide up) and
 *   Cancel (slide inward) chips around the holding pill that highlight magnetically as the thumb
 *   slides toward them.
 * - After releasing (`Stopping`), hides the slide hints and keeps the single-pill `"Finishing…"`
 *   silhouette until transcription finishes instead of flashing the hands-free bar.
 */
@Composable
private fun PushToTalkOverlay(
    recording: BubbleOverlayState.Recording,
    dockedEdge: DockedEdge,
    horizontalAlignment: Alignment.Horizontal,
    gesture: PushToTalkGesture,
    elevation: Dp,
    reduceMotion: Boolean,
    audioLevelProvider: () -> Float,
    onConfirm: () -> Unit,
) {
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val maxRowWidth = (screenWidthDp - 32).coerceAtLeast(220).dp
    val isStopping = recording.session is SessionState.Stopping
    val isConnecting = recording.session is SessionState.Connecting
    val idleBarColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f)
    val lockHighlighted = !isStopping && gesture == PushToTalkGesture.Lock
    val cancelHighlighted = !isStopping && gesture == PushToTalkGesture.Cancel

    val lockScale by animateFloatAsState(
        targetValue = if (lockHighlighted && !reduceMotion) 1.08f else 1f,
        animationSpec = if (reduceMotion) snap() else spring(stiffness = Spring.StiffnessMedium),
        label = "pttLockScale",
    )
    val cancelScale by animateFloatAsState(
        targetValue = if (cancelHighlighted && !reduceMotion) 1.08f else 1f,
        animationSpec = if (reduceMotion) snap() else spring(stiffness = Spring.StiffnessMedium),
        label = "pttCancelScale",
    )

    Column(
        horizontalAlignment = horizontalAlignment,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (!isStopping) {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = if (lockHighlighted) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                },
                contentColor = if (lockHighlighted) {
                    MaterialTheme.colorScheme.onPrimary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                shadowElevation = elevation,
                border = BorderStroke(
                    1.dp,
                    if (lockHighlighted) {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
                    } else {
                        MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
                    },
                ),
                modifier = Modifier.graphicsLayer {
                    clip = false
                    scaleX = lockScale
                    scaleY = lockScale
                },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    if (!lockHighlighted) {
                        Icon(
                            painter = painterResource(R.drawable.ic_arrow_up),
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                    Icon(
                        painter = painterResource(R.drawable.ic_lock),
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = if (lockHighlighted) "Release to lock" else "Lock",
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                    )
                }
            }
        }

        val cancelChip: @Composable () -> Unit = {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = if (cancelHighlighted) {
                    MaterialTheme.colorScheme.errorContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                },
                contentColor = if (cancelHighlighted) {
                    MaterialTheme.colorScheme.onErrorContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                shadowElevation = elevation,
                border = BorderStroke(
                    1.dp,
                    if (cancelHighlighted) {
                        MaterialTheme.colorScheme.error.copy(alpha = 0.7f)
                    } else {
                        MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
                    },
                ),
                modifier = Modifier.graphicsLayer {
                    clip = false
                    scaleX = cancelScale
                    scaleY = cancelScale
                },
            ) {
                Row(
                    modifier = Modifier
                        .heightIn(min = 40.dp)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (!cancelHighlighted && dockedEdge == DockedEdge.RIGHT) {
                        Icon(
                            painter = painterResource(R.drawable.ic_arrow_left),
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                    if (cancelHighlighted || dockedEdge == DockedEdge.RIGHT) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                    Text(
                        text = "Cancel",
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                    )
                    if (!cancelHighlighted && dockedEdge == DockedEdge.LEFT) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                        )
                        Icon(
                            painter = painterResource(R.drawable.ic_arrow_right),
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
            }
        }

        val pillContainerColor = when {
            isStopping -> MaterialTheme.colorScheme.secondaryContainer
            cancelHighlighted -> MaterialTheme.colorScheme.errorContainer
            lockHighlighted -> MaterialTheme.colorScheme.primary
            else -> MaterialTheme.colorScheme.primaryContainer
        }
        val pillContentColor = when {
            isStopping -> MaterialTheme.colorScheme.onSecondaryContainer
            cancelHighlighted -> MaterialTheme.colorScheme.onErrorContainer
            lockHighlighted -> MaterialTheme.colorScheme.onPrimary
            else -> MaterialTheme.colorScheme.onPrimaryContainer
        }
        val pillBorderColor = when {
            isStopping -> MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)
            cancelHighlighted -> MaterialTheme.colorScheme.error.copy(alpha = 0.7f)
            lockHighlighted -> MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
            else -> MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
        }
        val pillWaveColor = when {
            cancelHighlighted -> MaterialTheme.colorScheme.error
            lockHighlighted -> MaterialTheme.colorScheme.onPrimary
            isConnecting -> MaterialTheme.colorScheme.secondary
            else -> MaterialTheme.colorScheme.primary
        }

        val holdingPill: @Composable (Modifier) -> Unit = { pillModifier ->
            Surface(
                onClick = { if (isStopping) onConfirm() },
                enabled = isStopping,
                shape = RoundedCornerShape(999.dp),
                color = pillContainerColor,
                contentColor = pillContentColor,
                shadowElevation = elevation,
                border = BorderStroke(1.dp, pillBorderColor),
                modifier = pillModifier.semantics {
                    if (isStopping) {
                        role = Role.Button
                        contentDescription = "Finishing dictation. Tap to finish immediately."
                    }
                },
            ) {
                Row(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (isStopping) {
                        StateWaitIndicator(
                            color = pillContentColor,
                            reduceMotion = reduceMotion,
                            size = 18.dp,
                        )
                        Text(
                            text = "Finishing…",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    } else {
                        if (isConnecting) {
                            StatusPulseDot(
                                color = pillWaveColor,
                                pulsing = true,
                                reduceMotion = reduceMotion,
                                size = 7.dp,
                            )
                        }
                        WaveformBars(
                            levelProvider = audioLevelProvider,
                            weights = FLOATING_WAVEFORM_WEIGHTS,
                            activeColor = pillWaveColor,
                            idleColor = if (lockHighlighted) {
                                MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.55f)
                            } else {
                                idleBarColor
                            },
                            barWidth = 3.5.dp,
                            minBarHeight = 4.dp,
                            reduceMotion = reduceMotion,
                            description = "Hold to dictate; release to send, slide up to lock, or slide inward to cancel",
                            modifier = Modifier
                                .width(60.dp)
                                .height(24.dp),
                        )
                        Text(
                            text = when (gesture) {
                                PushToTalkGesture.Cancel -> "Release to cancel"
                                PushToTalkGesture.Lock -> "Release to lock"
                                PushToTalkGesture.Send -> "Release to send"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        if (isStopping) {
            holdingPill(Modifier.widthIn(max = maxRowWidth))
        } else {
            Row(
                modifier = Modifier.widthIn(max = maxRowWidth),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (dockedEdge == DockedEdge.RIGHT) {
                    cancelChip()
                    holdingPill(Modifier.weight(1f, fill = false))
                } else {
                    holdingPill(Modifier.weight(1f, fill = false))
                    cancelChip()
                }
            }
        }
    }
}

@Composable
private fun ActiveRecordingBar(
    recording: BubbleOverlayState.Recording,
    dockedEdge: DockedEdge,
    elevation: Dp,
    reduceMotion: Boolean,
    audioLevelProvider: () -> Float,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    onPauseOrResume: () -> Unit,
    onRetry: () -> Unit,
) {
    val session = recording.session
    val isFailed = session is SessionState.Failed
    val isStopping = session is SessionState.Stopping
    val canSalvageOnFailure = isFailed && recording.bufferedCharCount > 0

    val cancelButton: @Composable () -> Unit = {
        val confirmDiscard = recording.cancelConfirmPending
        Surface(
            onClick = onCancel,
            shape = CircleShape,
            color = if (confirmDiscard) {
                MaterialTheme.colorScheme.errorContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh
            },
            contentColor = if (confirmDiscard) {
                MaterialTheme.colorScheme.onErrorContainer
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            shadowElevation = elevation,
            border = BorderStroke(
                1.dp,
                if (confirmDiscard) {
                    MaterialTheme.colorScheme.error.copy(alpha = 0.7f)
                } else {
                    MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)
                },
            ),
            modifier = Modifier
                .size(48.dp)
                .semantics {
                    role = Role.Button
                    contentDescription = if (confirmDiscard) {
                        "Confirm discard dictation"
                    } else {
                        "Cancel dictation"
                    }
                },
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }

    val confirmButton: @Composable () -> Unit = {
        val confirmAction = if (isFailed && !canSalvageOnFailure) onRetry else onConfirm
        val confirmDescription = when {
            isStopping -> "Finish immediately"
            isFailed && canSalvageOnFailure -> "Insert or copy saved transcript"
            isFailed -> "Retry connection"
            else -> "Finish and insert transcript"
        }
        val containerColor = when {
            isFailed && !canSalvageOnFailure -> MaterialTheme.colorScheme.errorContainer
            isStopping -> MaterialTheme.colorScheme.secondaryContainer
            else -> MaterialTheme.colorScheme.primary
        }
        val contentColor = when {
            isFailed && !canSalvageOnFailure -> MaterialTheme.colorScheme.onErrorContainer
            isStopping -> MaterialTheme.colorScheme.onSecondaryContainer
            else -> MaterialTheme.colorScheme.onPrimary
        }
        val borderColor = when {
            isFailed && !canSalvageOnFailure -> MaterialTheme.colorScheme.error.copy(alpha = 0.65f)
            isStopping -> MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)
            else -> MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
        }

        // Uses Surface with matching shadowElevation & border so Confirm shares the exact
        // elevation plane as Cancel and CenterStatusPill over arbitrary apps.
        Surface(
            onClick = confirmAction,
            shape = CircleShape,
            color = containerColor,
            contentColor = contentColor,
            shadowElevation = elevation,
            border = BorderStroke(1.dp, borderColor),
            modifier = Modifier
                .size(48.dp)
                .semantics {
                    role = Role.Button
                    contentDescription = confirmDescription
                },
        ) {
            Box(contentAlignment = Alignment.Center) {
                when {
                    isStopping -> StateWaitIndicator(
                        color = contentColor,
                        reduceMotion = reduceMotion,
                        size = 20.dp,
                    )
                    isFailed && !canSalvageOnFailure -> Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                    else -> Icon(
                        painter = painterResource(R.drawable.ic_check),
                        contentDescription = null,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }
    }

    // The pill in the middle gives way first, so a long message never squeezes a button.
    // Mirror button order on the left edge so Confirm stays anchored under the user's thumb
    // rather than placing destructive Cancel directly over the bubble tap point.
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (dockedEdge == DockedEdge.LEFT) {
            confirmButton()
            CenterStatusPill(
                recording = recording,
                elevation = elevation,
                reduceMotion = reduceMotion,
                audioLevelProvider = audioLevelProvider,
                onPauseOrResume = onPauseOrResume,
                onRetry = onRetry,
                modifier = Modifier.weight(1f, fill = false),
            )
            cancelButton()
        } else {
            cancelButton()
            CenterStatusPill(
                recording = recording,
                elevation = elevation,
                reduceMotion = reduceMotion,
                audioLevelProvider = audioLevelProvider,
                onPauseOrResume = onPauseOrResume,
                onRetry = onRetry,
                modifier = Modifier.weight(1f, fill = false),
            )
            confirmButton()
        }
    }
}

@Composable
private fun CenterStatusPill(
    recording: BubbleOverlayState.Recording,
    elevation: Dp,
    reduceMotion: Boolean,
    audioLevelProvider: () -> Float,
    onPauseOrResume: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val session = recording.session
    val isFailed = session is SessionState.Failed
    val isPaused = session is SessionState.Paused
    val isListening = session is SessionState.Listening
    val isConnecting = session is SessionState.Connecting
    val canTogglePause = (isListening || isConnecting || isPaused) && !recording.cancelConfirmPending
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    // Reserve room for Cancel (48) + Confirm (48) + gaps (16) + window margins (32) = 144 dp.
    val maxPillWidth = (screenWidthDp - 144).coerceIn(132, 224).dp
    val idleBarColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f)

    val containerColor = when {
        isFailed || recording.cancelConfirmPending -> MaterialTheme.colorScheme.errorContainer
        isPaused -> MaterialTheme.colorScheme.secondaryContainer
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val contentColor = when {
        isFailed || recording.cancelConfirmPending -> MaterialTheme.colorScheme.onErrorContainer
        isPaused -> MaterialTheme.colorScheme.onSecondaryContainer
        else -> MaterialTheme.colorScheme.onSurface
    }
    val borderColor = when {
        isFailed || recording.cancelConfirmPending -> MaterialTheme.colorScheme.error.copy(alpha = 0.6f)
        isPaused -> MaterialTheme.colorScheme.secondary.copy(alpha = 0.55f)
        else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)
    }

    val pillActionDescription = when {
        isFailed && recording.bufferedCharCount > 0 -> "Reconnect and keep saved text"
        isFailed -> "Retry connection"
        isPaused -> "Resume recording"
        canTogglePause -> "Pause recording"
        else -> null
    }

    val liveModifier = modifier
        .widthIn(min = 128.dp, max = maxPillWidth)
        .semantics {
            if (pillActionDescription != null) {
                role = Role.Button
                onClick(label = pillActionDescription, action = null)
            }
        }

    val content: @Composable () -> Unit = {
        Row(
            modifier = Modifier
                .heightIn(min = 48.dp)
                .padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        ) {
            when {
                recording.cancelConfirmPending -> {
                    Text(
                        text = "Tap cancel again",
                        style = MaterialTheme.typography.labelMedium,
                        color = contentColor,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                session is SessionState.Connecting -> {
                    // Match Listening's exact 128 dp pill footprint so Connecting -> Listening
                    // never shifts horizontally on connect.
                    StatusPulseDot(
                        color = MaterialTheme.colorScheme.secondary,
                        pulsing = true,
                        reduceMotion = reduceMotion,
                        size = 7.dp,
                    )
                    WaveformBars(
                        levelProvider = audioLevelProvider,
                        weights = FLOATING_WAVEFORM_WEIGHTS,
                        activeColor = MaterialTheme.colorScheme.secondary,
                        idleColor = idleBarColor,
                        barWidth = 3.5.dp,
                        minBarHeight = 4.dp,
                        reduceMotion = reduceMotion,
                        description = "Connecting and buffering audio; tap to pause",
                        modifier = Modifier
                            .width(85.dp)
                            .height(24.dp),
                    )
                }
                session is SessionState.Listening -> {
                    Icon(
                        painter = painterResource(R.drawable.ic_pause),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                    WaveformBars(
                        levelProvider = audioLevelProvider,
                        weights = FLOATING_WAVEFORM_WEIGHTS,
                        activeColor = MaterialTheme.colorScheme.primary,
                        idleColor = idleBarColor,
                        barWidth = 3.5.dp,
                        minBarHeight = 4.dp,
                        reduceMotion = reduceMotion,
                        description = "Listening for voice dictation; tap to pause",
                        modifier = Modifier
                            .width(76.dp)
                            .height(24.dp),
                    )
                }
                session is SessionState.Paused -> {
                    Icon(
                        painter = painterResource(R.drawable.ic_mic),
                        contentDescription = null,
                        tint = contentColor,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "Resume",
                        style = MaterialTheme.typography.labelMedium,
                        color = contentColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                session is SessionState.Stopping -> {
                    Text(
                        text = "Finishing…",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                session is SessionState.Failed -> {
                    Icon(
                        painter = painterResource(R.drawable.ic_warning),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    val headline = shortFailureLabel(session.kind)
                    val detail = if (recording.bufferedCharCount > 0) {
                        "$headline · save or retry"
                    } else {
                        "$headline · tap to retry"
                    }
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.labelMedium,
                        color = contentColor,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                else -> Unit
            }
        }
    }

    if (isFailed || canTogglePause) {
        Surface(
            onClick = if (isFailed) onRetry else onPauseOrResume,
            shape = RoundedCornerShape(999.dp),
            color = containerColor,
            contentColor = contentColor,
            shadowElevation = elevation,
            border = BorderStroke(1.dp, borderColor),
            modifier = liveModifier,
            content = content,
        )
    } else {
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = containerColor,
            contentColor = contentColor,
            shadowElevation = elevation,
            border = BorderStroke(1.dp, borderColor),
            modifier = liveModifier,
            content = content,
        )
    }
}

@Composable
private fun NoticePill(
    notice: BubbleOverlayState.Notice,
    elevation: Dp,
    onDismiss: () -> Unit,
    onUndo: () -> Unit,
) {
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val maxNoticeWidth = (screenWidthDp - 40).coerceIn(180, 280).dp
    val containerColor = if (notice.isError) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.secondaryContainer
    }
    val contentColor = if (notice.isError) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onSecondaryContainer
    }

    Surface(
        onClick = onDismiss,
        shape = RoundedCornerShape(999.dp),
        color = containerColor,
        contentColor = contentColor,
        shadowElevation = elevation,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)),
        modifier = Modifier
            .widthIn(max = maxNoticeWidth)
            .semantics {
                role = Role.Button
                liveRegion = LiveRegionMode.Polite
                onClick(label = "Dismiss notice", action = null)
            },
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = 48.dp)
                .padding(
                    start = 16.dp,
                    end = if (notice.undoText.isNotEmpty()) 6.dp else 16.dp,
                    top = 6.dp,
                    bottom = 6.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                painter = painterResource(if (notice.isError) R.drawable.ic_warning else R.drawable.ic_check),
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = notice.message,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (notice.undoText.isNotEmpty()) {
                TextButton(
                    onClick = onUndo,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        text = "Undo",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}
