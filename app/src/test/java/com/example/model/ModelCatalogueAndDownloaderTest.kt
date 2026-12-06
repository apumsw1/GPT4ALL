package com.example.model

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger

class ModelCatalogueAndDownloaderTest {

    private lateinit var tempDir: File
    private lateinit var server: HttpServer
    private lateinit var baseUrl: String
    private lateinit var ggufPayload: ByteArray
    private lateinit var ggufSha256: String
    private val failNextGet = AtomicInteger(0)
    private val rangeRequestsSeen = AtomicInteger(0)
    private val failHfSearchApi = AtomicInteger(0)

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("gpt4all_cat_test").toFile()
        ggufPayload = buildSyntheticGgufBytes(paddingBytes = 512 * 1024)
        ggufSha256 = sha256Hex(ggufPayload)

        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        baseUrl = "http://127.0.0.1:${server.address.port}"

        // Hugging Face Hub /api/models
        server.createContext("/api/models") { exchange ->
            val path = exchange.requestURI.path
            when {
                path == "/api/models" -> {
                    if (failHfSearchApi.get() > 0) {
                        sendJson(exchange, 500, """{"error":"search api unavailable"}""")
                        return@createContext
                    }
                    val json = """
                        [
                          {
                            "id": "bartowski/SmolLM2-1.7B-Instruct-GGUF",
                            "author": "bartowski",
                            "private": false,
                            "disabled": false,
                            "gated": false,
                            "tags": ["gguf", "llama", "text-generation", "license:apache-2.0"],
                            "cardData": { "license": "apache-2.0" },
                            "siblings": [
                              { "rfilename": "SmolLM2-1.7B-Instruct-Q4_K_M.gguf" }
                            ]
                          },
                          {
                            "id": "Qwen/Qwen2.5-0.5B-Instruct-GGUF",
                            "author": "Qwen",
                            "private": false,
                            "disabled": false,
                            "gated": false,
                            "tags": ["gguf", "qwen2", "text-generation", "license:apache-2.0"],
                            "cardData": { "license": "apache-2.0" },
                            "siblings": [
                              { "rfilename": "qwen2.5-0.5b-instruct-q4_k_m.gguf" }
                            ]
                          },
                          {
                            "id": "Gated/Secret-GGUF",
                            "author": "Gated",
                            "private": false,
                            "disabled": false,
                            "gated": "manual",
                            "tags": ["gguf", "llama", "license:llama3"],
                            "siblings": [
                              { "rfilename": "secret-q4_k_m.gguf" }
                            ]
                          },
                          {
                            "id": "NoLicense/NoLic-GGUF",
                            "author": "NoLicense",
                            "private": false,
                            "disabled": false,
                            "gated": false,
                            "tags": ["gguf", "llama"],
                            "siblings": [
                              { "rfilename": "nolic-q4_k_m.gguf" }
                            ]
                          }
                        ]
                    """.trimIndent()
                    sendJson(exchange, 200, json)
                }
                path == "/api/models/bartowski/SmolLM2-1.7B-Instruct-GGUF/tree/main" -> {
                    val json = """
                        [
                          {
                            "type": "file",
                            "path": "SmolLM2-1.7B-Instruct-Q4_K_M.gguf",
                            "size": ${ggufPayload.size},
                            "lfs": {
                              "oid": "$ggufSha256",
                              "size": ${ggufPayload.size}
                            }
                          }
                        ]
                    """.trimIndent()
                    sendJson(exchange, 200, json)
                }
                path == "/api/models/Qwen/Qwen2.5-0.5B-Instruct-GGUF/tree/main" -> {
                    val json = """
                        [
                          {
                            "type": "file",
                            "path": "qwen2.5-0.5b-instruct-q4_k_m.gguf",
                            "size": ${ggufPayload.size},
                            "lfs": {
                              "oid": "$ggufSha256",
                              "size": ${ggufPayload.size}
                            }
                          }
                        ]
                    """.trimIndent()
                    sendJson(exchange, 200, json)
                }
                else -> sendJson(exchange, 404, "{}")
            }
        }

        // Secondary GPT4All models3.json
        server.createContext("/models/models3.json") { exchange ->
            val json = """
                [
                  {
                    "name": "GPT4All Mini Test",
                    "filename": "gpt4all-mini-q4_0.gguf",
                    "filesize": "${ggufPayload.size}",
                    "license": "MIT",
                    "publisher": "Nomic AI / GPT4All",
                    "ramrequired": "1",
                    "quant": "Q4_0",
                    "type": "llama",
                    "url": "$baseUrl/models/gguf/gpt4all-mini-q4_0.gguf"
                  },
                  {
                    "name": "Broken Webpage Entry",
                    "filename": "webpage.gguf",
                    "filesize": "${ggufPayload.size}",
                    "license": "MIT",
                    "type": "llama",
                    "url": "https://gpt4all.io/models/gguf/"
                  }
                ]
            """.trimIndent()
            sendJson(exchange, 200, json)
        }

        // Featured SmolLM2 endpoint simulates 302 redirect to opaque CDN path without .gguf extension
        server.createContext("/bartowski/SmolLM2-1.7B-Instruct-GGUF/resolve/main/SmolLM2-1.7B-Instruct-Q4_K_M.gguf") { exchange ->
            exchange.responseHeaders.add("Location", "$baseUrl/xet-bridge-us/opaque-blob-id-671234?token=signed")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        server.createContext("/xet-bridge-us/opaque-blob-id-671234") { exchange ->
            serveBinaryWithRange(exchange, ggufPayload)
        }

        // Direct GGUF binary endpoints supporting HEAD + Range
        server.createContext("/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/qwen2.5-0.5b-instruct-q4_k_m.gguf") { exchange ->
            serveBinaryWithRange(exchange, ggufPayload)
        }
        server.createContext("/models/gguf/gpt4all-mini-q4_0.gguf") { exchange ->
            serveBinaryWithRange(exchange, ggufPayload)
        }
        server.createContext("/corrupt.gguf") { exchange ->
            val corrupt = ggufPayload.copyOf().apply {
                this[size - 1] = (this[size - 1].toInt() xor 0xFF).toByte()
            }
            serveBinaryWithRange(exchange, corrupt)
        }

        server.start()
    }

    @After
    fun tearDown() {
        server.stop(0)
        tempDir.deleteRecursively()
    }

    @Test
    fun `fetches primary and secondary catalogues, deduplicates featured SmolLM2, and survives search API outage`() = runBlocking {
        val client = HttpUrlConnectionModelHttpClient(allowInsecureLocalhostForTesting = true)
        val repo = ModelCatalogueRepository(
            httpClient = client,
            huggingFaceBaseUrl = baseUrl,
            gpt4AllModelsJsonUrl = "$baseUrl/models/models3.json",
            gpt4AllGgufDirectoryUrl = "$baseUrl/models/gguf/",
            allowLocalhostForTesting = true
        )

        val result = repo.fetchCatalogue(
            sourceFilter = CatalogueSourceFilter.ALL,
            searchQuery = "",
            deviceTotalRamBytes = 8L * 1024 * 1024 * 1024
        )
        assertTrue(result.isSuccess)
        val fetch = result.getOrThrow()

        // Featured SmolLM2 + Qwen + GPT4All Mini = 3 verified models (SmolLM2 must not duplicate!)
        assertEquals(3, fetch.verifiedModels.size)
        assertEquals(1, fetch.verifiedModels.count { it.fileName == ModelCatalogueRepository.FEATURED_SMOLLM2_FILENAME })
        assertTrue(fetch.rejectedCount >= 3)

        val featured = fetch.verifiedModels[0]
        assertTrue(featured.isFeatured)
        assertEquals("SmolLM2 1.7B Instruct", featured.name)
        assertEquals("bartowski", featured.publisher)
        assertEquals("Apache-2.0", featured.license)
        assertEquals("Q4_K_M", featured.quantization)
        assertEquals(
            "$baseUrl/bartowski/SmolLM2-1.7B-Instruct-GGUF/resolve/main/SmolLM2-1.7B-Instruct-Q4_K_M.gguf?download=true",
            featured.downloadUrl
        )
        assertEquals(ggufSha256, featured.expectedSha256)
        assertTrue(featured.verification.isVerified)

        val qwenModel = fetch.verifiedModels[1]
        assertEquals(ModelSource.HUGGING_FACE, qwenModel.source)
        assertEquals("Qwen", qwenModel.publisher)

        val gpt4AllModel = fetch.verifiedModels[2]
        assertEquals(ModelSource.GPT4ALL_OFFICIAL, gpt4AllModel.source)
        assertEquals("MIT", gpt4AllModel.license)

        // When live HF search API fails, featured SmolLM2 still appears on initial load and SmolLM2 search
        failHfSearchApi.set(1)
        val searchFallback = repo.fetchCatalogue(
            sourceFilter = CatalogueSourceFilter.PRIMARY_HUGGING_FACE,
            searchQuery = "SmolLM2",
            deviceTotalRamBytes = 8L * 1024 * 1024 * 1024
        )
        assertTrue(searchFallback.isSuccess)
        val fallbackModels = searchFallback.getOrThrow().verifiedModels
        assertEquals(1, fallbackModels.size)
        assertEquals(ModelCatalogueRepository.FEATURED_SMOLLM2_FILENAME, fallbackModels[0].fileName)
        assertTrue(fallbackModels[0].isFeatured)
    }

    @Test
    fun `supports pause, resume via HTTP Range, retry, cancel, and SHA-256 verification`() = runBlocking {
        val client = HttpUrlConnectionModelHttpClient(allowInsecureLocalhostForTesting = true)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val modelsDir = File(tempDir, "models").apply { mkdirs() }
        var completedFile: File? = null

        val downloader = ResumableModelDownloader(
            modelsDirectory = modelsDir,
            httpClient = client,
            scope = scope,
            allowLocalhostForTesting = true,
            onModelReady = { _, file -> completedFile = file }
        )

        val downloadUrl = "$baseUrl/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/qwen2.5-0.5b-instruct-q4_k_m.gguf"
        val model = CatalogueModel(
            id = "hf:qwen-test",
            source = ModelSource.HUGGING_FACE,
            name = "Qwen 0.5B",
            fileName = "qwen2.5-0.5b-instruct-q4_k_m.gguf",
            repoId = "Qwen/Qwen2.5-0.5B-Instruct-GGUF",
            publisher = "Qwen",
            license = "apache-2.0",
            fileFormat = "GGUF",
            quantization = "Q4_K_M",
            architecture = "qwen2",
            parameters = "0.5B",
            ramRequiredBytes = null,
            fileSizeBytes = ggufPayload.size.toLong(),
            downloadUrl = downloadUrl,
            expectedSha256 = ggufSha256,
            expectedMd5 = null,
            description = null,
            verification = CatalogueVerification(
                formatVerified = true,
                fileSizeVerified = true,
                publisherVerified = true,
                licenseVerified = true,
                downloadUrlVerified = true,
                compatibilityVerified = true,
                compatibilityNote = "ARM64 CPU compatible"
            )
        )

        // Pre-seed partial .part file (half downloaded) to simulate paused transfer across restart
        val downloadingDir = File(modelsDir, ".downloading").apply { mkdirs() }
        val partFile = File(downloadingDir, "${model.fileName}.part")
        val splitAt = ggufPayload.size / 2
        partFile.writeBytes(ggufPayload.copyOfRange(0, splitAt))

        // Force first GET attempt to fail with HTTP 500 so Retry flow is also exercised
        failNextGet.set(1)
        rangeRequestsSeen.set(0)
        downloader.resume(model)

        waitUntil { downloader.downloadStates.value[model.id] is DownloadTaskState.Failed }
        assertTrue(partFile.exists())
        assertEquals(splitAt.toLong(), partFile.length())

        // Now Retry -> resumes from splitAt via HTTP 206 Partial Content and passes SHA-256
        downloader.retry(model)
        waitUntil { downloader.downloadStates.value[model.id] is DownloadTaskState.Completed }

        val completed = downloader.downloadStates.value[model.id] as DownloadTaskState.Completed
        assertEquals("SHA-256 verified", completed.hashStatus)
        assertTrue(rangeRequestsSeen.get() >= 1)
        assertTrue(completedFile != null && completedFile!!.exists())
        assertEquals(ggufSha256, downloader.computeSha256(completedFile!!))
        assertFalse(partFile.exists())

        // Test SHA-256 mismatch detection rejects corrupt download
        val corruptModel = model.copy(
            id = "hf:corrupt-test",
            fileName = "corrupt.gguf",
            downloadUrl = "$baseUrl/corrupt.gguf"
        )
        downloader.startOrResume(corruptModel)
        waitUntil { downloader.downloadStates.value[corruptModel.id] is DownloadTaskState.Failed }
        val failed = downloader.downloadStates.value[corruptModel.id] as DownloadTaskState.Failed
        assertTrue(failed.message.contains("SHA-256 verification failed"))
        assertFalse(File(modelsDir, "corrupt.gguf").exists())

        // Test Cancel deletes failed/partial artifacts and clears state
        downloader.cancel(corruptModel.id, corruptModel.fileName)
        assertFalse(downloader.downloadStates.value.containsKey(corruptModel.id))

        scope.cancel()
    }

    private fun serveBinaryWithRange(exchange: HttpExchange, payload: ByteArray) {
        val method = exchange.requestMethod
        if (method == "GET" && failNextGet.getAndDecrement() > 0) {
            exchange.sendResponseHeaders(500, -1)
            exchange.close()
            return
        }

        exchange.responseHeaders.add("Content-Type", "application/octet-stream")
        exchange.responseHeaders.add("Accept-Ranges", "bytes")
        exchange.responseHeaders.add("ETag", "\"$ggufSha256\"")

        if (method == "HEAD") {
            exchange.responseHeaders.add("Content-Length", payload.size.toString())
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
            return
        }

        val rangeHeader = exchange.requestHeaders.getFirst("Range")
        if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
            rangeRequestsSeen.incrementAndGet()
            val spec = rangeHeader.removePrefix("bytes=").split("-")
            val start = spec[0].toInt()
            val end = if (spec.size > 1 && spec[1].isNotBlank()) {
                spec[1].toInt().coerceAtMost(payload.size - 1)
            } else {
                payload.size - 1
            }
            val slice = payload.copyOfRange(start, end + 1)
            exchange.responseHeaders.add("Content-Range", "bytes $start-$end/${payload.size}")
            exchange.sendResponseHeaders(206, slice.size.toLong())
            exchange.responseBody.use { it.write(slice) }
        } else {
            exchange.sendResponseHeaders(200, payload.size.toLong())
            exchange.responseBody.use { it.write(payload) }
        }
    }

    private fun sendJson(exchange: HttpExchange, status: Int, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        exchange.responseHeaders.add("Content-Type", "application/json")
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    private fun buildSyntheticGgufBytes(paddingBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("GGUF".toByteArray(Charsets.US_ASCII))
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(3).array())
        out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(1L).array())
        out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(1L).array())
        val key = "general.architecture".toByteArray(Charsets.UTF_8)
        out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(key.size.toLong()).array())
        out.write(key)
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(8).array())
        val value = "qwen2".toByteArray(Charsets.UTF_8)
        out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(value.size.toLong()).array())
        out.write(value)
        out.write(ByteArray(paddingBytes) { (it % 251).toByte() })
        return out.toByteArray()
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun waitUntil(timeoutMs: Long = 5000L, condition: () -> Boolean) {
        val start = System.currentTimeMillis()
        while (!condition()) {
            Thread.sleep(20)
            if (System.currentTimeMillis() - start > timeoutMs) {
                throw AssertionError("Timed out after ${timeoutMs}ms waiting for condition")
            }
        }
    }
}
