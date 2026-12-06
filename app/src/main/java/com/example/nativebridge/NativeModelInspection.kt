package com.example.nativebridge

data class NativeModelInspection(
    val isValid: Boolean,
    val isEmbeddingModel: Boolean,
    val maxContextLength: Int,
    val layerCount: Int,
    val requiredMemBytes: Long,
    val systemTotalRamBytes: Long,
    val systemAvailableRamBytes: Long,
    val chatTemplate: String,
    val errorMessage: String?
)
