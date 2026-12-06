package com.example.viewmodel

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

enum class MessageSender {
    USER, MODEL
}

data class ChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val sender: MessageSender,
    val text: String,
    val timestamp: Long = System.currentTimeMillis()
)

sealed interface ChatUiState {
    data object Idle : ChatUiState
    data object Loading : ChatUiState
    data class Streaming(val partialText: String) : ChatUiState
    data class Error(val message: String) : ChatUiState
}

class ChatViewModel : ViewModel() {

    private val _messages = MutableStateFlow(
        listOf(
            ChatMessage(
                sender = MessageSender.MODEL,
                text = "GPT4All is ready. Install a local GGUF model to start chatting."
            )
        )
    )
    val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()

    private val _uiState =
        MutableStateFlow<ChatUiState>(ChatUiState.Idle)
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    private val _selectedModel =
        MutableStateFlow("Local GGUF")
    val selectedModel: StateFlow<String> = _selectedModel.asStateFlow()

    private val _systemInstruction =
        MutableStateFlow("You are GPT4All, a helpful AI assistant.")
    val systemInstruction: StateFlow<String> =
        _systemInstruction.asStateFlow()

    fun setSelectedModel(modelName: String) {
        _selectedModel.value = modelName
    }

    fun setSystemInstruction(instruction: String) {
        _systemInstruction.value = instruction
    }

    fun clearChat() {
        _messages.value = emptyList()
        _uiState.value = ChatUiState.Idle
    }

    fun sendMessage(userText: String) {
        if (userText.isBlank()) return

        val updated = _messages.value.toMutableList()
        updated.add(
            ChatMessage(
                sender = MessageSender.USER,
                text = userText
            )
        )
        updated.add(
            ChatMessage(
                sender = MessageSender.MODEL,
                text = "Local GGUF inference is not installed yet. No cloud service is being used."
            )
        )

        _messages.value = updated
        _uiState.value = ChatUiState.Idle
    }
}
