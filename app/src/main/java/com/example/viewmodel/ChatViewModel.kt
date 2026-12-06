package com.example.viewmodel

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.chat.ChatPromptFormatter
import com.example.model.CatalogueModel
import com.example.model.CatalogueSourceFilter
import com.example.model.CatalogueUiState
import com.example.model.DeviceMemoryInfo
import com.example.model.DownloadTaskState
import com.example.model.EngineStatus
import com.example.model.GgufModelManager
import com.example.model.HttpUrlConnectionModelHttpClient
import com.example.model.ImportedModel
import com.example.model.ModelCatalogueRepository
import com.example.model.ModelHttpClient
import com.example.model.ResumableModelDownloader
import com.example.nativebridge.GenerationConfig
import com.example.nativebridge.Gpt4AllLocalEngine
import com.example.nativebridge.LocalLlmEngine
import com.example.nativebridge.NativeModelInspection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID

private const val TAG = "ChatViewModel"

enum class MessageSender {
    USER, MODEL
}

data class ChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val sender: MessageSender,
    val text: String,
    val timestamp: Long = System.currentTimeMillis()
)

sealed interface ChatUiState {
    data object Idle : ChatUiState
    data class Streaming(val partialText: String) : ChatUiState
    data class Error(val message: String) : ChatUiState
}

class ChatViewModel(
    application: Application,
    private val engine: LocalLlmEngine,
    private val modelManager: GgufModelManager,
    private val catalogueRepository: ModelCatalogueRepository = ModelCatalogueRepository(),
    httpClient: ModelHttpClient = HttpUrlConnectionModelHttpClient(),
    allowLocalhostForTesting: Boolean = false
) : AndroidViewModel(application) {

    @Suppress("unused")
    constructor(application: Application) : this(
        application = application,
        engine = Gpt4AllLocalEngine(),
        modelManager = GgufModelManager(application),
        catalogueRepository = ModelCatalogueRepository(),
        httpClient = HttpUrlConnectionModelHttpClient(),
        allowLocalhostForTesting = false
    )

    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()

    private val _uiState = MutableStateFlow<ChatUiState>(ChatUiState.Idle)
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    private val _engineStatus = MutableStateFlow<EngineStatus>(EngineStatus.NoModelLoaded)
    val engineStatus: StateFlow<EngineStatus> = _engineStatus.asStateFlow()

    private val _importedModels = MutableStateFlow<List<ImportedModel>>(emptyList())
    val importedModels: StateFlow<List<ImportedModel>> = _importedModels.asStateFlow()

    private val _loadedModel = MutableStateFlow<ImportedModel?>(null)
    val loadedModel: StateFlow<ImportedModel?> = _loadedModel.asStateFlow()

    private val _isImporting = MutableStateFlow(false)
    val isImporting: StateFlow<Boolean> = _isImporting.asStateFlow()

    private val _importProgress = MutableStateFlow<Float?>(null)
    val importProgress: StateFlow<Float?> = _importProgress.asStateFlow()

    private val _engineVersion = MutableStateFlow("Checking native engine...")
    val engineVersion: StateFlow<String> = _engineVersion.asStateFlow()

    private val _isNativeReady = MutableStateFlow(false)
    val isNativeReady: StateFlow<Boolean> = _isNativeReady.asStateFlow()

    private val _deviceMemory = MutableStateFlow(DeviceMemoryInfo())
    val deviceMemory: StateFlow<DeviceMemoryInfo> = _deviceMemory.asStateFlow()

    private val _activeInspection = MutableStateFlow<NativeModelInspection?>(null)
    val activeInspection: StateFlow<NativeModelInspection?> = _activeInspection.asStateFlow()

    private val _generationConfig = MutableStateFlow(GenerationConfig())
    val generationConfig: StateFlow<GenerationConfig> = _generationConfig.asStateFlow()

    private val _systemInstruction = MutableStateFlow(
        "You are GPT4All, a helpful, honest, and concise offline AI assistant."
    )
    val systemInstruction: StateFlow<String> = _systemInstruction.asStateFlow()

    private val _catalogueState = MutableStateFlow<CatalogueUiState>(CatalogueUiState.Idle)
    val catalogueState: StateFlow<CatalogueUiState> = _catalogueState.asStateFlow()

    private val _catalogueSourceFilter = MutableStateFlow(CatalogueSourceFilter.PRIMARY_HUGGING_FACE)
    val catalogueSourceFilter: StateFlow<CatalogueSourceFilter> = _catalogueSourceFilter.asStateFlow()

    private val _catalogueSearchQuery = MutableStateFlow("")
    val catalogueSearchQuery: StateFlow<String> = _catalogueSearchQuery.asStateFlow()

    private val downloader = ResumableModelDownloader(
        modelsDirectory = modelManager.modelsDirectory,
        httpClient = httpClient,
        scope = viewModelScope,
        allowLocalhostForTesting = allowLocalhostForTesting,
        onModelReady = { _, _ ->
            _importedModels.value = modelManager.listModels()
        }
    )

    val downloadStates: StateFlow<Map<String, DownloadTaskState>> = downloader.downloadStates

    private var loadJob: Job? = null
    private var generationJob: Job? = null
    private var importJob: Job? = null
    private var catalogueJob: Job? = null

    init {
        initializeEngineAndModels()
    }

    private fun initializeEngineAndModels() {
        val appContext = getApplication<Application>()
        val initResult = engine.initialize(appContext)
        initResult.fold(
            onSuccess = { version ->
                _engineVersion.value = version
                _isNativeReady.value = true
                _engineStatus.value = EngineStatus.NativeEngineReady
                refreshDeviceMemory()
            },
            onFailure = { error ->
                _isNativeReady.value = false
                val msg = error.message ?: "Native ARM64 engine failed to initialize."
                _engineVersion.value = "Unavailable"
                _engineStatus.value = EngineStatus.ModelError(msg)
                refreshDeviceMemory()
            }
        )
        refreshModels()
    }

    fun refreshDeviceMemory() {
        val (nativeTotal, nativeAvail) = engine.getDeviceRamBytes()
        if (nativeTotal > 0L) {
            _deviceMemory.value = DeviceMemoryInfo(nativeTotal, nativeAvail)
            return
        }
        try {
            val am = getApplication<Application>().getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            if (am != null) {
                val memInfo = ActivityManager.MemoryInfo()
                am.getMemoryInfo(memInfo)
                _deviceMemory.value = DeviceMemoryInfo(memInfo.totalMem, memInfo.availMem)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to query device RAM", e)
        }
    }

    fun refreshModels() {
        viewModelScope.launch {
            _importedModels.value = modelManager.listModels()
            if (_loadedModel.value == null && _isNativeReady.value && _engineStatus.value is EngineStatus.NativeEngineReady) {
                _engineStatus.value = EngineStatus.NoModelLoaded
            }
        }
    }

    fun importModelFromUri(uri: Uri) {
        if (importJob?.isActive == true) return
        importJob = viewModelScope.launch {
            _isImporting.value = true
            _importProgress.value = null
            val result = modelManager.importModelFromUri(uri) { progress ->
                _importProgress.value = progress
            }
            _isImporting.value = false
            _importProgress.value = null

            result.fold(
                onSuccess = { imported ->
                    _importedModels.value = modelManager.listModels()
                    if (_isNativeReady.value) {
                        val inspection = engine.inspectModel(
                            imported.filePath,
                            _generationConfig.value.contextLength
                        )
                        _activeInspection.value = inspection
                        if (!inspection.isValid) {
                            _uiState.value = ChatUiState.Error(
                                inspection.errorMessage ?: "Imported GGUF is incompatible with this backend."
                            )
                        } else {
                            _uiState.value = ChatUiState.Idle
                        }
                    }
                },
                onFailure = { error ->
                    _uiState.value = ChatUiState.Error(
                        error.message ?: "Failed to import GGUF file."
                    )
                }
            )
        }
    }

    fun loadModel(model: ImportedModel) {
        if (!_isNativeReady.value) {
            _engineStatus.value = EngineStatus.ModelError(
                "Native ARM64 engine is unavailable on this device/ABI."
            )
            return
        }
        if (loadJob?.isActive == true) {
            return
        }
        if (generationJob?.isActive == true) {
            stopGeneration()
        }

        loadJob = viewModelScope.launch {
            refreshDeviceMemory()
            val config = _generationConfig.value
            _engineStatus.value = EngineStatus.ModelLoading(model.fileName, 0f)
            _uiState.value = ChatUiState.Idle

            val inspection = engine.inspectModel(model.filePath, config.contextLength)
            _activeInspection.value = inspection
            if (!inspection.isValid) {
                val err = inspection.errorMessage ?: "Model validation failed."
                _loadedModel.value = null
                _engineStatus.value = EngineStatus.ModelError(err)
                _uiState.value = ChatUiState.Error(err)
                return@launch
            }

            val targetContext = if (inspection.maxContextLength > 0) {
                minOf(config.contextLength, inspection.maxContextLength)
            } else {
                config.contextLength
            }

            val result = engine.loadModel(
                modelPath = model.filePath,
                contextLength = targetContext,
                threadCount = config.threadCount
            ) { progress ->
                _engineStatus.value = EngineStatus.ModelLoading(model.fileName, progress)
            }

            result.fold(
                onSuccess = { effectiveCtx ->
                    refreshDeviceMemory()
                    _loadedModel.value = model
                    _uiState.value = ChatUiState.Idle
                    loadJob = null
                    _engineStatus.value = EngineStatus.ModelLoaded(model, effectiveCtx)
                },
                onFailure = { error ->
                    _loadedModel.value = null
                    val msg = error.message ?: "Failed to load GGUF model."
                    loadJob = null
                    _engineStatus.value = EngineStatus.ModelError(msg)
                    _uiState.value = ChatUiState.Error(msg)
                }
            )
        }
    }

    fun unloadModel() {
        if (generationJob?.isActive == true) {
            engine.stopGeneration()
            generationJob?.cancel()
            generationJob = null
        }
        viewModelScope.launch {
            engine.unloadModel()
            _loadedModel.value = null
            _engineStatus.value = if (_isNativeReady.value) {
                EngineStatus.NoModelLoaded
            } else {
                EngineStatus.ModelError("Native engine unavailable.")
            }
            refreshDeviceMemory()
        }
    }

    fun deleteModel(model: ImportedModel) {
        viewModelScope.launch {
            if (_loadedModel.value?.filePath == model.filePath) {
                if (generationJob?.isActive == true) {
                    engine.stopGeneration()
                    generationJob?.cancel()
                    generationJob = null
                }
                engine.unloadModel()
                _loadedModel.value = null
                _engineStatus.value = if (_isNativeReady.value) {
                    EngineStatus.NoModelLoaded
                } else {
                    EngineStatus.ModelError("Native engine unavailable.")
                }
            }
            modelManager.deleteModel(model)
            _importedModels.value = modelManager.listModels()
        }
    }

    fun updateGenerationConfig(newConfig: GenerationConfig, newSystemInstruction: String) {
        _generationConfig.value = newConfig
        _systemInstruction.value = newSystemInstruction
    }

    fun clearChat() {
        if (generationJob?.isActive == true) {
            stopGeneration()
        }
        _messages.value = emptyList()
        _uiState.value = ChatUiState.Idle
    }

    fun sendMessage(userText: String) {
        val trimmed = userText.trim()
        if (trimmed.isEmpty()) return

        val activeModel = _loadedModel.value
        if (activeModel == null || !engine.isModelLoaded()) {
            _engineStatus.value = if (_isNativeReady.value) {
                EngineStatus.NoModelLoaded
            } else {
                EngineStatus.ModelError("Native ARM64 engine is not available.")
            }
            _uiState.value = ChatUiState.Error(
                "No GGUF model is loaded. Import and load a local .gguf model first."
            )
            return
        }

        if (generationJob?.isActive == true || loadJob?.isActive == true) {
            return
        }

        val userMsg = ChatMessage(sender = MessageSender.USER, text = trimmed)
        val updatedHistory = _messages.value + userMsg
        _messages.value = updatedHistory

        val style = ChatPromptFormatter.detectStyle(
            architecture = activeModel.architecture,
            chatTemplate = activeModel.chatTemplate ?: _activeInspection.value?.chatTemplate
        )
        val formattedPrompt = ChatPromptFormatter.formatPrompt(
            systemInstruction = _systemInstruction.value,
            history = updatedHistory,
            style = style
        )
        val config = _generationConfig.value

        generationJob = viewModelScope.launch {
            _engineStatus.value = EngineStatus.Generating(activeModel.fileName)
            _uiState.value = ChatUiState.Streaming("")

            val accumulator = StringBuilder()
            var lastUiUpdateTime = 0L

            try {
                val result = engine.generate(formattedPrompt, config) { chunk ->
                    accumulator.append(chunk)
                    val now = System.currentTimeMillis()
                    if (now - lastUiUpdateTime >= 40L || accumulator.length <= 24) {
                        lastUiUpdateTime = now
                        _uiState.value = ChatUiState.Streaming(accumulator.toString())
                    }
                }

                val finalOutput = accumulator.toString().trimEnd()
                result.fold(
                    onSuccess = {
                        if (finalOutput.isNotEmpty()) {
                            _messages.value = _messages.value + ChatMessage(
                                sender = MessageSender.MODEL,
                                text = finalOutput
                            )
                        }
                        _uiState.value = ChatUiState.Idle
                        if (_engineStatus.value !is EngineStatus.GenerationStopped) {
                            val currentModel = _loadedModel.value
                            if (currentModel != null) {
                                _engineStatus.value = EngineStatus.ModelLoaded(
                                    currentModel,
                                    config.contextLength
                                )
                            }
                        }
                    },
                    onFailure = { error ->
                        if (finalOutput.isNotEmpty()) {
                            _messages.value = _messages.value + ChatMessage(
                                sender = MessageSender.MODEL,
                                text = finalOutput
                            )
                        }
                        val errMsg = error.message ?: "Native inference failed."
                        _uiState.value = ChatUiState.Error(errMsg)
                        _engineStatus.value = EngineStatus.ModelError(errMsg)
                    }
                )
            } catch (ce: CancellationException) {
                val partial = accumulator.toString().trimEnd()
                if (partial.isNotEmpty()) {
                    _messages.value = _messages.value + ChatMessage(
                        sender = MessageSender.MODEL,
                        text = partial
                    )
                }
                _uiState.value = ChatUiState.Idle
                _engineStatus.value = EngineStatus.GenerationStopped(activeModel.fileName)
                throw ce
            } catch (oom: OutOfMemoryError) {
                Log.e(TAG, "OutOfMemoryError during generation", oom)
                val msg = "Device ran out of memory during inference. Try lowering context length."
                _uiState.value = ChatUiState.Error(msg)
                _engineStatus.value = EngineStatus.ModelError(msg)
            } finally {
                if (generationJob === coroutineContext[Job]) {
                    generationJob = null
                }
            }
        }
    }

    fun stopGeneration() {
        engine.stopGeneration()
        val active = _loadedModel.value
        if (active != null) {
            _engineStatus.value = EngineStatus.GenerationStopped(active.fileName)
        }
    }

    fun selectCatalogueSource(filter: CatalogueSourceFilter) {
        _catalogueSourceFilter.value = filter
        refreshCatalogue()
    }

    fun updateCatalogueSearchQuery(query: String) {
        _catalogueSearchQuery.value = query
    }

    fun refreshCatalogue() {
        catalogueJob?.cancel()
        catalogueJob = viewModelScope.launch {
            refreshDeviceMemory()
            _catalogueState.value = CatalogueUiState.Loading
            val result = catalogueRepository.fetchCatalogue(
                sourceFilter = _catalogueSourceFilter.value,
                searchQuery = _catalogueSearchQuery.value,
                deviceTotalRamBytes = _deviceMemory.value.totalRamBytes
            )
            result.fold(
                onSuccess = { fetch ->
                    _catalogueState.value = CatalogueUiState.Loaded(
                        models = fetch.verifiedModels,
                        filteredOutCount = fetch.rejectedCount,
                        sourceWarnings = fetch.sourceWarnings
                    )
                },
                onFailure = { err ->
                    _catalogueState.value = CatalogueUiState.Error(
                        err.message ?: "Unable to fetch verified model catalogue."
                    )
                }
            )
        }
    }

    fun downloadCatalogueModel(model: CatalogueModel) {
        downloader.startOrResume(model)
    }

    fun pauseDownload(modelId: String) {
        downloader.pause(modelId)
    }

    fun resumeDownload(model: CatalogueModel) {
        downloader.resume(model)
    }

    fun retryDownload(model: CatalogueModel) {
        downloader.retry(model)
    }

    fun cancelDownload(model: CatalogueModel) {
        downloader.cancel(model.id, model.fileName)
    }

    override fun onCleared() {
        super.onCleared()
        loadJob?.cancel()
        generationJob?.cancel()
        importJob?.cancel()
        catalogueJob?.cancel()
        downloader.cancelAll()
        engine.stopGeneration()
        engine.close()
    }
}
