package com.example.model

import java.net.URI

data class CompatibilityEvaluation(
    val isCompatible: Boolean,
    val note: String
)

object ModelVerifier {

    private val SPLIT_GGUF_REGEX = Regex(".*-\\d{5}-of-\\d{5}\\.gguf$", RegexOption.IGNORE_CASE)
    private val MMPROJ_REGEX = Regex("(^|[_.-])mmproj([_.-]|$)", RegexOption.IGNORE_CASE)

    private val UNSUPPORTED_ARCH_HINTS = setOf(
        "clip", "whisper", "mamba", "rwkv", "bert", "nomic-bert", "roberta",
        "xlm-roberta", "jina-bert", "diffusion", "flux", "sdxl", "audio", "tts"
    )

    private val SUPPORTED_ARCH_HINTS = setOf(
        "llama", "llama2", "llama3", "mistral", "mixtral", "qwen", "qwen2",
        "qwen2moe", "phi", "phi2", "phi3", "gemma", "gemma2", "starcoder",
        "starcoder2", "stablelm", "command-r", "cohere", "deepseek", "deepseek2",
        "internlm", "internlm2", "olmo", "orion", "arctic", "baichuan", "chatglm",
        "falcon", "gpt2", "gptj", "gptneox", "mpt", "bloom", "persimmon",
        "openelm", "minicpm", "smollm", "tinyllama", "yi", "granite"
    )

    private val SUPPORTED_QUANTS = setOf(
        "Q2_K", "Q3_K_S", "Q3_K_M", "Q3_K_L", "Q4_0", "Q4_1",
        "Q4_K_S", "Q4_K_M", "Q5_0", "Q5_1", "Q5_K_S", "Q5_K_M",
        "Q6_K", "Q8_0", "IQ1_S", "IQ2_XXS", "IQ2_XS", "IQ2_S",
        "IQ3_XXS", "IQ3_S", "IQ3_M", "IQ4_NL", "IQ4_XS", "F16", "F32", "BF16"
    )

    fun isDirectGgufDownloadUrl(url: String, allowLocalhost: Boolean = false): Boolean {
        val parsed = try {
            URI(url.trim())
        } catch (_: Exception) {
            return false
        }
        val scheme = parsed.scheme?.lowercase() ?: return false
        val host = parsed.host?.lowercase() ?: return false
        val path = parsed.path?.lowercase() ?: return false

        val validScheme = scheme == "https" ||
            (allowLocalhost && scheme == "http" && (host == "127.0.0.1" || host == "localhost"))
        if (!validScheme) return false

        // Never treat catalogue/listing/blob HTML pages as direct binary download URLs
        if (path.endsWith("/")) return false
        if (isHuggingFaceHost(host)) {
            if (path == "/models" || path.startsWith("/models/") || path.contains("/blob/") || path.contains("/tree/")) {
                return false
            }
            if (!path.contains("/resolve/")) {
                return false
            }
        }
        if (isGpt4AllHost(host) && path == "/models/gguf") {
            return false
        }
        if (!path.endsWith(".gguf")) return false

        return true
    }

    fun isTrustedRedirectTargetUrl(
        originalUrl: String,
        finalUrl: String,
        allowLocalhost: Boolean = false
    ): Boolean {
        val orig = try {
            URI(originalUrl.trim())
        } catch (_: Exception) {
            return false
        }
        val target = try {
            URI(finalUrl.trim())
        } catch (_: Exception) {
            return false
        }
        val origHost = orig.host?.lowercase() ?: return false
        val targetScheme = target.scheme?.lowercase() ?: return false
        val targetHost = target.host?.lowercase() ?: return false

        val validScheme = targetScheme == "https" ||
            (allowLocalhost && targetScheme == "http" && (targetHost == "127.0.0.1" || targetHost == "localhost"))
        if (!validScheme) return false

        if (allowLocalhost && (origHost == "127.0.0.1" || origHost == "localhost")) {
            return targetHost == "127.0.0.1" || targetHost == "localhost"
        }

        return when {
            isHuggingFaceHost(origHost) -> isTrustedHuggingFaceDownloadHost(targetHost)
            isGpt4AllHost(origHost) -> isGpt4AllHost(targetHost) || isTrustedHuggingFaceDownloadHost(targetHost)
            else -> targetHost == origHost
        }
    }

    private fun isHuggingFaceHost(host: String): Boolean =
        host == "huggingface.co" || host.endsWith(".huggingface.co")

    private fun isTrustedHuggingFaceDownloadHost(host: String): Boolean =
        isHuggingFaceHost(host) ||
            host == "xethub.hf.co" ||
            host.endsWith(".xethub.hf.co") ||
            host == "hf.co" ||
            host.endsWith(".hf.co")

    private fun isGpt4AllHost(host: String): Boolean =
        host == "gpt4all.io" || host.endsWith(".gpt4all.io")

    fun inferQuantizationFromName(fileName: String): String? {
        val upper = fileName.uppercase()
        return SUPPORTED_QUANTS.sortedByDescending { it.length }
            .firstOrNull { quant ->
                Regex("(^|[._-])${Regex.escape(quant)}([._-]|\\.GGUF$)").containsMatchIn(upper)
            }
    }

    fun evaluateCompatibility(
        fileName: String,
        architecture: String?,
        quantization: String?,
        tags: List<String>,
        isEmbeddingModel: Boolean = false,
        ramRequiredBytes: Long? = null,
        fileSizeBytes: Long,
        deviceTotalRamBytes: Long
    ): CompatibilityEvaluation {
        if (!fileName.endsWith(".gguf", ignoreCase = true)) {
            return CompatibilityEvaluation(false, "Unsupported format (expected .gguf).")
        }
        if (SPLIT_GGUF_REGEX.matches(fileName)) {
            return CompatibilityEvaluation(false, "Split multi-part GGUF shards are not supported.")
        }
        if (MMPROJ_REGEX.containsMatchIn(fileName)) {
            return CompatibilityEvaluation(false, "Multimodal vision projector (mmproj) is not a standalone LLM.")
        }
        if (isEmbeddingModel) {
            return CompatibilityEvaluation(false, "Embedding-only model is not compatible with offline chat.")
        }

        val lowerTags = tags.map { it.lowercase() }.toSet()
        if (("feature-extraction" in lowerTags || "sentence-similarity" in lowerTags) &&
            "text-generation" !in lowerTags
        ) {
            return CompatibilityEvaluation(false, "Embedding/feature-extraction model is incompatible with chat.")
        }

        val normalizedArch = architecture?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
        if (normalizedArch != null && normalizedArch in UNSUPPORTED_ARCH_HINTS) {
            return CompatibilityEvaluation(false, "Architecture '$architecture' is not supported for offline chat.")
        }

        if (quantization != null) {
            val normalizedQuant = quantization.trim().uppercase()
            if (normalizedQuant.isNotBlank() && normalizedQuant !in SUPPORTED_QUANTS) {
                return CompatibilityEvaluation(false, "Quantization '$quantization' is unsupported.")
            }
        }

        if (deviceTotalRamBytes > 0L && fileSizeBytes > 0L) {
            val estimatedNeedBytes = maxOf(
                ramRequiredBytes ?: 0L,
                (fileSizeBytes * 1.25).toLong() + 384L * 1024L * 1024L
            )
            val safeBudgetBytes = (deviceTotalRamBytes * 0.90).toLong()
            if (estimatedNeedBytes > safeBudgetBytes) {
                return CompatibilityEvaluation(
                    false,
                    "Requires ~${formatApproxGb(estimatedNeedBytes)} RAM (exceeds device RAM budget)."
                )
            }
        }

        val archSupportedNote = when {
            normalizedArch != null && normalizedArch in SUPPORTED_ARCH_HINTS ->
                "ARM64 CPU compatible ($architecture)"
            else -> "ARM64 GGUF compatible"
        }
        return CompatibilityEvaluation(true, archSupportedNote)
    }

    fun verifyCandidate(
        fileName: String,
        publisher: String,
        license: String,
        fileSizeBytes: Long,
        downloadUrl: String,
        architecture: String?,
        quantization: String?,
        tags: List<String>,
        isEmbeddingModel: Boolean,
        ramRequiredBytes: Long?,
        deviceTotalRamBytes: Long,
        probe: BinaryProbeResult,
        allowLocalhost: Boolean = false
    ): CatalogueVerification {
        val reasons = mutableListOf<String>()

        val effectiveSize = maxOf(fileSizeBytes, probe.contentLengthBytes ?: 0L)
        val formatOk = fileName.endsWith(".gguf", ignoreCase = true) && probe.hasGgufMagic
        if (!formatOk) reasons += "Invalid GGUF file format"

        val sizeOk = effectiveSize > 0L
        if (!sizeOk) reasons += "Unknown file size"

        val publisherOk = publisher.isNotBlank()
        if (!publisherOk) reasons += "Missing publisher"

        val normalizedLicense = license.trim().lowercase()
        val licenseOk = normalizedLicense.isNotBlank() &&
            normalizedLicense != "unknown" &&
            normalizedLicense != "none" &&
            normalizedLicense != "n/a"
        if (!licenseOk) reasons += "Missing license"

        val urlOk = isDirectGgufDownloadUrl(downloadUrl, allowLocalhost) &&
            isTrustedRedirectTargetUrl(downloadUrl, probe.finalUrl, allowLocalhost) &&
            probe.isReachable &&
            !probe.isHtmlContent
        if (!urlOk) {
            reasons += (probe.errorReason ?: "Download URL or redirect target failed verification")
        }

        val compat = evaluateCompatibility(
            fileName = fileName,
            architecture = architecture,
            quantization = quantization,
            tags = tags,
            isEmbeddingModel = isEmbeddingModel,
            ramRequiredBytes = ramRequiredBytes,
            fileSizeBytes = effectiveSize,
            deviceTotalRamBytes = deviceTotalRamBytes
        )
        if (!compat.isCompatible) {
            reasons += compat.note
        }

        return CatalogueVerification(
            formatVerified = formatOk,
            fileSizeVerified = sizeOk,
            publisherVerified = publisherOk,
            licenseVerified = licenseOk,
            downloadUrlVerified = urlOk,
            compatibilityVerified = compat.isCompatible,
            compatibilityNote = compat.note,
            failureReasons = reasons
        )
    }

    private fun formatApproxGb(bytes: Long): String {
        val gb = bytes.toDouble() / (1024.0 * 1024.0 * 1024.0)
        return String.format("%.1f GB", gb)
    }
}
