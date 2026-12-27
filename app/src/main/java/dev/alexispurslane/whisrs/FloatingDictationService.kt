package dev.alexispurslane.whisrs

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.InputMethod
import android.annotation.SuppressLint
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
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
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
import dev.alexispurslane.whisrs.core.OverlayMotion
import dev.alexispurslane.whisrs.core.OverlayPosition
import dev.alexispurslane.whisrs.core.PushToTalkGesture
import dev.alexispurslane.whisrs.core.SessionState
import dev.alexispurslane.whisrs.core.SnoozeDuration
import dev.alexispurslane.whisrs.core.TextCommitFormatter
import dev.alexispurslane.whisrs.core.idleDockPosition
import dev.alexispurslane.whisrs.core.keyboardHeightPx
import dev.alexispurslane.whisrs.core.planAccessibilityNodeSeamEdit
import dev.alexispurslane.whisrs.core.planFieldInsertion
import dev.alexispurslane.whisrs.core.resolvePushToTalkGesture
import dev.alexispurslane.whisrs.core.resolveSnoozeSlotIndex
import dev.alexispurslane.whisrs.core.yFractionOf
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
    private lateinit var overlayWindow: OverlayWindow

    @Volatile
    private var audioGeneration = 0L
    @Volatile
    private var socketGeneration = 0L

    private var uiState by mutableStateOf<BubbleOverlayState>(BubbleOverlayState.Hidden)
    private var liveAudioLevel by mutableFloatStateOf(0f)
    private var isDraggingOverlay by mutableStateOf(false)
    private var hoveredSnoozeSlotIndex by mutableStateOf<Int?>(null)
    private var pushToTalkGesture by mutableStateOf(PushToTalkGesture.Send)
    private var appearancePrefs by mutableStateOf(BubbleAppearancePrefs())
    private var activeModelForHistory: String = ""

    private var serviceConnected = false
    private var isForeground = false

    private var overlayHost: DraggableOverlayHost? = null
    private var snoozeZoneView: ComposeView? = null
    private var keyboardHeight = 0

    private var imeInputEditable = false
    private var imeInputPassword = false
    private var imeInputPackage: String? = null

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

    private val prepareSnoozeDropZoneRunnable = Runnable {
        if (overlayHost != null) prepareSnoozeDropZone()
    }

    private val showSnoozeDropZoneRunnable = Runnable {
        if (serviceConnected && isDraggingOverlay && bubbleSession.state is BubbleOverlayState.Ready) {
            prepareSnoozeDropZone()
            snoozeZoneView?.visibility = View.VISIBLE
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
            dockIdleBubble()
        }
    }

    override fun onCreate() {
        super.onCreate()
        savedStateController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)

        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        overlayWindow = OverlayWindow(windowManager, reduceMotion = { isReduceMotionEnabled(this) })
        settingsStore = SettingsStore(this)
        historyStore = HistoryStore(this)
        appearancePrefs = settingsStore.loadBubbleAppearance()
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
        val newBounds = measuredBounds()
        var screenResized = false
        overlayWindow.update {
            screenResized = newBounds.screenWidthPx != bounds.screenWidthPx ||
                newBounds.screenHeightPx != bounds.screenHeightPx
            boundsChanged(newBounds)
        }
        if (screenResized) {
            // The saved height and the keyboard are different on this screen, so go home from
            // scratch. A finger that was dragging is no longer over what it grabbed.
            overlayHost?.cancelDrag()
            keyboardHeight = measureKeyboardHeight(imeTopPx = null)
            overlayWindow.update { place(homePosition()) }
        }
        keepSnoozeDropZoneAboveNavigation()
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
        dockIdleBubble()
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
        settingsStore.saveBubbleEdge(appearancePrefs.dockedEdge.opposite)
        appearancePrefs = settingsStore.loadBubbleAppearance()
        dockIdleBubble()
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
            isDraggingOverlay = false
            pushToTalkGesture = PushToTalkGesture.Send
            detachOverlay()
            return
        }

        if (!serviceConnected) return
        if (overlayHost == null) {
            attachOverlay()
        } else if (!wasReady) {
            dockIdleBubble()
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

        val host = DraggableOverlayHost(
            context = this,
            liveArea = { liveOverlayArea() },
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
                        dockedEdge = overlayWindow.edge,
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
            onGrab = { overlayWindow.update { hold() } },
            onMoveBy = { dx, dy ->
                overlayWindow.update {
                    dragBy(dx, dy)
                    // Only while the bar shows: nobody can mean to drop the bubble on nothing.
                    if (snoozeZoneView?.visibility == View.VISIBLE) hoverSnoozeSlot(this)
                }
            },
            onLetGo = {
                overlayWindow.update { letGo() }
                settleOverlay()
            },
            onDragStart = {
                isDraggingOverlay = true
                mainHandler.removeCallbacks(showSnoozeDropZoneRunnable)
                if (bubbleSession.state is BubbleOverlayState.Ready) {
                    mainHandler.postDelayed(showSnoozeDropZoneRunnable, SNOOZE_ZONE_SHOW_DELAY_MS)
                }
            },
            onDragEnd = { velocityX, velocityY, canceled ->
                val wasIdle = bubbleSession.state is BubbleOverlayState.Ready
                val chosenSlot = hoveredSnoozeSlotIndex
                overlayWindow.update { letGo() }
                isDraggingOverlay = false
                hideSnoozeDropZone()

                if (canceled) {
                    settleOverlay()
                    return@DraggableOverlayHost
                }

                val speed = hypot(velocityX.toDouble(), velocityY.toDouble())
                if (wasIdle && chosenSlot != null && speed < dpToPx(SNOOZE_MAX_FLICK_DP_PER_SEC)) {
                    val duration = appearancePrefs.snoozeSlots.getOrNull(chosenSlot)
                    handleSnoozeBubble(duration)
                    return@DraggableOverlayHost
                }

                // Wherever the overlay is dropped becomes its home. The pill stays put until it
                // collapses, and then the bubble docks against the edge nearest to that spot.
                overlayWindow.update {
                    val dropped = position.releasedWith(velocityX, velocityY, bounds, snapToEdge = wasIdle)
                    saveHome(dropped)
                    if (!wasIdle) glideTo(dropped, velocityX = velocityX, velocityY = velocityY)
                }
                if (wasIdle) dockIdleBubble(velocityX, velocityY)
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
                        dockedEdge = overlayWindow.edge,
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
        host.addOnLayoutChangeListener { view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (overlayHost !== view) return@addOnLayoutChangeListener
            // Moving the window lays it out again too, on every frame of a drag. Only size matters here.
            val resized = right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop
            if (!resized || view.width == 0 || view.height == 0) return@addOnLayoutChangeListener
            updateSystemGestureExclusion(view)
            overlayWindow.update { boundsChanged(measuredBounds()) }
        }

        try {
            overlayWindow.attach(host, createOverlayParams(), homePosition(), idleBubbleBounds())
            overlayHost = host
            schedulePrepareSnoozeDropZone()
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

    private fun schedulePrepareSnoozeDropZone() {
        mainHandler.removeCallbacks(prepareSnoozeDropZoneRunnable)
        mainHandler.postDelayed(prepareSnoozeDropZoneRunnable, SNOOZE_ZONE_PREPARE_DELAY_MS)
    }

    /**
     * Builds the snooze bar's window, still invisible. Composing it takes long enough to freeze a
     * drag that is just getting going, so it is done ahead of time while the bubble is resting.
     */
    private fun prepareSnoozeDropZone() {
        if (snoozeZoneView != null || !serviceConnected) return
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
            y = snoozeDropZoneBottomPx()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }

        val view = ComposeView(this).apply {
            visibility = View.INVISIBLE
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

    private fun snoozeDropZoneBottomPx(): Int = safeVerticalInsetsPx().second + dpToPx(8)

    /** Moved rather than rebuilt, because someone may be dragging the bubble onto it right now. */
    private fun keepSnoozeDropZoneAboveNavigation() {
        val view = snoozeZoneView ?: return
        val params = view.layoutParams as? WindowManager.LayoutParams ?: return
        params.y = snoozeDropZoneBottomPx()
        windowManager.updateViewLayout(view, params)
    }

    private fun hideSnoozeDropZone() {
        mainHandler.removeCallbacks(showSnoozeDropZoneRunnable)
        hoveredSnoozeSlotIndex = null
        snoozeZoneView?.visibility = View.INVISIBLE
    }

    private fun detachSnoozeDropZone() {
        hideSnoozeDropZone()
        mainHandler.removeCallbacks(prepareSnoozeDropZoneRunnable)
        val view = snoozeZoneView ?: return
        snoozeZoneView = null
        try {
            windowManager.removeViewImmediate(view)
        } catch (_: Exception) {
        }
    }

    private fun updateSystemGestureExclusion(view: View) {
        if (view.width <= 0 || view.height <= 0) return
        // Exclude the overlay bounds from system edge Back gestures so dragging inward from the
        // screen bezel responds on frame 1 instead of fighting the Back gesture recognizer.
        view.systemGestureExclusionRects = listOf(Rect(0, 0, view.width, view.height))
    }

    private fun detachOverlay() {
        detachSnoozeDropZone()
        if (overlayHost == null) return
        overlayHost = null
        overlayWindow.detach()
        if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        }
        if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        }
    }

    private fun createOverlayParams(): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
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
        }

    /** Springs the idle bubble home. Does nothing while recording, held, or hidden. */
    private fun dockIdleBubble(velocityX: Float = 0f, velocityY: Float = 0f) {
        if (bubbleSession.state !is BubbleOverlayState.Ready || overlayHost == null || overlayWindow.isHeld) return
        // Only the bubble has to fit at home, even if the pill it replaces does not.
        overlayWindow.update { glideTo(homePosition(), idleBubbleBounds(), velocityX, velocityY) }
    }

    /** Returns the overlay to where it belongs after a touch that did not reposition it. */
    private fun settleOverlay() {
        if (bubbleSession.state is BubbleOverlayState.Ready) {
            dockIdleBubble()
        } else {
            overlayWindow.update { returnToRest() }
        }
    }

    private fun hoverSnoozeSlot(motion: OverlayMotion) {
        val bounds = motion.bounds
        val nextSlot = resolveSnoozeSlotIndex(
            centerX = motion.position.centerX(bounds),
            centerY = motion.position.centerY(bounds),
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

    private fun isLandscape(): Boolean =
        resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    private fun saveHome(position: OverlayPosition) {
        settingsStore.saveBubblePlacement(position.edge, isLandscape(), yFractionOf(position, idleBubbleBounds()))
        appearancePrefs = settingsStore.loadBubbleAppearance()
    }

    private fun homePosition(): OverlayPosition = idleDockPosition(
        edge = appearancePrefs.dockedEdge,
        yFraction = if (isLandscape()) appearancePrefs.landscapeYFraction else appearancePrefs.portraitYFraction,
        keyboardHeightPx = keyboardHeight,
        idleBounds = idleBubbleBounds(),
        // Keeps the bubble clear of messaging app Send/voice buttons (Signal, WhatsApp, Telegram).
        aboveKeyboardGapPx = dpToPx(ABOVE_IME_GAP_DP),
        noKeyboardInsetPx = dpToPx(IDLE_NO_IME_BOTTOM_DP),
    )

    private fun idleBubbleBounds(): OverlayBounds = overlayBounds(
        viewWidthPx = dpToPx(OverlayMetrics.idleTouchTargetDp(appearancePrefs.size)) +
            2 * dpToPx(OverlayMetrics.SHADOW_HORIZONTAL_DP),
        viewHeightPx = dpToPx(OverlayMetrics.idleTouchTargetDp(appearancePrefs.size)) +
            dpToPx(OverlayMetrics.SHADOW_TOP_DP) + dpToPx(OverlayMetrics.SHADOW_BOTTOM_DP),
    )

    /** Bounds for the window at its current size, or the idle bubble's before its first layout. */
    private fun measuredBounds(): OverlayBounds {
        val host = overlayHost?.takeIf { it.width > 0 && it.height > 0 } ?: return idleBubbleBounds()
        return overlayBounds(host.width, host.height)
    }

    /**
     * The part of the window that takes touches, shadows included. That is all of it, except while a
     * pill is shrinking into the bubble: then only the bubble in its corner is really there.
     */
    private fun liveOverlayArea(): Rect {
        val window = measuredBounds()
        if (bubbleSession.state !is BubbleOverlayState.Ready) return Rect(0, 0, window.viewWidthPx, window.viewHeightPx)
        val idle = idleBubbleBounds()
        val left = if (overlayWindow.edge == DockedEdge.LEFT) 0 else window.viewWidthPx - idle.viewWidthPx
        val top = window.viewHeightPx - idle.viewHeightPx
        return Rect(left, top, left + idle.viewWidthPx, top + idle.viewHeightPx)
    }

    private fun overlayBounds(viewWidthPx: Int, viewHeightPx: Int): OverlayBounds {
        val (screenW, screenH) = screenSizePx()
        val (topSafe, bottomSafe) = safeVerticalInsetsPx()
        val (leftSafe, rightSafe) = safeHorizontalInsetsPx()
        return OverlayBounds(
            screenWidthPx = screenW,
            screenHeightPx = screenH,
            viewWidthPx = viewWidthPx,
            viewHeightPx = viewHeightPx,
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
     * - Drag past touch slop -> reposition with flick momentum / snooze
     *
     * The overlay follows the finger from the first pixel, before anything is recognized. Touch slop
     * only decides what letting go means, so it is never felt as a dead zone or a jump: under it, the
     * overlay settles back as if tapped; past it, the overlay stays where it was dragged.
     *
     * Every [onGrab] is followed by exactly one [onLetGo] or [onDragEnd], unless the window goes away.
     */
    @SuppressLint("ViewConstructor")
    private class DraggableOverlayHost(
        context: Context,
        /** The part of the window that takes touches, shadow margins included. */
        private val liveArea: () -> Rect,
        private val canDrag: () -> Boolean,
        private val canHoldToTalk: () -> Boolean,
        private val onHoldStart: () -> Unit,
        private val onHoldMove: (dxPx: Float, dyPx: Float) -> Unit,
        private val onHoldRelease: (canceled: Boolean) -> Unit,
        private val onGrab: () -> Unit,
        private val onMoveBy: (dxPx: Float, dyPx: Float) -> Unit,
        private val onLetGo: () -> Unit,
        private val onDragStart: () -> Unit,
        private val onDragEnd: (velocityX: Float, velocityY: Float, canceled: Boolean) -> Unit,
    ) : FrameLayout(context) {
        private enum class Touch {
            /** No finger down, or one that only the content cares about. */
            None,

            /** A finger is down on something that is not there anymore; nothing may react to it. */
            Ignored,

            /** Following the finger, but it could still turn out to be a tap or a hold. */
            Pressed,
            Dragging,
            Talking,
            ;

            /** Whether the content must not see this touch. */
            val isClaimed: Boolean
                get() = this == Ignored || this == Dragging || this == Talking
        }

        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        private val holdHandler = Handler(Looper.getMainLooper())
        private var touch = Touch.None
        private var velocityTracker: VelocityTracker? = null
        private var activePointerId = MotionEvent.INVALID_POINTER_ID
        private var downRawX = 0f
        private var downRawY = 0f

        private val holdRunnable = Runnable {
            if (touch == Touch.Pressed && canHoldToTalk()) {
                touch = Touch.Talking
                onLetGo()
                onHoldStart()
            }
        }

        /** Ends a drag in progress as if it never happened. Hold-to-talk carries on. */
        fun cancelDrag() {
            if (touch != Touch.Pressed && touch != Touch.Dragging) return
            finish(canceled = true)
            touch = Touch.Ignored
        }

        /**
         * Compose asks for this as soon as anything inside consumes a movement. Going along with it
         * would hide the rest of the touch, so the overlay would never learn that it was let go.
         */
        override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) = Unit

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            holdHandler.removeCallbacks(holdRunnable)
            touch = Touch.None
            recycleTracker()
        }

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            val wasClaimed = touch.isClaimed
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                begin(ev)
                return touch.isClaimed
            }
            follow(ev)
            return wasClaimed || touch.isClaimed
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            // Intercepting already saw this one. Claim touches that miss everything clickable, such as
            // in the shadow margins, so that drags can start there too.
            if (event.actionMasked == MotionEvent.ACTION_DOWN) return touch != Touch.None
            follow(event)
            return true
        }

        private fun begin(ev: MotionEvent) {
            // The previous touch should have ended long ago, but nothing may stay held if it did not.
            if (touch != Touch.None) finish(canceled = true)
            val live = liveArea()
            if (!live.contains(ev.x.toInt(), ev.y.toInt())) {
                touch = Touch.Ignored
                return
            }
            if (!canDrag()) return

            touch = Touch.Pressed
            activePointerId = ev.getPointerId(0)
            downRawX = ev.getRawX(0)
            downRawY = ev.getRawY(0)
            velocityTracker = VelocityTracker.obtain()
            trackVelocity(ev, 0)
            onGrab()
            if (canHoldToTalk() && isOnContent(ev, live)) {
                holdHandler.postDelayed(holdRunnable, HOLD_TO_TALK_MS)
            }
        }

        private fun follow(ev: MotionEvent) {
            when (ev.actionMasked) {
                MotionEvent.ACTION_MOVE -> moveTo(ev)
                MotionEvent.ACTION_POINTER_UP -> handOver(ev)
                MotionEvent.ACTION_UP -> finish(canceled = false)
                MotionEvent.ACTION_CANCEL -> finish(canceled = true)
            }
        }

        private fun moveTo(ev: MotionEvent) {
            if (touch == Touch.None || touch == Touch.Ignored) return
            val pointerIndex = ev.findPointerIndex(activePointerId)
            if (pointerIndex < 0) return
            val dx = ev.getRawX(pointerIndex) - downRawX
            val dy = ev.getRawY(pointerIndex) - downRawY
            if (touch == Touch.Talking) {
                onHoldMove(dx, dy)
                return
            }
            trackVelocity(ev, pointerIndex)
            if (touch == Touch.Pressed && hypot(dx, dy) > touchSlop) {
                holdHandler.removeCallbacks(holdRunnable)
                touch = Touch.Dragging
                onDragStart()
            }
            onMoveBy(dx, dy)
        }

        /** Carries on with another finger when the one being followed lifts first. */
        private fun handOver(ev: MotionEvent) {
            val liftedIndex = ev.actionIndex
            if (ev.getPointerId(liftedIndex) != activePointerId) return
            val nextIndex = if (liftedIndex == 0) 1 else 0
            if (nextIndex >= ev.pointerCount) return
            downRawX += ev.getRawX(nextIndex) - ev.getRawX(liftedIndex)
            downRawY += ev.getRawY(nextIndex) - ev.getRawY(liftedIndex)
            activePointerId = ev.getPointerId(nextIndex)
            velocityTracker?.clear()
        }

        private fun finish(canceled: Boolean) {
            holdHandler.removeCallbacks(holdRunnable)
            val ended = touch
            touch = Touch.None
            activePointerId = MotionEvent.INVALID_POINTER_ID
            var velocityX = 0f
            var velocityY = 0f
            velocityTracker?.takeIf { ended == Touch.Dragging && !canceled }?.let { tracker ->
                tracker.computeCurrentVelocity(1000)
                velocityX = tracker.xVelocity
                velocityY = tracker.yVelocity
            }
            recycleTracker()
            when (ended) {
                Touch.None, Touch.Ignored -> Unit
                Touch.Pressed -> onLetGo()
                Touch.Dragging -> onDragEnd(velocityX, velocityY, canceled)
                Touch.Talking -> onHoldRelease(canceled)
            }
        }

        private fun isOnContent(ev: MotionEvent, live: Rect): Boolean {
            val density = resources.displayMetrics.density
            return ev.x >= live.left + OverlayMetrics.SHADOW_HORIZONTAL_DP * density &&
                ev.x <= live.right - OverlayMetrics.SHADOW_HORIZONTAL_DP * density &&
                ev.y >= live.top + OverlayMetrics.SHADOW_TOP_DP * density &&
                ev.y <= live.bottom - OverlayMetrics.SHADOW_BOTTOM_DP * density
        }

        /** Velocity has to be measured on screen, because the window moves along with the finger. */
        private fun trackVelocity(ev: MotionEvent, pointerIndex: Int) {
            val onScreen = MotionEvent.obtain(
                ev.downTime,
                ev.eventTime,
                if (ev.actionMasked == MotionEvent.ACTION_DOWN) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_MOVE,
                ev.getRawX(pointerIndex),
                ev.getRawY(pointerIndex),
                0,
            )
            velocityTracker?.addMovement(onScreen)
            onScreen.recycle()
        }

        private fun recycleTracker() {
            velocityTracker?.recycle()
            velocityTracker = null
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
        const val SNOOZE_ZONE_PREPARE_DELAY_MS = 400L
        const val PTT_LOCK_THRESHOLD_DP = 56
        const val PTT_CANCEL_THRESHOLD_DP = 64
        const val SNOOZE_BAND_HEIGHT_DP = 132
        const val SNOOZE_MAX_FLICK_DP_PER_SEC = 530
        const val ABOVE_IME_GAP_DP = 68
        const val MIN_SAFE_INSET_DP = 12
        const val TOP_SAFE_CLEARANCE_DP = 44
        const val BOTTOM_SAFE_CLEARANCE_DP = 56
        const val IDLE_NO_IME_BOTTOM_DP = 112
    }
}
