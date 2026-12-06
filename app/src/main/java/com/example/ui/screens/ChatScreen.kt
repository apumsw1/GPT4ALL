package com.example.ui.screens

import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.model.DeviceMemoryInfo
import com.example.model.EngineStatus
import com.example.model.ImportedModel
import com.example.nativebridge.GenerationConfig
import com.example.viewmodel.ChatMessage
import com.example.viewmodel.ChatUiState
import com.example.viewmodel.ChatViewModel
import com.example.viewmodel.MessageSender
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainChatScreen(viewModel: ChatViewModel = viewModel()) {
    val context = LocalContext.current
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val engineStatus by viewModel.engineStatus.collectAsStateWithLifecycle()
    val importedModels by viewModel.importedModels.collectAsStateWithLifecycle()
    val loadedModel by viewModel.loadedModel.collectAsStateWithLifecycle()
    val isImporting by viewModel.isImporting.collectAsStateWithLifecycle()
    val importProgress by viewModel.importProgress.collectAsStateWithLifecycle()
    val engineVersion by viewModel.engineVersion.collectAsStateWithLifecycle()
    val deviceMemory by viewModel.deviceMemory.collectAsStateWithLifecycle()
    val generationConfig by viewModel.generationConfig.collectAsStateWithLifecycle()
    val systemInstruction by viewModel.systemInstruction.collectAsStateWithLifecycle()

    var inputText by remember { mutableStateOf("") }
    var showModelsDialog by remember { mutableStateOf(false) }
    var showSettingsDialog by remember { mutableStateOf(false) }

    val modelPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importModelFromUri(uri)
        }
    }

    val listState = rememberLazyListState()
    val isGenerating = engineStatus is EngineStatus.Generating
    val isLoadingModel = engineStatus is EngineStatus.ModelLoading
    val hasLoadedModel = loadedModel != null

    LaunchedEffect(messages.size, uiState) {
        val totalItems = messages.size + if (uiState is ChatUiState.Streaming) 1 else 0
        if (totalItems > 0) {
            listState.animateScrollToItem(totalItems - 1)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("GPT4All", style = MaterialTheme.typography.titleLarge)
                        StatusSubtitle(engineStatus)
                    }
                },
                actions = {
                    TextButton(
                        onClick = { showModelsDialog = true },
                        modifier = Modifier.testTag("models_button")
                    ) {
                        Text(if (hasLoadedModel) "Models" else "Load GGUF")
                    }
                    IconButton(
                        onClick = { viewModel.clearChat() },
                        modifier = Modifier.testTag("clear_chat_button")
                    ) {
                        Icon(Icons.Default.Delete, contentDescription = "Clear Chat")
                    }
                    IconButton(
                        onClick = { showSettingsDialog = true },
                        modifier = Modifier.testTag("settings_button")
                    ) {
                        Icon(Icons.Default.Settings, contentDescription = "Settings")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        },
        bottomBar = {
            Surface(
                tonalElevation = 3.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .imePadding()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    if (engineStatus is EngineStatus.ModelLoading) {
                        val loading = engineStatus as EngineStatus.ModelLoading
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 6.dp)
                        ) {
                            Text(
                                text = "Loading ${loading.modelName}...",
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            loading.progress?.let { pct ->
                                Text(
                                    text = "${(pct * 100).roundToInt()}%",
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }
                        }
                        if (loading.progress != null) {
                            LinearProgressIndicator(
                                progress = { loading.progress },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 8.dp)
                            )
                        } else {
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = 8.dp)
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = inputText,
                            onValueChange = { inputText = it },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("chat_input_field"),
                            enabled = !isLoadingModel,
                            placeholder = {
                                Text(
                                    if (hasLoadedModel) {
                                        "Message ${loadedModel?.fileName ?: "model"} (offline)..."
                                    } else {
                                        "Import & load a GGUF model to chat offline..."
                                    }
                                )
                            },
                            maxLines = 4,
                            shape = RoundedCornerShape(24.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        if (isGenerating) {
                            IconButton(
                                onClick = { viewModel.stopGeneration() },
                                modifier = Modifier
                                    .size(48.dp)
                                    .background(MaterialTheme.colorScheme.error, CircleShape)
                                    .testTag("stop_button")
                            ) {
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = "Stop Generation",
                                    tint = MaterialTheme.colorScheme.onError
                                )
                            }
                        } else {
                            IconButton(
                                onClick = {
                                    if (inputText.isNotBlank()) {
                                        val msg = inputText
                                        inputText = ""
                                        viewModel.sendMessage(msg)
                                    }
                                },
                                enabled = hasLoadedModel && !isLoadingModel && inputText.isNotBlank(),
                                modifier = Modifier
                                    .size(48.dp)
                                    .background(
                                        if (hasLoadedModel && inputText.isNotBlank()) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.surfaceVariant
                                        },
                                        CircleShape
                                    )
                                    .testTag("send_button")
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Filled.Send,
                                    contentDescription = "Send",
                                    tint = if (hasLoadedModel && inputText.isNotBlank()) {
                                        MaterialTheme.colorScheme.onPrimary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(MaterialTheme.colorScheme.background)
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(vertical = 16.dp)
            ) {
                if (messages.isEmpty() && uiState !is ChatUiState.Streaming) {
                    item {
                        OfflineStatusCard(
                            engineStatus = engineStatus,
                            engineVersion = engineVersion,
                            deviceMemory = deviceMemory,
                            loadedModel = loadedModel,
                            importedCount = importedModels.size,
                            onImportClick = { modelPickerLauncher.launch(arrayOf("*/*")) },
                            onManageModelsClick = { showModelsDialog = true },
                            formatBytes = { Formatter.formatShortFileSize(context, it) }
                        )
                    }
                }

                items(messages, key = { it.id }) { message ->
                    ChatBubble(message = message)
                }

                if (uiState is ChatUiState.Streaming) {
                    val partial = (uiState as ChatUiState.Streaming).partialText
                    item {
                        ChatBubble(
                            message = ChatMessage(
                                id = "streaming_bubble",
                                sender = MessageSender.MODEL,
                                text = if (partial.isEmpty()) "▌" else "$partial ▌"
                            )
                        )
                    }
                }

                if (uiState is ChatUiState.Error) {
                    val errorMsg = (uiState as ChatUiState.Error).message
                    item {
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("error_banner")
                        ) {
                            Text(
                                text = errorMsg,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    if (showModelsDialog) {
        ModelManagerDialog(
            models = importedModels,
            loadedModel = loadedModel,
            engineStatus = engineStatus,
            engineVersion = engineVersion,
            deviceMemory = deviceMemory,
            isImporting = isImporting,
            importProgress = importProgress,
            onImportClick = { modelPickerLauncher.launch(arrayOf("*/*")) },
            onLoadClick = { viewModel.loadModel(it) },
            onUnloadClick = { viewModel.unloadModel() },
            onDeleteClick = { viewModel.deleteModel(it) },
            onDismiss = { showModelsDialog = false },
            formatBytes = { Formatter.formatShortFileSize(context, it) }
        )
    }

    if (showSettingsDialog) {
        SettingsDialog(
            loadedModel = loadedModel,
            currentConfig = generationConfig,
            currentSystemInstruction = systemInstruction,
            onOpenModelManager = {
                showSettingsDialog = false
                showModelsDialog = true
            },
            onDismiss = { showSettingsDialog = false },
            onSave = { newConfig, newInstruction ->
                viewModel.updateGenerationConfig(newConfig, newInstruction)
                showSettingsDialog = false
            }
        )
    }
}

@Composable
private fun StatusSubtitle(status: EngineStatus) {
    val (label, color) = when (status) {
        is EngineStatus.NativeEngineReady -> "Native Engine Ready • No Model" to MaterialTheme.colorScheme.secondary
        is EngineStatus.NoModelLoaded -> "No Model Loaded" to MaterialTheme.colorScheme.outline
        is EngineStatus.ModelLoading -> "Loading ${status.modelName}..." to MaterialTheme.colorScheme.primary
        is EngineStatus.ModelLoaded -> "${status.model.fileName} (ctx ${status.effectiveContextLength})" to MaterialTheme.colorScheme.primary
        is EngineStatus.Generating -> "Generating offline..." to MaterialTheme.colorScheme.primary
        is EngineStatus.GenerationStopped -> "Generation Stopped" to MaterialTheme.colorScheme.tertiary
        is EngineStatus.ModelError -> "Model Error" to MaterialTheme.colorScheme.error
    }
    Text(
        text = label,
        style = MaterialTheme.typography.bodySmall,
        color = color,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.testTag("engine_status_text")
    )
}

@Composable
private fun OfflineStatusCard(
    engineStatus: EngineStatus,
    engineVersion: String,
    deviceMemory: DeviceMemoryInfo,
    loadedModel: ImportedModel?,
    importedCount: Int,
    onImportClick: () -> Unit,
    onManageModelsClick: () -> Unit,
    formatBytes: (Long) -> String
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("offline_status_card")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = if (loadedModel != null) {
                    "Offline Model Ready"
                } else {
                    "GPT4All Local GGUF Inference"
                },
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "Engine: $engineVersion",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (deviceMemory.totalRamBytes > 0L) {
                Text(
                    text = "Device RAM: ${formatBytes(deviceMemory.availableRamBytes)} free / ${formatBytes(deviceMemory.totalRamBytes)} total",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (loadedModel != null) {
                Text(
                    text = "Loaded: ${loadedModel.fileName} (${formatBytes(loadedModel.sizeBytes)}). All prompts run 100% offline on ARM64 CPU.",
                    style = MaterialTheme.typography.bodyMedium
                )
            } else {
                Text(
                    text = "No GGUF model is loaded yet ($importedCount imported). Import a compatible quantized .gguf model (e.g., Q4_K_M / Q4_0, 1B–3B recommended for phones) from local storage to start chatting offline.",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            if (engineStatus is EngineStatus.ModelError) {
                Text(
                    text = engineStatus.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Button(
                    onClick = onImportClick,
                    modifier = Modifier.testTag("import_gguf_empty_button")
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Import .gguf")
                }
                OutlinedButton(
                    onClick = onManageModelsClick,
                    modifier = Modifier.testTag("manage_models_empty_button")
                ) {
                    Text("Models ($importedCount)")
                }
            }
        }
    }
}

@Composable
fun ChatBubble(message: ChatMessage) {
    val isUser = message.sender == MessageSender.USER
    val backgroundColor = if (isUser) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    val textColor = if (isUser) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val alignment = if (isUser) Alignment.End else Alignment.Start

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = alignment
    ) {
        Text(
            text = if (isUser) "You" else "GPT4All",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.outline,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
        )
        Box(
            modifier = Modifier
                .widthIn(max = 320.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(backgroundColor)
                .padding(12.dp)
        ) {
            Text(
                text = message.text,
                color = textColor,
                style = MaterialTheme.typography.bodyLarge
            )
        }
    }
}

@Composable
fun ModelManagerDialog(
    models: List<ImportedModel>,
    loadedModel: ImportedModel?,
    engineStatus: EngineStatus,
    engineVersion: String,
    deviceMemory: DeviceMemoryInfo,
    isImporting: Boolean,
    importProgress: Float?,
    onImportClick: () -> Unit,
    onLoadClick: (ImportedModel) -> Unit,
    onUnloadClick: () -> Unit,
    onDeleteClick: (ImportedModel) -> Unit,
    onDismiss: () -> Unit,
    formatBytes: (Long) -> String
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("model_manager_dialog"),
        title = { Text("Local GGUF Models") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = engineVersion,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                if (deviceMemory.totalRamBytes > 0L) {
                    Text(
                        text = "RAM: ${formatBytes(deviceMemory.availableRamBytes)} free / ${formatBytes(deviceMemory.totalRamBytes)} total",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Button(
                    onClick = onImportClick,
                    enabled = !isImporting,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("import_gguf_button")
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (isImporting) "Importing GGUF..." else "Import .gguf Model")
                }

                if (isImporting) {
                    if (importProgress != null) {
                        LinearProgressIndicator(
                            progress = { importProgress },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            text = "Copying into app storage: ${(importProgress * 100).roundToInt()}%",
                            style = MaterialTheme.typography.labelSmall
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }

                HorizontalDivider()

                if (models.isEmpty()) {
                    Text(
                        text = "No GGUF models imported yet. Tap 'Import .gguf Model' to choose a .gguf file via Android Storage Access Framework.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    models.forEach { model ->
                        val isLoaded = loadedModel?.filePath == model.filePath
                        val isLoadingThis = engineStatus is EngineStatus.ModelLoading &&
                            engineStatus.modelName == model.fileName
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = if (isLoaded) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant
                                }
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = model.fileName,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val metaParts = buildList {
                                    add(formatBytes(model.sizeBytes))
                                    model.architecture?.let { add(it) }
                                    model.quantization?.let { add(it) }
                                    model.maxContextLength?.let { add("max ctx $it") }
                                }
                                Text(
                                    text = metaParts.joinToString(" • "),
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Text(
                                    text = when {
                                        !model.isValidGguf -> "Invalid: ${model.errorReason ?: "bad GGUF"}"
                                        isLoadingThis -> "Status: Loading..."
                                        isLoaded -> "Status: Loaded"
                                        else -> "Status: Ready to load"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (!model.isValidGguf) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.primary
                                    }
                                )
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    if (isLoaded) {
                                        OutlinedButton(
                                            onClick = onUnloadClick,
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Text("Unload")
                                        }
                                    } else {
                                        Button(
                                            onClick = { onLoadClick(model) },
                                            enabled = model.isValidGguf && engineStatus !is EngineStatus.ModelLoading,
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            if (isLoadingThis) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(16.dp),
                                                    strokeWidth = 2.dp
                                                )
                                            } else {
                                                Text("Load")
                                            }
                                        }
                                    }
                                    OutlinedButton(
                                        onClick = { onDeleteClick(model) },
                                        colors = ButtonDefaults.outlinedButtonColors(
                                            contentColor = MaterialTheme.colorScheme.error
                                        )
                                    ) {
                                        Text("Delete")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        }
    )
}

@Composable
fun SettingsDialog(
    loadedModel: ImportedModel?,
    currentConfig: GenerationConfig,
    currentSystemInstruction: String,
    onOpenModelManager: () -> Unit,
    onDismiss: () -> Unit,
    onSave: (GenerationConfig, String) -> Unit
) {
    var contextLength by remember { mutableIntStateOf(currentConfig.contextLength) }
    var maxTokens by remember { mutableIntStateOf(currentConfig.maxTokens) }
    var temperature by remember { mutableFloatStateOf(currentConfig.temperature) }
    var threadCount by remember { mutableIntStateOf(currentConfig.threadCount) }
    var systemInstruction by remember { mutableStateOf(currentSystemInstruction) }

    val contextChoices = listOf(512, 1024, 2048, 4096)

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("settings_dialog"),
        title = { Text("Offline Inference Settings") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = "Current Model: ${loadedModel?.fileName ?: "None loaded"}",
                    style = MaterialTheme.typography.titleSmall
                )
                if (loadedModel != null) {
                    Text(
                        text = "Arch: ${loadedModel.architecture ?: "unknown"} • Quant: ${loadedModel.quantization ?: "unknown"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                OutlinedButton(
                    onClick = onOpenModelManager,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Open Local GGUF Model Manager")
                }

                HorizontalDivider()

                Text("Context Length (applies on model load): $contextLength", style = MaterialTheme.typography.labelLarge)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    contextChoices.forEach { choice ->
                        FilterChip(
                            selected = contextLength == choice,
                            onClick = { contextLength = choice },
                            label = { Text("$choice") }
                        )
                    }
                }

                Text("CPU Threads (applies on model load): $threadCount", style = MaterialTheme.typography.labelLarge)
                Slider(
                    value = threadCount.toFloat(),
                    onValueChange = { threadCount = it.roundToInt().coerceIn(1, 8) },
                    valueRange = 1f..8f,
                    steps = 6
                )

                Text("Max Output Tokens: $maxTokens", style = MaterialTheme.typography.labelLarge)
                Slider(
                    value = maxTokens.toFloat(),
                    onValueChange = { maxTokens = (it.roundToInt() / 64) * 64 },
                    valueRange = 128f..2048f,
                    steps = 29
                )

                Text(
                    text = "Temperature: ${"%.2f".format(temperature)}",
                    style = MaterialTheme.typography.labelLarge
                )
                Slider(
                    value = temperature,
                    onValueChange = { temperature = it },
                    valueRange = 0f..1.5f
                )

                OutlinedTextField(
                    value = systemInstruction,
                    onValueChange = { systemInstruction = it },
                    label = { Text("System Instruction") },
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 3
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(
                        currentConfig.copy(
                            contextLength = contextLength,
                            maxTokens = maxTokens.coerceIn(64, 2048),
                            temperature = temperature,
                            threadCount = threadCount
                        ),
                        systemInstruction
                    )
                },
                modifier = Modifier.testTag("save_settings_button")
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
