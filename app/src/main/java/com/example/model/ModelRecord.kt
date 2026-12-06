package com.example.model

data class ImportedModel(
    val id: String,
    val fileName: String,
    val filePath: String,
    val sizeBytes: Long,
    val architecture: String?,
    val displayName: String?,
    val quantization: String?,
    val maxContextLength: Int?,
    val chatTemplate: String?,
    val isValidGguf: Boolean,
    val errorReason: String? = null
)

sealed interface EngineStatus {
    data object NativeEngineReady : EngineStatus
    data object NoModelLoaded : EngineStatus
    data class ModelLoading(val modelName: String, val progress: Float?) : EngineStatus
    data class ModelLoaded(
        val model: ImportedModel,
        val effectiveContextLength: Int
    ) : EngineStatus
    data class Generating(val modelName: String) : EngineStatus
    data class GenerationStopped(val modelName: String) : EngineStatus
    data class ModelError(val message: String) : EngineStatus
}

data class DeviceMemoryInfo(
    val totalRamBytes: Long = 0L,
    val availableRamBytes: Long = 0L
)
