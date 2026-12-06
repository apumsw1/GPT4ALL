package com.example.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelVerifierTest {

    private fun validProbe(url: String, sizeBytes: Long = 1024L * 1024L) = BinaryProbeResult(
        isReachable = true,
        statusCode = 206,
        finalUrl = url,
        contentType = "application/octet-stream",
        contentLengthBytes = sizeBytes,
        eTag = "\"abc123\"",
        linkedSha256 = null,
        acceptsRanges = true,
        hasGgufMagic = true
    )

    @Test
    fun `rejects catalogue webpage urls and non-resolve hf urls`() {
        assertFalse(ModelVerifier.isDirectGgufDownloadUrl("https://huggingface.co/models?library=gguf"))
        assertFalse(ModelVerifier.isDirectGgufDownloadUrl("https://gpt4all.io/models/gguf/"))
        assertFalse(ModelVerifier.isDirectGgufDownloadUrl("https://gpt4all.io/models/gguf"))
        assertFalse(ModelVerifier.isDirectGgufDownloadUrl("https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/blob/main/qwen.gguf"))
        assertFalse(ModelVerifier.isDirectGgufDownloadUrl("http://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/qwen.gguf"))
        assertTrue(ModelVerifier.isDirectGgufDownloadUrl("https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/qwen2.5-1.5b-instruct-q4_k_m.gguf"))
        assertTrue(ModelVerifier.isDirectGgufDownloadUrl("https://gpt4all.io/models/gguf/mistral-7b-openorca.gguf2.Q4_0.gguf"))
    }

    @Test
    fun `rejects missing license, publisher, size, non-gguf magic, or ram excess`() {
        val url = "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/qwen2.5-1.5b-instruct-q4_k_m.gguf"
        val sixGb = 6L * 1024 * 1024 * 1024

        // Valid case passes all 6 checks
        val ok = ModelVerifier.verifyCandidate(
            fileName = "qwen2.5-1.5b-instruct-q4_k_m.gguf",
            publisher = "Qwen",
            license = "apache-2.0",
            fileSizeBytes = 1_100_000_000L,
            downloadUrl = url,
            architecture = "qwen2",
            quantization = "Q4_K_M",
            tags = listOf("gguf", "text-generation"),
            isEmbeddingModel = false,
            ramRequiredBytes = null,
            deviceTotalRamBytes = sixGb,
            probe = validProbe(url, 1_100_000_000L)
        )
        assertTrue(ok.isVerified)

        // Missing license fails
        val noLicense = ModelVerifier.verifyCandidate(
            fileName = "qwen2.5-1.5b-instruct-q4_k_m.gguf",
            publisher = "Qwen",
            license = "",
            fileSizeBytes = 1_100_000_000L,
            downloadUrl = url,
            architecture = "qwen2",
            quantization = "Q4_K_M",
            tags = emptyList(),
            isEmbeddingModel = false,
            ramRequiredBytes = null,
            deviceTotalRamBytes = sixGb,
            probe = validProbe(url, 1_100_000_000L)
        )
        assertFalse(noLicense.isVerified)
        assertFalse(noLicense.licenseVerified)

        // HTML webpage response fails
        val htmlProbe = validProbe(url).copy(contentType = "text/html; charset=utf-8", hasGgufMagic = false)
        val htmlResult = ModelVerifier.verifyCandidate(
            fileName = "qwen2.5-1.5b-instruct-q4_k_m.gguf",
            publisher = "Qwen",
            license = "apache-2.0",
            fileSizeBytes = 1_100_000_000L,
            downloadUrl = url,
            architecture = "qwen2",
            quantization = "Q4_K_M",
            tags = emptyList(),
            isEmbeddingModel = false,
            ramRequiredBytes = null,
            deviceTotalRamBytes = sixGb,
            probe = htmlProbe
        )
        assertFalse(htmlResult.isVerified)
        assertFalse(htmlResult.downloadUrlVerified)

        // Exceeds device RAM fails compatibility
        val hugeModel = ModelVerifier.verifyCandidate(
            fileName = "llama-70b-q4_k_m.gguf",
            publisher = "meta",
            license = "llama3",
            fileSizeBytes = 40L * 1024 * 1024 * 1024,
            downloadUrl = url,
            architecture = "llama",
            quantization = "Q4_K_M",
            tags = emptyList(),
            isEmbeddingModel = false,
            ramRequiredBytes = null,
            deviceTotalRamBytes = sixGb,
            probe = validProbe(url, 40L * 1024 * 1024 * 1024)
        )
        assertFalse(hugeModel.isVerified)
        assertFalse(hugeModel.compatibilityVerified)

        // Split shard fails compatibility
        val split = ModelVerifier.evaluateCompatibility(
            fileName = "model-00001-of-00003.gguf",
            architecture = "llama",
            quantization = "Q4_K_M",
            tags = emptyList(),
            isEmbeddingModel = false,
            ramRequiredBytes = null,
            fileSizeBytes = 1_000_000L,
            deviceTotalRamBytes = sixGb
        )
        assertFalse(split.isCompatible)
    }

    @Test
    fun `accepts trusted Hugging Face Xet and LFS redirects and rejects untrusted redirect hosts`() {
        val originalUrl =
            "https://huggingface.co/bartowski/SmolLM2-1.7B-Instruct-GGUF/resolve/main/SmolLM2-1.7B-Instruct-Q4_K_M.gguf?download=true"
        val sixGb = 6L * 1024 * 1024 * 1024

        val xetRedirectUrl =
            "https://cas-bridge.xethub.hf.co/xet-bridge-us/67123456abcdef?X-Amz-Algorithm=AWS4-HMAC-SHA256"
        val lfsRedirectUrl =
            "https://cdn-lfs-us-1.hf.co/repos/ab/cd/1234567890abcdef"
        val evilRedirectUrl =
            "https://evil-cdn.example.com/payload.gguf"

        assertTrue(ModelVerifier.isDirectGgufDownloadUrl(originalUrl))
        assertTrue(ModelVerifier.isTrustedRedirectTargetUrl(originalUrl, xetRedirectUrl))
        assertTrue(ModelVerifier.isTrustedRedirectTargetUrl(originalUrl, lfsRedirectUrl))
        assertFalse(ModelVerifier.isTrustedRedirectTargetUrl(originalUrl, evilRedirectUrl))
        assertFalse(ModelVerifier.isTrustedRedirectTargetUrl(originalUrl, "http://xethub.hf.co/insecure"))

        val verifiedXet = ModelVerifier.verifyCandidate(
            fileName = "SmolLM2-1.7B-Instruct-Q4_K_M.gguf",
            publisher = "bartowski",
            license = "Apache-2.0",
            fileSizeBytes = 1_055_609_824L,
            downloadUrl = originalUrl,
            architecture = "llama",
            quantization = "Q4_K_M",
            tags = listOf("gguf", "text-generation"),
            isEmbeddingModel = false,
            ramRequiredBytes = null,
            deviceTotalRamBytes = sixGb,
            probe = validProbe(xetRedirectUrl, 1_055_609_824L)
        )
        assertTrue(verifiedXet.isVerified)

        val rejectedEvil = ModelVerifier.verifyCandidate(
            fileName = "SmolLM2-1.7B-Instruct-Q4_K_M.gguf",
            publisher = "bartowski",
            license = "Apache-2.0",
            fileSizeBytes = 1_055_609_824L,
            downloadUrl = originalUrl,
            architecture = "llama",
            quantization = "Q4_K_M",
            tags = listOf("gguf", "text-generation"),
            isEmbeddingModel = false,
            ramRequiredBytes = null,
            deviceTotalRamBytes = sixGb,
            probe = validProbe(evilRedirectUrl, 1_055_609_824L)
        )
        assertFalse(rejectedEvil.isVerified)
        assertFalse(rejectedEvil.downloadUrlVerified)
    }
}
