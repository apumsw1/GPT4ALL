package com.example.nativebridge

fun interface NativeTokenListener {
    fun onTokenBytes(bytes: ByteArray): Boolean
}
