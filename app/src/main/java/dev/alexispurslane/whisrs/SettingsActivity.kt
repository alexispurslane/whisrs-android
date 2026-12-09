package dev.alexispurslane.whisrs

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.text.format.DateUtils
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.alexispurslane.whisrs.core.DictationCoordinator
import dev.alexispurslane.whisrs.core.DictationHistoryEntry
import dev.alexispurslane.whisrs.core.DictationSurface
import dev.alexispurslane.whisrs.core.HistoryRetention
import dev.alexispurslane.whisrs.core.HistoryStatus
import dev.alexispurslane.whisrs.core.KNOWN_MODELS
import dev.alexispurslane.whisrs.core.ServerSettings
import dev.alexispurslane.whisrs.core.SnoozeDuration
import dev.alexispurslane.whisrs.core.ValidationField
import dev.alexispurslane.whisrs.core.ValidationResult
import dev.alexispurslane.whisrs.core.countWords
import dev.alexispurslane.whisrs.core.formatSnoozeRemaining
import dev.alexispurslane.whisrs.core.isCleartextPotentiallyBlocked
import dev.alexispurslane.whisrs.core.isEmulatorDefaultUrl
import dev.alexispurslane.whisrs.core.validateSettings
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Companion Home & Settings screen for Whisrs Voice.
 *
 * Uses a native Material 3 bottom `NavigationBar` with two tabs:
 * - **History** (default once initial setup is complete): searchable, filterable on-device
 *   dictation history with 1-tap Copy, Share, Delete + Undo, and quick snooze wake controls.
 * - **Settings** (default during first-run setup or when opened from the Voice IME gear icon):
 *   collapsible Setup checklist, Server endpoint & live connection probe, Dictation & Bubble
 *   appearance controls, customizable/reorderable 3-slot Bubble Snooze targets, and a Try Dictation
 *   scratchpad.
 */
class SettingsActivity : ComponentActivity() {

    private lateinit var settingsStore: SettingsStore
    private lateinit var historyStore: HistoryStore
    private lateinit var probeClient: RealtimeWebSocketClient

    private var openSettingsToken by mutableIntStateOf(0)
    private var requestMicToken by mutableIntStateOf(0)
    private var finishAfterMicGrant by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        settingsStore = SettingsStore(this)
        historyStore = HistoryStore(this)
        probeClient = RealtimeWebSocketClient()
        settingsStore.syncSnoozeToCoordinator()

        if (savedInstanceState == null) {
            handleLaunchIntent(intent)
        }

        setContent {
            WhisrsTheme {
                HomeAndSettingsScreen(
                    activity = this,
                    settingsStore = settingsStore,
                    historyStore = historyStore,
                    probeClient = probeClient,
                    openSettingsToken = openSettingsToken,
                    requestMicToken = requestMicToken,
                    finishAfterMicGrant = finishAfterMicGrant,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleLaunchIntent(intent)
    }

    private fun handleLaunchIntent(launchIntent: Intent?) {
        if (launchIntent?.getBooleanExtra(EXTRA_OPEN_SETTINGS_TAB, false) == true) {
            openSettingsToken++
        }
        if (launchIntent?.getBooleanExtra(EXTRA_REQUEST_MIC_PERMISSION, false) == true) {
            finishAfterMicGrant = true
            requestMicToken++
        }
    }

    override fun onDestroy() {
        DictationCoordinator.setScratchpadFocused(false)
        probeClient.shutdown()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_REQUEST_MIC_PERMISSION = "dev.alexispurslane.whisrs.EXTRA_REQUEST_MIC_PERMISSION"
        const val EXTRA_OPEN_SETTINGS_TAB = "dev.alexispurslane.whisrs.EXTRA_OPEN_SETTINGS_TAB"
    }
}

private enum class AppTab {
    History,
    Settings,
}

private data class TimeoutPreset(val label: String, val ms: Long)

private val AUTO_STOP_PRESETS = listOf(
    TimeoutPreset("Manual", 0L),
    TimeoutPreset("2.5s", 2500L),
    TimeoutPreset("4s", 4000L),
    TimeoutPreset("6s", 6000L),
)

private val SNOOZE_SLOT_LABELS = listOf("Left target", "Center target", "Right target")

private enum class SetupStatus {
    Ready,
    Pending,
    Optional,
}

private sealed interface ProbeUiState {
    data object Idle : ProbeUiState
    data class Probing(val url: String, val model: String) : ProbeUiState
    data class Succeeded(val latencyMs: Long, val model: String, val testedUrl: String) : ProbeUiState
    data class Failed(val message: String) : ProbeUiState
    data object Cancelled : ProbeUiState
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun HomeAndSettingsScreen(
    activity: ComponentActivity,
    settingsStore: SettingsStore,
    historyStore: HistoryStore,
    probeClient: RealtimeWebSocketClient,
    openSettingsToken: Int,
    requestMicToken: Int,
    finishAfterMicGrant: Boolean,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val historyScrollState = rememberScrollState()
    val settingsScrollState = rememberScrollState()

    var savedSettings by remember { mutableStateOf(settingsStore.load()) }
    var urlText by rememberSaveable { mutableStateOf(savedSettings.url) }
    var modelText by rememberSaveable { mutableStateOf(savedSettings.model) }
    var autoStopMs by rememberSaveable { mutableLongStateOf(savedSettings.autoStopSilenceMs) }
    var recentModels by remember { mutableStateOf(settingsStore.loadRecentCustomModels()) }

    var bubbleAppearance by remember { mutableStateOf(settingsStore.loadBubbleAppearance()) }
    var idleOpacitySlider by rememberSaveable { mutableFloatStateOf(bubbleAppearance.idleOpacity) }
    var historyRetention by remember { mutableStateOf(settingsStore.loadHistoryRetention()) }
    var historyEntries by remember { mutableStateOf(historyStore.load(historyRetention)) }
    var historyNowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var historyQuery by rememberSaveable { mutableStateOf("") }
    var historyStatusFilter by rememberSaveable { mutableStateOf<HistoryStatus?>(null) }
    var confirmClearHistory by rememberSaveable { mutableStateOf(false) }

    var scratchpad by rememberSaveable { mutableStateOf("") }
    var validationError by remember { mutableStateOf<ValidationResult.Invalid?>(null) }
    var probeJob by remember { mutableStateOf<Job?>(null) }
    var probeState by remember { mutableStateOf<ProbeUiState>(ProbeUiState.Idle) }

    var micGranted by remember { mutableStateOf(hasMicPermission(context)) }
    var notifGranted by remember { mutableStateOf(hasNotificationPermission(context)) }
    var imeEnabled by remember { mutableStateOf(FutoIntegration.isWhisrsImeEnabled(context)) }
    var futoInstalled by remember { mutableStateOf(FutoIntegration.findInstalledFutoPackage(context) != null) }
    var futoConfirmedDone by remember { mutableStateOf(settingsStore.isFutoConfirmedDone()) }
    var floatingBubbleEnabled by remember { mutableStateOf(FutoIntegration.isFloatingBubbleEnabled(context)) }
    var serverVerifiedOnce by remember { mutableStateOf(settingsStore.isServerVerifiedOnce()) }
    var micRequestedBefore by remember { mutableStateOf(settingsStore.wasMicPermissionRequested()) }
    var bubbleSnoozed by remember { mutableStateOf(DictationCoordinator.isBubbleSnoozed()) }
    var snoozeRemainingMs by remember { mutableLongStateOf(DictationCoordinator.bubbleSnoozeRemainingMs()) }
    var showRestrictedGuide by rememberSaveable { mutableStateOf(false) }

    val serverReady = serverVerifiedOnce || !isEmulatorDefaultUrl(savedSettings.url)
    val coreSetupComplete = micGranted && (imeEnabled || floatingBubbleEnabled) && serverReady
    var setupExpanded by rememberSaveable { mutableStateOf(!coreSetupComplete) }
    var selectedTab by rememberSaveable {
        mutableStateOf(
            if (openSettingsToken > 0 || requestMicToken > 0 || !coreSetupComplete) {
                AppTab.Settings
            } else {
                AppTab.History
            },
        )
    }
    var handledOpenSettingsToken by rememberSaveable { mutableIntStateOf(openSettingsToken) }
    var handledMicRequestToken by rememberSaveable { mutableIntStateOf(0) }

    val isServerDirty = urlText.trim() != savedSettings.url || modelText.trim() != savedSettings.model

    fun cancelActiveProbe(nextState: ProbeUiState = ProbeUiState.Idle) {
        probeJob?.cancel()
        probeJob = null
        probeState = nextState
    }

    fun refreshSystemState() {
        settingsStore.syncSnoozeToCoordinator()
        micGranted = hasMicPermission(context)
        notifGranted = hasNotificationPermission(context)
        imeEnabled = FutoIntegration.isWhisrsImeEnabled(context)
        futoInstalled = FutoIntegration.findInstalledFutoPackage(context) != null
        futoConfirmedDone = settingsStore.isFutoConfirmedDone()
        floatingBubbleEnabled = FutoIntegration.isFloatingBubbleEnabled(context)
        bubbleSnoozed = DictationCoordinator.isBubbleSnoozed()
        snoozeRemainingMs = DictationCoordinator.bubbleSnoozeRemainingMs()
        bubbleAppearance = settingsStore.loadBubbleAppearance()
        idleOpacitySlider = bubbleAppearance.idleOpacity
        historyNowMs = System.currentTimeMillis()
        historyEntries = historyStore.load(historyRetention)
    }

    fun wakeSnoozedBubble() {
        settingsStore.clearBubbleSnooze()
        bubbleSnoozed = false
        snoozeRemainingMs = 0L
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshSystemState()
            }
        }
        val coordinatorListener = {
            activity.runOnUiThread {
                bubbleSnoozed = DictationCoordinator.isBubbleSnoozed()
                snoozeRemainingMs = DictationCoordinator.bubbleSnoozeRemainingMs()
            }
        }
        val historyListener = {
            activity.runOnUiThread {
                historyNowMs = System.currentTimeMillis()
                historyEntries = historyStore.load(historyRetention)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        DictationCoordinator.addListener(coordinatorListener)
        HistoryStore.addListener(historyListener)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            DictationCoordinator.removeListener(coordinatorListener)
            HistoryStore.removeListener(historyListener)
            DictationCoordinator.setScratchpadFocused(false)
        }
    }

    // Keep the snooze banner countdown live and auto-dismiss when the deadline passes.
    LaunchedEffect(bubbleSnoozed) {
        while (bubbleSnoozed) {
            val remaining = DictationCoordinator.bubbleSnoozeRemainingMs()
            snoozeRemainingMs = remaining
            if (remaining <= 0L) {
                bubbleSnoozed = false
                break
            }
            delay(remaining.coerceAtMost(15_000L) + 100L)
        }
    }

    LaunchedEffect(selectedTab) {
        focusManager.clearFocus()
        if (selectedTab != AppTab.Settings) {
            DictationCoordinator.setScratchpadFocused(false)
        }
    }

    LaunchedEffect(openSettingsToken) {
        if (openSettingsToken > handledOpenSettingsToken) {
            handledOpenSettingsToken = openSettingsToken
            selectedTab = AppTab.Settings
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        micGranted = granted
        settingsStore.markMicPermissionRequested()
        micRequestedBefore = true
        if (granted && finishAfterMicGrant) {
            activity.finish()
        } else if (!granted) {
            scope.launch {
                snackbarHostState.showSnackbar("Microphone denied — enable it in App info if prompt doesn't appear")
            }
        }
    }

    val notifPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        notifGranted = granted
    }

    fun requestMicOrOpenAppInfo() {
        val permanentlyDenied = micRequestedBefore &&
            !micGranted &&
            !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.RECORD_AUDIO)
        if (permanentlyDenied) {
            FutoIntegration.openAppInfoSettings(context)
            scope.launch {
                snackbarHostState.showSnackbar("Enable Microphone under Permissions")
            }
        } else {
            settingsStore.markMicPermissionRequested()
            micRequestedBefore = true
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    LaunchedEffect(requestMicToken) {
        if (requestMicToken > handledMicRequestToken) {
            handledMicRequestToken = requestMicToken
            selectedTab = AppTab.Settings
            if (!micGranted) {
                requestMicOrOpenAppInfo()
            }
        }
    }

    fun commitServerSettings(): ServerSettings? {
        val candidate = ServerSettings(
            url = urlText,
            model = modelText,
            autoStopSilenceMs = autoStopMs,
        )
        return when (val checked = validateSettings(candidate)) {
            is ValidationResult.Invalid -> {
                validationError = checked
                null
            }
            is ValidationResult.Valid -> {
                validationError = null
                urlText = checked.normalized.url
                modelText = checked.normalized.model
                savedSettings = checked.normalized
                settingsStore.save(checked.normalized)
                recentModels = settingsStore.loadRecentCustomModels()
                if (!isEmulatorDefaultUrl(checked.normalized.url)) {
                    settingsStore.markServerVerifiedOnce()
                    serverVerifiedOnce = true
                }
                checked.normalized
            }
        }
    }

    if (confirmClearHistory) {
        AlertDialog(
            onDismissRequest = { confirmClearHistory = false },
            title = { Text("Clear dictation history?") },
            text = {
                Text("This permanently deletes all ${historyEntries.size} saved dictations on this device.")
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                    onClick = {
                        confirmClearHistory = false
                        historyStore.clearAll()
                        historyEntries = emptyList()
                        historyQuery = ""
                        historyStatusFilter = null
                        scope.launch { snackbarHostState.showSnackbar("History cleared") }
                    },
                ) {
                    Text("Clear all")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearHistory = false }) {
                    Text("Cancel")
                }
            },
        )
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            TopAppBar(
                title = { Text("Whisrs Voice") },
                actions = {
                    if (selectedTab == AppTab.History && historyEntries.isNotEmpty()) {
                        TextButton(
                            onClick = { confirmClearHistory = true },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Clear all")
                        }
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == AppTab.History,
                    onClick = { selectedTab = AppTab.History },
                    icon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_history),
                            contentDescription = null,
                            modifier = Modifier.size(22.dp),
                        )
                    },
                    label = { Text("History") },
                )
                NavigationBarItem(
                    selected = selectedTab == AppTab.Settings,
                    onClick = { selectedTab = AppTab.Settings },
                    icon = {
                        Icon(
                            imageVector = Icons.Rounded.Settings,
                            contentDescription = null,
                            modifier = Modifier.size(22.dp),
                        )
                    },
                    label = { Text("Settings") },
                )
            }
        },
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                    .consumeWindowInsets(WindowInsets.navigationBars)
                    .consumeWindowInsets(PaddingValues(bottom = 80.dp))
                    .imePadding(),
            )
        },
    ) { innerPadding ->
        val verticalScaffoldPadding = PaddingValues(
            top = innerPadding.calculateTopPadding(),
            bottom = innerPadding.calculateBottomPadding(),
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(verticalScaffoldPadding)
                .consumeWindowInsets(verticalScaffoldPadding)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .imePadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            when (selectedTab) {
                AppTab.History -> HistoryTabContent(
                    scrollState = historyScrollState,
                    bubbleSnoozed = bubbleSnoozed,
                    snoozeRemainingMs = snoozeRemainingMs,
                    coreSetupComplete = coreSetupComplete,
                    historyRetention = historyRetention,
                    entries = historyEntries,
                    nowMs = historyNowMs,
                    query = historyQuery,
                    statusFilter = historyStatusFilter,
                    onQueryChange = { historyQuery = it },
                    onStatusFilterChange = { historyStatusFilter = it },
                    onWakeSnooze = { wakeSnoozedBubble() },
                    onOpenSetup = {
                        setupExpanded = true
                        selectedTab = AppTab.Settings
                    },
                    onOpenSettings = { selectedTab = AppTab.Settings },
                    onEnableDefaultRetention = {
                        historyRetention = HistoryRetention.SevenDays
                        settingsStore.saveHistoryRetention(HistoryRetention.SevenDays)
                        historyEntries = historyStore.load(HistoryRetention.SevenDays)
                    },
                    onCopyEntry = { entry ->
                        val clipboard =
                            context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        clipboard?.setPrimaryClip(
                            ClipData.newPlainText(context.getString(R.string.app_name), entry.text),
                        )
                        scope.launch { snackbarHostState.showSnackbar("Copied to clipboard") }
                    },
                    onShareEntry = { entry ->
                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, entry.text)
                        }
                        context.startActivity(Intent.createChooser(shareIntent, "Share dictation"))
                    },
                    onDeleteEntry = { entry ->
                        historyEntries = historyStore.delete(entry.id, historyRetention)
                        scope.launch {
                            snackbarHostState.currentSnackbarData?.dismiss()
                            val result = snackbarHostState.showSnackbar(
                                message = "Deleted dictation",
                                actionLabel = "Undo",
                                duration = SnackbarDuration.Short,
                            )
                            if (result == SnackbarResult.ActionPerformed) {
                                historyEntries = historyStore.restore(entry, historyRetention)
                            }
                        }
                    },
                )

                AppTab.Settings -> Column(
                    modifier = Modifier
                        .widthIn(max = 600.dp)
                        .fillMaxWidth()
                        .verticalScroll(settingsScrollState)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    if (bubbleSnoozed) {
                        SnoozeActiveBanner(
                            remainingMs = snoozeRemainingMs,
                            onWake = { wakeSnoozedBubble() },
                        )
                    }

                    // ── Setup / Readiness ────────────────────────────────────
                    if (coreSetupComplete && !setupExpanded) {
                        CollapsedReadinessBar(
                            imeEnabled = imeEnabled,
                            bubbleEnabled = floatingBubbleEnabled,
                            onExpand = { setupExpanded = true },
                        )
                    } else {
                        SettingsSectionCard(
                            title = "Setup",
                            trailing = if (coreSetupComplete) {
                                {
                                    TextButton(onClick = { setupExpanded = false }) {
                                        Text("Hide")
                                    }
                                }
                            } else {
                                null
                            },
                        ) {
                            val micPermanentlyDenied = micRequestedBefore &&
                                !micGranted &&
                                !ActivityCompat.shouldShowRequestPermissionRationale(
                                    activity,
                                    Manifest.permission.RECORD_AUDIO,
                                )

                            SetupRow(
                                title = "Microphone permission",
                                subtitle = if (micGranted) {
                                    "Ready to record audio"
                                } else if (micPermanentlyDenied) {
                                    "Blocked in Android settings — open App info, then Permissions"
                                } else {
                                    "Required to stream voice to your server"
                                },
                                status = if (micGranted) SetupStatus.Ready else SetupStatus.Pending,
                                actionLabel = if (micGranted) null else if (micPermanentlyDenied) "App info" else "Grant",
                                actionDescription = if (micPermanentlyDenied) {
                                    "Open App info to enable microphone permission"
                                } else {
                                    "Grant microphone permission"
                                },
                                onAction = { requestMicOrOpenAppInfo() },
                            )

                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                            SetupRow(
                                title = "Voice keyboard (IME)",
                                subtitle = if (imeEnabled) {
                                    "Enabled in Android keyboard settings"
                                } else {
                                    "Enable Whisrs Voice for FUTO's microphone key"
                                },
                                status = if (imeEnabled) SetupStatus.Ready else SetupStatus.Pending,
                                actionLabel = if (imeEnabled) "Manage" else "Enable",
                                actionDescription = "Open Android keyboard settings",
                                onAction = { FutoIntegration.openAndroidKeyboardSettings(context) },
                            )

                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                            SetupRow(
                                title = "FUTO Keyboard voice input",
                                subtitle = when {
                                    futoConfirmedDone -> "Configured to delegate FUTO's mic key to Whisrs"
                                    futoInstalled -> "In FUTO, open Voice Input and turn on \"Disable built-in voice input\""
                                    else -> "Optional — install FUTO Keyboard or use the floating bubble"
                                },
                                status = when {
                                    futoConfirmedDone -> SetupStatus.Ready
                                    futoInstalled -> SetupStatus.Pending
                                    else -> SetupStatus.Optional
                                },
                                actionLabel = if (futoInstalled) "Open FUTO" else null,
                                actionDescription = "Open FUTO Keyboard settings",
                                onAction = {
                                    if (!FutoIntegration.openFutoSettings(context)) {
                                        scope.launch {
                                            snackbarHostState.showSnackbar(
                                                "Open FUTO Keyboard, go to Voice Input, and turn on Disable built-in voice input",
                                            )
                                        }
                                    }
                                },
                                secondaryActionLabel = if (futoInstalled) {
                                    if (futoConfirmedDone) "Undo" else "Mark done"
                                } else {
                                    null
                                },
                                onSecondaryAction = {
                                    val next = !futoConfirmedDone
                                    settingsStore.setFutoConfirmedDone(next)
                                    futoConfirmedDone = next
                                },
                            )

                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                            SetupRow(
                                title = "Floating dictation bubble",
                                subtitle = if (floatingBubbleEnabled) {
                                    "Active · tap to lock, hold for push-to-talk (slide up to lock, inward to cancel), drag down to snooze"
                                } else {
                                    "Optional · dictate across apps without switching keyboards"
                                },
                                status = if (floatingBubbleEnabled) SetupStatus.Ready else SetupStatus.Optional,
                                actionLabel = if (floatingBubbleEnabled) "Manage" else "Enable",
                                actionDescription = "Open Android Accessibility settings for Whisrs Floating Bubble",
                                onAction = {
                                    if (!floatingBubbleEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        showRestrictedGuide = true
                                    } else {
                                        FutoIntegration.openAccessibilitySettings(context)
                                    }
                                },
                            )

                            if (showRestrictedGuide && !floatingBubbleEnabled) {
                                RestrictedSettingsHelperCard(
                                    onOpenAppInfo = { FutoIntegration.openAppInfoSettings(context) },
                                    onOpenAccessibility = {
                                        showRestrictedGuide = false
                                        FutoIntegration.openAccessibilitySettings(context)
                                    },
                                    onDismiss = { showRestrictedGuide = false },
                                )
                            }

                            if (floatingBubbleEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !notifGranted) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                SetupRow(
                                    title = "Recording status notification",
                                    subtitle = "Optional · shows Finish & Cancel controls in your shade while dictating",
                                    status = SetupStatus.Optional,
                                    actionLabel = "Allow",
                                    actionDescription = "Allow recording status notification",
                                    onAction = {
                                        notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    },
                                )
                            }
                        }
                    }

                    // ── Server ───────────────────────────────────────────────
                    SettingsSectionCard(title = "Server") {
                        val urlError = validationError?.takeIf { it.field == ValidationField.Url }
                        val modelError = validationError?.takeIf { it.field == ValidationField.Model }
                        val showEmulatorWarning = isEmulatorDefaultUrl(urlText)
                        val showCleartextWarning = urlError == null && isCleartextPotentiallyBlocked(urlText)

                        OutlinedTextField(
                            value = urlText,
                            onValueChange = {
                                urlText = it
                                if (validationError?.field == ValidationField.Url) validationError = null
                                cancelActiveProbe()
                            },
                            label = { Text("Realtime WebSocket URL") },
                            placeholder = { Text("wss://host.your-tailnet.ts.net/realtime") },
                            singleLine = true,
                            isError = urlError != null,
                            supportingText = when {
                                urlError != null -> ({ Text(urlError.message) })
                                showEmulatorWarning -> ({
                                    Text("10.0.2.2 only works on an emulator — enter your LAN or VPN host.")
                                })
                                showCleartextWarning -> ({
                                    Text("Android may block plain ws:// to this host. Prefer wss:// or a *.ts.net address.")
                                })
                                else -> null
                            },
                            textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Uri,
                                autoCorrectEnabled = false,
                                imeAction = ImeAction.Next,
                            ),
                            keyboardActions = KeyboardActions(
                                onNext = { focusManager.moveFocus(FocusDirection.Down) },
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )

                        OutlinedTextField(
                            value = modelText,
                            onValueChange = {
                                modelText = it
                                if (validationError?.field == ValidationField.Model) validationError = null
                                cancelActiveProbe()
                            },
                            label = { Text("Model") },
                            placeholder = { Text("lfm3-audio-tidy") },
                            singleLine = true,
                            isError = modelError != null,
                            supportingText = if (modelError != null) {
                                { Text(modelError.message) }
                            } else {
                                { Text("Any model ID your server accepts") }
                            },
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Ascii,
                                autoCorrectEnabled = false,
                                imeAction = ImeAction.Done,
                            ),
                            keyboardActions = KeyboardActions(
                                onDone = { focusManager.clearFocus() },
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )

                        val modelPresets = remember(recentModels) {
                            (KNOWN_MODELS + recentModels).distinct()
                        }
                        if (modelPresets.isNotEmpty()) {
                            Text(
                                text = "Presets",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                for (preset in modelPresets) {
                                    val selected = modelText.trim() == preset
                                    FilterChip(
                                        selected = selected,
                                        onClick = {
                                            modelText = preset
                                            if (validationError?.field == ValidationField.Model) validationError = null
                                            cancelActiveProbe()
                                        },
                                        leadingIcon = if (selected) {
                                            {
                                                Icon(
                                                    imageVector = Icons.Rounded.Check,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(16.dp),
                                                )
                                            }
                                        } else {
                                            null
                                        },
                                        label = { Text(preset) },
                                    )
                                }
                            }
                        }

                        val isProbing = probeState is ProbeUiState.Probing
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                enabled = isServerDirty,
                                onClick = {
                                    cancelActiveProbe()
                                    if (commitServerSettings() != null) {
                                        focusManager.clearFocus()
                                        scope.launch { snackbarHostState.showSnackbar("Server settings saved") }
                                    }
                                },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text("Save")
                            }

                            if (isProbing) {
                                OutlinedButton(
                                    onClick = { cancelActiveProbe(ProbeUiState.Cancelled) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text("Cancel test")
                                }
                            } else {
                                OutlinedButton(
                                    onClick = {
                                        val candidate = ServerSettings(
                                            url = urlText,
                                            model = modelText,
                                            autoStopSilenceMs = autoStopMs,
                                        )
                                        when (val checked = validateSettings(candidate)) {
                                            is ValidationResult.Invalid -> {
                                                validationError = checked
                                            }
                                            is ValidationResult.Valid -> {
                                                validationError = null
                                                val target = checked.normalized
                                                cancelActiveProbe(ProbeUiState.Probing(target.url, target.model))
                                                val launched = scope.launch {
                                                    try {
                                                        when (val res = probeClient.probeConnection(target)) {
                                                            is RealtimeWebSocketClient.ProbeResult.Connected -> {
                                                                if (urlText.trim() == target.url && modelText.trim() == target.model) {
                                                                    probeState = ProbeUiState.Succeeded(
                                                                        latencyMs = res.latencyMs,
                                                                        model = res.model,
                                                                        testedUrl = target.url,
                                                                    )
                                                                    if (target.url == savedSettings.url && target.model == savedSettings.model) {
                                                                        settingsStore.markServerVerifiedOnce()
                                                                        serverVerifiedOnce = true
                                                                    }
                                                                }
                                                            }
                                                            is RealtimeWebSocketClient.ProbeResult.Failed -> {
                                                                if (urlText.trim() == target.url && modelText.trim() == target.model) {
                                                                    probeState = ProbeUiState.Failed(res.message)
                                                                }
                                                            }
                                                        }
                                                    } finally {
                                                        if (probeJob == coroutineContext[Job]) {
                                                            probeJob = null
                                                        }
                                                    }
                                                }
                                                probeJob = launched
                                            }
                                        }
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text("Test connection")
                                }
                            }

                            if (isServerDirty) {
                                TextButton(
                                    onClick = {
                                        cancelActiveProbe()
                                        urlText = savedSettings.url
                                        modelText = savedSettings.model
                                        validationError = null
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text("Discard")
                                }
                            }
                        }

                        if (probeState !is ProbeUiState.Idle && probeState !is ProbeUiState.Probing) {
                            ProbeResultChip(
                                state = probeState,
                                showSaveAndApply = probeState is ProbeUiState.Succeeded && isServerDirty,
                                onSaveAndApply = {
                                    if (commitServerSettings() != null) {
                                        settingsStore.markServerVerifiedOnce()
                                        serverVerifiedOnce = true
                                        scope.launch { snackbarHostState.showSnackbar("Server settings saved") }
                                    }
                                },
                            )
                        }
                    }

                    // ── Dictation & Bubble Appearance ────────────────────────
                    val config = LocalConfiguration.current
                    val useWrappedChips = config.fontScale >= 1.2f || config.screenWidthDp < 360

                    SettingsSectionCard(title = "Dictation") {
                        Text(
                            text = "Voice keyboard auto-stop after silence",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "Applies to the Voice Keyboard only; Floating Bubble always waits for confirm.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (useWrappedChips) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                for (preset in AUTO_STOP_PRESETS) {
                                    val selected = autoStopMs == preset.ms
                                    FilterChip(
                                        selected = selected,
                                        onClick = {
                                            autoStopMs = preset.ms
                                            savedSettings = savedSettings.copy(autoStopSilenceMs = preset.ms)
                                            settingsStore.saveAutoStopSilenceMs(preset.ms)
                                        },
                                        leadingIcon = if (selected) {
                                            {
                                                Icon(
                                                    imageVector = Icons.Rounded.Check,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(16.dp),
                                                )
                                            }
                                        } else {
                                            null
                                        },
                                        label = { Text(preset.label) },
                                    )
                                }
                            }
                        } else {
                            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                                AUTO_STOP_PRESETS.forEachIndexed { index, preset ->
                                    SegmentedButton(
                                        selected = autoStopMs == preset.ms,
                                        onClick = {
                                            autoStopMs = preset.ms
                                            savedSettings = savedSettings.copy(autoStopSilenceMs = preset.ms)
                                            settingsStore.saveAutoStopSilenceMs(preset.ms)
                                        },
                                        icon = {},
                                        shape = SegmentedButtonDefaults.itemShape(
                                            index = index,
                                            count = AUTO_STOP_PRESETS.size,
                                        ),
                                    ) {
                                        Text(preset.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                        Text(
                            text = "Floating bubble appearance",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        if (useWrappedChips) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                for (sizeOption in BubbleSize.entries) {
                                    val selected = bubbleAppearance.size == sizeOption
                                    FilterChip(
                                        selected = selected,
                                        onClick = {
                                            bubbleAppearance = bubbleAppearance.copy(size = sizeOption)
                                            settingsStore.saveBubbleAppearance(
                                                idleOpacity = bubbleAppearance.idleOpacity,
                                                size = sizeOption,
                                                showLivePreview = bubbleAppearance.showLivePreview,
                                            )
                                        },
                                        leadingIcon = if (selected) {
                                            {
                                                Icon(
                                                    imageVector = Icons.Rounded.Check,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(16.dp),
                                                )
                                            }
                                        } else {
                                            null
                                        },
                                        label = { Text(sizeOption.label) },
                                    )
                                }
                            }
                        } else {
                            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                                BubbleSize.entries.forEachIndexed { index, sizeOption ->
                                    val selected = bubbleAppearance.size == sizeOption
                                    SegmentedButton(
                                        selected = selected,
                                        onClick = {
                                            bubbleAppearance = bubbleAppearance.copy(size = sizeOption)
                                            settingsStore.saveBubbleAppearance(
                                                idleOpacity = bubbleAppearance.idleOpacity,
                                                size = sizeOption,
                                                showLivePreview = bubbleAppearance.showLivePreview,
                                            )
                                        },
                                        icon = {},
                                        shape = SegmentedButtonDefaults.itemShape(
                                            index = index,
                                            count = BubbleSize.entries.size,
                                        ),
                                    ) {
                                        Text(sizeOption.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }

                        val opacityPct = (idleOpacitySlider * 100f).roundToInt()
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "Resting opacity",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = "$opacityPct%",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        Slider(
                            value = idleOpacitySlider,
                            onValueChange = { idleOpacitySlider = it },
                            onValueChangeFinished = {
                                bubbleAppearance = bubbleAppearance.copy(idleOpacity = idleOpacitySlider)
                                settingsStore.saveBubbleAppearance(
                                    idleOpacity = idleOpacitySlider,
                                    size = bubbleAppearance.size,
                                    showLivePreview = bubbleAppearance.showLivePreview,
                                )
                            },
                            valueRange = BubbleAppearancePrefs.MIN_IDLE_OPACITY..BubbleAppearancePrefs.MAX_IDLE_OPACITY,
                            modifier = Modifier.semantics {
                                contentDescription = "Resting opacity"
                                stateDescription = "$opacityPct percent"
                            },
                        )

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .toggleable(
                                    value = bubbleAppearance.showLivePreview,
                                    role = Role.Switch,
                                    onValueChange = { next ->
                                        bubbleAppearance = bubbleAppearance.copy(showLivePreview = next)
                                        settingsStore.saveBubbleAppearance(
                                            idleOpacity = bubbleAppearance.idleOpacity,
                                            size = bubbleAppearance.size,
                                            showLivePreview = next,
                                        )
                                    },
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Live preview chip while recording",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = "Show recent transcribed words above the floating pill",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = bubbleAppearance.showLivePreview,
                                onCheckedChange = null,
                            )
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                        Text(
                            text = "On-device history retention",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            for (option in HistoryRetention.entries) {
                                val selected = historyRetention == option
                                FilterChip(
                                    selected = selected,
                                    onClick = {
                                        historyRetention = option
                                        settingsStore.saveHistoryRetention(option)
                                        historyEntries = historyStore.load(option)
                                    },
                                    leadingIcon = if (selected) {
                                        {
                                            Icon(
                                                imageVector = Icons.Rounded.Check,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                    } else {
                                        null
                                    },
                                    label = { Text(option.label) },
                                )
                            }
                        }
                    }

                    // ── Bubble Snooze Targets (3 configurable & reorderable slots) ──
                    SnoozeTargetsCard(
                        slots = bubbleAppearance.snoozeSlots,
                        onUpdateSlots = { updated ->
                            bubbleAppearance = bubbleAppearance.copy(snoozeSlots = updated)
                            settingsStore.saveSnoozeSlots(updated)
                        },
                    )

                    // ── Try Dictation Scratchpad ─────────────────────────────
                    SettingsSectionCard(
                        title = "Try dictation",
                        trailing = if (scratchpad.isNotEmpty()) {
                            {
                                TextButton(onClick = { scratchpad = "" }) {
                                    Text("Clear")
                                }
                            }
                        } else {
                            null
                        },
                    ) {
                        OutlinedTextField(
                            value = scratchpad,
                            onValueChange = { scratchpad = it },
                            placeholder = {
                                Text("Tap here, then tap FUTO's mic key or the floating bubble")
                            },
                            minLines = 3,
                            maxLines = 6,
                            modifier = Modifier
                                .fillMaxWidth()
                                .onFocusChanged { focusState ->
                                    DictationCoordinator.setScratchpadFocused(focusState.isFocused)
                                },
                        )
                    }

                    Spacer(Modifier.height(12.dp))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HistoryTabContent(
    scrollState: androidx.compose.foundation.ScrollState,
    bubbleSnoozed: Boolean,
    snoozeRemainingMs: Long,
    coreSetupComplete: Boolean,
    historyRetention: HistoryRetention,
    entries: List<DictationHistoryEntry>,
    nowMs: Long,
    query: String,
    statusFilter: HistoryStatus?,
    onQueryChange: (String) -> Unit,
    onStatusFilterChange: (HistoryStatus?) -> Unit,
    onWakeSnooze: () -> Unit,
    onOpenSetup: () -> Unit,
    onOpenSettings: () -> Unit,
    onEnableDefaultRetention: () -> Unit,
    onCopyEntry: (DictationHistoryEntry) -> Unit,
    onShareEntry: (DictationHistoryEntry) -> Unit,
    onDeleteEntry: (DictationHistoryEntry) -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val trimmedQuery = query.trim().lowercase()
    val filteredEntries = remember(entries, trimmedQuery, statusFilter) {
        entries.filter { entry ->
            val statusMatches = statusFilter == null || entry.status == statusFilter
            val queryMatches = trimmedQuery.isEmpty() || entry.text.lowercase().contains(trimmedQuery)
            statusMatches && queryMatches
        }
    }

    Column(
        modifier = Modifier
            .widthIn(max = 600.dp)
            .fillMaxWidth()
            .verticalScroll(scrollState)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (bubbleSnoozed) {
            SnoozeActiveBanner(
                remainingMs = snoozeRemainingMs,
                onWake = onWakeSnooze,
            )
        }

        if (!coreSetupComplete) {
            Surface(
                onClick = onOpenSetup,
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Info,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Finish setup",
                            style = MaterialTheme.typography.labelLarge,
                        )
                        Text(
                            text = "Grant microphone access or enable Whisrs Voice to start dictating.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Text(
                        text = "Open",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }

        if (historyRetention == HistoryRetention.Off) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "On-device history is off",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "Enable local retention to keep delivered, copied, and recovered transcripts on this phone so spoken text is never lost.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = onEnableDefaultRetention,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Keep for 7 days")
                        }
                        OutlinedButton(
                            onClick = onOpenSettings,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Settings")
                        }
                    }
                }
            }
        } else if (entries.isEmpty()) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_mic),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(28.dp),
                    )
                    Text(
                        text = "No dictations yet",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "Dictate anywhere with FUTO's microphone key or the floating bubble. Completed, copied, and recovered transcripts appear here for ${historyRetention.label.lowercase()}.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(
                        onClick = onOpenSettings,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Open Settings & Scratchpad")
                    }
                }
            }
        } else {
            OutlinedTextField(
                value = query,
                onValueChange = onQueryChange,
                placeholder = { Text("Search dictations…") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                leadingIcon = {
                    Icon(
                        painter = painterResource(R.drawable.ic_search),
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                },
                trailingIcon = if (query.isNotEmpty()) {
                    {
                        IconButton(onClick = { onQueryChange("") }) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Clear search",
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                } else {
                    null
                },
                modifier = Modifier.fillMaxWidth(),
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                FilterChip(
                    selected = statusFilter == null,
                    onClick = { onStatusFilterChange(null) },
                    label = { Text("All (${entries.size})") },
                )
                for (status in HistoryStatus.entries) {
                    val count = entries.count { it.status == status }
                    if (count > 0 || statusFilter == status) {
                        FilterChip(
                            selected = statusFilter == status,
                            onClick = {
                                onStatusFilterChange(if (statusFilter == status) null else status)
                            },
                            label = { Text("${status.label} ($count)") },
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Kept on-device · ${historyRetention.label}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (filteredEntries.size != entries.size) {
                    Text(
                        text = "${filteredEntries.size} shown",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (filteredEntries.isEmpty()) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "No matching dictations",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        TextButton(
                            onClick = {
                                onQueryChange("")
                                onStatusFilterChange(null)
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("Reset filters")
                        }
                    }
                }
            } else {
                for (entry in filteredEntries) {
                    key(entry.id) {
                        HistoryEntryCard(
                            entry = entry,
                            nowMs = nowMs,
                            onCopy = { onCopyEntry(entry) },
                            onShare = { onShareEntry(entry) },
                            onDelete = { onDeleteEntry(entry) },
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun SnoozeTargetsCard(
    slots: List<SnoozeDuration>,
    onUpdateSlots: (List<SnoozeDuration>) -> Unit,
) {
    val activeSlots = if (slots.size == SnoozeDuration.SLOT_COUNT) slots else SnoozeDuration.DEFAULT_SLOTS
    val isDefault = activeSlots == SnoozeDuration.DEFAULT_SLOTS
    val largeFont = LocalConfiguration.current.fontScale >= 1.2f

    SettingsSectionCard(
        title = "Bubble snooze targets",
        trailing = if (!isDefault) {
            {
                TextButton(onClick = { onUpdateSlots(SnoozeDuration.DEFAULT_SLOTS) }) {
                    Text("Reset")
                }
            }
        } else {
            null
        },
    ) {
        Text(
            text = "Drag the floating bubble to the bottom edge to snooze it using any of these three targets. The first target is also used by the Quick Settings tile.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // Compact decorative preview of the 3 bottom drop targets (hidden from TalkBack since the
        // interactive rows directly below announce each target and its configured duration).
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clearAndSetSemantics {},
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            activeSlots.forEach { duration ->
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.weight(1f),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_snooze),
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = duration.shortLabel,
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        activeSlots.forEachIndexed { index, duration ->
            if (index > 0) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
            var menuExpanded by remember { mutableStateOf(false) }
            val slotLabel = SNOOZE_SLOT_LABELS.getOrElse(index) { "Target ${index + 1}" }

            val controls: @Composable () -> Unit = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box {
                        OutlinedButton(
                            onClick = { menuExpanded = true },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .semantics {
                                    contentDescription = "Change $slotLabel duration, currently ${duration.fullLabel}"
                                },
                        ) {
                            Text(duration.shortLabel)
                        }
                        DropdownMenu(
                            expanded = menuExpanded,
                            onDismissRequest = { menuExpanded = false },
                        ) {
                            for (option in SnoozeDuration.entries) {
                                DropdownMenuItem(
                                    text = { Text("${option.fullLabel} (${option.shortLabel})") },
                                    leadingIcon = if (option == duration) {
                                        {
                                            Icon(
                                                imageVector = Icons.Rounded.Check,
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                    } else {
                                        null
                                    },
                                    onClick = {
                                        menuExpanded = false
                                        val updated = activeSlots.toMutableList()
                                        updated[index] = option
                                        onUpdateSlots(updated)
                                    },
                                )
                            }
                        }
                    }

                    IconButton(
                        enabled = index > 0,
                        onClick = {
                            val updated = activeSlots.toMutableList()
                            val tmp = updated[index - 1]
                            updated[index - 1] = updated[index]
                            updated[index] = tmp
                            onUpdateSlots(updated)
                        },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_arrow_up),
                            contentDescription = "Move $slotLabel earlier",
                            modifier = Modifier.size(20.dp),
                        )
                    }

                    IconButton(
                        enabled = index < activeSlots.lastIndex,
                        onClick = {
                            val updated = activeSlots.toMutableList()
                            val tmp = updated[index + 1]
                            updated[index + 1] = updated[index]
                            updated[index] = tmp
                            onUpdateSlots(updated)
                        },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_arrow_down),
                            contentDescription = "Move $slotLabel later",
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }

            if (largeFont) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = slotLabel,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = duration.fullLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    controls()
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = slotLabel,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = duration.fullLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    controls()
                }
            }
        }
    }
}

@Composable
private fun SettingsSectionCard(
    title: String,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .semantics { heading() },
                )
                trailing?.invoke()
            }
            content()
        }
    }
}

@Composable
private fun CollapsedReadinessBar(
    imeEnabled: Boolean,
    bubbleEnabled: Boolean,
    onExpand: () -> Unit,
) {
    val activeSurfaces = buildList {
        if (imeEnabled) add("Voice keyboard")
        if (bubbleEnabled) add("Floating bubble")
    }.joinToString(" & ")

    Surface(
        onClick = onExpand,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = "Setup ready",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Ready to dictate",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = activeSurfaces,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = "Setup",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun SnoozeActiveBanner(
    remainingMs: Long,
    onWake: () -> Unit,
) {
    val remainingLabel = formatSnoozeRemaining(remainingMs)
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_snooze),
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Floating bubble snoozed",
                    style = MaterialTheme.typography.labelLarge,
                )
                Text(
                    text = "Resumes automatically in $remainingLabel",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            OutlinedButton(
                onClick = onWake,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Wake now")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RestrictedSettingsHelperCard(
    onOpenAppInfo: () -> Unit,
    onOpenAccessibility: () -> Unit,
    onDismiss: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Android 13+ sideloaded APK steps",
                style = MaterialTheme.typography.labelLarge,
            )
            Text(
                text = "1. Tap Open App Info, open the top-right menu, and select Allow restricted settings.\n" +
                    "2. Tap Open Accessibility, choose Downloaded apps, and turn on Whisrs Floating Bubble.",
                style = MaterialTheme.typography.bodySmall,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onOpenAppInfo,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("1. Open App Info")
                }
                OutlinedButton(
                    onClick = onOpenAccessibility,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("2. Open Accessibility")
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Close")
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProbeResultChip(
    state: ProbeUiState,
    showSaveAndApply: Boolean,
    onSaveAndApply: () -> Unit,
) {
    val containerColor = when (state) {
        is ProbeUiState.Succeeded -> MaterialTheme.colorScheme.primaryContainer
        is ProbeUiState.Failed -> MaterialTheme.colorScheme.errorContainer
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val contentColor = when (state) {
        is ProbeUiState.Succeeded -> MaterialTheme.colorScheme.onPrimaryContainer
        is ProbeUiState.Failed -> MaterialTheme.colorScheme.onErrorContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val message = when (state) {
        is ProbeUiState.Succeeded -> "Connected in ${state.latencyMs} ms · ${state.model}"
        is ProbeUiState.Failed -> state.message
        is ProbeUiState.Cancelled -> "Connection test cancelled"
        else -> return
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = containerColor,
        contentColor = contentColor,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.semantics(mergeDescendants = true) {
                    liveRegion = LiveRegionMode.Polite
                },
            ) {
                when (state) {
                    is ProbeUiState.Succeeded -> Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = "Connected",
                        modifier = Modifier.size(18.dp),
                    )
                    is ProbeUiState.Failed -> Icon(
                        painter = painterResource(R.drawable.ic_warning),
                        contentDescription = "Connection failed",
                        modifier = Modifier.size(18.dp),
                    )
                    else -> Icon(
                        imageVector = Icons.Rounded.Info,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f),
                )
            }
            if (showSaveAndApply) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onSaveAndApply,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Save & apply")
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SetupRow(
    title: String,
    subtitle: String,
    status: SetupStatus,
    actionLabel: String?,
    actionDescription: String,
    onAction: () -> Unit,
    secondaryActionLabel: String? = null,
    onSecondaryAction: (() -> Unit)? = null,
) {
    val largeFont = LocalConfiguration.current.fontScale >= 1.2f
    val statusDescription = when (status) {
        SetupStatus.Ready -> "Completed"
        SetupStatus.Pending -> "Required"
        SetupStatus.Optional -> "Optional"
    }

    val statusIcon: @Composable () -> Unit = {
        when (status) {
            SetupStatus.Ready -> Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = statusDescription,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp),
            )
            SetupStatus.Pending -> Icon(
                painter = painterResource(R.drawable.ic_circle_outline),
                contentDescription = statusDescription,
                tint = MaterialTheme.colorScheme.outline,
                modifier = Modifier.size(22.dp),
            )
            SetupStatus.Optional -> Icon(
                imageVector = Icons.Rounded.Info,
                contentDescription = statusDescription,
                tint = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.size(22.dp),
            )
        }
    }

    val actions: @Composable () -> Unit = {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (actionLabel != null) {
                OutlinedButton(
                    onClick = onAction,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .semantics { contentDescription = actionDescription },
                ) {
                    Text(actionLabel)
                }
            }
            if (secondaryActionLabel != null && onSecondaryAction != null) {
                TextButton(
                    onClick = onSecondaryAction,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(secondaryActionLabel)
                }
            }
        }
    }

    if (largeFont) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                statusIcon()
                Column(modifier = Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (actionLabel != null || secondaryActionLabel != null) {
                actions()
            }
        }
    } else {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                statusIcon()
                Column(modifier = Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (actionLabel != null && secondaryActionLabel == null) {
                    OutlinedButton(
                        onClick = onAction,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .semantics { contentDescription = actionDescription },
                    ) {
                        Text(actionLabel)
                    }
                }
            }
            if (secondaryActionLabel != null) {
                actions()
            }
        }
    }
}

@Composable
private fun HistoryEntryCard(
    entry: DictationHistoryEntry,
    nowMs: Long,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
) {
    var expanded by rememberSaveable(entry.id) { mutableStateOf(false) }
    var isTruncated by remember(entry.id) { mutableStateOf(false) }
    val timeLabel = remember(entry.timestampMs, nowMs) {
        DateUtils.getRelativeTimeSpanString(
            entry.timestampMs,
            nowMs,
            DateUtils.MINUTE_IN_MILLIS,
            DateUtils.FORMAT_ABBREV_RELATIVE,
        ).toString()
    }
    val surfaceLabel = when (entry.surface) {
        DictationSurface.FloatingBubble -> "Bubble"
        DictationSurface.VoiceIme -> "Keyboard"
    }
    val wordCount = remember(entry.text) { countWords(entry.text) }
    val statusContainer = when (entry.status) {
        HistoryStatus.Discarded -> MaterialTheme.colorScheme.errorContainer
        HistoryStatus.Salvaged -> MaterialTheme.colorScheme.secondaryContainer
        HistoryStatus.Copied -> MaterialTheme.colorScheme.secondaryContainer
        HistoryStatus.Delivered -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val statusContent = when (entry.status) {
        HistoryStatus.Discarded -> MaterialTheme.colorScheme.onErrorContainer
        HistoryStatus.Salvaged -> MaterialTheme.colorScheme.onSecondaryContainer
        HistoryStatus.Copied -> MaterialTheme.colorScheme.onSecondaryContainer
        HistoryStatus.Delivered -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    val canToggleExpand = isTruncated || expanded
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (canToggleExpand) {
                    Modifier.clickable(
                        onClickLabel = if (expanded) "Collapse transcript" else "Expand transcript",
                    ) {
                        expanded = !expanded
                    }
                } else {
                    Modifier
                },
            ),
    ) {
        Column(
            modifier = Modifier.padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "$timeLabel · $surfaceLabel · ${wordCount}w",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = statusContainer,
                    contentColor = statusContent,
                ) {
                    Text(
                        text = entry.status.label,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }

            Text(
                text = entry.text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = if (expanded) Int.MAX_VALUE else 4,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { result ->
                    if (!expanded) {
                        isTruncated = result.hasVisualOverflow
                    }
                },
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                TextButton(
                    onClick = onCopy,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_copy),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Copy")
                }
                TextButton(
                    onClick = onShare,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_share),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Share")
                }
                Spacer(Modifier.weight(1f))
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Delete history entry",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

private fun hasMicPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED

private fun hasNotificationPermission(context: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED
