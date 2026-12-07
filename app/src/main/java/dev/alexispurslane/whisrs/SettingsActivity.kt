package dev.alexispurslane.whisrs

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.alexispurslane.whisrs.core.KNOWN_MODELS
import dev.alexispurslane.whisrs.core.ServerSettings
import dev.alexispurslane.whisrs.core.ValidationResult
import dev.alexispurslane.whisrs.core.validateSettings
import kotlinx.coroutines.launch

class SettingsActivity : ComponentActivity() {

    private lateinit var settingsStore: SettingsStore
    private lateinit var wsClient: RealtimeWebSocketClient

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        settingsStore = SettingsStore(this)
        wsClient = RealtimeWebSocketClient()

        setContent {
            WhisrsTheme {
                SettingsScreen(
                    initial = settingsStore.load(),
                    onSave = { settingsStore.save(it) },
                    onProbe = { wsClient.probeConnection(it) },
                )
            }
        }
    }
}

private data class TimeoutPreset(val label: String, val ms: Long)

private val TIMEOUT_PRESETS = listOf(
    TimeoutPreset("Manual", 0L),
    TimeoutPreset("2.5 s", 2500L),
    TimeoutPreset("4 s", 4000L),
    TimeoutPreset("6 s", 6000L),
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun SettingsScreen(
    initial: ServerSettings,
    onSave: (ServerSettings) -> Unit,
    onProbe: suspend (ServerSettings) -> RealtimeWebSocketClient.ProbeResult,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    var micGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var imeEnabled by remember { mutableStateOf(FutoIntegration.isWhisrsImeEnabled(context)) }
    var futoInstalled by remember { mutableStateOf(FutoIntegration.findInstalledFutoPackage(context) != null) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                micGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                    PackageManager.PERMISSION_GRANTED
                imeEnabled = FutoIntegration.isWhisrsImeEnabled(context)
                futoInstalled = FutoIntegration.findInstalledFutoPackage(context) != null
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted -> micGranted = granted }

    var urlText by remember { mutableStateOf(initial.url) }
    var modelText by remember { mutableStateOf(initial.model) }
    var autoStopMs by remember { mutableLongStateOf(initial.autoStopSilenceMs) }
    var validationError by remember { mutableStateOf<String?>(null) }
    var savedNotice by remember { mutableStateOf<String?>(null) }
    var probing by remember { mutableStateOf(false) }
    var probeStatus by remember { mutableStateOf<String?>(null) }
    var probeFailed by remember { mutableStateOf(false) }
    var futoNotice by remember { mutableStateOf<String?>(null) }
    var scratchpad by remember { mutableStateOf("") }

    fun validatedOrShowError(): ServerSettings? {
        return when (val result = validateSettings(ServerSettings(urlText, modelText, autoStopMs))) {
            is ValidationResult.Valid -> {
                validationError = null
                urlText = result.normalized.url
                modelText = result.normalized.model
                result.normalized
            }
            is ValidationResult.Invalid -> {
                validationError = result.message
                savedNotice = null
                null
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("Whisrs Voice") })
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Text(
                text = "Setup",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(8.dp))

            SetupRow(
                title = "Microphone access",
                subtitle = if (micGranted) "Granted" else "Required to stream 16 kHz audio",
                done = micGranted,
                actionLabel = "Grant",
                onAction = { micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            SetupRow(
                title = "Android keyboard list",
                subtitle = if (imeEnabled) "Whisrs Voice is enabled" else "Enable Whisrs Voice in On-screen keyboards",
                done = imeEnabled,
                actionLabel = "Enable",
                onAction = { FutoIntegration.openAndroidKeyboardSettings(context) },
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            SetupRow(
                title = "FUTO Keyboard voice input",
                subtitle = futoNotice ?: if (futoInstalled) {
                    "Select Whisrs Voice as FUTO Keyboard's external voice backend"
                } else {
                    "In FUTO Keyboard: Settings -> Voice Input -> Whisrs Voice"
                },
                done = false,
                actionLabel = if (futoInstalled) "Set in FUTO" else null,
                onAction = {
                    val opened = FutoIntegration.openFutoVoiceSwitchPopup(context)
                    if (!opened) {
                        futoNotice = "Open FUTO Keyboard -> Settings -> Voice Input -> Whisrs Voice"
                    }
                },
            )

            Spacer(Modifier.height(24.dp))
            Text(
                text = "Server",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(10.dp))

            OutlinedTextField(
                value = urlText,
                onValueChange = {
                    urlText = it
                    validationError = null
                    savedNotice = null
                },
                label = { Text("Realtime WebSocket URL") },
                maxLines = 2,
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(14.dp))
            Text(
                text = "Model",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(6.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (model in KNOWN_MODELS) {
                    FilterChip(
                        selected = modelText.trim() == model,
                        onClick = {
                            modelText = model
                            validationError = null
                            savedNotice = null
                        },
                        label = { Text(model) },
                    )
                }
            }

            Spacer(Modifier.height(14.dp))
            Text(
                text = "Auto-stop after silence",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(6.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (preset in TIMEOUT_PRESETS) {
                    FilterChip(
                        selected = autoStopMs == preset.ms,
                        onClick = {
                            autoStopMs = preset.ms
                            validationError = null
                            savedNotice = null
                        },
                        label = { Text(preset.label) },
                    )
                }
            }

            validationError?.let { err ->
                Spacer(Modifier.height(8.dp))
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            Spacer(Modifier.height(14.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = {
                        val valid = validatedOrShowError() ?: return@Button
                        onSave(valid)
                        savedNotice = "Saved."
                    },
                ) {
                    Text("Save settings")
                }

                OutlinedButton(
                    enabled = !probing,
                    onClick = {
                        val valid = validatedOrShowError() ?: return@OutlinedButton
                        onSave(valid)
                        probing = true
                        probeStatus = null
                        probeFailed = false
                        scope.launch {
                            when (val result = onProbe(valid)) {
                                is RealtimeWebSocketClient.ProbeResult.Connected -> {
                                    probeStatus = "Connected in ${result.latencyMs} ms · ${result.model}"
                                    probeFailed = false
                                }
                                is RealtimeWebSocketClient.ProbeResult.Failed -> {
                                    probeStatus = result.message
                                    probeFailed = true
                                }
                            }
                            probing = false
                        }
                    },
                ) {
                    if (probing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    Text("Test connection")
                }
            }

            savedNotice?.let { notice ->
                Spacer(Modifier.height(8.dp))
                Text(
                    text = notice,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            probeStatus?.let { status ->
                Spacer(Modifier.height(8.dp))
                Text(
                    text = status,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (probeFailed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                )
            }

            Spacer(Modifier.height(24.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(Modifier.height(16.dp))

            Text(
                text = "Try dictation",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = scratchpad,
                onValueChange = { scratchpad = it },
                placeholder = { Text("Tap here and trigger Whisrs Voice to test") },
                minLines = 3,
                maxLines = 6,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(40.dp))
        }
    }
}

@Composable
private fun SetupRow(
    title: String,
    subtitle: String,
    done: Boolean,
    actionLabel: String?,
    onAction: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
        ) {
            if (done) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = "Completed",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
            } else {
                Icon(
                    painter = painterResource(R.drawable.ic_circle_outline),
                    contentDescription = "Pending",
                    tint = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (actionLabel != null && !done) {
            OutlinedButton(onClick = onAction) {
                Text(actionLabel)
            }
        }
    }
}
