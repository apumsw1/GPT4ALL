package com.example.model

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

@Serializable
private data class DownloadSidecar(
    val modelId: String,
    val fileName: String,
    val downloadUrl: String,
    val totalBytes: Long,
    val downloadedBytes: Long,
    val eTag: String? = null,
    val expectedSha256: String? = null,
    val expectedMd5: String? = null,
    val status: String
)

class ResumableModelDownloader(
    private val modelsDirectory: File,
    private val httpClient: ModelHttpClient = HttpUrlConnectionModelHttpClient(),
    private val scope: CoroutineScope,
    private val allowLocalhostForTesting: Boolean = false,
    private val onModelReady: suspend (CatalogueModel, File) -> Unit = { _, _ -> }
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val downloadingDir: File
        get() = File(modelsDirectory, ".downloading").apply {
            if (!exists()) mkdirs()
        }

    private val _downloadStates = MutableStateFlow<Map<String, DownloadTaskState>>(emptyMap())
    val downloadStates: StateFlow<Map<String, DownloadTaskState>> = _downloadStates.asStateFlow()

    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val pausedIds = ConcurrentHashMap.newKeySet<String>()
    private val cancelledIds = ConcurrentHashMap.newKeySet<String>()

    init {
        restorePendingDownloads()
    }

    fun restorePendingDownloads() {
        val dir = downloadingDir
        val sidecars = dir.listFiles { file ->
            file.isFile && file.name.endsWith(".download.json")
        } ?: return

        val restored = mutableMapOf<String, DownloadTaskState>()
        for (sidecarFile in sidecars) {
            runCatching {
                val record = json.decodeFromString<DownloadSidecar>(sidecarFile.readText())
                val partFile = partFileFor(record.fileName)
                val actualBytes = if (partFile.exists()) partFile.length() else 0L
                if (actualBytes > 0L || record.status == "FAILED") {
                    restored[record.modelId] = when (record.status) {
                        "FAILED" -> DownloadTaskState.Failed(
                            message = "Previous download did not finish. Tap Retry to resume.",
                            downloadedBytes = actualBytes,
                            totalBytes = record.totalBytes
                        )
                        else -> DownloadTaskState.Paused(
                            downloadedBytes = actualBytes,
                            totalBytes = record.totalBytes
                        )
                    }
                }
            }
        }
        if (restored.isNotEmpty()) {
            _downloadStates.update { current -> restored + current }
        }
    }

    fun startOrResume(model: CatalogueModel) {
        if (!model.verification.isVerified ||
            !ModelVerifier.isDirectGgufDownloadUrl(model.downloadUrl, allowLocalhostForTesting)
        ) {
            _downloadStates.update {
                it + (model.id to DownloadTaskState.Failed(
                    message = "Model failed verification; download blocked.",
                    downloadedBytes = 0L,
                    totalBytes = model.fileSizeBytes
                ))
            }
            return
        }

        if (activeJobs[model.id]?.isActive == true) return
        pausedIds.remove(model.id)
        cancelledIds.remove(model.id)

        val job = scope.launch(Dispatchers.IO) {
            executeDownload(model)
        }
        activeJobs[model.id] = job
    }

    fun pause(modelId: String) {
        pausedIds.add(modelId)
        activeJobs.remove(modelId)?.cancel()
    }

    fun resume(model: CatalogueModel) {
        startOrResume(model)
    }

    fun retry(model: CatalogueModel) {
        startOrResume(model)
    }

    fun cancel(modelId: String, fileName: String? = null) {
        cancelledIds.add(modelId)
        pausedIds.remove(modelId)
        activeJobs.remove(modelId)?.cancel()

        val resolvedFileName = fileName ?: findSidecarByModelId(modelId)?.fileName
        if (resolvedFileName != null) {
            partFileFor(resolvedFileName).delete()
            sidecarFileFor(resolvedFileName).delete()
        }
        _downloadStates.update { it - modelId }
    }

    fun cancelAll() {
        activeJobs.values.forEach { it.cancel() }
        activeJobs.clear()
    }

    private suspend fun executeDownload(model: CatalogueModel) {
        val safeFileName = sanitizeFileName(model.fileName)
        val partFile = partFileFor(safeFileName)
        val sidecarFile = sidecarFileFor(safeFileName)

        val existingSidecar = runCatching {
            if (sidecarFile.exists()) json.decodeFromString<DownloadSidecar>(sidecarFile.readText()) else null
        }.getOrNull()

        if (existingSidecar != null && existingSidecar.downloadUrl != model.downloadUrl) {
            partFile.delete()
        }

        var existingBytes = if (partFile.exists()) partFile.length() else 0L
        var expectedTotalBytes = model.fileSizeBytes
        if (expectedTotalBytes > 0L && existingBytes > expectedTotalBytes) {
            partFile.delete()
            existingBytes = 0L
        }

        val initialEtag = existingSidecar?.eTag
        var trustedSha256 = model.expectedSha256 ?: existingSidecar?.expectedSha256

        updateState(
            model.id,
            DownloadTaskState.Downloading(
                downloadedBytes = existingBytes,
                totalBytes = expectedTotalBytes,
                bytesPerSecond = 0L
            )
        )

        var totalWritten = existingBytes
        var currentEtag = initialEtag

        try {
            if (expectedTotalBytes <= 0L || existingBytes < expectedTotalBytes) {
                var streamResponse: DownloadStreamResponse? = null
                try {
                    streamResponse = httpClient.openDownloadStream(
                        url = model.downloadUrl,
                        startOffsetBytes = existingBytes,
                        ifRangeETag = initialEtag
                    )
                } catch (rse: RangeSatisfiedOrInvalidException) {
                    val serverTotal = rse.totalBytes ?: expectedTotalBytes
                    if (serverTotal > 0L && existingBytes == serverTotal) {
                        expectedTotalBytes = serverTotal
                    } else {
                        partFile.delete()
                        existingBytes = 0L
                        totalWritten = 0L
                        streamResponse = httpClient.openDownloadStream(
                            url = model.downloadUrl,
                            startOffsetBytes = 0L,
                            ifRangeETag = null
                        )
                    }
                }

                if (streamResponse != null) {
                    streamResponse.use { resp ->
                        if (!ModelVerifier.isTrustedRedirectTargetUrl(
                                originalUrl = model.downloadUrl,
                                finalUrl = resp.finalUrl,
                                allowLocalhost = allowLocalhostForTesting
                            )
                        ) {
                            throw SecurityException("Blocked untrusted redirect host: ${resp.finalUrl}")
                        }
                        val append = resp.isPartialContent && existingBytes > 0L
                        if (!append && existingBytes > 0L) {
                            partFile.delete()
                            totalWritten = 0L
                        }
                        if ((resp.totalBytes ?: 0L) > 0L) {
                            expectedTotalBytes = resp.totalBytes!!
                        }
                        currentEtag = resp.eTag ?: currentEtag
                        if (trustedSha256.isNullOrBlank() && !resp.linkedSha256.isNullOrBlank()) {
                            trustedSha256 = resp.linkedSha256
                        }

                        writeSidecar(
                            sidecarFile,
                            DownloadSidecar(
                                modelId = model.id,
                                fileName = safeFileName,
                                downloadUrl = model.downloadUrl,
                                totalBytes = expectedTotalBytes,
                                downloadedBytes = totalWritten,
                                eTag = currentEtag,
                                expectedSha256 = trustedSha256,
                                expectedMd5 = model.expectedMd5,
                                status = "DOWNLOADING"
                            )
                        )

                        FileOutputStream(partFile, append).use { fos ->
                            val buffer = ByteArray(64 * 1024)
                            var lastUiAt = System.currentTimeMillis()
                            var bytesSinceTick = 0L
                            var bytesSinceSave = 0L

                            while (currentCoroutineContext().isActive) {
                                val read = resp.inputStream.read(buffer)
                                if (read <= 0) break

                                fos.write(buffer, 0, read)
                                totalWritten += read
                                bytesSinceTick += read
                                bytesSinceSave += read

                                val now = System.currentTimeMillis()
                                val elapsedMs = now - lastUiAt
                                if (elapsedMs >= 150L) {
                                    val bps = (bytesSinceTick * 1000L) / elapsedMs.coerceAtLeast(1L)
                                    updateState(
                                        model.id,
                                        DownloadTaskState.Downloading(
                                            downloadedBytes = totalWritten,
                                            totalBytes = expectedTotalBytes,
                                            bytesPerSecond = bps
                                        )
                                    )
                                    lastUiAt = now
                                    bytesSinceTick = 0L
                                }

                                if (bytesSinceSave >= 1024L * 1024L) {
                                    bytesSinceSave = 0L
                                    writeSidecar(
                                        sidecarFile,
                                        DownloadSidecar(
                                            modelId = model.id,
                                            fileName = safeFileName,
                                            downloadUrl = model.downloadUrl,
                                            totalBytes = expectedTotalBytes,
                                            downloadedBytes = totalWritten,
                                            eTag = currentEtag,
                                            expectedSha256 = trustedSha256,
                                            expectedMd5 = model.expectedMd5,
                                            status = "DOWNLOADING"
                                        )
                                    )
                                }
                            }
                            fos.flush()
                        }
                    }
                }
            }

            if (cancelledIds.remove(model.id)) {
                partFile.delete()
                sidecarFile.delete()
                _downloadStates.update { it - model.id }
                return
            }

            if (pausedIds.remove(model.id) || !currentCoroutineContext().isActive) {
                val actualLen = if (partFile.exists()) partFile.length() else totalWritten
                writeSidecar(
                    sidecarFile,
                    DownloadSidecar(
                        modelId = model.id,
                        fileName = safeFileName,
                        downloadUrl = model.downloadUrl,
                        totalBytes = expectedTotalBytes,
                        downloadedBytes = actualLen,
                        eTag = currentEtag,
                        expectedSha256 = trustedSha256,
                        expectedMd5 = model.expectedMd5,
                        status = "PAUSED"
                    )
                )
                updateState(model.id, DownloadTaskState.Paused(actualLen, expectedTotalBytes))
                return
            }

            // Verification stage
            val actualSize = partFile.length()
            if (expectedTotalBytes > 0L && actualSize != expectedTotalBytes) {
                throw IllegalStateException(
                    "Downloaded size mismatch (expected $expectedTotalBytes bytes, got $actualSize bytes)."
                )
            }

            updateState(model.id, DownloadTaskState.Verifying("Inspecting GGUF header..."))
            val header = GgufHeaderReader.inspectFile(partFile)
            if (!header.isValidGguf) {
                partFile.delete()
                sidecarFile.delete()
                throw IllegalStateException(header.errorReason ?: "Downloaded file is not a valid GGUF model.")
            }

            val hashStatus = verifyIntegrityHashes(
                modelId = model.id,
                file = partFile,
                expectedSha256 = trustedSha256,
                expectedMd5 = model.expectedMd5
            )

            val targetFile = resolveUniqueTargetFile(safeFileName)
            if (!partFile.renameTo(targetFile)) {
                partFile.copyTo(targetFile, overwrite = true)
                partFile.delete()
            }
            sidecarFile.delete()

            updateState(
                model.id,
                DownloadTaskState.Completed(
                    filePath = targetFile.absolutePath,
                    hashStatus = hashStatus
                )
            )
            onModelReady(model, targetFile)
        } catch (ce: CancellationException) {
            if (cancelledIds.remove(model.id)) {
                partFile.delete()
                sidecarFile.delete()
                _downloadStates.update { it - model.id }
            } else {
                pausedIds.remove(model.id)
                val actualLen = if (partFile.exists()) partFile.length() else totalWritten
                writeSidecar(
                    sidecarFile,
                    DownloadSidecar(
                        modelId = model.id,
                        fileName = safeFileName,
                        downloadUrl = model.downloadUrl,
                        totalBytes = expectedTotalBytes,
                        downloadedBytes = actualLen,
                        eTag = currentEtag,
                        expectedSha256 = trustedSha256,
                        expectedMd5 = model.expectedMd5,
                        status = "PAUSED"
                    )
                )
                updateState(model.id, DownloadTaskState.Paused(actualLen, expectedTotalBytes))
            }
            throw ce
        } catch (e: Exception) {
            val actualLen = if (partFile.exists()) partFile.length() else 0L
            writeSidecar(
                sidecarFile,
                DownloadSidecar(
                    modelId = model.id,
                    fileName = safeFileName,
                    downloadUrl = model.downloadUrl,
                    totalBytes = expectedTotalBytes,
                    downloadedBytes = actualLen,
                    eTag = currentEtag,
                    expectedSha256 = trustedSha256,
                    expectedMd5 = model.expectedMd5,
                    status = "FAILED"
                )
            )
            updateState(
                model.id,
                DownloadTaskState.Failed(
                    message = e.message ?: "Download failed.",
                    downloadedBytes = actualLen,
                    totalBytes = expectedTotalBytes
                )
            )
        } finally {
            activeJobs.remove(model.id)
        }
    }

    private fun verifyIntegrityHashes(
        modelId: String,
        file: File,
        expectedSha256: String?,
        expectedMd5: String?
    ): String {
        val cleanSha = expectedSha256?.trim()?.lowercase()?.takeIf { it.length == 64 }
        if (cleanSha != null) {
            updateState(modelId, DownloadTaskState.Verifying("Verifying SHA-256 checksum..."))
            val actualSha = computeDigestHex(file, "SHA-256")
            if (actualSha != cleanSha) {
                file.delete()
                throw SecurityException(
                    "SHA-256 verification failed (expected ${cleanSha.take(12)}..., got ${actualSha.take(12)}...)."
                )
            }
            return "SHA-256 verified"
        }

        val cleanMd5 = expectedMd5?.trim()?.lowercase()?.takeIf { it.length == 32 }
        if (cleanMd5 != null) {
            updateState(modelId, DownloadTaskState.Verifying("Verifying MD5 checksum..."))
            val actualMd5 = computeDigestHex(file, "MD5")
            if (actualMd5 != cleanMd5) {
                file.delete()
                throw SecurityException(
                    "MD5 verification failed (expected ${cleanMd5.take(12)}..., got ${actualMd5.take(12)}...)."
                )
            }
            return "MD5 verified (SHA-256 not published)"
        }

        return "GGUF header verified (no trusted SHA-256 published)"
    }

    suspend fun computeSha256(file: File): String = withContext(Dispatchers.IO) {
        computeDigestHex(file, "SHA-256")
    }

    private fun computeDigestHex(file: File, algorithm: String): String {
        val digest = MessageDigest.getInstance(algorithm)
        val buffer = ByteArray(64 * 1024)
        FileInputStream(file).use { fis ->
            while (true) {
                val read = fis.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun updateState(modelId: String, state: DownloadTaskState) {
        _downloadStates.update { it + (modelId to state) }
    }

    private fun writeSidecar(file: File, sidecar: DownloadSidecar) {
        runCatching {
            file.writeText(json.encodeToString(sidecar))
        }
    }

    private fun findSidecarByModelId(modelId: String): DownloadSidecar? {
        val files = downloadingDir.listFiles { f -> f.isFile && f.name.endsWith(".download.json") }
            ?: return null
        for (file in files) {
            val parsed = runCatching { json.decodeFromString<DownloadSidecar>(file.readText()) }.getOrNull()
            if (parsed?.modelId == modelId) return parsed
        }
        return null
    }

    private fun partFileFor(safeFileName: String): File = File(downloadingDir, "$safeFileName.part")
    private fun sidecarFileFor(safeFileName: String): File = File(downloadingDir, "$safeFileName.download.json")

    private fun sanitizeFileName(raw: String): String {
        val cleaned = raw.substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .trim('_')
        val ensured = if (cleaned.isBlank()) "model.gguf" else cleaned
        return if (ensured.endsWith(".gguf", ignoreCase = true)) ensured else "$ensured.gguf"
    }

    private fun resolveUniqueTargetFile(fileName: String): File {
        val initial = File(modelsDirectory, fileName)
        if (!initial.exists()) return initial
        val base = fileName.removeSuffix(".gguf").removeSuffix(".GGUF")
        var idx = 1
        while (true) {
            val candidate = File(modelsDirectory, "${base}_$idx.gguf")
            if (!candidate.exists()) return candidate
            idx++
        }
    }
}
