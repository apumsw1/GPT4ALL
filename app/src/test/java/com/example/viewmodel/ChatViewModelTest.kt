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
}
