package com.example.model

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class GgufHeaderSummary(
    val isValidGguf: Boolean,
    val formatVersion: Int = 0,
    val tensorCount: Long = 0L,
    val metadataKvCount: Long = 0L,
    val architecture: String? = null,
    val modelName: String? = null,
    val fileTypeLabel: String? = null,
    val chatTemplate: String? = null,
    val contextLength: Int? = null,
    val errorReason: String? = null
)

object GgufHeaderReader {
    private const val GGUF_MAGIC = 0x46554747 // "GGUF" little-endian
    private const val MAX_STRING_BYTES = 1024 * 1024
    private const val MAX_KV_TO_SCAN = 256

    private enum class GgufValueType(val code: Int) {
        UINT8(0),
        INT8(1),
        UINT16(2),
        INT16(3),
        UINT32(4),
        INT32(5),
        FLOAT32(6),
        BOOL(7),
        STRING(8),
        ARRAY(9),
        UINT64(10),
        INT64(11),
        FLOAT64(12);

        companion object {
            fun fromCode(code: Int): GgufValueType? = entries.firstOrNull { it.code == code }
        }
    }

    fun inspectFile(file: File): GgufHeaderSummary {
        if (!file.exists() || !file.isFile) {
            return GgufHeaderSummary(isValidGguf = false, errorReason = "File does not exist.")
        }
        return try {
            FileInputStream(file).use { fis ->
                inspectStream(BufferedInputStream(fis, 64 * 1024))
            }
        } catch (e: Exception) {
            GgufHeaderSummary(
                isValidGguf = false,
                errorReason = e.message ?: "Unable to read GGUF header."
            )
        }
    }

    fun inspectStream(inputStream: InputStream): GgufHeaderSummary {
        val dis = DataInputStream(inputStream)
        val magic = readIntLE(dis)
        if (magic != GGUF_MAGIC) {
            return GgufHeaderSummary(
                isValidGguf = false,
                errorReason = "Not a GGUF file (missing 'GGUF' magic header)."
            )
        }

        val version = readIntLE(dis)
        if (version !in 1..3) {
            return GgufHeaderSummary(
                isValidGguf = false,
                formatVersion = version,
                errorReason = "Unsupported GGUF version $version (expected 1..3)."
            )
        }

        val tensorCount = if (version >= 2) readLongLE(dis) else readIntLE(dis).toLong() and 0xFFFFFFFFL
        val kvCount = if (version >= 2) readLongLE(dis) else readIntLE(dis).toLong() and 0xFFFFFFFFL

        if (tensorCount < 0 || kvCount < 0) {
            return GgufHeaderSummary(
                isValidGguf = false,
                formatVersion = version,
                errorReason = "Corrupt GGUF counts."
            )
        }

        var architecture: String? = null
        var modelName: String? = null
        var fileType: Int? = null
        var chatTemplate: String? = null
        var contextLength: Int? = null

        val limit = minOf(kvCount, MAX_KV_TO_SCAN.toLong()).toInt()
        for (i in 0 until limit) {
            val key = readString(dis, version) ?: break
            val typeCode = readIntLE(dis)
            val vType = GgufValueType.fromCode(typeCode) ?: break

            when {
                key == "general.architecture" && vType == GgufValueType.STRING -> {
                    architecture = readString(dis, version)
                }
                key == "general.name" && vType == GgufValueType.STRING -> {
                    modelName = readString(dis, version)
                }
                key == "general.file_type" && (vType == GgufValueType.UINT32 || vType == GgufValueType.INT32) -> {
                    fileType = readIntLE(dis)
                }
                key == "tokenizer.chat_template" && vType == GgufValueType.STRING -> {
                    chatTemplate = readString(dis, version)
                }
                key.endsWith(".context_length") && (vType == GgufValueType.UINT32 || vType == GgufValueType.INT32) -> {
                    contextLength = readIntLE(dis)
                }
                else -> {
                    if (!skipValue(dis, vType, version)) break
                }
            }
        }

        return GgufHeaderSummary(
            isValidGguf = true,
            formatVersion = version,
            tensorCount = tensorCount,
            metadataKvCount = kvCount,
            architecture = architecture,
            modelName = modelName,
            fileTypeLabel = fileType?.let(::fileTypeToLabel),
            chatTemplate = chatTemplate,
            contextLength = contextLength
        )
    }

    private fun fileTypeToLabel(ft: Int): String = when (ft) {
        0 -> "F32"
        1 -> "F16"
        2 -> "Q4_0"
        3 -> "Q4_1"
        7 -> "Q8_0"
        8 -> "Q5_0"
        9 -> "Q5_1"
        10 -> "Q2_K"
        11 -> "Q3_K_S"
        12 -> "Q3_K_M"
        13 -> "Q3_K_L"
        14 -> "Q4_K_S"
        15 -> "Q4_K_M"
        16 -> "Q5_K_S"
        17 -> "Q5_K_M"
        18 -> "Q6_K"
        19 -> "IQ2_XXS"
        20 -> "IQ2_XS"
        21 -> "IQ3_XXS"
        22 -> "IQ1_S"
        23 -> "IQ4_NL"
        24 -> "IQ3_S"
        25 -> "IQ2_S"
        26 -> "IQ4_XS"
        27 -> "IQ3_M"
        else -> "Type-$ft"
    }

    private fun skipValue(dis: DataInputStream, vType: GgufValueType, version: Int): Boolean {
        return when (vType) {
            GgufValueType.UINT8, GgufValueType.INT8, GgufValueType.BOOL -> {
                skipExact(dis, 1)
                true
            }
            GgufValueType.UINT16, GgufValueType.INT16 -> {
                skipExact(dis, 2)
                true
            }
            GgufValueType.UINT32, GgufValueType.INT32, GgufValueType.FLOAT32 -> {
                skipExact(dis, 4)
                true
            }
            GgufValueType.UINT64, GgufValueType.INT64, GgufValueType.FLOAT64 -> {
                skipExact(dis, 8)
                true
            }
            GgufValueType.STRING -> {
                val len = if (version >= 2) readLongLE(dis) else readIntLE(dis).toLong() and 0xFFFFFFFFL
                if (len < 0 || len > 32L * 1024L * 1024L) return false
                skipExact(dis, len)
                true
            }
            GgufValueType.ARRAY -> {
                val elemTypeCode = readIntLE(dis)
                val elemType = GgufValueType.fromCode(elemTypeCode) ?: return false
                val count = if (version >= 2) readLongLE(dis) else readIntLE(dis).toLong() and 0xFFFFFFFFL
                if (count < 0 || count > 2_000_000L) return false
                val fixedSize = fixedByteSize(elemType)
                if (fixedSize != null) {
                    skipExact(dis, count * fixedSize)
                    true
                } else {
                    for (j in 0 until count) {
                        if (!skipValue(dis, elemType, version)) return false
                    }
                    true
                }
            }
        }
    }

    private fun fixedByteSize(vType: GgufValueType): Long? = when (vType) {
        GgufValueType.UINT8, GgufValueType.INT8, GgufValueType.BOOL -> 1L
        GgufValueType.UINT16, GgufValueType.INT16 -> 2L
        GgufValueType.UINT32, GgufValueType.INT32, GgufValueType.FLOAT32 -> 4L
        GgufValueType.UINT64, GgufValueType.INT64, GgufValueType.FLOAT64 -> 8L
        else -> null
    }

    private fun readString(dis: DataInputStream, version: Int): String? {
        val len = if (version >= 2) readLongLE(dis) else readIntLE(dis).toLong() and 0xFFFFFFFFL
        if (len < 0 || len > MAX_STRING_BYTES) return null
        val bytes = ByteArray(len.toInt())
        dis.readFully(bytes)
        return String(bytes, Charsets.UTF_8)
    }

    private fun skipExact(dis: DataInputStream, bytes: Long) {
        var remaining = bytes
        while (remaining > 0) {
            val skipped = dis.skip(remaining)
            if (skipped > 0) {
                remaining -= skipped
            } else {
                if (dis.read() == -1) throw EOFException("Unexpected EOF while skipping GGUF metadata.")
                remaining -= 1
            }
        }
    }

    private fun readIntLE(dis: DataInputStream): Int {
        val b = ByteArray(4)
        dis.readFully(b)
        return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).int
    }

    private fun readLongLE(dis: DataInputStream): Long {
        val b = ByteArray(8)
        dis.readFully(b)
        return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).long
    }
}
