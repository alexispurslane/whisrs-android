package dev.alexispurslane.whisrs

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.InputMethod
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.Log
import android.view.Choreographer
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import androidx.annotation.RequiresApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import dev.alexispurslane.whisrs.core.BubbleOverlayState
import dev.alexispurslane.whisrs.core.CursorContext
import dev.alexispurslane.whisrs.core.DeliveryOutcome
import dev.alexispurslane.whisrs.core.DictationCoordinator
import dev.alexispurslane.whisrs.core.DictationSurface
import dev.alexispurslane.whisrs.core.DockedEdge
import dev.alexispurslane.whisrs.core.EditorFocusSnapshot
import dev.alexispurslane.whisrs.core.FloatingAction
import dev.alexispurslane.whisrs.core.FloatingBubbleSession
import dev.alexispurslane.whisrs.core.HistoryStatus
import dev.alexispurslane.whisrs.core.OverlayBounds
import dev.alexispurslane.whisrs.core.OverlaySpringPhysics
import dev.alexispurslane.whisrs.core.PushToTalkGesture
import dev.alexispurslane.whisrs.core.SessionState
import dev.alexispurslane.whisrs.core.SnoozeDuration
import dev.alexispurslane.whisrs.core.TextCommitFormatter
import dev.alexispurslane.whisrs.core.keyboardHeightPx
import dev.alexispurslane.whisrs.core.planAccessibilityNodeSeamEdit
import dev.alexispurslane.whisrs.core.planFieldInsertion
import dev.alexispurslane.whisrs.core.resolvePushToTalkGesture
import dev.alexispurslane.whisrs.core.resolveSnoozeSlotIndex
import kotlin.math.hypot

/**
 * AccessibilityService providing a persistent floating dictation bubble.
 *
 * When idle, the compact bubble appears only while a non-password text field is focused (never
 * over Whisrs's own voice IME or server-settings fields), rests still along its persisted screen
 * edge above messaging composer bars, supports tap-to-toggle or hold-to-talk, springs with flick
 * momentum when dragged, and can be snoozed via a slow drag to any of the three configurable
 * bottom snooze targets.
 */
class FloatingDictationService :
    AccessibilityService(),
    LifecycleOwner,
    ViewModelStoreOwner,
    SavedStateRegistryOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val store = ViewModelStore()
    private val savedStateController = SavedStateRegistryController.create(this)

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val viewModelStore: ViewModelStore get() = store
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var windowManager: WindowManager
    private lateinit var settingsStore: SettingsStore
    private lateinit var historyStore: HistoryStore
    private lateinit var wsClient: RealtimeWebSocketClient
    private lateinit var recorder: PcmAudioRecorder

    private val bubbleSession = FloatingBubbleSession()
    private val spring = OverlaySpringPhysics()

    @Volatile
    private var audioGeneration = 0L
    @Volatile
    private var socketGeneration = 0L

    private var uiState by mutableStateOf<BubbleOverlayState>(BubbleOverlayState.Hidden)
    private var liveAudioLevel by mutableFloatStateOf(0f)
    private var isDraggingOverlay by mutableStateOf(false)
    private var hoveredSnoozeSlotIndex by mutableStateOf<Int?>(null)
    private var pushToTalkGesture by mutableStateOf(PushToTalkGesture.Send)
    private var dockedEdge by mutableStateOf(DockedEdge.RIGHT)
    private var appearancePrefs by mutableStateOf(BubbleAppearancePrefs())
    private var activeModelForHistory: String = ""
    private var pillManuallyRepositioned = false
    private var overlayScreenLeftPx = 0
    private var overlayScreenTopPx = 0

    private var serviceConnected = false
    private var isForeground = false

    private var overlayHost: DraggableOverlayHost? = null
    private var overlayParams: WindowManager.LayoutParams? = null
    private var snoozeZoneView: ComposeView? = null
    private var dragStartX = 0
    private var dragStartY = 0
    private var lastMeasuredWidthPx = 0
    private var lastMeasuredHeightPx = 0
    private var keyboardHeight = 0

    private var springRunning = false
    private var lastSpringFrameNanos = 0L

    private var imeInputEditable = false
    private var imeInputPassword = false
    private var imeInputPackage: String? = null

    private val springFrameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!springRunning) return
            val host = overlayHost
            val params = overlayParams
            if (host == null || params == null) {
                stopSpringAnimation()
                return
            }

            val dtSeconds = if (lastSpringFrameNanos == 0L) {
                1f / 60f
            } else {
                ((frameTimeNanos - lastSpringFrameNanos) / 1_000_000_000f).coerceAtLeast(0f)
            }
            lastSpringFrameNanos = frameTimeNanos

            val stillMoving = spring.step(dtSeconds)
            val (nextX, nextY) = spring.roundedPosition()
            if (!stillMoving) {
                springRunning = false
                lastSpringFrameNanos = 0L
            }
            val bounds = currentOverlayBounds()
            if (applyWindowCoordinates(params, nextX, nextY, bounds)) {
                try {
                    windowManager.updateViewLayout(host, params)
                } catch (_: Exception) {
                    stopSpringAnimation()
                    return
                }
            }

            if (stillMoving) {
                Choreographer.getInstance().postFrameCallback(this)
            }
        }
    }

    private val refreshFocusRunnable = Runnable {
        refreshFocusAndPosition()
    }

    private val stopTimeoutRunnable = Runnable {
        dispatchActions(bubbleSession.onStopTimeout())
        syncOverlay()
    }

    private val clearNoticeRunnable = Runnable {
        dispatchActions(bubbleSession.onNoticeTimeout())
        syncOverlay()
    }

    private val snoozeExpiryRunnable = Runnable {
        if (serviceConnected && !DictationCoordinator.isBubbleSnoozed()) {
            scheduleFocusRefresh()
        }
    }

    private val attachSnoozeDropZoneRunnable = Runnable {
        if (serviceConnected && isDraggingOverlay && bubbleSession.state is BubbleOverlayState.Ready) {
            attachSnoozeDropZone()
        }
    }

    private val voiceImeVisibilityListener: () -> Unit = {
        mainHandler.post {
            if (serviceConnected) {
                scheduleFocusRefresh()
            }
        }
    }

    private val coordinatorListener: () -> Unit = {
        mainHandler.post {
            if (!serviceConnected) return@post
            scheduleSnoozeExpiryIfNeeded()
            scheduleFocusRefresh()
        }
    }

    private val settingsListener: () -> Unit = {
        mainHandler.post {
            if (!serviceConnected) return@post
            appearancePrefs = settingsStore.loadBubbleAppearance()
            dockedEdge = appearancePrefs.dockedEdge
        }
    }

    override fun onCreate() {
        super.onCreate()
        savedStateController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)

        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        settingsStore = SettingsStore(this)
        historyStore = HistoryStore(this)
        appearancePrefs = settingsStore.loadBubbleAppearance()
        dockedEdge = appearancePrefs.dockedEdge
        settingsStore.syncSnoozeToCoordinator()
        wsClient = RealtimeWebSocketClient()
        recorder = PcmAudioRecorder(
            context = this,
            onChunk = { pcm, len, durationMs ->
                val gen = audioGeneration
                mainHandler.post {
                    if (gen != audioGeneration) return@post
                    dispatchActions(bubbleSession.onAudioChunk(pcm, len, durationMs))
                    syncOverlay()
                }
            },
            onError = { message ->
                val gen = audioGeneration
                mainHandler.post {
                    if (gen != audioGeneration) return@post
                    dispatchActions(bubbleSession.onMicFailure(message))
                    syncOverlay()
                }
            },
        )
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (serviceConnected) {
            when (intent?.action) {
                ACTION_NOTIFICATION_FINISH -> mainHandler.post { if (serviceConnected) handleConfirm() }
                ACTION_NOTIFICATION_CANCEL -> mainHandler.post { if (serviceConnected) handleCancel(forceImmediate = true) }
            }
        }
        stopSelf(startId)
        return START_NOT_STICKY
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun onCreateInputMethod(): InputMethod {
        return object : InputMethod(this) {
            override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
                super.onStartInput(attribute, restarting)
                val editable = attribute.inputType != InputType.TYPE_NULL
                val isPassword = isPasswordInputType(attribute.inputType)
                val pkg = attribute.packageName
                mainHandler.post {
                    imeInputEditable = editable
                    imeInputPassword = isPassword
                    imeInputPackage = pkg
                    scheduleFocusRefresh()
                }
            }

            override fun onFinishInput() {
                super.onFinishInput()
                mainHandler.post {
                    imeInputEditable = false
                    imeInputPassword = false
                    imeInputPackage = null
                    scheduleFocusRefresh()
                }
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        serviceConnected = true
        appearancePrefs = settingsStore.loadBubbleAppearance()
        dockedEdge = appearancePrefs.dockedEdge
        settingsStore.syncSnoozeToCoordinator()
        serviceInfo?.let { info ->
            var updatedFlags = info.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                updatedFlags = updatedFlags or AccessibilityServiceInfo.FLAG_INPUT_METHOD_EDITOR
            }
            if (updatedFlags != info.flags) {
                info.flags = updatedFlags
                serviceInfo = info
            }
        }
        VoiceImeService.setVisibilityListener(voiceImeVisibilityListener)
        DictationCoordinator.addListener(coordinatorListener)
        SettingsStore.addListener(settingsListener)
        scheduleSnoozeExpiryIfNeeded()
        scheduleFocusRefresh()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!serviceConnected || event == null) return
        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_FOCUSED,
            AccessibilityEvent.TYPE_WINDOWS_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            -> scheduleFocusRefresh()
            else -> Unit
        }
    }

    override fun onInterrupt() {
        // Accessibility feedback interruption does not tear down active voice dictation.
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!serviceConnected) return
        clampCurrentOverlayToScreen()
        scheduleFocusRefresh()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        teardownService()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        teardownService()
        wsClient.shutdown()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        store.clear()
        super.onDestroy()
    }

    private fun teardownService() {
        serviceConnected = false
        audioGeneration++
        socketGeneration++
        imeInputEditable = false
        imeInputPassword = false
        imeInputPackage = null
        VoiceImeService.setVisibilityListener(null)
        DictationCoordinator.removeListener(coordinatorListener)
        SettingsStore.removeListener(settingsListener)
        DictationCoordinator.release(DictationSurface.FloatingBubble)
        mainHandler.removeCallbacksAndMessages(null)
        stopSpringAnimation()
        detachSnoozeDropZone()
        dispatchActions(bubbleSession.onTeardown())
        detachOverlay()
        demoteFromForeground()
    }

    private fun scheduleSnoozeExpiryIfNeeded() {
        mainHandler.removeCallbacks(snoozeExpiryRunnable)
        val remaining = DictationCoordinator.bubbleSnoozeRemainingMs()
        if (remaining > 0L) {
            mainHandler.postDelayed(snoozeExpiryRunnable, remaining + 100L)
        }
    }

    private fun scheduleFocusRefresh() {
        mainHandler.removeCallbacks(refreshFocusRunnable)
        mainHandler.postDelayed(refreshFocusRunnable, FOCUS_REFRESH_DEBOUNCE_MS)
    }

    private fun refreshFocusAndPosition() {
        if (!serviceConnected) return
        val snapshot = captureFocusSnapshot()
        dispatchActions(bubbleSession.onIdleVisibilityChanged(snapshot.shouldShowIdleBubble))
        syncOverlay()
        if (bubbleSession.state is BubbleOverlayState.Ready && !isDraggingOverlay && overlayHost != null) {
            animateIdleOverlayToDockedPosition()
        }
    }

    private fun captureFocusSnapshot(): EditorFocusSnapshot {
        var softKeyboardVisible = false
        val imeBounds = Rect()
        var activeAppPkg: String? = null

        val activeWindows = try {
            windows
        } catch (_: Exception) {
            emptyList<AccessibilityWindowInfo>()
        }

        val rect = Rect()
        for (win in activeWindows) {
            try {
                when (win.type) {
                    AccessibilityWindowInfo.TYPE_INPUT_METHOD -> {
                        win.getBoundsInScreen(rect)
                        if (!rect.isEmpty) {
                            softKeyboardVisible = true
                            // Key popups can be windows of their own; the keyboard is the largest.
                            if (rect.width() * rect.height() > imeBounds.width() * imeBounds.height()) {
                                imeBounds.set(rect)
                            }
                        }
                    }
                    AccessibilityWindowInfo.TYPE_APPLICATION -> {
                        if (win.isActive) {
                            val root = try {
                                win.root
                            } catch (_: Exception) {
                                null
                            }
                            if (root != null) {
                                activeAppPkg = root.packageName?.toString()
                                recycleLegacyNode(root)
                            }
                        }
                    }
                    else -> Unit
                }
            } finally {
                recycleLegacyWindow(win)
            }
        }
        keyboardHeight = measureKeyboardHeight(imeTopPx = imeBounds.top.takeUnless { imeBounds.isEmpty })

        val focusedNode = try {
            findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        } catch (_: Exception) {
            null
        }
        val focusedNodeEditable = focusedNode?.isEditable == true
        val focusedNodePassword = focusedNode != null &&
            (focusedNode.isPassword || isPasswordInputType(focusedNode.inputType))
        if (activeAppPkg == null) {
            activeAppPkg = focusedNode?.packageName?.toString()
        }
        recycleLegacyNode(focusedNode)

        val config = resources.configuration
        val hardwareKeyboardAttached =
            config.keyboard == Configuration.KEYBOARD_QWERTY &&
                config.hardKeyboardHidden == Configuration.HARDKEYBOARDHIDDEN_NO

        val isOwnSettingsField = activeAppPkg == packageName && !DictationCoordinator.isScratchpadFocused()

        return EditorFocusSnapshot(
            whisrsImeShowing = VoiceImeService.isInputViewVisible,
            imeInputEditable = imeInputEditable,
            imeInputPackage = imeInputPackage,
            activeWindowPackage = activeAppPkg,
            focusedNodeEditable = focusedNodeEditable,
            softKeyboardVisible = softKeyboardVisible,
            hardwareKeyboardAttached = hardwareKeyboardAttached,
            isPasswordField = focusedNodePassword || imeInputPassword,
            isOwnSettingsField = isOwnSettingsField,
            isSnoozed = DictationCoordinator.isBubbleSnoozed(),
        )
    }

    /** [imeTopPx] is the top of the keyboard's accessibility window, or `null` if there is none. */
    private fun measureKeyboardHeight(imeTopPx: Int?): Int = keyboardHeightPx(
        imeInsetPx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            windowManager.currentWindowMetrics.windowInsets.getInsets(WindowInsets.Type.ime()).bottom
        } else {
            null
        },
        imeTopPx = imeTopPx,
        previousPx = keyboardHeight,
        screenHeightPx = screenSizePx().second,
        topSafePx = safeVerticalInsetsPx().first,
        bottomSafePx = safeVerticalInsetsPx().second,
    )

    private fun isPasswordInputType(inputType: Int): Boolean {
        val typeClass = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        return when (typeClass) {
            InputType.TYPE_CLASS_TEXT ->
                variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }

    @Suppress("DEPRECATION")
    private fun recycleLegacyNode(node: AccessibilityNodeInfo?) {
        if (node != null && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            try {
                node.recycle()
            } catch (_: Exception) {
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun recycleLegacyWindow(window: AccessibilityWindowInfo?) {
        if (window != null && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            try {
                window.recycle()
            } catch (_: Exception) {
            }
        }
    }

    private fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun promptForMicPermission() {
        dispatchActions(bubbleSession.showErrorNotice("Microphone permission needed"))
        syncOverlay()
        val intent = Intent(this, SettingsActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(SettingsActivity.EXTRA_REQUEST_MIC_PERMISSION, true)
        }
        startActivity(intent)
    }

    private fun handleStartOrRetry(pushToTalk: Boolean = false) {
        if (!hasRecordAudioPermission()) {
            promptForMicPermission()
            return
        }

        val settings = settingsStore.load()
        activeModelForHistory = settings.model

        val snapshot = captureFocusSnapshot()
        val initialContext = if (snapshot.hasFocusedEditableField && !snapshot.isPasswordField && !snapshot.isOwnSettingsField) {
            captureLiveCursorContext(snapshot)
        } else {
            CursorContext.EMPTY
        }
        dispatchActions(bubbleSession.onStartTapped(settings, initialContext, pushToTalk = pushToTalk))
        syncOverlay()
    }

    private fun handleConfirm() {
        dispatchActions(bubbleSession.onConfirmTapped())
        syncOverlay()
    }

    private fun handleCancel(forceImmediate: Boolean = false) {
        dispatchActions(bubbleSession.onCancelTapped(forceImmediate = forceImmediate))
        syncOverlay()
    }

    private fun handlePauseOrResume() {
        val current = bubbleSession.state as? BubbleOverlayState.Recording ?: return
        if (current.isPushToTalk) return
        when (current.session) {
            is SessionState.Paused -> {
                if (!hasRecordAudioPermission()) {
                    promptForMicPermission()
                    return
                }
                dispatchActions(bubbleSession.onResumeTapped())
                syncOverlay()
            }
            is SessionState.Connecting,
            is SessionState.Listening,
            -> {
                dispatchActions(bubbleSession.onPauseTapped())
                syncOverlay()
            }
            else -> Unit
        }
    }

    private fun handleUndoNotice() {
        dispatchActions(bubbleSession.onUndoNoticeTapped())
        syncOverlay()
    }

    private fun handleToggleEdgeFromA11y() {
        val nextEdge = if (dockedEdge == DockedEdge.RIGHT) DockedEdge.LEFT else DockedEdge.RIGHT
        dockedEdge = nextEdge
        val bounds = currentOverlayBounds()
        val yFraction = computeYFraction(overlayParams?.y?.toFloat() ?: bounds.minY, bounds)
        settingsStore.saveBubblePlacement(nextEdge, isLandscape(), yFraction)
        appearancePrefs = settingsStore.loadBubbleAppearance()
        animateIdleOverlayToDockedPosition()
    }

    private fun handleSnoozeBubble(duration: SnoozeDuration? = null) {
        settingsStore.snoozeBubble(duration)
        scheduleSnoozeExpiryIfNeeded()
        scheduleFocusRefresh()
    }

    private fun dispatchActions(actions: List<FloatingAction>) {
        for (action in actions) {
            when (action) {
                is FloatingAction.StartMic -> {
                    audioGeneration++
                    DictationCoordinator.claim(DictationSurface.FloatingBubble) {
                        val yieldAction = {
                            if (serviceConnected && DictationCoordinator.activeSurface() != DictationSurface.FloatingBubble) {
                                val active = bubbleSession.state as? BubbleOverlayState.Recording
                                if (active != null && !active.isPushToTalk) {
                                    dispatchActions(bubbleSession.onPauseTapped())
                                    syncOverlay()
                                } else if (active != null) {
                                    handleCancel(forceImmediate = true)
                                }
                            }
                        }
                        if (Looper.myLooper() == Looper.getMainLooper()) {
                            yieldAction()
                        } else {
                            mainHandler.post(yieldAction)
                        }
                    }
                    if (!promoteToMicrophoneForeground()) {
                        DictationCoordinator.release(DictationSurface.FloatingBubble)
                        dispatchActions(
                            bubbleSession.onMicFailure("Could not start background microphone service."),
                        )
                        return
                    }
                    recorder.start()
                }
                is FloatingAction.StopMic -> {
                    audioGeneration++
                    liveAudioLevel = 0f
                    recorder.stop()
                    demoteFromForeground()
                    DictationCoordinator.release(DictationSurface.FloatingBubble)
                }
                is FloatingAction.OpenSocket -> {
                    val gen = ++socketGeneration
                    wsClient.connect(
                        url = action.url,
                        onOpen = {
                            mainHandler.post {
                                if (gen != socketGeneration) return@post
                                dispatchActions(bubbleSession.onSocketOpened())
                                syncOverlay()
                            }
                        },
                        onMessage = { text ->
                            mainHandler.post {
                                if (gen != socketGeneration) return@post
                                dispatchActions(bubbleSession.onServerMessage(text))
                                syncOverlay()
                            }
                        },
                        onFailure = { reason ->
                            mainHandler.post {
                                if (gen != socketGeneration) return@post
                                dispatchActions(bubbleSession.onTransportFailure(reason))
                                syncOverlay()
                            }
                        },
                    )
                }
                is FloatingAction.SendText -> wsClient.send(action.json)
                is FloatingAction.CloseSocket -> {
                    socketGeneration++
                    wsClient.close()
                }
                is FloatingAction.ScheduleStopTimeout -> {
                    mainHandler.removeCallbacks(stopTimeoutRunnable)
                    mainHandler.postDelayed(stopTimeoutRunnable, STOP_GRACE_MS)
                }
                is FloatingAction.CancelStopTimeout -> {
                    mainHandler.removeCallbacks(stopTimeoutRunnable)
                }
                is FloatingAction.ScheduleNoticeClear -> {
                    val notice = bubbleSession.state as? BubbleOverlayState.Notice
                    val isError = notice?.isError == true
                    val hasUndo = notice?.undoText?.isNotEmpty() == true
                    mainHandler.removeCallbacks(clearNoticeRunnable)
                    mainHandler.postDelayed(clearNoticeRunnable, recommendedNoticeTimeoutMs(isError, hasUndo))
                }
                is FloatingAction.CancelNoticeClear -> {
                    mainHandler.removeCallbacks(clearNoticeRunnable)
                }
                is FloatingAction.RecordDiscardedHistory -> {
                    historyStore.record(
                        text = action.text,
                        surface = DictationSurface.FloatingBubble,
                        status = HistoryStatus.Discarded,
                        model = activeModelForHistory,
                        retention = settingsStore.loadHistoryRetention(),
                    )
                }
                is FloatingAction.DeliverTranscript -> {
                    val outcome = deliverTranscript(action)
                    val historyText = action.fallbackText.ifBlank { action.text }.trim()
                    if (historyText.isNotEmpty()) {
                        val status = when (outcome) {
                            is DeliveryOutcome.CommittedToField ->
                                if (action.wasSalvagedFromFailure) HistoryStatus.Salvaged else HistoryStatus.Delivered
                            is DeliveryOutcome.CopiedToClipboard ->
                                if (action.wasSalvagedFromFailure) HistoryStatus.Salvaged else HistoryStatus.Copied
                            is DeliveryOutcome.Failed -> HistoryStatus.Salvaged
                        }
                        historyStore.record(
                            text = historyText,
                            surface = DictationSurface.FloatingBubble,
                            status = status,
                            model = activeModelForHistory,
                            retention = settingsStore.loadHistoryRetention(),
                        )
                    }
                    val followUps = bubbleSession.onDeliveryFinished(outcome)
                    dispatchActions(followUps)
                }
            }
        }
    }

    private fun deliverTranscript(delivery: FloatingAction.DeliverTranscript): DeliveryOutcome {
        val snapshot = captureFocusSnapshot()
        if (snapshot.hasFocusedEditableField && !snapshot.isPasswordField && !snapshot.isOwnSettingsField) {
            if (tryCommitViaAccessibilityInputMethod(delivery, snapshot)) {
                return DeliveryOutcome.CommittedToField
            }
            val fallback = tryInsertViaAccessibilityNode(delivery)
            if (fallback != null) {
                return fallback
            }
        }
        val clipboardText = delivery.fallbackText.ifBlank { delivery.text }.trim()
        return copyToClipboard(clipboardText)
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun activeAccessibilityInputConnection(
        snapshot: EditorFocusSnapshot,
    ): InputMethod.AccessibilityInputConnection? {
        val im = inputMethod ?: return null
        if (!im.currentInputStarted || !imeInputEditable || imeInputPassword) return null
        val activePkg = snapshot.activeWindowPackage?.takeIf { it.isNotBlank() }
        val imePkg = imeInputPackage?.takeIf { it.isNotBlank() }
        if (activePkg != null && imePkg != null && activePkg != imePkg) return null
        return im.currentInputConnection
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun readInputConnectionCursorContext(
        ic: InputMethod.AccessibilityInputConnection,
    ): CursorContext? {
        val surrounding = try {
            ic.getSurroundingText(CURSOR_LOOKBACK_CHARS, CURSOR_LOOKBACK_CHARS, 0)
        } catch (_: Exception) {
            null
        } ?: return null
        val text = surrounding.text
        val selStart = minOf(surrounding.selectionStart, surrounding.selectionEnd).coerceIn(0, text.length)
        val selEnd = maxOf(surrounding.selectionStart, surrounding.selectionEnd).coerceIn(0, text.length)
        return CursorContext(
            before = text.subSequence(0, selStart).toString(),
            after = text.subSequence(selEnd, text.length).toString(),
        )
    }

    private fun captureLiveCursorContext(snapshot: EditorFocusSnapshot): CursorContext {
        if (snapshot.isPasswordField || snapshot.isOwnSettingsField) return CursorContext.EMPTY
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            activeAccessibilityInputConnection(snapshot)
                ?.let { readInputConnectionCursorContext(it) }
                ?.let { return it }
        }

        val node = try {
            findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        } catch (_: Exception) {
            null
        } ?: return CursorContext.EMPTY
        return try {
            if (!node.isEditable || node.isPassword || isPasswordInputType(node.inputType)) {
                CursorContext.EMPTY
            } else {
                readNodeCursorContext(node)
            }
        } finally {
            recycleLegacyNode(node)
        }
    }

    private fun readNodeCursorContext(node: AccessibilityNodeInfo): CursorContext {
        val existingText = if (node.isShowingHintText) "" else node.text?.toString().orEmpty()
        if (existingText.isEmpty()) return CursorContext.EMPTY
        val rawStart = node.textSelectionStart
        val rawEnd = node.textSelectionEnd
        return if (rawStart in 0..existingText.length && rawEnd in 0..existingText.length) {
            val selStart = minOf(rawStart, rawEnd)
            val selEnd = maxOf(rawStart, rawEnd)
            CursorContext(
                before = existingText.substring(0, selStart).takeLast(CURSOR_LOOKBACK_CHARS),
                after = existingText.substring(selEnd).take(CURSOR_LOOKBACK_CHARS),
            )
        } else {
            CursorContext(
                before = existingText.takeLast(CURSOR_LOOKBACK_CHARS),
                after = "",
            )
        }
    }

    private fun tryCommitViaAccessibilityInputMethod(
        delivery: FloatingAction.DeliverTranscript,
        snapshot: EditorFocusSnapshot,
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        val ic = activeAccessibilityInputConnection(snapshot) ?: return false
        // Require a live getSurroundingText response so a stale AccessibilityInputConnection
        // cannot silently swallow commitText (which returns Unit).
        val liveContext = readInputConnectionCursorContext(ic) ?: return false
        val plan = planFieldInsertion(delivery, liveContext)
        if (plan.isNoOp) return true

        return try {
            if (plan.deleteBeforeCount > 0 || plan.deleteAfterCount > 0) {
                ic.deleteSurroundingText(plan.deleteBeforeCount, plan.deleteAfterCount)
            }
            if (plan.commitText.isNotEmpty()) {
                ic.commitText(plan.commitText, 1, null)
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "AccessibilityInputConnection edit failed", e)
            false
        }
    }

    private fun tryInsertViaAccessibilityNode(
        delivery: FloatingAction.DeliverTranscript,
    ): DeliveryOutcome? {
        val node = try {
            findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        } catch (_: Exception) {
            null
        } ?: return null

        return try {
            if (!node.isEditable || node.isPassword || isPasswordInputType(node.inputType)) {
                return null
            }
            val rawText = node.text
            val existingText = if (node.isShowingHintText) "" else rawText?.toString().orEmpty()
            val liveContext = readNodeCursorContext(node)
            val plan = planFieldInsertion(delivery, liveContext)
            if (plan.isNoOp) return DeliveryOutcome.CommittedToField
            val cleanFallbackText = delivery.fallbackText.ifBlank { delivery.text }.trim()

            if (plan.deleteBeforeCount > 0 || plan.deleteAfterCount > 0) {
                val rawStart = node.textSelectionStart
                val rawEnd = node.textSelectionEnd
                val seamEdit = planAccessibilityNodeSeamEdit(existingText, rawStart, rawEnd, plan)
                if (seamEdit != null) {
                    val args = Bundle().apply {
                        putCharSequence(
                            AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                            seamEdit.splicedText,
                        )
                    }
                    if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                        val selArgs = Bundle().apply {
                            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, seamEdit.newCaret)
                            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, seamEdit.newCaret)
                        }
                        node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
                        return DeliveryOutcome.CommittedToField
                    }
                    // WebViews and Compose fields often reject ACTION_SET_TEXT while supporting
                    // ACTION_SET_SELECTION + ACTION_PASTE over the exact seam range.
                    if (seamEdit.pasteText.isNotEmpty()) {
                        val rangeArgs = Bundle().apply {
                            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, seamEdit.cutStart)
                            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, seamEdit.cutEnd)
                        }
                        if (node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, rangeArgs)) {
                            val clipResult = copyToClipboard(seamEdit.pasteText)
                            if (clipResult is DeliveryOutcome.CopiedToClipboard &&
                                node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                            ) {
                                return DeliveryOutcome.CommittedToField
                            }
                            val restoreArgs = Bundle().apply {
                                putInt(
                                    AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT,
                                    minOf(rawStart, rawEnd),
                                )
                                putInt(
                                    AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT,
                                    maxOf(rawStart, rawEnd),
                                )
                            }
                            node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, restoreArgs)
                        }
                    }
                }
                val fallbackFormatted = TextCommitFormatter.formatClauseForCommit(
                    textBeforeCursor = liveContext.before,
                    clauseText = cleanFallbackText,
                    textAfterCursor = liveContext.after,
                )
                if (fallbackFormatted.isEmpty()) return DeliveryOutcome.CommittedToField
                val clipResult = copyToClipboard(fallbackFormatted)
                if (clipResult is DeliveryOutcome.CopiedToClipboard && node.performAction(AccessibilityNodeInfo.ACTION_PASTE)) {
                    return DeliveryOutcome.CommittedToField
                }
                return if (fallbackFormatted != cleanFallbackText) {
                    copyToClipboard(cleanFallbackText)
                } else {
                    clipResult
                }
            }

            // Only use ACTION_SET_TEXT when we positively know the field is empty (hint shown or
            // explicit empty text), never when node.text == null on a custom/WebView input.
            val supportsSetText = node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT }
            if (existingText.isEmpty() && (node.isShowingHintText || rawText != null) && supportsSetText) {
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, plan.commitText)
                }
                if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                    val selArgs = Bundle().apply {
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, plan.commitText.length)
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, plan.commitText.length)
                    }
                    node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
                    return DeliveryOutcome.CommittedToField
                }
            }

            val clipResult = copyToClipboard(plan.commitText)
            if (clipResult is DeliveryOutcome.CopiedToClipboard) {
                if (node.performAction(AccessibilityNodeInfo.ACTION_PASTE)) {
                    return DeliveryOutcome.CommittedToField
                }
                return if (plan.commitText != cleanFallbackText) {
                    copyToClipboard(cleanFallbackText)
                } else {
                    DeliveryOutcome.CopiedToClipboard
                }
            }
            clipResult
        } finally {
            recycleLegacyNode(node)
        }
    }

    private fun copyToClipboard(text: String): DeliveryOutcome {
        return try {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                ?: return DeliveryOutcome.Failed("Clipboard unavailable")
            clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.app_name), text))
            DeliveryOutcome.CopiedToClipboard
        } catch (e: Exception) {
            Log.w(TAG, "Clipboard copy failed", e)
            DeliveryOutcome.Failed("Could not copy to clipboard")
        }
    }

    private fun syncOverlay() {
        val next = bubbleSession.state
        val wasReady = uiState is BubbleOverlayState.Ready

        liveAudioLevel = if (next is BubbleOverlayState.Recording) bubbleSession.audioLevel else 0f
        uiState = next

        if (next is BubbleOverlayState.Hidden) {
            stopSpringAnimation()
            isDraggingOverlay = false
            hoveredSnoozeSlotIndex = null
            pushToTalkGesture = PushToTalkGesture.Send
            pillManuallyRepositioned = false
            mainHandler.removeCallbacks(attachSnoozeDropZoneRunnable)
            detachSnoozeDropZone()
            detachOverlay()
            return
        }

        if (next is BubbleOverlayState.Ready) {
            pillManuallyRepositioned = false
        }

        if (!serviceConnected) return
        if (overlayHost == null) {
            attachOverlay()
        } else if (!wasReady && next is BubbleOverlayState.Ready && !isDraggingOverlay) {
            animateIdleOverlayToDockedPosition()
        }
    }

    private fun attachOverlay() {
        if (overlayHost != null || !serviceConnected) return

        if (!lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        }
        if (!lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }

        val params = createOverlayParams()
        spring.snapTo(overlayScreenLeftPx.toFloat(), overlayScreenTopPx.toFloat())
        lastMeasuredWidthPx = 0
        lastMeasuredHeightPx = 0

        val interactiveInsets = Rect(
            dpToPx(OverlayMetrics.SHADOW_HORIZONTAL_DP),
            dpToPx(OverlayMetrics.SHADOW_TOP_DP),
            dpToPx(OverlayMetrics.SHADOW_HORIZONTAL_DP),
            dpToPx(OverlayMetrics.SHADOW_BOTTOM_DP),
        )

        val host = DraggableOverlayHost(
            context = this,
            interactiveInsetsPx = interactiveInsets,
            canDrag = { bubbleSession.state !is BubbleOverlayState.Notice },
            canHoldToTalk = { bubbleSession.state is BubbleOverlayState.Ready },
            onHoldStart = {
                pushToTalkGesture = PushToTalkGesture.Send
                overlayHost?.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                handleStartOrRetry(pushToTalk = true)
            },
            onHoldMove = { dx, dy ->
                val activePtt = (bubbleSession.state as? BubbleOverlayState.Recording)?.let {
                    it.isPushToTalk && it.session !is SessionState.Stopping && it.session !is SessionState.Failed
                } == true
                if (activePtt) {
                    val nextGesture = resolvePushToTalkGesture(
                        dxPx = dx,
                        dyPx = dy,
                        dockedEdge = dockedEdge,
                        lockThresholdPx = dpToPx(PTT_LOCK_THRESHOLD_DP).toFloat(),
                        cancelThresholdPx = dpToPx(PTT_CANCEL_THRESHOLD_DP).toFloat(),
                    )
                    if (nextGesture != pushToTalkGesture) {
                        pushToTalkGesture = nextGesture
                        overlayHost?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    }
                }
            },
            onHoldRelease = { canceled ->
                val chosen = pushToTalkGesture
                pushToTalkGesture = PushToTalkGesture.Send
                val recording = bubbleSession.state as? BubbleOverlayState.Recording
                if (recording != null && recording.isPushToTalk && recording.session !is SessionState.Stopping) {
                    when {
                        canceled || chosen == PushToTalkGesture.Cancel -> handleCancel(forceImmediate = true)
                        chosen == PushToTalkGesture.Lock -> {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                overlayHost?.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                            } else {
                                overlayHost?.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            }
                            dispatchActions(bubbleSession.onLockPushToTalk())
                            syncOverlay()
                        }
                        else -> handleConfirm()
                    }
                }
            },
            onDragStart = {
                stopSpringAnimation()
                isDraggingOverlay = true
                hoveredSnoozeSlotIndex = null
                dragStartX = overlayScreenLeftPx
                dragStartY = overlayScreenTopPx
                // Defer snooze drop-zone ComposeView attachment off frame 1 so dragging begins
                // instantaneously under the user's finger without a composition hitch.
                mainHandler.removeCallbacks(attachSnoozeDropZoneRunnable)
                if (bubbleSession.state is BubbleOverlayState.Ready) {
                    mainHandler.postDelayed(attachSnoozeDropZoneRunnable, SNOOZE_ZONE_SHOW_DELAY_MS)
                }
            },
            onDragBy = { dx, dy ->
                val bounds = currentOverlayBounds()
                val nextLeft = (dragStartX + dx).coerceIn(
                    bounds.leftSafePx,
                    (bounds.screenWidthPx - bounds.viewWidthPx - bounds.rightSafePx).coerceAtLeast(bounds.leftSafePx),
                )
                val nextTop = (dragStartY + dy).coerceIn(bounds.minY.toInt(), bounds.maxY.toInt())
                applyWindowCoordinates(params, nextLeft, nextTop, bounds)
                spring.snapTo(nextLeft.toFloat(), nextTop.toFloat())

                if (bubbleSession.state is BubbleOverlayState.Ready) {
                    val nextSlot = resolveSnoozeSlotIndex(
                        centerX = nextLeft + bounds.viewWidthPx / 2f,
                        centerY = nextTop + bounds.viewHeightPx / 2f,
                        screenWidthPx = bounds.screenWidthPx,
                        screenHeightPx = bounds.screenHeightPx,
                        bottomSafePx = bounds.bottomSafePx,
                        bandHeightPx = dpToPx(SNOOZE_BAND_HEIGHT_DP).toFloat(),
                        horizontalInsetPx = dpToPx(12).toFloat(),
                        slotCount = appearancePrefs.snoozeSlots.size,
                    )
                    if (nextSlot != hoveredSnoozeSlotIndex && nextSlot != null) {
                        overlayHost?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    }
                    hoveredSnoozeSlotIndex = nextSlot
                }

                overlayHost?.let { view ->
                    try {
                        windowManager.updateViewLayout(view, params)
                    } catch (_: Exception) {
                    }
                }
            },
            onDragEnd = { velocityX, velocityY, canceled ->
                val wasIdle = bubbleSession.state is BubbleOverlayState.Ready
                val chosenSlot = hoveredSnoozeSlotIndex
                isDraggingOverlay = false
                hoveredSnoozeSlotIndex = null
                mainHandler.removeCallbacks(attachSnoozeDropZoneRunnable)
                detachSnoozeDropZone()

                if (canceled) {
                    if (wasIdle) {
                        animateIdleOverlayToDockedPosition()
                    } else {
                        clampCurrentOverlayToScreen()
                    }
                    return@DraggableOverlayHost
                }

                val speed = hypot(velocityX.toDouble(), velocityY.toDouble())
                if (wasIdle && chosenSlot != null && speed < SNOOZE_MAX_FLICK_SPEED_PX_PER_SEC) {
                    val duration = appearancePrefs.snoozeSlots.getOrNull(chosenSlot)
                    handleSnoozeBubble(duration)
                    return@DraggableOverlayHost
                }

                val bounds = currentOverlayBounds()
                val target = OverlaySpringPhysics.planReleaseTarget(
                    currentX = overlayScreenLeftPx.toFloat(),
                    currentY = overlayScreenTopPx.toFloat(),
                    velocityX = velocityX,
                    velocityY = velocityY,
                    bounds = bounds,
                    snapToHorizontalEdge = wasIdle,
                )
                if (wasIdle) {
                    dockedEdge = target.edge
                    pillManuallyRepositioned = false
                    val yFraction = computeYFraction(target.y, bounds)
                    settingsStore.saveBubblePlacement(target.edge, isLandscape(), yFraction)
                    appearancePrefs = settingsStore.loadBubbleAppearance()
                } else {
                    pillManuallyRepositioned = true
                }
                startSpringAnimation(
                    fromX = overlayScreenLeftPx.toFloat(),
                    fromY = overlayScreenTopPx.toFloat(),
                    toX = target.x,
                    toY = target.y,
                    velocityX = velocityX,
                    velocityY = velocityY,
                )
            },
        ).apply {
            clipChildren = false
            clipToPadding = false
            setViewTreeLifecycleOwner(this@FloatingDictationService)
            setViewTreeViewModelStoreOwner(this@FloatingDictationService)
            setViewTreeSavedStateRegistryOwner(this@FloatingDictationService)
        }

        val composeView = ComposeView(this).apply {
            clipChildren = false
            clipToPadding = false
            setViewTreeLifecycleOwner(this@FloatingDictationService)
            setViewTreeViewModelStoreOwner(this@FloatingDictationService)
            setViewTreeSavedStateRegistryOwner(this@FloatingDictationService)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                WhisrsTheme {
                    FloatingBubbleUi(
                        state = uiState,
                        dockedEdge = dockedEdge,
                        isDragging = isDraggingOverlay,
                        pushToTalkGesture = pushToTalkGesture,
                        idleOpacity = appearancePrefs.idleOpacity,
                        bubbleSize = appearancePrefs.size,
                        showLivePreview = appearancePrefs.showLivePreview,
                        audioLevelProvider = { liveAudioLevel },
                        onStart = { handleStartOrRetry(pushToTalk = false) },
                        onConfirm = { handleConfirm() },
                        onCancel = { handleCancel(forceImmediate = false) },
                        onPauseOrResume = { handlePauseOrResume() },
                        onRetry = { handleStartOrRetry(pushToTalk = false) },
                        onDismissNotice = { handleCancel(forceImmediate = true) },
                        onUndoNotice = { handleUndoNotice() },
                        onToggleEdge = { handleToggleEdgeFromA11y() },
                        onSnooze = { handleSnoozeBubble() },
                    )
                }
            }
        }
        host.addView(composeView)
        host.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            if (overlayHost !== view) return@addOnLayoutChangeListener
            updateSystemGestureExclusion(view)
            val newWidth = view.width
            val newHeight = view.height
            if (newWidth <= 0 || newHeight <= 0) return@addOnLayoutChangeListener

            val prevWidth = lastMeasuredWidthPx
            val prevHeight = lastMeasuredHeightPx
            lastMeasuredWidthPx = newWidth
            lastMeasuredHeightPx = newHeight
            if (isDraggingOverlay) return@addOnLayoutChangeListener
            val currentParams = overlayParams ?: return@addOnLayoutChangeListener
            val bounds = currentOverlayBounds(viewWidthOverride = newWidth, viewHeightOverride = newHeight)

            var nextX = overlayScreenLeftPx
            if (!springRunning && (prevWidth == 0 || !pillManuallyRepositioned)) {
                nextX = when (dockedEdge) {
                    DockedEdge.LEFT -> bounds.minX.toInt()
                    DockedEdge.RIGHT -> bounds.maxX.toInt()
                }
            } else if (newWidth != prevWidth && dockedEdge == DockedEdge.RIGHT) {
                nextX -= (newWidth - prevWidth)
            }
            nextX = nextX.coerceIn(bounds.minX.toInt(), bounds.maxX.toInt())

            // Anchor the bottom edge across height changes (such as the Lock hint or live tail
            // preview chip appearing above the pill) so the active pill never jumps away from the
            // user's thumb.
            var nextY = overlayScreenTopPx
            if (prevHeight > 0 && newHeight != prevHeight) {
                nextY -= (newHeight - prevHeight)
            }
            nextY = nextY.coerceIn(bounds.minY.toInt(), bounds.maxY.toInt())

            val deltaX = nextX - overlayScreenLeftPx
            val deltaY = nextY - overlayScreenTopPx
            val layoutChanged = applyWindowCoordinates(currentParams, nextX, nextY, bounds)
            if (deltaX != 0 || deltaY != 0) {
                if (springRunning) {
                    spring.shiftOrigin(deltaX.toFloat(), deltaY.toFloat())
                    val retargetX = when {
                        bubbleSession.state is BubbleOverlayState.Ready && dockedEdge == DockedEdge.RIGHT -> bounds.maxX
                        bubbleSession.state is BubbleOverlayState.Ready -> bounds.minX
                        else -> spring.targetX.coerceIn(bounds.minX, bounds.maxX)
                    }
                    spring.retarget(retargetX, spring.targetY.coerceIn(bounds.minY, bounds.maxY))
                } else {
                    spring.snapTo(nextX.toFloat(), nextY.toFloat())
                }
            }
            if (layoutChanged) {
                try {
                    windowManager.updateViewLayout(view, currentParams)
                } catch (_: Exception) {
                }
            }
        }

        try {
            windowManager.addView(host, params)
            overlayHost = host
            overlayParams = params
        } catch (e: Exception) {
            Log.e(TAG, "Failed to attach floating dictation overlay", e)
            if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            }
            if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            }
        }
    }

    private fun attachSnoozeDropZone() {
        if (snoozeZoneView != null || !serviceConnected) return
        val (_, bottomSafe) = safeVerticalInsetsPx()
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = bottomSafe + dpToPx(8)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }

        val view = ComposeView(this).apply {
            clipChildren = false
            clipToPadding = false
            setViewTreeLifecycleOwner(this@FloatingDictationService)
            setViewTreeViewModelStoreOwner(this@FloatingDictationService)
            setViewTreeSavedStateRegistryOwner(this@FloatingDictationService)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                WhisrsTheme {
                    SnoozeDropZoneUi(
                        slots = appearancePrefs.snoozeSlots,
                        hoveredIndex = hoveredSnoozeSlotIndex,
                    )
                }
            }
        }

        try {
            windowManager.addView(view, params)
            snoozeZoneView = view
        } catch (_: Exception) {
        }
    }

    private fun detachSnoozeDropZone() {
        mainHandler.removeCallbacks(attachSnoozeDropZoneRunnable)
        val view = snoozeZoneView ?: return
        snoozeZoneView = null
        try {
            windowManager.removeViewImmediate(view)
        } catch (_: Exception) {
        }
    }

    private fun updateSystemGestureExclusion(view: android.view.View) {
        if (view.width <= 0 || view.height <= 0) return
        // Exclude the overlay bounds from system edge Back gestures so dragging inward from the
        // screen bezel responds on frame 1 instead of fighting the Back gesture recognizer.
        view.systemGestureExclusionRects = listOf(Rect(0, 0, view.width, view.height))
    }

    private fun detachOverlay() {
        stopSpringAnimation()
        detachSnoozeDropZone()
        val host = overlayHost ?: return
        overlayHost = null
        overlayParams = null
        lastMeasuredWidthPx = 0
        lastMeasuredHeightPx = 0
        try {
            windowManager.removeViewImmediate(host)
        } catch (_: Exception) {
        }
        if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        }
        if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        }
    }

    private fun shouldAnchorEndGravity(): Boolean =
        dockedEdge == DockedEdge.RIGHT && !pillManuallyRepositioned && !isDraggingOverlay && !springRunning

    /**
     * Converts physical screen-left coordinates `(screenLeftPx, screenTopPx)` to `WindowManager`
     * layout params, using physical `Gravity.RIGHT` whenever anchored to the right edge so
     * `WRAP_CONTENT` expansions grow purely leftward on Frame 0 without any horizontal jump.
     */
    private fun applyWindowCoordinates(
        params: WindowManager.LayoutParams,
        screenLeftPx: Int,
        screenTopPx: Int,
        bounds: OverlayBounds,
    ): Boolean {
        overlayScreenLeftPx = screenLeftPx
        overlayScreenTopPx = screenTopPx
        val rightGravity = shouldAnchorEndGravity()
        val desiredGravity = if (rightGravity) (Gravity.TOP or Gravity.RIGHT) else (Gravity.TOP or Gravity.LEFT)
        val desiredX = if (rightGravity) {
            (bounds.screenWidthPx - bounds.viewWidthPx - screenLeftPx).coerceAtLeast(bounds.rightSafePx)
        } else {
            screenLeftPx
        }
        val changed = params.gravity != desiredGravity || params.x != desiredX || params.y != screenTopPx
        params.gravity = desiredGravity
        params.x = desiredX
        params.y = screenTopPx
        return changed
    }

    private fun createOverlayParams(): WindowManager.LayoutParams {
        val bounds = currentOverlayBounds()
        val (defaultX, defaultY) = idleDockedCoordinates()
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
            applyWindowCoordinates(this, defaultX, defaultY, bounds)
        }
    }

    private fun animateIdleOverlayToDockedPosition() {
        val params = overlayParams ?: return
        if (overlayHost == null) return
        val (targetX, targetY) = idleDockedCoordinates()
        if (overlayScreenLeftPx == targetX && overlayScreenTopPx == targetY && !springRunning) {
            val bounds = currentOverlayBounds()
            if (applyWindowCoordinates(params, targetX, targetY, bounds)) {
                overlayHost?.let { host ->
                    try {
                        windowManager.updateViewLayout(host, params)
                    } catch (_: Exception) {
                    }
                }
            }
            return
        }
        startSpringAnimation(
            fromX = overlayScreenLeftPx.toFloat(),
            fromY = overlayScreenTopPx.toFloat(),
            toX = targetX.toFloat(),
            toY = targetY.toFloat(),
        )
    }

    private fun clampCurrentOverlayToScreen() {
        val host = overlayHost ?: return
        val params = overlayParams ?: return
        stopSpringAnimation()
        val bounds = currentOverlayBounds()
        val clampedX = if (!pillManuallyRepositioned && !isDraggingOverlay) {
            if (dockedEdge == DockedEdge.RIGHT) bounds.maxX.toInt() else bounds.minX.toInt()
        } else {
            overlayScreenLeftPx.coerceIn(bounds.minX.toInt(), bounds.maxX.toInt())
        }
        val clampedY = if (bubbleSession.state is BubbleOverlayState.Ready && !isDraggingOverlay) {
            idleDockedCoordinates().second
        } else {
            overlayScreenTopPx.coerceIn(bounds.minY.toInt(), bounds.maxY.toInt())
        }
        spring.snapTo(clampedX.toFloat(), clampedY.toFloat())
        if (applyWindowCoordinates(params, clampedX, clampedY, bounds)) {
            try {
                windowManager.updateViewLayout(host, params)
            } catch (_: Exception) {
            }
        }
    }

    private fun isLandscape(): Boolean =
        resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    private fun computeYFraction(yPx: Float, bounds: OverlayBounds): Float {
        val span = (bounds.maxY - bounds.minY).coerceAtLeast(1f)
        return ((yPx - bounds.minY) / span).coerceIn(0f, 1f)
    }

    private fun idleDockedCoordinates(): Pair<Int, Int> {
        val bounds = currentOverlayBounds()
        val x = when (dockedEdge) {
            DockedEdge.LEFT -> bounds.minX.toInt()
            DockedEdge.RIGHT -> bounds.maxX.toInt()
        }
        val imeTop = if (keyboardHeight > 0) bounds.screenHeightPx - keyboardHeight else null
        // Park 68 dp above the soft keyboard by default so the bubble stays cleanly clear of
        // messaging app Send/voice buttons (Signal, WhatsApp, Telegram, Messages, Slack).
        val aboveImeY = if (imeTop != null && imeTop > bounds.minY.toInt()) {
            imeTop - bounds.viewHeightPx - dpToPx(ABOVE_IME_GAP_DP)
        } else {
            bounds.screenHeightPx - bounds.viewHeightPx - dpToPx(IDLE_NO_IME_BOTTOM_DP)
        }

        val savedFraction = if (isLandscape()) {
            appearancePrefs.landscapeYFraction
        } else {
            appearancePrefs.portraitYFraction
        }
        val savedY = savedFraction?.let { frac ->
            (bounds.minY + frac * (bounds.maxY - bounds.minY)).toInt()
        }

        // Respect the user's persisted Y unless the soft keyboard would cover the bubble.
        val maxAboveIme = if (imeTop != null) imeTop - bounds.viewHeightPx else bounds.maxY.toInt()
        val preferredY = savedY?.let { y ->
            if (imeTop != null && y > maxAboveIme) maxAboveIme else y
        } ?: aboveImeY

        return x to preferredY.coerceIn(bounds.minY.toInt(), bounds.maxY.toInt())
    }

    private fun currentOverlayBounds(
        viewWidthOverride: Int? = null,
        viewHeightOverride: Int? = null,
    ): OverlayBounds {
        val (screenW, screenH) = screenSizePx()
        val viewW = viewWidthOverride ?: overlayHost?.width?.takeIf { it > 0 } ?: dpToPx(ESTIMATED_IDLE_WIDTH_DP)
        val viewH = viewHeightOverride ?: overlayHost?.height?.takeIf { it > 0 } ?: dpToPx(ESTIMATED_IDLE_HEIGHT_DP)
        val (topSafe, bottomSafe) = safeVerticalInsetsPx()
        val (leftSafe, rightSafe) = safeHorizontalInsetsPx()
        return OverlayBounds(
            screenWidthPx = screenW,
            screenHeightPx = screenH,
            viewWidthPx = viewW,
            viewHeightPx = viewH,
            edgeMarginPx = dpToPx(DEFAULT_EDGE_MARGIN_DP),
            topSafePx = topSafe,
            bottomSafePx = bottomSafe,
            leftSafePx = leftSafe,
            rightSafePx = rightSafe,
        )
    }

    private fun safeVerticalInsetsPx(): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val insets = windowManager.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
            )
            return maxOf(insets.top, dpToPx(MIN_SAFE_INSET_DP)) to
                maxOf(insets.bottom, dpToPx(MIN_SAFE_INSET_DP))
        }
        return maxOf(cutoutInsetsBeforeR().top, dpToPx(TOP_SAFE_CLEARANCE_DP)) to dpToPx(BOTTOM_SAFE_CLEARANCE_DP)
    }

    private fun safeHorizontalInsetsPx(): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val insets = windowManager.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
            )
            return insets.left to insets.right
        }
        val cutout = cutoutInsetsBeforeR()
        return cutout.left to cutout.right
    }

    /** Space taken by the display cutout, in pixels per side, on releases without window metrics. */
    @Suppress("DEPRECATION")
    private fun cutoutInsetsBeforeR(): Rect {
        val cutout = windowManager.defaultDisplay.cutout ?: return Rect()
        return Rect(cutout.safeInsetLeft, cutout.safeInsetTop, cutout.safeInsetRight, cutout.safeInsetBottom)
    }

    private fun recommendedNoticeTimeoutMs(isError: Boolean, hasUndo: Boolean): Long {
        val baseMs = when {
            hasUndo -> UNDO_NOTICE_DURATION_MS
            isError -> ERROR_NOTICE_DURATION_MS
            else -> NOTICE_DURATION_MS
        }
        val am = getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        return if (am != null) {
            am.getRecommendedTimeoutMillis(
                baseMs,
                AccessibilityManager.FLAG_CONTENT_TEXT or AccessibilityManager.FLAG_CONTENT_CONTROLS,
            ).toLong().coerceAtLeast(baseMs.toLong())
        } else {
            baseMs.toLong()
        }
    }

    private fun startSpringAnimation(
        fromX: Float,
        fromY: Float,
        toX: Float,
        toY: Float,
        velocityX: Float = 0f,
        velocityY: Float = 0f,
    ) {
        if (isReduceMotionEnabled(this)) {
            stopSpringAnimation()
            spring.snapTo(toX, toY)
            val host = overlayHost
            val params = overlayParams
            if (host != null && params != null) {
                val (nextX, nextY) = spring.roundedPosition()
                val bounds = currentOverlayBounds()
                if (applyWindowCoordinates(params, nextX, nextY, bounds)) {
                    try {
                        windowManager.updateViewLayout(host, params)
                    } catch (_: Exception) {
                    }
                }
            }
            return
        }
        spring.animateTo(
            fromX = fromX,
            fromY = fromY,
            toX = toX,
            toY = toY,
            velocityX = velocityX,
            velocityY = velocityY,
        )
        if (!springRunning) {
            springRunning = true
            lastSpringFrameNanos = 0L
            Choreographer.getInstance().postFrameCallback(springFrameCallback)
        }
    }

    private fun stopSpringAnimation() {
        if (springRunning) {
            springRunning = false
            lastSpringFrameNanos = 0L
            Choreographer.getInstance().removeFrameCallback(springFrameCallback)
        }
    }

    private fun screenSizePx(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            // These leave out the cutout, but the overlay's window reaches behind it.
            val dm = resources.displayMetrics
            val cutout = cutoutInsetsBeforeR()
            dm.widthPixels + cutout.left + cutout.right to dm.heightPixels + cutout.top + cutout.bottom
        }
    }

    private fun dpToPx(dp: Int): Int =
        (dp * resources.displayMetrics.density + 0.5f).toInt()

    private fun ensureNotificationChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val channel = NotificationChannel(
            NOTIFICATION_CHANNEL_ID,
            getString(R.string.floating_bubble_notification_channel),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.floating_bubble_service_description)
            setShowBadge(false)
            setSound(null, null)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildRecordingNotification(): Notification {
        val openSettings = PendingIntent.getActivity(
            this,
            0,
            Intent(this, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val finishPending = PendingIntent.getService(
            this,
            1,
            Intent(this, FloatingDictationService::class.java).setAction(ACTION_NOTIFICATION_FINISH),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val cancelPending = PendingIntent.getService(
            this,
            2,
            Intent(this, FloatingDictationService::class.java).setAction(ACTION_NOTIFICATION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.floating_bubble_recording_notification))
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openSettings)
            .addAction(R.drawable.ic_check, "Finish", finishPending)
            .addAction(R.drawable.ic_stop, "Cancel", cancelPending)
            .build()
    }

    private fun promoteToMicrophoneForeground(): Boolean {
        if (isForeground) return true
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else {
            0
        }
        return try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildRecordingNotification(), type)
            isForeground = true
            true
        } catch (e: Exception) {
            Log.w(TAG, "Unable to promote AccessibilityService to microphone foreground", e)
            Build.VERSION.SDK_INT < Build.VERSION_CODES.R || (hasRecordAudioPermission() && overlayHost != null)
        }
    }

    private fun demoteFromForeground() {
        if (!isForeground) return
        isForeground = false
        try {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {
        }
    }

    /**
     * Unified touch interceptor supporting:
     * - Short tap (<350 ms, no drag) -> passes through to Compose `onClick` (hands-free lock)
     * - Press-and-hold (>=350 ms inside interactive surface) -> push-to-talk with live slide gestures
     *   (release = send, slide up + release = lock hands-free, slide inward + release = cancel)
     * - Drag past touch slop -> smooth 1:1 reposition starting on frame 1 + flick momentum / snooze
     */
    private class DraggableOverlayHost(
        context: Context,
        private val interactiveInsetsPx: Rect,
        private val canDrag: () -> Boolean,
        private val canHoldToTalk: () -> Boolean,
        private val onHoldStart: () -> Unit,
        private val onHoldMove: (dxPx: Float, dyPx: Float) -> Unit,
        private val onHoldRelease: (canceled: Boolean) -> Unit,
        private val onDragStart: () -> Unit,
        private val onDragBy: (dx: Int, dy: Int) -> Unit,
        private val onDragEnd: (velocityX: Float, velocityY: Float, canceled: Boolean) -> Unit,
    ) : FrameLayout(context) {
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        private val holdHandler = Handler(Looper.getMainLooper())
        private var velocityTracker: VelocityTracker? = null
        private var activePointerId = MotionEvent.INVALID_POINTER_ID
        private var downRawX = 0f
        private var downRawY = 0f
        private var dragOriginRawX = 0f
        private var dragOriginRawY = 0f
        private var dragging = false
        private var holdingToTalk = false
        private var touchDownActive = false

        private val holdRunnable = Runnable {
            if (touchDownActive && !dragging && canHoldToTalk()) {
                holdingToTalk = true
                onHoldStart()
            }
        }

        private fun isInsideInteractiveArea(localX: Float, localY: Float): Boolean {
            if (width <= 0 || height <= 0) return true
            val minX = interactiveInsetsPx.left.toFloat().coerceAtMost(width / 2f)
            val maxX = (width - interactiveInsetsPx.right).toFloat().coerceAtLeast(minX)
            val minY = interactiveInsetsPx.top.toFloat().coerceAtMost(height / 2f)
            val maxY = (height - interactiveInsetsPx.bottom).toFloat().coerceAtLeast(minY)
            return localX in minX..maxX && localY in minY..maxY
        }

        private fun trackRawPointer(ev: MotionEvent, pointerIndex: Int, action: Int) {
            val tracker = velocityTracker ?: return
            val rawX = ev.getRawX(pointerIndex)
            val rawY = ev.getRawY(pointerIndex)
            val sample = MotionEvent.obtain(ev.downTime, ev.eventTime, action, rawX, rawY, 0)
            tracker.addMovement(sample)
            sample.recycle()
        }

        private fun recycleTracker() {
            velocityTracker?.recycle()
            velocityTracker = null
        }

        private fun cancelHoldTimer() {
            holdHandler.removeCallbacks(holdRunnable)
        }

        private fun resetGestureState() {
            cancelHoldTimer()
            touchDownActive = false
            dragging = false
            holdingToTalk = false
            activePointerId = MotionEvent.INVALID_POINTER_ID
            recycleTracker()
        }

        private fun handlePointerUp(ev: MotionEvent) {
            val pointerIndex = ev.actionIndex
            val pointerId = ev.getPointerId(pointerIndex)
            if (pointerId != activePointerId) return
            val newIndex = if (pointerIndex == 0) 1 else 0
            if (newIndex >= ev.pointerCount) return
            val oldRawX = ev.getRawX(pointerIndex)
            val oldRawY = ev.getRawY(pointerIndex)
            val newRawX = ev.getRawX(newIndex)
            val newRawY = ev.getRawY(newIndex)
            downRawX += (newRawX - oldRawX)
            downRawY += (newRawY - oldRawY)
            dragOriginRawX += (newRawX - oldRawX)
            dragOriginRawY += (newRawY - oldRawY)
            activePointerId = ev.getPointerId(newIndex)
            velocityTracker?.clear()
        }

        private fun beginDragIfPastSlop(rawX: Float, rawY: Float): Boolean {
            val dx = rawX - downRawX
            val dy = rawY - downRawY
            if (!dragging && canDrag() && hypot(dx.toDouble(), dy.toDouble()) > touchSlop) {
                cancelHoldTimer()
                dragging = true
                dragOriginRawX = downRawX
                dragOriginRawY = downRawY
                onDragStart()
                onDragBy((rawX - dragOriginRawX).toInt(), (rawY - dragOriginRawY).toInt())
                return true
            }
            return false
        }

        private fun finishTouch(canceled: Boolean) {
            cancelHoldTimer()
            touchDownActive = false
            if (holdingToTalk) {
                holdingToTalk = false
                activePointerId = MotionEvent.INVALID_POINTER_ID
                recycleTracker()
                onHoldRelease(canceled)
                return
            }
            if (dragging) {
                dragging = false
                activePointerId = MotionEvent.INVALID_POINTER_ID
                var vx = 0f
                var vy = 0f
                if (!canceled) {
                    val tracker = velocityTracker
                    if (tracker != null) {
                        tracker.computeCurrentVelocity(1000)
                        vx = tracker.xVelocity
                        vy = tracker.yVelocity
                    }
                }
                recycleTracker()
                onDragEnd(vx, vy, canceled)
                return
            }
            activePointerId = MotionEvent.INVALID_POINTER_ID
            recycleTracker()
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            resetGestureState()
        }

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    recycleTracker()
                    cancelHoldTimer()
                    velocityTracker = VelocityTracker.obtain()
                    activePointerId = ev.getPointerId(0)
                    downRawX = ev.getRawX(0)
                    downRawY = ev.getRawY(0)
                    trackRawPointer(ev, 0, MotionEvent.ACTION_DOWN)
                    dragging = false
                    holdingToTalk = false
                    touchDownActive = true
                    if (canHoldToTalk() && isInsideInteractiveArea(ev.x, ev.y)) {
                        holdHandler.postDelayed(holdRunnable, HOLD_TO_TALK_MS)
                    }
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    handlePointerUp(ev)
                }
                MotionEvent.ACTION_MOVE -> {
                    val idx = ev.findPointerIndex(activePointerId)
                    if (idx < 0) return false
                    val rawX = ev.getRawX(idx)
                    val rawY = ev.getRawY(idx)
                    if (holdingToTalk) {
                        onHoldMove(rawX - downRawX, rawY - downRawY)
                        return true
                    }
                    trackRawPointer(ev, idx, MotionEvent.ACTION_MOVE)
                    if (beginDragIfPastSlop(rawX, rawY)) {
                        return true
                    }
                }
                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL,
                -> {
                    val wasClaimed = holdingToTalk || dragging
                    finishTouch(canceled = ev.actionMasked == MotionEvent.ACTION_CANCEL)
                    return wasClaimed
                }
            }
            return false
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    // Claim touches that miss clickable child surfaces (such as shadow margins or
                    // non-clickable pill chrome) when draggable so drags never drop and timers
                    // never leak.
                    if (canDrag() || holdingToTalk) {
                        return true
                    }
                    resetGestureState()
                    return false
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    handlePointerUp(event)
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val idx = event.findPointerIndex(activePointerId)
                    if (idx < 0) return dragging || holdingToTalk
                    val rawX = event.getRawX(idx)
                    val rawY = event.getRawY(idx)
                    if (holdingToTalk) {
                        onHoldMove(rawX - downRawX, rawY - downRawY)
                        return true
                    }
                    trackRawPointer(event, idx, MotionEvent.ACTION_MOVE)
                    if (dragging) {
                        onDragBy((rawX - dragOriginRawX).toInt(), (rawY - dragOriginRawY).toInt())
                        return true
                    }
                    if (beginDragIfPastSlop(rawX, rawY)) {
                        return true
                    }
                    return touchDownActive
                }
                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL,
                -> {
                    finishTouch(canceled = event.actionMasked == MotionEvent.ACTION_CANCEL)
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }

    private companion object {
        const val TAG = "WhisrsFloatingBubble"
        const val NOTIFICATION_CHANNEL_ID = "whisrs_floating_recording"
        const val NOTIFICATION_ID = 4102
        const val ACTION_NOTIFICATION_FINISH = "dev.alexispurslane.whisrs.ACTION_BUBBLE_FINISH"
        const val ACTION_NOTIFICATION_CANCEL = "dev.alexispurslane.whisrs.ACTION_BUBBLE_CANCEL"
        const val STOP_GRACE_MS = 4500L
        const val CURSOR_LOOKBACK_CHARS = 512
        const val NOTICE_DURATION_MS = 2200
        const val ERROR_NOTICE_DURATION_MS = 3500
        const val UNDO_NOTICE_DURATION_MS = 5000
        const val FOCUS_REFRESH_DEBOUNCE_MS = 40L
        const val HOLD_TO_TALK_MS = 350L
        const val SNOOZE_ZONE_SHOW_DELAY_MS = 48L
        const val PTT_LOCK_THRESHOLD_DP = 56
        const val PTT_CANCEL_THRESHOLD_DP = 64
        const val SNOOZE_BAND_HEIGHT_DP = 132
        const val SNOOZE_MAX_FLICK_SPEED_PX_PER_SEC = 1400.0
        const val DEFAULT_EDGE_MARGIN_DP = 0
        const val ABOVE_IME_GAP_DP = 68
        const val MIN_SAFE_INSET_DP = 12
        const val TOP_SAFE_CLEARANCE_DP = 44
        const val BOTTOM_SAFE_CLEARANCE_DP = 56
        const val IDLE_NO_IME_BOTTOM_DP = 112
        const val ESTIMATED_IDLE_WIDTH_DP = 80
        const val ESTIMATED_IDLE_HEIGHT_DP = 86
    }
}
