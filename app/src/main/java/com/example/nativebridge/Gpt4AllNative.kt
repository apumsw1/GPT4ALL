package com.example.nativebridge

import android.content.Context
import android.util.Log

object Gpt4AllNative {
    private const val TAG = "Gpt4AllNative"

    @Volatile
    private var librariesLoaded = false

    @Volatile
    private var loadError: String? = null

    @Synchronized
    fun ensureInitialized(context: Context): Boolean {
        if (!librariesLoaded && loadError == null) {
            try {
                System.loadLibrary("c++_shared")
                System.loadLibrary("llmodel")
                System.loadLibrary("gpt4all_jni")
                librariesLoaded = true
            } catch (t: Throwable) {
                loadError = t.message ?: t::class.java.simpleName
                Log.e(TAG, "Failed to load native GPT4All libraries", t)
                return false
            }
        }

        if (librariesLoaded) {
            val nativeLibDir = context.applicationInfo.nativeLibraryDir
            if (!nativeLibDir.isNullOrBlank()) {
                nativeSetBackendSearchPath(nativeLibDir)
            }
        }
        return librariesLoaded
    }

    fun isLibraryLoaded(): Boolean = librariesLoaded

    fun libraryLoadError(): String? = loadError

    external fun nativeGetEngineVersion(): String
    external fun nativeSetBackendSearchPath(nativeLibDir: String)
    external fun nativeCheckAvailabilityError(): String?
    external fun nativeCreateSession(): Long
    external fun nativeDestroySession(handle: Long)
    external fun nativeGetDeviceRamInfo(): LongArray
    external fun nativeInspectModel(modelPath: String, requestedContextLength: Int): NativeModelInspection?
    external fun nativeLoadModel(
        handle: Long,
        modelPath: String,
        contextLength: Int,
        threadCount: Int,
        progressListener: NativeProgressListener?
    ): String?
    external fun nativeGenerate(
        handle: Long,
        prompt: String,
        maxTokens: Int,
        temperature: Float,
        topP: Float,
        topK: Int,
        minP: Float,
        repeatPenalty: Float,
        repeatLastN: Int,
        tokenListener: NativeTokenListener?
    ): String?
    external fun nativeStopGeneration(handle: Long)
    external fun nativeUnloadModel(handle: Long)
    external fun nativeIsModelLoaded(handle: Long): Boolean
    external fun nativeGetLoadedContextLength(handle: Long): Int
}
