package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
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
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.model.CatalogueModel
import com.example.model.CatalogueSourceFilter
import com.example.model.CatalogueUiState
import com.example.model.DeviceMemoryInfo
import com.example.model.DownloadTaskState
import com.example.model.EngineStatus
import com.example.model.ImportedModel
import com.example.model.ModelSource
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelHubDialog(
    initialTab: Int,
    models: List<ImportedModel>,
    loadedModel: ImportedModel?,
    engineStatus: EngineStatus,
    engineVersion: String,
    deviceMemory: DeviceMemoryInfo,
    isImporting: Boolean,
    importProgress: Float?,
    catalogueState: CatalogueUiState,
    catalogueSourceFilter: CatalogueSourceFilter,
    catalogueSearchQuery: String,
    downloadStates: Map<String, DownloadTaskState>,
    onImportClick: () -> Unit,
    onLoadClick: (ImportedModel) -> Unit,
    onUnloadClick: () -> Unit,
    onDeleteClick: (ImportedModel) -> Unit,
    onSelectCatalogueSource: (CatalogueSourceFilter) -> Unit,
    onCatalogueSearchQueryChange: (String) -> Unit,
    onRefreshCatalogue: () -> Unit,
    onDownloadClick: (CatalogueModel) -> Unit,
    onPauseDownloadClick: (String) -> Unit,
    onResumeDownloadClick: (CatalogueModel) -> Unit,
    onRetryDownloadClick: (CatalogueModel) -> Unit,
    onCancelDownloadClick: (CatalogueModel) -> Unit,
    onDismiss: () -> Unit,
    formatBytes: (Long) -> String
) {
    var selectedTab by remember(initialTab) { mutableIntStateOf(initialTab) }

    LaunchedEffect(selectedTab) {
        if (selectedTab == 1 && catalogueState is CatalogueUiState.Idle) {
            onRefreshCatalogue()
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("model_manager_dialog"),
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("GGUF Models")
                PrimaryTabRow(selectedTabIndex = selectedTab) {
                    Tab(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        modifier = Modifier.testTag("tab_local_models"),
                        text = { Text("Local (${models.size})") }
                    )
                    Tab(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        modifier = Modifier.testTag("tab_download_catalogue"),
                        text = { Text("Catalogue") }
                    )
                }
            }
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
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

                if (selectedTab == 0) {
                    LocalModelsTabContent(
                        models = models,
                        loadedModel = loadedModel,
                        engineStatus = engineStatus,
                        isImporting = isImporting,
                        importProgress = importProgress,
                        onImportClick = onImportClick,
                        onOpenCatalogue = { selectedTab = 1 },
                        onLoadClick = onLoadClick,
                        onUnloadClick = onUnloadClick,
                        onDeleteClick = onDeleteClick,
                        formatBytes = formatBytes
                    )
                } else {
                    CatalogueTabContent(
                        localModels = models,
                        catalogueState = catalogueState,
                        sourceFilter = catalogueSourceFilter,
                        searchQuery = catalogueSearchQuery,
                        downloadStates = downloadStates,
                        onSelectSource = onSelectCatalogueSource,
                        onSearchQueryChange = onCatalogueSearchQueryChange,
                        onRefresh = onRefreshCatalogue,
                        onDownloadClick = onDownloadClick,
                        onPauseClick = onPauseDownloadClick,
                        onResumeClick = onResumeDownloadClick,
                        onRetryClick = onRetryDownloadClick,
                        onCancelClick = onCancelDownloadClick,
                        onLoadLocalModel = { local ->
                            onLoadClick(local)
                            selectedTab = 0
                        },
                        formatBytes = formatBytes
                    )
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
private fun LocalModelsTabContent(
    models: List<ImportedModel>,
    loadedModel: ImportedModel?,
    engineStatus: EngineStatus,
    isImporting: Boolean,
    importProgress: Float?,
    onImportClick: () -> Unit,
    onOpenCatalogue: () -> Unit,
    onLoadClick: (ImportedModel) -> Unit,
    onUnloadClick: () -> Unit,
    onDeleteClick: (ImportedModel) -> Unit,
    formatBytes: (Long) -> String
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Button(
            onClick = onImportClick,
            enabled = !isImporting,
            modifier = Modifier
                .weight(1f)
                .testTag("import_gguf_button")
        ) {
            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(4.dp))
            Text(if (isImporting) "Importing..." else "Import .gguf")
        }
        OutlinedButton(
            onClick = onOpenCatalogue,
            modifier = Modifier
                .weight(1f)
                .testTag("browse_catalogue_button")
        ) {
            Text("Download GGUF")
        }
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
            text = "No GGUF models stored locally yet. Import a .gguf file from device storage or switch to Catalogue to download verified GGUF models.",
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

@Composable
private fun CatalogueTabContent(
    localModels: List<ImportedModel>,
    catalogueState: CatalogueUiState,
    sourceFilter: CatalogueSourceFilter,
    searchQuery: String,
    downloadStates: Map<String, DownloadTaskState>,
    onSelectSource: (CatalogueSourceFilter) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onRefresh: () -> Unit,
    onDownloadClick: (CatalogueModel) -> Unit,
    onPauseClick: (String) -> Unit,
    onResumeClick: (CatalogueModel) -> Unit,
    onRetryClick: (CatalogueModel) -> Unit,
    onCancelClick: (CatalogueModel) -> Unit,
    onLoadLocalModel: (ImportedModel) -> Unit,
    formatBytes: (Long) -> String
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        OutlinedTextField(
            value = searchQuery,
            onValueChange = onSearchQueryChange,
            label = { Text("Search GGUF models") },
            placeholder = { Text("e.g. qwen, llama, phi, smollm") },
            singleLine = true,
            modifier = Modifier
                .weight(1f)
                .testTag("catalogue_search_field")
        )
        IconButton(
            onClick = onRefresh,
            modifier = Modifier.testTag("catalogue_search_button")
        ) {
            Icon(Icons.Default.Search, contentDescription = "Search Catalogue")
        }
    }

    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        CatalogueSourceFilter.entries.forEach { filter ->
            FilterChip(
                selected = sourceFilter == filter,
                onClick = { onSelectSource(filter) },
                label = {
                    Text(
                        text = when (filter) {
                            CatalogueSourceFilter.PRIMARY_HUGGING_FACE -> "Hugging Face"
                            CatalogueSourceFilter.SECONDARY_GPT4ALL -> "GPT4All"
                            CatalogueSourceFilter.ALL -> "All"
                        },
                        maxLines = 1
                    )
                }
            )
        }
        IconButton(
            onClick = onRefresh,
            modifier = Modifier.testTag("catalogue_refresh_button")
        ) {
            Icon(Icons.Default.Refresh, contentDescription = "Refresh Catalogue")
        }
    }

    val activeSourceText = when (sourceFilter) {
        CatalogueSourceFilter.PRIMARY_HUGGING_FACE ->
            "Primary: ${ModelSource.HUGGING_FACE.catalogueWebUrl}"
        CatalogueSourceFilter.SECONDARY_GPT4ALL ->
            "Secondary: ${ModelSource.GPT4ALL_OFFICIAL.catalogueWebUrl}"
        CatalogueSourceFilter.ALL ->
            "Primary: Hugging Face Hub • Secondary: GPT4All Official GGUF"
    }
    Text(
        text = activeSourceText,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis
    )

    HorizontalDivider()

    when (catalogueState) {
        is CatalogueUiState.Idle, is CatalogueUiState.Loading -> {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 20.dp)
            ) {
                CircularProgressIndicator(modifier = Modifier.size(28.dp))
                Text(
                    text = "Fetching & verifying downloadable GGUF files (format, size, publisher, license, compatibility)...",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        is CatalogueUiState.Error -> {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = catalogueState.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                    Button(onClick = onRefresh) {
                        Text("Retry")
                    }
                }
            }
        }

        is CatalogueUiState.Loaded -> {
            if (catalogueState.sourceWarnings.isNotEmpty()) {
                Text(
                    text = catalogueState.sourceWarnings.joinToString(" • "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.tertiary
                )
            }
            if (catalogueState.filteredOutCount > 0) {
                Text(
                    text = "${catalogueState.models.size} verified downloadable • ${catalogueState.filteredOutCount} unverified/incompatible hidden",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (catalogueState.models.isEmpty()) {
                Text(
                    text = "No verified compatible GGUF models matched this query/device RAM.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                catalogueState.models.forEach { model ->
                    val existingLocal = localModels.firstOrNull {
                        it.fileName.equals(model.fileName, ignoreCase = true) && it.isValidGguf
                    }
                    val taskState = downloadStates[model.id] ?: DownloadTaskState.NotDownloaded
                    CatalogueModelCard(
                        model = model,
                        existingLocal = existingLocal,
                        taskState = taskState,
                        onDownloadClick = { onDownloadClick(model) },
                        onPauseClick = { onPauseClick(model.id) },
                        onResumeClick = { onResumeClick(model) },
                        onRetryClick = { onRetryClick(model) },
                        onCancelClick = { onCancelClick(model) },
                        onLoadLocalClick = { existingLocal?.let(onLoadLocalModel) },
                        formatBytes = formatBytes
                    )
                }
            }
        }
    }
}

@Composable
private fun CatalogueModelCard(
    model: CatalogueModel,
    existingLocal: ImportedModel?,
    taskState: DownloadTaskState,
    onDownloadClick: () -> Unit,
    onPauseClick: () -> Unit,
    onResumeClick: () -> Unit,
    onRetryClick: () -> Unit,
    onCancelClick: () -> Unit,
    onLoadLocalClick: () -> Unit,
    formatBytes: (Long) -> String
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("catalogue_model_card_${model.fileName}")
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = if (model.isFeatured) {
                        "Featured • ${model.source.badgeLabel}"
                    } else {
                        model.source.badgeLabel
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                Icon(
                    imageVector = Icons.Default.CheckCircle,
                    contentDescription = "Verified GGUF metadata",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp)
                )
            }

            Text(
                text = model.name,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            Text(
                text = model.fileName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            val sizeDisplay = when {
                model.fileSizeBytes > 0L && model.approximateSizeLabel != null ->
                    "${formatBytes(model.fileSizeBytes)} (${model.approximateSizeLabel})"
                model.fileSizeBytes > 0L -> formatBytes(model.fileSizeBytes)
                model.approximateSizeLabel != null -> model.approximateSizeLabel
                else -> "Verified size"
            }

            val metaLine = buildList {
                add(model.fileFormat)
                model.quantization?.let { add(it) }
                add(sizeDisplay)
                model.architecture?.let { add(it) }
            }.joinToString(" | ")

            Text(
                text = metaLine,
                style = MaterialTheme.typography.bodySmall
            )

            Text(
                text = "Publisher: ${model.publisher}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "License: ${model.license}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            val hashBadge = when {
                !model.expectedSha256.isNullOrBlank() -> "SHA-256 verified hash available"
                !model.expectedMd5.isNullOrBlank() -> "MD5 hash available"
                else -> "GGUF header check"
            }
            Text(
                text = "${model.verification.compatibilityNote} • $hashBadge",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )

            when (taskState) {
                is DownloadTaskState.Downloading -> {
                    if (taskState.progress != null) {
                        LinearProgressIndicator(
                            progress = { taskState.progress!! },
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    val speedText = if (taskState.bytesPerSecond > 0L) {
                        " • ${formatBytes(taskState.bytesPerSecond)}/s"
                    } else ""
                    Text(
                        text = "${formatBytes(taskState.downloadedBytes)} / ${formatBytes(taskState.totalBytes)}$speedText",
                        style = MaterialTheme.typography.labelSmall
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        OutlinedButton(
                            onClick = onPauseClick,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Pause")
                        }
                        OutlinedButton(
                            onClick = onCancelClick,
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error
                            )
                        ) {
                            Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Cancel")
                        }
                    }
                }

                is DownloadTaskState.Paused -> {
                    taskState.progress?.let { pct ->
                        LinearProgressIndicator(
                            progress = { pct },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Text(
                        text = "Paused at ${formatBytes(taskState.downloadedBytes)} / ${formatBytes(taskState.totalBytes)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.tertiary
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Button(
                            onClick = onResumeClick,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Resume")
                        }
                        OutlinedButton(
                            onClick = onCancelClick,
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error
                            )
                        ) {
                            Text("Cancel")
                        }
                    }
                }

                is DownloadTaskState.Verifying -> {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text(
                        text = taskState.stage,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                is DownloadTaskState.Failed -> {
                    Text(
                        text = taskState.message,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Button(
                            onClick = onRetryClick,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Retry")
                        }
                        OutlinedButton(onClick = onCancelClick) {
                            Text("Cancel")
                        }
                    }
                }

                is DownloadTaskState.Completed -> {
                    Text(
                        text = "Downloaded • ${taskState.hashStatus}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    if (existingLocal != null) {
                        Button(
                            onClick = onLoadLocalClick,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("load_downloaded_model_button_${model.fileName}")
                        ) {
                            Text("Load Model")
                        }
                    }
                }

                is DownloadTaskState.NotDownloaded -> {
                    if (existingLocal != null) {
                        Button(
                            onClick = onLoadLocalClick,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("load_downloaded_model_button_${model.fileName}")
                        ) {
                            Text("Load Model")
                        }
                    } else if (model.verification.isVerified) {
                        Button(
                            onClick = onDownloadClick,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("download_model_button_${model.fileName}")
                        ) {
                            Text("Download Model")
                        }
                    }
                }
            }
        }
    }
}
