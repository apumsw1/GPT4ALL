package com.example.nativebridge

fun interface NativeProgressListener {
    fun onProgress(progress: Float): Boolean
}
