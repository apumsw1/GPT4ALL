package com.example.model

enum class ModelSource(
    val displayName: String,
    val badgeLabel: String,
    val catalogueWebUrl: String
) {
    HUGGING_FACE(
        displayName = "Hugging Face Hub",
        badgeLabel = "Primary • Hugging Face",
        catalogueWebUrl = "https://huggingface.co/models?library=gguf"
    ),
    GPT4ALL_OFFICIAL(
        displayName = "GPT4All Official GGUF",
        badgeLabel = "Secondary • GPT4All",
        catalogueWebUrl = "https://gpt4all.io/models/gguf/"
    )
}

enum class CatalogueSourceFilter(val label: String) {
    ALL("All Sources"),
    PRIMARY_HUGGING_FACE("Hugging Face"),
    SECONDARY_GPT4ALL("GPT4All Official")
}

data class CatalogueVerification(
    val formatVerified: Boolean,
    val fileSizeVerified: Boolean,
    val publisherVerified: Boolean,
    val licenseVerified: Boolean,
    val downloadUrlVerified: Boolean,
    val compatibilityVerified: Boolean,
    val compatibilityNote: String,
    val failureReasons: List<String> = emptyList()
) {
    val isVerified: Boolean
        get() = formatVerified &&
            fileSizeVerified &&
            publisherVerified &&
            licenseVerified &&
            downloadUrlVerified &&
            compatibilityVerified &&
            failureReasons.isEmpty()
}

data class CatalogueModel(
    val id: String,
    val source: ModelSource,
    val name: String,
    val fileName: String,
    val repoId: String?,
    val publisher: String,
    val license: String,
    val fileFormat: String,
    val quantization: String?,
    val architecture: String?,
    val parameters: String?,
    val ramRequiredBytes: Long?,
    val fileSizeBytes: Long,
    val downloadUrl: String,
    val expectedSha256: String?,
    val expectedMd5: String?,
    val description: String?,
    val verification: CatalogueVerification,
    val isFeatured: Boolean = false,
    val approximateSizeLabel: String? = null
)

sealed interface DownloadTaskState {
    data object NotDownloaded : DownloadTaskState

    data class Downloading(
        val downloadedBytes: Long,
        val totalBytes: Long,
        val bytesPerSecond: Long
    ) : DownloadTaskState {
        val progress: Float?
            get() = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else null
    }

    data class Paused(
        val downloadedBytes: Long,
        val totalBytes: Long
    ) : DownloadTaskState {
        val progress: Float?
            get() = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else null
    }

    data class Verifying(val stage: String) : DownloadTaskState

    data class Completed(
        val filePath: String,
        val hashStatus: String
    ) : DownloadTaskState

    data class Failed(
        val message: String,
        val downloadedBytes: Long,
        val totalBytes: Long
    ) : DownloadTaskState
}

sealed interface CatalogueUiState {
    data object Idle : CatalogueUiState
    data object Loading : CatalogueUiState
    data class Loaded(
        val models: List<CatalogueModel>,
        val filteredOutCount: Int = 0,
        val sourceWarnings: List<String> = emptyList()
    ) : CatalogueUiState
    data class Error(val message: String) : CatalogueUiState
}
