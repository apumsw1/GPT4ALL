package com.example.model

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream

class GgufModelManager(private val context: Context) {

    val modelsDirectory: File
        get() = File(context.filesDir, "models").apply {
            if (!exists()) mkdirs()
        }

    suspend fun listModels(): List<ImportedModel> = withContext(Dispatchers.IO) {
        val files = modelsDirectory.listFiles { file ->
            file.isFile && file.name.endsWith(".gguf", ignoreCase = true)
        }?.sortedByDescending { it.lastModified() } ?: emptyList()

        files.map { file ->
            val header = GgufHeaderReader.inspectFile(file)
            ImportedModel(
                id = file.absolutePath,
                fileName = file.name,
                filePath = file.absolutePath,
                sizeBytes = file.length(),
                architecture = header.architecture,
                displayName = header.modelName,
                quantization = header.fileTypeLabel,
                maxContextLength = header.contextLength,
                chatTemplate = header.chatTemplate,
                isValidGguf = header.isValidGguf,
                errorReason = header.errorReason
            )
        }
    }

    suspend fun importModelFromUri(
        uri: Uri,
        onProgress: (Float?) -> Unit
    ): Result<ImportedModel> = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val (rawName, reportedSize) = queryDisplayNameAndSize(uri)
        val sanitizedName = sanitizeFileName(rawName)
        if (!sanitizedName.endsWith(".gguf", ignoreCase = true)) {
            return@withContext Result.failure(
                IllegalArgumentException("Please select a .gguf model file (selected: $sanitizedName).")
            )
        }

        val targetFile = resolveUniqueTargetFile(sanitizedName)
        val tempFile = File(modelsDirectory, ".${targetFile.name}.importing")
        if (tempFile.exists()) {
            tempFile.delete()
        }

        try {
            val input = resolver.openInputStream(uri)
                ?: return@withContext Result.failure(
                    IllegalStateException("Unable to open the selected GGUF file from Android storage.")
                )

            input.use { stream ->
                BufferedOutputStream(FileOutputStream(tempFile), 64 * 1024).use { out ->
                    val buffer = ByteArray(64 * 1024)
                    var totalCopied = 0L
                    var lastReportedBucket = -1
                    while (true) {
                        val read = stream.read(buffer)
                        if (read <= 0) break

                        if (totalCopied == 0L && read >= 4) {
                            val isGguf = buffer[0] == 'G'.code.toByte() &&
                                buffer[1] == 'G'.code.toByte() &&
                                buffer[2] == 'U'.code.toByte() &&
                                buffer[3] == 'F'.code.toByte()
                            if (!isGguf) {
                                return@withContext Result.failure(
                                    IllegalArgumentException("Selected file does not have a valid GGUF header.")
                                )
                            }
                        }

                        out.write(buffer, 0, read)
                        totalCopied += read

                        if (reportedSize > 0L) {
                            val pct = (totalCopied.toFloat() / reportedSize.toFloat()).coerceIn(0f, 1f)
                            val bucket = (pct * 100).toInt()
                            if (bucket != lastReportedBucket) {
                                lastReportedBucket = bucket
                                onProgress(pct)
                            }
                        } else if (lastReportedBucket == -1) {
                            lastReportedBucket = 0
                            onProgress(null)
                        }
                    }
                    out.flush()
                }
            }

            val header = GgufHeaderReader.inspectFile(tempFile)
            if (!header.isValidGguf) {
                tempFile.delete()
                return@withContext Result.failure(
                    IllegalArgumentException(header.errorReason ?: "Imported file is not a valid GGUF model.")
                )
            }

            if (!tempFile.renameTo(targetFile)) {
                tempFile.delete()
                return@withContext Result.failure(
                    IllegalStateException("Failed to finalize imported model file in app storage.")
                )
            }

            Result.success(
                ImportedModel(
                    id = targetFile.absolutePath,
                    fileName = targetFile.name,
                    filePath = targetFile.absolutePath,
                    sizeBytes = targetFile.length(),
                    architecture = header.architecture,
                    displayName = header.modelName,
                    quantization = header.fileTypeLabel,
                    maxContextLength = header.contextLength,
                    chatTemplate = header.chatTemplate,
                    isValidGguf = true
                )
            )
        } catch (e: OutOfMemoryError) {
            tempFile.delete()
            Result.failure(IllegalStateException("Device ran out of memory while importing model."))
        } catch (e: Exception) {
            tempFile.delete()
            Result.failure(e)
        }
    }

    suspend fun deleteModel(model: ImportedModel): Boolean = withContext(Dispatchers.IO) {
        val file = File(model.filePath)
        !file.exists() || file.delete()
    }

    private fun queryDisplayNameAndSize(uri: Uri): Pair<String, Long> {
        var displayName: String? = null
        var size = -1L
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx >= 0) displayName = cursor.getString(nameIdx)
                if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx)
            }
        }
        val fallback = uri.lastPathSegment?.substringAfterLast('/') ?: "model.gguf"
        return (displayName ?: fallback) to size
    }

    private fun sanitizeFileName(raw: String): String {
        val cleaned = raw.substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .trim('_')
        return if (cleaned.isBlank()) "model.gguf" else cleaned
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
