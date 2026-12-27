package com.example.eventtracker

import android.app.Activity
import android.app.RemoteInput
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.PositionIndicator
import androidx.wear.compose.material.Scaffold
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeText
import androidx.wear.compose.material.ToggleChip
import androidx.wear.compose.material.ToggleChipDefaults
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController
import androidx.wear.input.RemoteInputIntentHelper
import androidx.wear.tiles.TileService
import com.example.eventtracker.data.EventRepository
import com.example.eventtracker.data.RecordResult
import com.example.eventtracker.data.TrackedEvent
import com.example.eventtracker.data.TrackerSettings
import com.example.eventtracker.sync.ExportResult
import com.example.eventtracker.sync.SheetsExporter
import com.example.eventtracker.sync.SyncWorker
import com.example.eventtracker.tile.EventTrackerTileService
import com.example.eventtracker.ui.HapticHelper
import com.example.eventtracker.ui.PhoneConfigServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val repository = EventRepository.getInstance(applicationContext)
        applyConfigIntent(intent, repository)
        setContent {
            MaterialTheme {
                EventTrackerApp(repository = repository)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyConfigIntent(intent, EventRepository.getInstance(applicationContext))
    }

    override fun onResume() {
        super.onResume()
        EventRepository.getInstance(applicationContext).refreshFromDisk()
    }

    private fun applyConfigIntent(intent: Intent?, repository: EventRepository) {
        if (intent == null) return
        val hasUrl = intent.hasExtra(EXTRA_SCRIPT_URL)
        val hasSecret = intent.hasExtra(EXTRA_SECRET_TOKEN)
        val hasLabel = intent.hasExtra(EXTRA_DEFAULT_LABEL)
        val hasAutoSync = intent.hasExtra(EXTRA_AUTO_SYNC)
        if (!hasUrl && !hasSecret && !hasLabel && !hasAutoSync) return

        val current = repository.settings.value
        val updated = TrackerSettings(
            scriptUrl = if (hasUrl) intent.getStringExtra(EXTRA_SCRIPT_URL).orEmpty() else current.scriptUrl,
            secretToken = if (hasSecret) intent.getStringExtra(EXTRA_SECRET_TOKEN).orEmpty() else current.secretToken,
            defaultLabel = if (hasLabel) intent.getStringExtra(EXTRA_DEFAULT_LABEL).orEmpty() else current.defaultLabel,
            autoSync = if (hasAutoSync) intent.getBooleanExtra(EXTRA_AUTO_SYNC, current.autoSync) else current.autoSync
        )
        repository.updateSettings(updated)
        Toast.makeText(this, "Sheet settings updated", Toast.LENGTH_SHORT).show()
    }

    companion object {
        const val EXTRA_SCRIPT_URL = "script_url"
        const val EXTRA_SECRET_TOKEN = "secret_token"
        const val EXTRA_DEFAULT_LABEL = "default_label"
        const val EXTRA_AUTO_SYNC = "auto_sync"
    }
}

@Composable
fun EventTrackerApp(repository: EventRepository) {
    val navController = rememberSwipeDismissableNavController()
    SwipeDismissableNavHost(
        navController = navController,
        startDestination = "home"
    ) {
        composable("home") {
            HomeScreen(
                repository = repository,
                onOpenSettings = { navController.navigate("settings") }
            )
        }
        composable("settings") {
            SettingsScreen(
                repository = repository,
                onSaved = { navController.popBackStack() }
            )
        }
    }
}

@Composable
fun HomeScreen(
    repository: EventRepository,
    onOpenSettings: () -> Unit
) {
    val context = LocalContext.current
    val events by repository.events.collectAsState()
    val settings by repository.settings.collectAsState()
    val listState = rememberScalingLazyListState()
    val scope = rememberCoroutineScope()

    var statusMessage by remember { mutableStateOf<String?>(null) }
    var isSyncing by remember { mutableStateOf(false) }
    var tapFeedback by remember { mutableStateOf("idle") }
    val logFocusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        runCatching { logFocusRequester.requestFocus() }
    }

    LaunchedEffect(tapFeedback) {
        if (tapFeedback != "idle") {
            delay(1_000L)
            tapFeedback = "idle"
        }
    }

    val pendingCount = events.count { !it.synced }

    Scaffold(
        timeText = { TimeText() },
        positionIndicator = { PositionIndicator(scalingLazyListState = listState) }
    ) {
        ScalingLazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
            state = listState,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            item {
                Text(
                    text = "Event Tracker",
                    style = MaterialTheme.typography.title3,
                    color = Color(0xFFA8C7FA),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
                )
            }

            if (statusMessage != null) {
                item {
                    Text(
                        text = statusMessage!!,
                        style = MaterialTheme.typography.caption2,
                        color = if (tapFeedback == "cooldown") Color(0xFFFDD663) else Color(0xFF81C995),
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
                    )
                }
            }

            item {
                val chipColors = when (tapFeedback) {
                    "recorded" -> ChipDefaults.chipColors(
                        backgroundColor = Color(0xFF81C995),
                        contentColor = Color(0xFF073B1A)
                    )
                    "cooldown" -> ChipDefaults.chipColors(
                        backgroundColor = Color(0xFFFDD663),
                        contentColor = Color(0xFF3E2800)
                    )
                    else -> ChipDefaults.primaryChipColors()
                }
                Chip(
                    onClick = {
                        when (val result = repository.tryRecordEvent()) {
                            is RecordResult.Recorded -> {
                                HapticHelper.vibrateRecorded(context)
                                tapFeedback = "recorded"
                                TileService.getUpdater(context)
                                    .requestUpdate(EventTrackerTileService::class.java)
                                if (settings.autoSync && settings.isConfigured) {
                                    SyncWorker.enqueue(context)
                                }
                                statusMessage = "Logged at ${result.event.shortTimeString()}"
                            }
                            is RecordResult.Cooldown -> {
                                tapFeedback = "cooldown"
                                statusMessage = "Cooldown (1s) — wait a moment"
                            }
                        }
                    },
                    label = {
                        Text(
                            when (tapFeedback) {
                                "recorded" -> "✓ Logged!"
                                "cooldown" -> "Wait 1s..."
                                else -> "Log Event Now"
                            }
                        )
                    },
                    secondaryLabel = { Text("Or tap the Tile widget") },
                    colors = chipColors,
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(logFocusRequester)
                        .focusable()
                )
            }

            item {
                Chip(
                    onClick = {
                        if (isSyncing) return@Chip
                        if (!settings.isConfigured) {
                            statusMessage = "Set Apps Script URL first"
                            onOpenSettings()
                            return@Chip
                        }
                        val pending = repository.getPendingEvents()
                        if (pending.isEmpty()) {
                            statusMessage = "All events already synced"
                            return@Chip
                        }
                        isSyncing = true
                        statusMessage = "Syncing ${pending.size}..."
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                SheetsExporter().exportEvents(
                                    scriptUrl = settings.scriptUrl,
                                    secretToken = settings.secretToken,
                                    events = pending
                                )
                            }
                            isSyncing = false
                            when (result) {
                                is ExportResult.Success -> {
                                    repository.markSynced(pending.map { it.id }.toSet())
                                    TileService.getUpdater(context)
                                        .requestUpdate(EventTrackerTileService::class.java)
                                    statusMessage = "Synced ${result.appended} to Sheet"
                                }
                                is ExportResult.Error -> {
                                    statusMessage = result.message
                                }
                            }
                        }
                    },
                    label = {
                        Text(
                            if (isSyncing) "Syncing..." else "Export to Sheet ($pendingCount)"
                        )
                    },
                    secondaryLabel = {
                        Text(
                            if (settings.isConfigured) "Apps Script ready" else "Tap to configure URL"
                        )
                    },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            item {
                Chip(
                    onClick = onOpenSettings,
                    label = { Text("Sheet Settings") },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            item {
                Text(
                    text = if (events.isEmpty()) "No events recorded" else "Recent (${events.size})",
                    style = MaterialTheme.typography.caption1,
                    color = Color(0xFFB0B8C4),
                    modifier = Modifier.padding(top = 8.dp, bottom = 2.dp)
                )
            }

            items(events, key = { it.id }) { event ->
                EventRow(
                    event = event,
                    onDelete = {
                        repository.deleteEvent(event.id)
                        TileService.getUpdater(context)
                            .requestUpdate(EventTrackerTileService::class.java)
                    }
                )
            }

            if (events.any { it.synced }) {
                item {
                    Chip(
                        onClick = {
                            repository.clearSynced()
                            TileService.getUpdater(context)
                                .requestUpdate(EventTrackerTileService::class.java)
                            statusMessage = "Cleared synced events"
                        },
                        label = { Text("Clear Synced") },
                        colors = ChipDefaults.secondaryChipColors(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun EventRow(
    event: TrackedEvent,
    onDelete: () -> Unit
) {
    Chip(
        onClick = onDelete,
        label = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = event.shortTimeString(),
                    fontWeight = FontWeight.Medium,
                    maxLines = 1
                )
                Text(
                    text = if (event.synced) "Synced" else "Pending",
                    fontSize = 11.sp,
                    color = if (event.synced) Color(0xFF81C995) else Color(0xFFFDD663),
                    maxLines = 1
                )
            }
        },
        secondaryLabel = {
            Text(
                text = "${event.label} • Tap to remove",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        },
        colors = ChipDefaults.secondaryChipColors(),
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
fun SettingsScreen(
    repository: EventRepository,
    onSaved: () -> Unit
) {
    val initial by repository.settings.collectAsState()
    var scriptUrl by remember(initial) { mutableStateOf(initial.scriptUrl) }
    var secretToken by remember(initial) { mutableStateOf(initial.secretToken) }
    var defaultLabel by remember(initial) { mutableStateOf(initial.defaultLabel) }
    var autoSync by remember(initial) { mutableStateOf(initial.autoSync) }

    var serverUrl by remember { mutableStateOf<String?>(null) }
    var serverStatus by remember { mutableStateOf<String?>(null) }

    val server = remember {
        PhoneConfigServer(
            currentSettings = {
                TrackerSettings(
                    scriptUrl = scriptUrl,
                    secretToken = secretToken,
                    defaultLabel = defaultLabel,
                    autoSync = autoSync
                )
            },
            onSaveSettings = { updated ->
                scriptUrl = updated.scriptUrl
                secretToken = updated.secretToken
                defaultLabel = updated.defaultLabel
                autoSync = updated.autoSync
                repository.updateSettings(updated)
                serverUrl = null
                serverStatus = "✓ Saved from phone!"
            }
        )
    }

    DisposableEffect(Unit) {
        onDispose {
            server.stop()
        }
    }

    val listState = rememberScalingLazyListState()

    Scaffold(
        timeText = { TimeText() },
        positionIndicator = { PositionIndicator(scalingLazyListState = listState) }
    ) {
        ScalingLazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
            state = listState,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            item {
                Text(
                    text = "Google Sheet Sync",
                    style = MaterialTheme.typography.title3,
                    color = Color(0xFFA8C7FA),
                    modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
                )
            }

            item {
                Chip(
                    onClick = {
                        if (serverUrl != null) {
                            server.stop()
                            serverUrl = null
                            serverStatus = null
                        } else {
                            val started = runCatching { server.start(8765) }.getOrNull()
                                ?: runCatching { server.start(0) }.getOrNull()
                            if (started != null) {
                                serverUrl = started
                                serverStatus = "Open in phone browser:"
                            } else {
                                serverStatus = "Connect watch to Wi-Fi first"
                            }
                        }
                    },
                    label = {
                        Text(
                            if (serverUrl != null) "Stop Phone Setup" else "Setup via Phone Browser"
                        )
                    },
                    secondaryLabel = {
                        Text(
                            serverUrl ?: "Paste URL & secret from phone",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    colors = if (serverUrl != null) {
                        ChipDefaults.chipColors(
                            backgroundColor = Color(0xFF81C995),
                            contentColor = Color(0xFF073B1A)
                        )
                    } else {
                        ChipDefaults.primaryChipColors()
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (serverStatus != null) {
                item {
                    Text(
                        text = if (serverUrl != null) "$serverStatus\n$serverUrl" else serverStatus!!,
                        style = MaterialTheme.typography.caption2,
                        color = Color(0xFF81C995),
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp)
                    )
                }
            }

            item {
                RemoteInputChip(
                    label = "Apps Script URL",
                    value = scriptUrl,
                    placeholder = "Tap to enter / type on phone",
                    onValueChange = { scriptUrl = it }
                )
            }

            item {
                RemoteInputChip(
                    label = "Event Label",
                    value = defaultLabel,
                    placeholder = "Event",
                    onValueChange = { defaultLabel = it }
                )
            }

            item {
                RemoteInputChip(
                    label = "Secret Token",
                    value = secretToken,
                    placeholder = "Optional (type on phone)",
                    maskValue = true,
                    onValueChange = { secretToken = it }
                )
            }

            item {
                ToggleChip(
                    checked = autoSync,
                    onCheckedChange = { autoSync = it },
                    label = { Text("Auto-sync on tap") },
                    toggleControl = {
                        androidx.wear.compose.material.Icon(
                            imageVector = ToggleChipDefaults.switchIcon(checked = autoSync),
                            contentDescription = null
                        )
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            item {
                Spacer(modifier = Modifier.height(4.dp))
                Chip(
                    onClick = {
                        repository.updateSettings(
                            TrackerSettings(
                                scriptUrl = scriptUrl,
                                secretToken = secretToken,
                                defaultLabel = defaultLabel,
                                autoSync = autoSync
                            )
                        )
                        onSaved()
                    },
                    label = { Text("Save Settings") },
                    colors = ChipDefaults.primaryChipColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

private const val KEY_REMOTE_INPUT = "remote_input_value"

@Composable
private fun RemoteInputChip(
    label: String,
    value: String,
    placeholder: String,
    maskValue: Boolean = false,
    onValueChange: (String) -> Unit
) {
    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val bundle = RemoteInput.getResultsFromIntent(result.data)
            val entered = bundle?.getCharSequence(KEY_REMOTE_INPUT)?.toString()
            if (entered != null) {
                onValueChange(entered.trim())
            }
        }
    }

    val displayValue = when {
        value.isBlank() -> placeholder
        maskValue -> "•••• (${value.length} chars)"
        else -> value
    }

    Chip(
        onClick = {
            val remoteInput = RemoteInput.Builder(KEY_REMOTE_INPUT)
                .setLabel(label)
                .build()
            val intent = RemoteInputIntentHelper.createActionRemoteInputIntent()
            RemoteInputIntentHelper.putRemoteInputsExtra(intent, listOf(remoteInput))
            launcher.launch(intent)
        },
        label = {
            Text(
                text = label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        },
        secondaryLabel = {
            Text(
                text = displayValue,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = if (value.isBlank()) Color(0xFFB0B8C4) else Color(0xFF81C995)
            )
        },
        colors = ChipDefaults.secondaryChipColors(),
        modifier = Modifier.fillMaxWidth()
    )
}
