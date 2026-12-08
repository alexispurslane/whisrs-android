package dev.alexispurslane.whisrs

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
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
import dev.alexispurslane.whisrs.core.DictationSession
import dev.alexispurslane.whisrs.core.EditAction
import dev.alexispurslane.whisrs.core.SessionAction
import dev.alexispurslane.whisrs.core.SessionState
import dev.alexispurslane.whisrs.core.TextEditLogic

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
    private lateinit var wsClient: RealtimeWebSocketClient
    private lateinit var recorder: PcmAudioRecorder

    private var session: DictationSession? = null
    private var uiState by mutableStateOf<VoiceStripUiState>(VoiceStripUiState.Active(SessionState.Idle))
    private var feedbackMessage by mutableStateOf<String?>(null)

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
        wsClient = RealtimeWebSocketClient()
        recorder = PcmAudioRecorder(
            onChunk = { pcm, len, durationMs ->
                mainHandler.post {
                    val active = session ?: return@post
                    dispatchActions(active.onAudioChunk(pcm, len, durationMs))
                    syncState()
                }
            },
            onError = { message ->
                mainHandler.post {
                    val active = session ?: return@post
                    dispatchActions(active.onSocketFailure(message))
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
        // Attach ViewTree owners onto the IME window decorView so Jetpack Compose recomposition
        // and animations work reliably inside InputMethodService.
        window?.window?.decorView?.let { decor ->
            decor.setViewTreeLifecycleOwner(this)
            decor.setViewTreeViewModelStoreOwner(this)
            decor.setViewTreeSavedStateRegistryOwner(this)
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
                        feedbackMessage = feedbackMessage,
                        onStop = { handleStop() },
                        onRetry = { startFreshSession() },
                        onSwitchFallbackVoice = { switchToFallbackVoice() },
                        onBackToKeyboard = { cancelAndReturnToKeyboard() },
                        onCopy = { handleCopy() },
                        onPaste = { handlePaste() },
                        onUndoLastClause = { handleUndoLastClause() },
                        onDelete = { handleDelete() },
                        onPunctuation = { mark -> handlePunctuation(mark) },
                        onEnter = { handleEnter() },
                        onOpenSettings = { openSettingsActivity() },
                    )
                }
            }
        }
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        if (!lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        }
        if (!lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        startFreshSession()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        teardownActiveSession()
        if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        }
        if (lifecycleRegistry.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        }
        super.onFinishInputView(finishingInput)
    }

    override fun onDestroy() {
        teardownActiveSession()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        store.clear()
        super.onDestroy()
    }

    private fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun startFreshSession() {
        teardownActiveSession()
        if (!hasRecordAudioPermission()) {
            uiState = VoiceStripUiState.PermissionRequired
            return
        }
        val next = DictationSession(settingsStore.load())
        session = next
        dispatchActions(next.start())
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

    private fun handleUndoLastClause() {
        val active = session ?: return
        dispatchActions(active.onUndoLastClause())
        syncState()
    }

    private fun handleDelete() {
        val ic = currentInputConnection ?: return
        val selected = ic.getSelectedText(0)
        applyEditAction(TextEditLogic.planDelete(selected))
    }

    private fun handleCopy() {
        val ic = currentInputConnection ?: return
        val selected = ic.getSelectedText(0)
        applyEditAction(TextEditLogic.planCopy(selected))
    }

    private fun handlePaste() {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clipText = clipboard?.primaryClip
            ?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)
            ?.coerceToText(this)
        val action = TextEditLogic.planPaste(clipText)
        applyEditAction(action)
        if (action is EditAction.ReplaceSelection) {
            showFeedback("Pasted")
        }
    }

    private fun handlePunctuation(mark: String) {
        val ic = currentInputConnection ?: return
        val selected = ic.getSelectedText(0)
        val before = ic.getTextBeforeCursor(4, 0)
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
                clipboard?.setPrimaryClip(ClipData.newPlainText("Whisrs Voice", action.text))
                showFeedback("Copied to clipboard")
            }
            is EditAction.RequestPlatformCopy -> {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                val beforeTimestamp = clipboard?.primaryClipDescription?.timestamp
                val handled = ic.performContextMenuAction(android.R.id.copy)
                val afterTimestamp = clipboard?.primaryClipDescription?.timestamp
                val copied = handled && afterTimestamp != null && afterTimestamp != beforeTimestamp
                showFeedback(if (copied) "Copied to clipboard" else "Select text to copy")
            }
            is EditAction.RequestPlatformPaste -> {
                val pasted = ic.performContextMenuAction(android.R.id.paste)
                showFeedback(if (pasted) "Pasted" else "Clipboard is empty")
            }
            is EditAction.TriggerEditorAction -> {
                if (!sendDefaultEditorAction(true)) {
                    ic.commitText("\n", 1)
                }
            }
        }
    }

    private fun showFeedback(message: String) {
        mainHandler.removeCallbacks(clearFeedbackRunnable)
        feedbackMessage = message
        mainHandler.postDelayed(clearFeedbackRunnable, FEEDBACK_DURATION_MS)
    }

    private fun cancelAndReturnToKeyboard() {
        val active = session
        if (active == null) {
            returnToPreviousKeyboard()
            return
        }
        dispatchActions(active.onCancelAndReturn())
        syncState()
    }

    private fun switchToFallbackVoice() {
        teardownActiveSession()
        val fallback = FutoIntegration.findFallbackVoiceIme(this)
        if (fallback != null) {
            switchInputMethod(fallback.id)
        } else {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showInputMethodPicker()
        }
    }

    private fun openSettingsActivity() {
        teardownActiveSession()
        val intent = Intent(this, SettingsActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)
    }

    private fun teardownActiveSession() {
        mainHandler.removeCallbacks(stopTimeoutRunnable)
        mainHandler.removeCallbacks(clearFeedbackRunnable)
        feedbackMessage = null
        recorder.stop()
        wsClient.close()
        session = null
    }

    private fun dispatchActions(actions: List<SessionAction>) {
        for (action in actions) {
            when (action) {
                is SessionAction.StartMic -> recorder.start()
                is SessionAction.StopMic -> recorder.stop()
                is SessionAction.OpenSocket -> {
                    wsClient.connect(
                        url = action.url,
                        onOpen = {
                            mainHandler.post {
                                val active = session ?: return@post
                                dispatchActions(active.onSocketOpened())
                                syncState()
                            }
                        },
                        onMessage = { text ->
                            mainHandler.post {
                                val active = session ?: return@post
                                val before = currentInputConnection?.getTextBeforeCursor(BEFORE_CURSOR_LOOKBACK_CHARS, 0)
                                dispatchActions(active.onServerMessage(text, before))
                                syncState()
                            }
                        },
                        onFailure = { reason ->
                            mainHandler.post {
                                val active = session ?: return@post
                                dispatchActions(active.onSocketFailure(reason))
                                syncState()
                            }
                        },
                    )
                }
                is SessionAction.SendText -> wsClient.send(action.json)
                is SessionAction.CloseSocket -> {
                    mainHandler.removeCallbacks(stopTimeoutRunnable)
                    wsClient.close()
                }
                is SessionAction.CommitText -> {
                    currentInputConnection?.commitText(action.text, 1)
                }
                is SessionAction.DeleteBeforeCursor -> {
                    currentInputConnection?.deleteSurroundingText(action.charCount, 0)
                }
                is SessionAction.ReplaceBeforeCursor -> {
                    val ic = currentInputConnection
                    if (ic != null) {
                        ic.beginBatchEdit()
                        try {
                            if (action.deleteCharCount > 0) {
                                ic.deleteSurroundingText(action.deleteCharCount, 0)
                            }
                            if (action.text.isNotEmpty()) {
                                ic.commitText(action.text, 1)
                            }
                        } finally {
                            ic.endBatchEdit()
                        }
                    }
                }
                is SessionAction.ReturnToPreviousIme -> {
                    mainHandler.removeCallbacks(stopTimeoutRunnable)
                    returnToPreviousKeyboard()
                }
            }
        }

        if (session?.state is SessionState.Stopping) {
            mainHandler.removeCallbacks(stopTimeoutRunnable)
            mainHandler.postDelayed(stopTimeoutRunnable, STOP_GRACE_MS)
        } else {
            mainHandler.removeCallbacks(stopTimeoutRunnable)
        }
    }

    private fun syncState() {
        val current = session?.state ?: SessionState.Idle
        uiState = VoiceStripUiState.Active(current)
    }

    private fun returnToPreviousKeyboard() {
        if (!switchToPreviousInputMethod()) {
            requestHideSelf(0)
        }
    }

    private companion object {
        const val STOP_GRACE_MS = 4500L
        const val FEEDBACK_DURATION_MS = 1600L
        const val BEFORE_CURSOR_LOOKBACK_CHARS = 512
    }
}
