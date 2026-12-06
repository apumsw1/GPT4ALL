package com.example.nativebridge

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

data class GenerationConfig(
    val maxTokens: Int = 512,
    val temperature: Float = 0.7f,
    val topP: Float = 0.9f,
    val topK: Int = 40,
    val minP: Float = 0.05f,
    val repeatPenalty: Float = 1.1f,
    val repeatLastN: Int = 64,
    val contextLength: Int = 2048,
    val threadCount: Int = 4
)

interface LocalLlmEngine : Closeable {
    fun initialize(context: Context): Result<String>
    fun getDeviceRamBytes(): Pair<Long, Long>
    suspend fun inspectModel(modelPath: String, requestedContextLength: Int): NativeModelInspection
    suspend fun loadModel(
        modelPath: String,
        contextLength: Int,
        threadCount: Int,
        onProgress: (Float) -> Unit
    ): Result<Int>
    suspend fun generate(
        prompt: String,
        config: GenerationConfig,
        onTokenChunk: suspend (String) -> Unit
    ): Result<Unit>
    fun stopGeneration()
    suspend fun unloadModel()
    fun isModelLoaded(): Boolean
}

class Gpt4AllLocalEngine : LocalLlmEngine {
    private val nativeDispatcher: CoroutineDispatcher =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "gpt4all-native-inference").apply {
                priority = Thread.NORM_PRIORITY
            }
        }.asCoroutineDispatcher()

    private val sessionHandle = AtomicLong(0L)

    override fun initialize(context: Context): Result<String> {
        val loaded = Gpt4AllNative.ensureInitialized(context.applicationContext)
        if (!loaded) {
            return Result.failure(
                IllegalStateException(
                    Gpt4AllNative.libraryLoadError()
                        ?: "Native ARM64 engine libraries could not be loaded on this ABI."
                )
            )
        }
        val backendErr = Gpt4AllNative.nativeCheckAvailabilityError()
        if (backendErr != null) {
            return Result.failure(IllegalStateException(backendErr))
        }
        if (sessionHandle.get() == 0L) {
            val created = Gpt4AllNative.nativeCreateSession()
            if (created == 0L) {
                return Result.failure(IllegalStateException("Failed to allocate native engine session."))
            }
            if (!sessionHandle.compareAndSet(0L, created)) {
                Gpt4AllNative.nativeDestroySession(created)
            }
        }
        return Result.success(Gpt4AllNative.nativeGetEngineVersion())
    }

    override fun getDeviceRamBytes(): Pair<Long, Long> {
        if (!Gpt4AllNative.isLibraryLoaded()) return 0L to 0L
        val info = Gpt4AllNative.nativeGetDeviceRamInfo()
        return if (info.size >= 2) info[0] to info[1] else 0L to 0L
    }

    override suspend fun inspectModel(
        modelPath: String,
        requestedContextLength: Int
    ): NativeModelInspection = withContext(nativeDispatcher) {
        if (!Gpt4AllNative.isLibraryLoaded()) {
            return@withContext NativeModelInspection(
                isValid = false,
                isEmbeddingModel = false,
                maxContextLength = -1,
                layerCount = -1,
                requiredMemBytes = 0L,
                systemTotalRamBytes = 0L,
                systemAvailableRamBytes = 0L,
                chatTemplate = "",
                errorMessage = Gpt4AllNative.libraryLoadError() ?: "Native engine is not initialized."
            )
        }
        Gpt4AllNative.nativeInspectModel(modelPath, requestedContextLength)
            ?: NativeModelInspection(
                isValid = false,
                isEmbeddingModel = false,
                maxContextLength = -1,
                layerCount = -1,
                requiredMemBytes = 0L,
                systemTotalRamBytes = 0L,
                systemAvailableRamBytes = 0L,
                chatTemplate = "",
                errorMessage = "Failed to inspect GGUF model."
            )
    }

    override suspend fun loadModel(
        modelPath: String,
        contextLength: Int,
        threadCount: Int,
        onProgress: (Float) -> Unit
    ): Result<Int> = withContext(nativeDispatcher) {
        val handle = sessionHandle.get()
        if (handle == 0L) {
            return@withContext Result.failure(IllegalStateException("Native engine session is not initialized."))
        }
        val err = Gpt4AllNative.nativeLoadModel(
            handle = handle,
            modelPath = modelPath,
            contextLength = contextLength,
            threadCount = threadCount,
            progressListener = NativeProgressListener { progress ->
                onProgress(progress.coerceIn(0f, 1f))
                true
            }
        )
        if (err != null) {
            Result.failure(IllegalStateException(err))
        } else {
            val effectiveCtx = Gpt4AllNative.nativeGetLoadedContextLength(handle)
            Result.success(if (effectiveCtx > 0) effectiveCtx else contextLength)
        }
    }

    override suspend fun generate(
        prompt: String,
        config: GenerationConfig,
        onTokenChunk: suspend (String) -> Unit
    ): Result<Unit> = withContext(nativeDispatcher) {
        val handle = sessionHandle.get()
        if (handle == 0L) {
            return@withContext Result.failure(IllegalStateException("Native engine session is not initialized."))
        }

        val utf8Decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)
        val pendingBytes = ByteArrayOutputStream()

        try {
            val err = Gpt4AllNative.nativeGenerate(
                handle = handle,
                prompt = prompt,
                maxTokens = config.maxTokens,
                temperature = config.temperature,
                topP = config.topP,
                topK = config.topK,
                minP = config.minP,
                repeatPenalty = config.repeatPenalty,
                repeatLastN = config.repeatLastN,
                tokenListener = NativeTokenListener { bytes ->
                    if (bytes.isEmpty()) return@NativeTokenListener true
                    pendingBytes.write(bytes)
                    val raw = pendingBytes.toByteArray()
                    val inBuf = ByteBuffer.wrap(raw)
                    val outBuf = CharBuffer.allocate(raw.size * 2)
                    val result = utf8Decoder.decode(inBuf, outBuf, false)
                    outBuf.flip()
                    val text = outBuf.toString()

                    pendingBytes.reset()
                    if (inBuf.hasRemaining()) {
                        val remaining = ByteArray(inBuf.remaining())
                        inBuf.get(remaining)
                        pendingBytes.write(remaining)
                    }

                    if (text.isNotEmpty()) {
                        kotlinx.coroutines.runBlocking {
                            onTokenChunk(text)
                        }
                    }
                    !result.isError
                }
            )

            // Flush any trailing bytes
            if (pendingBytes.size() > 0) {
                val raw = pendingBytes.toByteArray()
                val text = String(raw, Charsets.UTF_8)
                if (text.isNotEmpty()) {
                    onTokenChunk(text)
                }
            }

            if (err != null) {
                Result.failure(IllegalStateException(err))
            } else {
                Result.success(Unit)
            }
        } catch (ce: CancellationException) {
            Gpt4AllNative.nativeStopGeneration(handle)
            throw ce
        }
    }

    override fun stopGeneration() {
        val handle = sessionHandle.get()
        if (handle != 0L) {
            Gpt4AllNative.nativeStopGeneration(handle)
        }
    }

    override suspend fun unloadModel() {
        withContext(nativeDispatcher) {
            val handle = sessionHandle.get()
            if (handle != 0L) {
                Gpt4AllNative.nativeUnloadModel(handle)
            }
        }
    }

    override fun isModelLoaded(): Boolean {
        val handle = sessionHandle.get()
        return handle != 0L && Gpt4AllNative.nativeIsModelLoaded(handle)
    }

    override fun close() {
        val handle = sessionHandle.getAndSet(0L)
        if (handle != 0L) {
            Gpt4AllNative.nativeStopGeneration(handle)
            Gpt4AllNative.nativeDestroySession(handle)
        }
    }
}
