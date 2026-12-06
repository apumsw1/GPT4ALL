package com.example.viewmodel

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.util.UUID

private const val TAG = "ChatViewModel"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded"
)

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

    private val _messages = MutableStateFlow<List<ChatMessage>>(
        listOf(
            ChatMessage(
                sender = MessageSender.MODEL,
                text = "Hello! I am GPT4All Assistant powered by Gemini. How can I help you today?"
            )
        )
    )
    val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()

    private val _uiState = MutableStateFlow<ChatUiState>(ChatUiState.Idle)
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    private val _selectedModel = MutableStateFlow("gemini-4-hydrogen")
    val selectedModel: StateFlow<String> = _selectedModel.asStateFlow()

    private val _systemInstruction = MutableStateFlow("You are GPT4All, a helpful, knowledgeable, and concise AI assistant.")
    val systemInstruction: StateFlow<String> = _systemInstruction.asStateFlow()

    fun setSelectedModel(modelName: String) {
        _selectedModel.value = modelName
    }

    fun setSystemInstruction(instruction: String) {
        _systemInstruction.value = instruction
    }

    fun clearChat() {
        _messages.value = listOf(
            ChatMessage(
                sender = MessageSender.MODEL,
                text = "Chat cleared. What would you like to discuss?"
            )
        )
        _uiState.value = ChatUiState.Idle
    }

    private fun createModel(modelName: String, systemPrompt: String): GenerativeModel {
        return Firebase.ai.generativeModel(
            modelName = modelName,
            systemInstruction = content {
                text(systemPrompt)
            }
        )
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) {
            return true
        }
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
        }
        return false
    }

    private suspend fun <T> runWithModelFallback(
        primaryModelName: String,
        systemPrompt: String,
        block: suspend (GenerativeModel) -> T
    ): T {
        val primary = createModel(primaryModelName, systemPrompt)
        val fallback = createModel("gemini-3.5-flash-lite", systemPrompt)

        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primary) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model $primaryModelName timed out; falling back to flash-lite", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) {
                throw e
            }
            Log.w(TAG, "Primary model $primaryModelName hit transient error; falling back", e)
        }

        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallback) }
    }

    fun sendMessage(userText: String) {
        if (userText.isBlank()) return

        val userMessage = ChatMessage(sender = MessageSender.USER, text = userText)
        val currentList = _messages.value.toMutableList()
        currentList.add(userMessage)
        _messages.value = currentList

        val currentModel = _selectedModel.value
        val currentSystemPrompt = _systemInstruction.value
        val historyForChat = currentList.dropLast(1).map { msg ->
            content(if (msg.sender == MessageSender.USER) "user" else "model") {
                text(msg.text)
            }
        }

        viewModelScope.launch {
            _uiState.value = ChatUiState.Loading
            try {
                val fullReply = runWithModelFallback(currentModel, currentSystemPrompt) { model ->
                    val chat = model.startChat(history = historyForChat)
                    val accumulated = StringBuilder()
                    val stream = chat.sendMessageStream(userText)
                    stream.collect { chunk ->
                        val delta = chunk.text
                        if (!delta.isNullOrEmpty()) {
                            accumulated.append(delta)
                            _uiState.value = ChatUiState.Streaming(accumulated.toString())
                        }
                    }
                    accumulated.toString()
                }

                if (fullReply.isNotBlank()) {
                    val modelMessage = ChatMessage(sender = MessageSender.MODEL, text = fullReply)
                    val updatedList = _messages.value.toMutableList()
                    updatedList.add(modelMessage)
                    _messages.value = updatedList
                    _uiState.value = ChatUiState.Idle
                } else {
                    _uiState.value = ChatUiState.Error("Model returned an empty response.")
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Chat generation timed out", e)
                _uiState.value = ChatUiState.Error("Request timed out. Please try again.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Chat generation failed", e)
                _uiState.value = ChatUiState.Error(e.localizedMessage ?: "Generation failed. Check App Check & network.")
            }
        }
    }
}
