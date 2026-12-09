package dev.alexispurslane.whisrs

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsControllerCompat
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
import dev.alexispurslane.whisrs.core.CursorContext
import dev.alexispurslane.whisrs.core.CursorDirection
import dev.alexispurslane.whisrs.core.DictationCoordinator
import dev.alexispurslane.whisrs.core.DictationSession
import dev.alexispurslane.whisrs.core.DictationSurface
import dev.alexispurslane.whisrs.core.EditAction
import dev.alexispurslane.whisrs.core.HistoryStatus
import dev.alexispurslane.whisrs.core.SessionAction
import dev.alexispurslane.whisrs.core.SessionState
import dev.alexispurslane.whisrs.core.TextEditLogic
import dev.alexispurslane.whisrs.core.TranscriptBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Semantic action performed by the Voice IME's Enter key, derived from [EditorInfo]. */
enum class ImeEnterAction(val label: String) {
    Newline("Return"),
    Send("Send"),
    Search("Search"),
    Go("Go"),
    Done("Done"),
    Next("Next"),
}

/**
 * Auxiliary Android voice Input Method Service triggered from FUTO Keyboard's microphone button.
 *
 * All [DictationSession] state transitions execute on [mainHandler] so audio callbacks, WebSocket
 * frames, and UI button taps stay strictly serialized.
 */
class VoiceImeService :
    InputMethodService(),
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
    private lateinit var settingsStore: SettingsStore
    private lateinit var historyStore: HistoryStore
    private lateinit var wsClient: RealtimeWebSocketClient
    private lateinit var recorder: PcmAudioRecorder

    private data class EditorFingerprint(
        val packageName: String?,
        val fieldId: Int,
        val fieldName: String?,
        val inputType: Int,
    )

    private var session: DictationSession? = null
    private val sessionHistoryBuffer = TranscriptBuffer()
    private var activeModelForHistory: String = ""
    private var activeEditorFingerprint: EditorFingerprint? = null
    private var activeFieldNoHistory: Boolean = false
    private var trackedCursorEnd: Int = -1
    private val pendingExpectedCursors = ArrayDeque<Int>()

    @Volatile
    private var audioGeneration = 0L
    @Volatile
    private var socketGeneration = 0L

    private var uiState by mutableStateOf<VoiceStripUiState>(VoiceStripUiState.Active(SessionState.Idle))
    private var liveAudioLevel by mutableFloatStateOf(0f)
    private var feedbackMessage by mutableStateOf<String?>(null)
    private var stripPanel by mutableStateOf<StripPanel>(StripPanel.Voice)
    private var enterAction by mutableStateOf(ImeEnterAction.Newline)

    private val stopTimeoutRunnable = Runnable {
        val active = session ?: return@Runnable
        dispatchActions(active.onStopTimeout())
        syncState()
    }

    private val clearFeedbackRunnable = Runnable {
        feedbackMessage = null
    }

    override fun onCreate() {
        super.onCreate()
        savedStateController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)

        settingsStore = SettingsStore(this)
        historyStore = HistoryStore(this)
        wsClient = RealtimeWebSocketClient()
        recorder = PcmAudioRecorder(
            context = this,
            onChunk = { pcm, len, durationMs ->
                val gen = audioGeneration
                mainHandler.post {
                    if (gen != audioGeneration) return@post
                    val active = session ?: return@post
                    dispatchActions(active.onAudioChunk(pcm, len, durationMs))
                    syncState()
                }
            },
            onError = { message ->
                val gen = audioGeneration
                mainHandler.post {
                    if (gen != audioGeneration) return@post
                    val active = session ?: return@post
                    dispatchActions(active.onMicFailure(message))
                    syncState()
                }
            },
        )
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    // Always display the voice strip when invoked, even if a hardware keyboard is connected.
    override fun onEvaluateInputViewShown(): Boolean {
        super.onEvaluateInputViewShown()
        return true
    }

    override fun onCreateInputView(): View {
        window?.window?.let { win ->
            val decor = win.decorView
            decor.setViewTreeLifecycleOwner(this)
            decor.setViewTreeViewModelStoreOwner(this)
            decor.setViewTreeSavedStateRegistryOwner(this)
            syncSystemNavBarAppearance()
        }

        return ComposeView(this).apply {
            setViewTreeLifecycleOwner(this@VoiceImeService)
            setViewTreeViewModelStoreOwner(this@VoiceImeService)
            setViewTreeSavedStateRegistryOwner(this@VoiceImeService)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                WhisrsTheme {
                    VoiceStripUi(
                        uiState = uiState,
                        audioLevelProvider = { liveAudioLevel },
                        feedbackMessage = feedbackMessage,
                        panel = stripPanel,
                        enterAction = enterAction,
                        onToggleMode = { handleToggleStripMode() },
                        onStop = { handleStop() },
                        onPauseOrResume = { handlePauseOrResume() },
                        onRetry = { startFreshSession() },
                        onSwitchFallbackVoice = { switchToFallbackVoice() },
                        onBackToKeyboard = { cancelAndReturnToKeyboard() },
                        onSpace = { handleSpace() },
                        onCut = { handleCut() },
                        onCopy = { handleCopy() },
                        onPaste = { handlePaste() },
                        onUndoLastClause = { handleUndoLastClause() },
                        onRedo = { handleRedo() },
                        onSelectAll = { handleSelectAll() },
                        onToggleSelectMode = { handleToggleSelectMode() },
                        onMoveCursor = { dir -> handleMoveCursor(dir) },
                        onDelete = { handleDelete() },
                        onPunctuation = { mark -> handlePunctuation(mark) },
                        onEnter = { handleEnter() },
                        onOpenSettings = { openSettingsActivity(requestMic = false) },
                        onGrantMicPermission = { openSettingsActivity(requestMic = true) },
                    )
                }
            }
        }
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        setInputViewVisible(true)
        syncSystemNavBarAppearance()
        enterAction = resolveEnterAction(info)
        activeFieldNoHistory = isNoHistoryEditor(info)

        if (!lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        }
        if (!lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }

        val nextFingerprint = info?.toFingerprint()
        val sameField = nextFingerprint != null && nextFingerprint == activeEditorFingerprint

        // Preserve live dictation or active Editor mode ONLY when the SAME field restarts input
        // (e.g., Compose/Chrome selection updates or minor config refreshes).
        val existing = session
        val hasLiveSession = existing != null &&
            existing.state !is SessionState.Idle &&
            existing.state !is SessionState.Failed
        if (restarting && sameField && hasRecordAudioPermission() && (hasLiveSession || stripPanel is StripPanel.Editor)) {
            syncState()
            return
        }
        activeEditorFingerprint = nextFingerprint
        trackedCursorEnd = info?.initialSelEnd ?: -1
        pendingExpectedCursors.clear()
        startFreshSession()
    }

    override fun onWindowShown() {
        super.onWindowShown()
        syncSystemNavBarAppearance()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        syncSystemNavBarAppearance()
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int,
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        if (newSelStart == newSelEnd && newSelEnd >= 0) {
            val matchIndex = pendingExpectedCursors.indexOf(newSelEnd)
            if (matchIndex >= 0) {
                repeat(matchIndex + 1) { pendingExpectedCursors.removeFirst() }
                trackedCursorEnd = newSelEnd
                return
            }
        }
        if (trackedCursorEnd >= 0 && (newSelStart != newSelEnd || newSelEnd != trackedCursorEnd)) {
            pendingExpectedCursors.clear()
            trackedCursorEnd = newSelEnd
            invalidatePendingUndo()
        } else {
            trackedCursorEnd = newSelEnd
            if (newSelStart != newSelEnd) {
                pendingExpectedCursors.clear()
                invalidatePendingUndo()
            }
        }
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        setInputViewVisible(false)
        flushHistoryIfAny()
        teardownActiveSession()
        activeEditorFingerprint = null
        activeFieldNoHistory = false
        trackedCursorEnd = -1
        pendingExpectedCursors.clear()
        if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        }
        if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        }
        super.onFinishInputView(finishingInput)
    }

    override fun onDestroy() {
        setInputViewVisible(false)
        flushHistoryIfAny()
        teardownActiveSession()
        mainHandler.removeCallbacksAndMessages(null)
        wsClient.shutdown()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        store.clear()
        super.onDestroy()
    }

    private fun syncSystemNavBarAppearance() {
        val win = window?.window ?: return
        val nightMode = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            @Suppress("DEPRECATION")
            win.navigationBarColor = whisrsSurfaceContainerLowArgb(this, nightMode)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && win.insetsController == null) {
            return
        }
        WindowInsetsControllerCompat(win, win.decorView).isAppearanceLightNavigationBars = !nightMode
    }

    private fun EditorInfo.toFingerprint(): EditorFingerprint = EditorFingerprint(
        packageName = packageName,
        fieldId = fieldId,
        fieldName = fieldName?.toString(),
        inputType = inputType,
    )

    private fun isPasswordEditor(info: EditorInfo?): Boolean {
        if (info == null) return false
        val typeClass = info.inputType and InputType.TYPE_MASK_CLASS
        val variation = info.inputType and InputType.TYPE_MASK_VARIATION
        return when (typeClass) {
            InputType.TYPE_CLASS_TEXT ->
                variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }

    private fun isNoHistoryEditor(info: EditorInfo?): Boolean {
        if (info == null) return false
        return isPasswordEditor(info) ||
            (info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0
    }

    private fun resolveEnterAction(info: EditorInfo?): ImeEnterAction {
        if (info == null) return ImeEnterAction.Newline
        val isMultiline = (info.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0
        val noEnterAction = (info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
        if (isMultiline || noEnterAction) return ImeEnterAction.Newline
        return when (info.imeOptions and EditorInfo.IME_MASK_ACTION) {
            EditorInfo.IME_ACTION_SEND -> ImeEnterAction.Send
            EditorInfo.IME_ACTION_SEARCH -> ImeEnterAction.Search
            EditorInfo.IME_ACTION_GO -> ImeEnterAction.Go
            EditorInfo.IME_ACTION_DONE -> ImeEnterAction.Done
            EditorInfo.IME_ACTION_NEXT -> ImeEnterAction.Next
            else -> ImeEnterAction.Newline
        }
    }

    private fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun readCursorContext(): CursorContext {
        if (isPasswordEditor(currentInputEditorInfo)) return CursorContext.EMPTY
        val ic = currentInputConnection ?: return CursorContext.EMPTY
        val before = ic.getTextBeforeCursor(BEFORE_CURSOR_LOOKBACK_CHARS, 0)?.toString().orEmpty()
        val after = ic.getTextAfterCursor(AFTER_CURSOR_LOOKBACK_CHARS, 0)?.toString().orEmpty()
        return CursorContext(before = before, after = after)
    }

    private fun startFreshSession() {
        flushHistoryIfAny()
        teardownActiveSession()
        stripPanel = StripPanel.Voice
        if (!hasRecordAudioPermission()) {
            uiState = VoiceStripUiState.PermissionRequired
            return
        }
        val settings = settingsStore.load()
        activeModelForHistory = settings.model
        val next = DictationSession(
            settings = settings,
            initialCursorContext = readCursorContext(),
        )
        session = next
        dispatchActions(next.start())
        syncState()
    }

    private fun handleToggleStripMode() {
        when (stripPanel) {
            is StripPanel.Voice -> {
                // Pause active capture cleanly so moving the cursor never injects ambient speech
                // or lets silence auto-stop kick the user out of Editor mode.
                session?.let { active ->
                    dispatchActions(active.onPauseRequested())
                    syncState()
                }
                stripPanel = StripPanel.Editor()
            }
            is StripPanel.Editor -> {
                stripPanel = StripPanel.Voice
                if (!hasRecordAudioPermission()) {
                    uiState = VoiceStripUiState.PermissionRequired
                    return
                }
                val active = session
                if (active != null && active.state is SessionState.Paused) {
                    dispatchActions(active.onResumeRequested(readCursorContext()))
                    syncState()
                } else if (active == null || active.state is SessionState.Idle) {
                    startFreshSession()
                }
            }
        }
    }

    private fun handlePauseOrResume() {
        val active = session ?: run {
            startFreshSession()
            return
        }
        when (active.state) {
            is SessionState.Listening, is SessionState.Connecting -> {
                dispatchActions(active.onPauseRequested())
                syncState()
            }
            is SessionState.Paused, is SessionState.Idle, is SessionState.Failed -> {
                if (!hasRecordAudioPermission()) {
                    uiState = VoiceStripUiState.PermissionRequired
                    return
                }
                dispatchActions(active.onResumeRequested(readCursorContext()))
                syncState()
            }
            is SessionState.Stopping -> Unit
        }
    }

    private fun handleToggleSelectMode() {
        val current = stripPanel
        if (current is StripPanel.Editor) {
            stripPanel = current.copy(selectMode = !current.selectMode)
        }
    }

    private fun clearSelectMode() {
        val current = stripPanel
        if (current is StripPanel.Editor && current.selectMode) {
            stripPanel = current.copy(selectMode = false)
        }
    }

    private fun invalidatePendingUndo() {
        session?.clearUndo()
        syncState()
    }

    private fun handleStop() {
        val active = session ?: run {
            returnToPreviousKeyboard()
            return
        }
        dispatchActions(active.onStopRequested())
        syncState()
    }

    private fun handleSpace() {
        val ic = currentInputConnection ?: return
        clearSelectMode()
        invalidatePendingUndo()
        ic.commitText(" ", 1)
    }

    private fun handleUndoLastClause() {
        val active = session
        val canClauseUndo = when (val s = active?.state) {
            is SessionState.Listening -> s.canUndoLastClause
            is SessionState.Paused -> s.canUndoLastClause
            else -> false
        }
        if (active != null && canClauseUndo) {
            dispatchActions(active.onUndoLastClause())
            syncState()
            showFeedback("Undid last phrase")
            return
        }
        applyEditAction(TextEditLogic.planPlatformUndo())
    }

    private fun handleRedo() {
        val active = session
        val canClauseRedo = when (val s = active?.state) {
            is SessionState.Listening -> s.canRedoLastClause
            is SessionState.Paused -> s.canRedoLastClause
            else -> false
        }
        if (active != null && canClauseRedo) {
            dispatchActions(active.onRedoLastClause())
            syncState()
            showFeedback("Redid last phrase")
            return
        }
        invalidatePendingUndo()
        applyEditAction(TextEditLogic.planRedo())
    }

    private fun handleSelectAll() {
        clearSelectMode()
        invalidatePendingUndo()
        applyEditAction(TextEditLogic.planSelectAll())
    }

    private fun handleMoveCursor(direction: CursorDirection) {
        val extendSelection = (stripPanel as? StripPanel.Editor)?.selectMode == true
        invalidatePendingUndo()
        applyEditAction(TextEditLogic.planCursorMove(direction, extendSelection))
    }

    private fun handleDelete() {
        val ic = currentInputConnection ?: return
        val selected = ic.getSelectedText(0)
        clearSelectMode()
        invalidatePendingUndo()
        applyEditAction(TextEditLogic.planDelete(selected))
    }

    private fun handleCut() {
        val ic = currentInputConnection ?: return
        val selected = ic.getSelectedText(0)
        clearSelectMode()
        invalidatePendingUndo()
        applyEditAction(TextEditLogic.planCut(selected))
    }

    private fun handleCopy() {
        val ic = currentInputConnection ?: return
        val selected = ic.getSelectedText(0)
        clearSelectMode()
        applyEditAction(TextEditLogic.planCopy(selected))
    }

    private fun handlePaste() {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clipText = clipboard?.primaryClip
            ?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)
            ?.coerceToText(this)
        val action = TextEditLogic.planPaste(clipText)
        clearSelectMode()
        invalidatePendingUndo()
        applyEditAction(action)
        if (action is EditAction.ReplaceSelection) {
            showFeedback("Pasted")
        }
    }

    private fun handlePunctuation(mark: String) {
        val ic = currentInputConnection ?: return
        val selected = ic.getSelectedText(0)
        val before = ic.getTextBeforeCursor(4, 0)
        clearSelectMode()
        invalidatePendingUndo()
        applyEditAction(TextEditLogic.planPunctuation(mark, selected, before))
    }

    private fun handleEnter() {
        val info = currentInputEditorInfo
        val isMultiline = info != null && (info.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0
        val actionId = (info?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION
        val hasExplicitAction = info != null &&
            actionId != EditorInfo.IME_ACTION_NONE &&
            actionId != EditorInfo.IME_ACTION_UNSPECIFIED &&
            (info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) == 0
        invalidatePendingUndo()
        applyEditAction(TextEditLogic.planNewlineOrAction(isMultiline, hasExplicitAction))
    }

    private fun applyEditAction(action: EditAction) {
        val ic = currentInputConnection ?: return
        when (action) {
            is EditAction.ReplaceSelection -> {
                ic.commitText(action.text, 1)
            }
            is EditAction.DeleteSurroundingAndCommit -> {
                ic.beginBatchEdit()
                try {
                    ic.deleteSurroundingText(action.deleteBefore, 0)
                    ic.commitText(action.text, 1)
                } finally {
                    ic.endBatchEdit()
                }
            }
            is EditAction.SendBackspaceKey -> {
                sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
            }
            is EditAction.CopyToClipboard -> {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                clipboard?.setPrimaryClip(ClipData.newPlainText(getString(R.string.app_name), action.text))
                showFeedback("Copied")
            }
            is EditAction.RequestPlatformCopy -> {
                performClipboardContextAction(
                    ic = ic,
                    actionId = android.R.id.copy,
                    successMessage = "Copied",
                    emptyMessage = "Select text to copy",
                )
            }
            is EditAction.CutToClipboard -> {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                clipboard?.setPrimaryClip(ClipData.newPlainText(getString(R.string.app_name), action.text))
                ic.commitText("", 1)
                showFeedback("Cut")
            }
            is EditAction.RequestPlatformCut -> {
                performClipboardContextAction(
                    ic = ic,
                    actionId = android.R.id.cut,
                    successMessage = "Cut",
                    emptyMessage = "Select text to cut",
                )
            }
            is EditAction.RequestPlatformPaste -> {
                val pasted = ic.performContextMenuAction(android.R.id.paste)
                showFeedback(if (pasted) "Pasted" else "Clipboard is empty")
            }
            is EditAction.RequestPlatformSelectAll -> {
                if (ic.performContextMenuAction(android.R.id.selectAll)) {
                    showFeedback("Selected all")
                } else {
                    showFeedback("Select all unavailable here")
                }
            }
            is EditAction.RequestPlatformUndo -> {
                if (ic.performContextMenuAction(android.R.id.undo)) {
                    showFeedback("Undid")
                } else {
                    showFeedback("Undo unavailable in this app")
                }
            }
            is EditAction.RequestPlatformRedo -> {
                if (ic.performContextMenuAction(android.R.id.redo)) {
                    showFeedback("Redid")
                } else {
                    showFeedback("Redo unavailable in this app")
                }
            }
            is EditAction.MoveCursor -> {
                val keyCode = when (action.direction) {
                    CursorDirection.LEFT -> KeyEvent.KEYCODE_DPAD_LEFT
                    CursorDirection.RIGHT -> KeyEvent.KEYCODE_DPAD_RIGHT
                    CursorDirection.UP -> KeyEvent.KEYCODE_DPAD_UP
                    CursorDirection.DOWN -> KeyEvent.KEYCODE_DPAD_DOWN
                }
                val now = SystemClock.uptimeMillis()
                val flags = KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE
                if (action.extendSelection) {
                    val shiftMeta = KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
                    ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SHIFT_LEFT, 0, shiftMeta, -1, 0, flags))
                    ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, shiftMeta, -1, 0, flags))
                    ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0, shiftMeta, -1, 0, flags))
                    ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SHIFT_LEFT, 0, 0, -1, 0, flags))
                } else {
                    ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, 0, -1, 0, flags))
                    ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0, 0, -1, 0, flags))
                }
            }
            is EditAction.TriggerEditorAction -> {
                if (!sendDefaultEditorAction(true)) {
                    ic.commitText("\n", 1)
                }
            }
        }
    }

    private fun performClipboardContextAction(
        ic: InputConnection,
        actionId: Int,
        successMessage: String,
        emptyMessage: String,
    ) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val beforeTimestamp = clipboard?.primaryClipDescription?.timestamp
        val handled = ic.performContextMenuAction(actionId)
        val afterTimestamp = clipboard?.primaryClipDescription?.timestamp
        val changed = handled && afterTimestamp != null && afterTimestamp != beforeTimestamp
        showFeedback(if (changed) successMessage else emptyMessage)
    }

    private fun showFeedback(message: String) {
        mainHandler.removeCallbacks(clearFeedbackRunnable)
        feedbackMessage = message
        val am = getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        val durationMs = if (am != null) {
            am.getRecommendedTimeoutMillis(
                FEEDBACK_DURATION_MS.toInt(),
                AccessibilityManager.FLAG_CONTENT_TEXT,
            ).toLong().coerceAtLeast(FEEDBACK_DURATION_MS)
        } else {
            FEEDBACK_DURATION_MS
        }
        mainHandler.postDelayed(clearFeedbackRunnable, durationMs)
    }

    private fun flushHistoryIfAny() {
        val text = sessionHistoryBuffer.snapshot()
        sessionHistoryBuffer.clear()
        if (text.isNotEmpty() && !activeFieldNoHistory) {
            historyStore.record(
                text = text,
                surface = DictationSurface.VoiceIme,
                status = HistoryStatus.Delivered,
                model = activeModelForHistory,
                retention = settingsStore.loadHistoryRetention(),
            )
        }
    }

    private fun recordExpectedCursorDelta(deletedBefore: Int, insertedLength: Int) {
        if (trackedCursorEnd < 0) return
        val next = (trackedCursorEnd - deletedBefore).coerceAtLeast(0) + insertedLength
        trackedCursorEnd = next
        pendingExpectedCursors.addLast(next)
        while (pendingExpectedCursors.size > 16) {
            pendingExpectedCursors.removeFirst()
        }
    }

    private fun cancelAndReturnToKeyboard() {
        flushHistoryIfAny()
        val active = session
        if (active == null) {
            returnToPreviousKeyboard()
            return
        }
        dispatchActions(active.onCancelAndReturn())
        syncState()
    }

    private fun switchToFallbackVoice() {
        flushHistoryIfAny()
        teardownActiveSession()
        val fallback = FutoIntegration.findFallbackVoiceIme(this)
        if (fallback != null) {
            switchInputMethod(fallback.id, fallback.subtype)
        } else {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showInputMethodPicker()
        }
    }

    private fun openSettingsActivity(requestMic: Boolean) {
        flushHistoryIfAny()
        teardownActiveSession()
        val intent = Intent(this, SettingsActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(SettingsActivity.EXTRA_OPEN_SETTINGS_TAB, true)
            if (requestMic) {
                putExtra(SettingsActivity.EXTRA_REQUEST_MIC_PERMISSION, true)
            }
        }
        startActivity(intent)
    }

    private fun teardownActiveSession() {
        audioGeneration++
        socketGeneration++
        liveAudioLevel = 0f
        pendingExpectedCursors.clear()
        mainHandler.removeCallbacks(stopTimeoutRunnable)
        mainHandler.removeCallbacks(clearFeedbackRunnable)
        feedbackMessage = null
        recorder.stop()
        wsClient.close()
        session = null
        DictationCoordinator.release(DictationSurface.VoiceIme)
    }

    private fun dispatchActions(actions: List<SessionAction>) {
        for (action in actions) {
            when (action) {
                is SessionAction.StartMic -> {
                    audioGeneration++
                    DictationCoordinator.claim(DictationSurface.VoiceIme) {
                        val yieldAction = {
                            if (DictationCoordinator.activeSurface() != DictationSurface.VoiceIme) {
                                flushHistoryIfAny()
                                teardownActiveSession()
                                syncState()
                            }
                        }
                        if (Looper.myLooper() == Looper.getMainLooper()) {
                            yieldAction()
                        } else {
                            mainHandler.post(yieldAction)
                        }
                    }
                    recorder.start()
                }
                is SessionAction.StopMic -> {
                    audioGeneration++
                    liveAudioLevel = 0f
                    recorder.stop()
                    DictationCoordinator.release(DictationSurface.VoiceIme)
                }
                is SessionAction.OpenSocket -> {
                    val gen = ++socketGeneration
                    wsClient.connect(
                        url = action.url,
                        onOpen = {
                            mainHandler.post {
                                if (gen != socketGeneration) return@post
                                val active = session ?: return@post
                                dispatchActions(active.onSocketOpened())
                                syncState()
                            }
                        },
                        onMessage = { text ->
                            mainHandler.post {
                                if (gen != socketGeneration) return@post
                                val active = session ?: return@post
                                val ctx = readCursorContext()
                                dispatchActions(active.onServerMessage(text, ctx.before, ctx.after))
                                syncState()
                            }
                        },
                        onFailure = { reason ->
                            mainHandler.post {
                                if (gen != socketGeneration) return@post
                                val active = session ?: return@post
                                dispatchActions(active.onSocketFailure(reason))
                                syncState()
                            }
                        },
                    )
                }
                is SessionAction.SendText -> wsClient.send(action.json)
                is SessionAction.CloseSocket -> {
                    socketGeneration++
                    mainHandler.removeCallbacks(stopTimeoutRunnable)
                    wsClient.close()
                }
                is SessionAction.CommitText -> {
                    val ic = currentInputConnection
                    if (ic != null && ic.commitText(action.text, 1)) {
                        sessionHistoryBuffer.applyCommit(action.text)
                        recordExpectedCursorDelta(deletedBefore = 0, insertedLength = action.text.length)
                    }
                }
                is SessionAction.DeleteBeforeCursor -> {
                    val ic = currentInputConnection
                    if (ic != null && ic.deleteSurroundingText(action.charCount, 0)) {
                        sessionHistoryBuffer.applyDelete(action.charCount)
                        recordExpectedCursorDelta(deletedBefore = action.charCount, insertedLength = 0)
                    }
                }
                is SessionAction.ReplaceAroundCursor -> {
                    val ic = currentInputConnection
                    if (ic != null) {
                        var ok = true
                        ic.beginBatchEdit()
                        try {
                            if (action.deleteBeforeCount > 0 || action.deleteAfterCount > 0) {
                                ok = ic.deleteSurroundingText(action.deleteBeforeCount, action.deleteAfterCount)
                            }
                            if (ok && action.text.isNotEmpty()) {
                                ok = ic.commitText(action.text, 1)
                            }
                        } finally {
                            ic.endBatchEdit()
                        }
                        if (ok) {
                            sessionHistoryBuffer.applyReplace(action.deleteBeforeCount, action.text)
                            recordExpectedCursorDelta(
                                deletedBefore = action.deleteBeforeCount,
                                insertedLength = action.text.length,
                            )
                        }
                    }
                }
                is SessionAction.ScheduleStopTimeout -> {
                    mainHandler.removeCallbacks(stopTimeoutRunnable)
                    mainHandler.postDelayed(stopTimeoutRunnable, STOP_GRACE_MS)
                }
                is SessionAction.CancelStopTimeout -> {
                    mainHandler.removeCallbacks(stopTimeoutRunnable)
                }
                is SessionAction.ReturnToPreviousIme -> {
                    mainHandler.removeCallbacks(stopTimeoutRunnable)
                    flushHistoryIfAny()
                    returnToPreviousKeyboard()
                }
            }
        }
    }

    private fun syncState() {
        val active = session
        liveAudioLevel = active?.audioLevel ?: 0f
        uiState = VoiceStripUiState.Active(active?.state ?: SessionState.Idle)
    }

    private fun returnToPreviousKeyboard() {
        if (!switchToPreviousInputMethod() && !switchToNextInputMethod(false)) {
            requestHideSelf(0)
        }
    }

    companion object {
        private const val STOP_GRACE_MS = 4500L
        private const val FEEDBACK_DURATION_MS = 1800L
        private const val BEFORE_CURSOR_LOOKBACK_CHARS = 512
        private const val AFTER_CURSOR_LOOKBACK_CHARS = 512

        private val inputViewVisible = AtomicBoolean(false)
        private val visibilityListener = AtomicReference<(() -> Unit)?>(null)

        /** True while Whisrs's own auxiliary voice IME strip is currently shown on screen. */
        val isInputViewVisible: Boolean
            get() = inputViewVisible.get()

        internal fun setVisibilityListener(listener: (() -> Unit)?) {
            visibilityListener.set(listener)
        }

        private fun setInputViewVisible(visible: Boolean) {
            if (inputViewVisible.getAndSet(visible) != visible) {
                visibilityListener.get()?.invoke()
            }
        }
    }
}
