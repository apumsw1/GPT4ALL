package com.example.viewmodel

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.model.EngineStatus
import com.example.model.GgufModelManager
import com.example.nativebridge.GenerationConfig
import com.example.nativebridge.LocalLlmEngine
import com.example.nativebridge.NativeModelInspection
import kotlinx.coroutines.delay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ChatViewModelTest {

    private class FakeLocalLlmEngine : LocalLlmEngine {
        var loaded = false
        var stopped = false
        var unloaded = false

        override fun initialize(context: android.content.Context): Result<String> =
            Result.success("GPT4All Test Engine")

        override fun getDeviceRamBytes(): Pair<Long, Long> =
            (8L * 1024 * 1024 * 1024) to (4L * 1024 * 1024 * 1024)

        override suspend fun inspectModel(
            modelPath: String,
            requestedContextLength: Int
        ): NativeModelInspection = NativeModelInspection(
            isValid = true,
            isEmbeddingModel = false,
            maxContextLength = 4096,
            layerCount = 16,
            requiredMemBytes = 512L * 1024 * 1024,
            systemTotalRamBytes = 8L * 1024 * 1024 * 1024,
            systemAvailableRamBytes = 4L * 1024 * 1024 * 1024,
            chatTemplate = "<|im_start|>user\n",
            errorMessage = null
        )

        override suspend fun loadModel(
            modelPath: String,
            contextLength: Int,
            threadCount: Int,
            onProgress: (Float) -> Unit
        ): Result<Int> {
            onProgress(0.5f)
            onProgress(1.0f)
            loaded = true
            return Result.success(contextLength)
        }

        override suspend fun generate(
            prompt: String,
            config: GenerationConfig,
            onTokenChunk: suspend (String) -> Unit
        ): Result<Unit> = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            stopped = false
            onTokenChunk("Hello ")
            delay(50)
            if (!stopped) {
                onTokenChunk("offline!")
            }
            Result.success(Unit)
        }

        override fun stopGeneration() {
            stopped = true
        }

        override suspend fun unloadModel() {
            loaded = false
            unloaded = true
        }

        override fun isModelLoaded(): Boolean = loaded

        override fun close() {
            loaded = false
        }
    }

    private fun writeSyntheticGguf(file: File) {
        val out = ByteArrayOutputStream()
        out.write("GGUF".toByteArray(Charsets.US_ASCII))
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(3).array())
        out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(1L).array())
        out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(1L).array())
        val key = "general.architecture".toByteArray(Charsets.UTF_8)
        out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(key.size.toLong()).array())
        out.write(key)
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(8).array())
        val value = "llama".toByteArray(Charsets.UTF_8)
        out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(value.size.toLong()).array())
        out.write(value)
        file.writeBytes(out.toByteArray())
    }

    private fun waitUntil(timeoutMs: Long = 5000L, describe: () -> String = { "" }, condition: () -> Boolean) {
        val start = System.currentTimeMillis()
        while (!condition()) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            Thread.sleep(20)
            if (System.currentTimeMillis() - start > timeoutMs) {
                throw AssertionError("Timed out after ${timeoutMs}ms waiting for condition. ${describe()}")
            }
        }
    }

    @Test
    fun `refuses chat when no model is loaded`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = ChatViewModel(app, FakeLocalLlmEngine(), GgufModelManager(app))

        waitUntil(describe = { "status=${vm.engineStatus.value}" }) {
            vm.engineStatus.value is EngineStatus.NoModelLoaded
        }
        assertNull(vm.loadedModel.value)

        vm.sendMessage("Hello")
        assertTrue(vm.uiState.value is ChatUiState.Error)
        assertTrue(vm.messages.value.isEmpty())
    }

    @Test
    fun `imports loads generates and unloads local gguf model`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val manager = GgufModelManager(app)
        manager.modelsDirectory.listFiles()?.forEach { it.delete() }

        val srcFile = File(app.cacheDir, "sample-test.gguf")
        writeSyntheticGguf(srcFile)

        val fakeEngine = FakeLocalLlmEngine()
        val vm = ChatViewModel(app, fakeEngine, manager)

        vm.importModelFromUri(Uri.fromFile(srcFile))
        waitUntil(describe = { "models=${vm.importedModels.value} importing=${vm.isImporting.value} ui=${vm.uiState.value}" }) {
            vm.importedModels.value.isNotEmpty() && !vm.isImporting.value
        }

        val imported = vm.importedModels.value.first()
        assertEquals("sample-test.gguf", imported.fileName)
        assertTrue(imported.isValidGguf)

        vm.loadModel(imported)
        waitUntil(describe = { "status=${vm.engineStatus.value} ui=${vm.uiState.value}" }) {
            vm.engineStatus.value is EngineStatus.ModelLoaded
        }
        assertTrue(fakeEngine.loaded)

        vm.sendMessage("Hi there")
        waitUntil(describe = { "msgs=${vm.messages.value} status=${vm.engineStatus.value} ui=${vm.uiState.value}" }) {
            vm.messages.value.size == 2 && vm.uiState.value is ChatUiState.Idle
        }
        assertEquals("Hello offline!", vm.messages.value[1].text)

        vm.unloadModel()
        waitUntil(describe = { "status=${vm.engineStatus.value}" }) {
            vm.engineStatus.value is EngineStatus.NoModelLoaded
        }
        assertFalse(fakeEngine.loaded)
        assertTrue(fakeEngine.unloaded)

        vm.deleteModel(imported)
        waitUntil(describe = { "models=${vm.importedModels.value}" }) {
            vm.importedModels.value.isEmpty()
        }
    }

    @Test
    fun `downloads featured SmolLM2 via in-app downloader, registers in model library, and loads into engine`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val manager = GgufModelManager(app)
        manager.modelsDirectory.listFiles()?.forEach { it.deleteRecursively() }

        val ggufOut = ByteArrayOutputStream().apply {
            write("GGUF".toByteArray(Charsets.US_ASCII))
            write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(3).array())
            write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(1L).array())
            write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(1L).array())
            val key = "general.architecture".toByteArray(Charsets.UTF_8)
            write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(key.size.toLong()).array())
            write(key)
            write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(8).array())
            val value = "llama".toByteArray(Charsets.UTF_8)
            write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(value.size.toLong()).array())
            write(value)
            write(ByteArray(64 * 1024) { (it % 251).toByte() })
        }
        val payload = ggufOut.toByteArray()
        val sha256 = java.security.MessageDigest.getInstance("SHA-256")
            .digest(payload)
            .joinToString("") { "%02x".format(it) }

        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        val baseUrl = "http://127.0.0.1:${server.address.port}"
        server.createContext("/api/models") { exchange ->
            val path = exchange.requestURI.path
            val body = if (path.endsWith("/tree/main")) {
                """[{"type":"file","path":"SmolLM2-1.7B-Instruct-Q4_K_M.gguf","size":${payload.size},"lfs":{"oid":"$sha256","size":${payload.size}}}]"""
            } else {
                "[]"
            }
            val bytes = body.toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.createContext("/bartowski/SmolLM2-1.7B-Instruct-GGUF/resolve/main/SmolLM2-1.7B-Instruct-Q4_K_M.gguf") { exchange ->
            exchange.responseHeaders.add("Location", "$baseUrl/xet/smollm2-blob")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        server.createContext("/xet/smollm2-blob") { exchange ->
            exchange.responseHeaders.add("Content-Type", "application/octet-stream")
            exchange.responseHeaders.add("Accept-Ranges", "bytes")
            if (exchange.requestMethod == "HEAD") {
                exchange.responseHeaders.add("Content-Length", payload.size.toString())
                exchange.sendResponseHeaders(200, -1)
                exchange.close()
            } else {
                val range = exchange.requestHeaders.getFirst("Range")
                if (range != null && range.startsWith("bytes=")) {
                    val parts = range.removePrefix("bytes=").split("-")
                    val start = parts[0].toInt()
                    val end = parts.getOrNull(1)?.toIntOrNull()?.coerceAtMost(payload.size - 1) ?: (payload.size - 1)
                    val slice = payload.copyOfRange(start, end + 1)
                    exchange.responseHeaders.add("Content-Range", "bytes $start-$end/${payload.size}")
                    exchange.sendResponseHeaders(206, slice.size.toLong())
                    exchange.responseBody.use { it.write(slice) }
                } else {
                    exchange.sendResponseHeaders(200, payload.size.toLong())
                    exchange.responseBody.use { it.write(payload) }
                }
            }
        }
        server.start()

        try {
            val client = com.example.model.HttpUrlConnectionModelHttpClient(allowInsecureLocalhostForTesting = true)
            val repo = com.example.model.ModelCatalogueRepository(
                httpClient = client,
                huggingFaceBaseUrl = baseUrl,
                gpt4AllModelsJsonUrl = "$baseUrl/models/models3.json",
                gpt4AllGgufDirectoryUrl = "$baseUrl/models/gguf/",
                allowLocalhostForTesting = true
            )
            val fakeEngine = FakeLocalLlmEngine()
            val vm = ChatViewModel(
                application = app,
                engine = fakeEngine,
                modelManager = manager,
                catalogueRepository = repo,
                httpClient = client,
                allowLocalhostForTesting = true
            )

            vm.refreshCatalogue()
            waitUntil(describe = { "cat=${vm.catalogueState.value}" }) {
                vm.catalogueState.value is com.example.model.CatalogueUiState.Loaded
            }

            val loadedCat = vm.catalogueState.value as com.example.model.CatalogueUiState.Loaded
            assertEquals(1, loadedCat.models.size)
            val smol = loadedCat.models.first()
            assertEquals("SmolLM2 1.7B Instruct", smol.name)
            assertEquals("bartowski", smol.publisher)
            assertEquals("Apache-2.0", smol.license)
            assertEquals(
                "$baseUrl/bartowski/SmolLM2-1.7B-Instruct-GGUF/resolve/main/SmolLM2-1.7B-Instruct-Q4_K_M.gguf?download=true",
                smol.downloadUrl
            )

            // Trigger in-app download via ChatViewModel.downloadCatalogueModel(smol)
            vm.downloadCatalogueModel(smol)
            waitUntil(describe = { "dl=${vm.downloadStates.value[smol.id]} models=${vm.importedModels.value}" }) {
                vm.downloadStates.value[smol.id] is com.example.model.DownloadTaskState.Completed &&
                    vm.importedModels.value.any { it.fileName == smol.fileName }
            }

            val downloadedModel = vm.importedModels.value.first { it.fileName == smol.fileName }
            assertTrue(downloadedModel.isValidGguf)
            assertTrue(File(manager.modelsDirectory, smol.fileName).exists())

            // Load downloaded model through the engine
            vm.loadModel(downloadedModel)
            waitUntil(describe = { "status=${vm.engineStatus.value}" }) {
                vm.engineStatus.value is EngineStatus.ModelLoaded
            }
            assertTrue(fakeEngine.loaded)
        } finally {
            server.stop(0)
        }
    }
}
