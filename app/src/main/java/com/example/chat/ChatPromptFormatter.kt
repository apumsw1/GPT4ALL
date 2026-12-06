package com.example.chat

import com.example.viewmodel.ChatMessage
import com.example.viewmodel.MessageSender

enum class ChatPromptStyle {
    CHATML,
    LLAMA3,
    GEMMA,
    PHI3,
    LLAMA2_INST,
    ALPACA_DEFAULT
}

object ChatPromptFormatter {

    fun detectStyle(architecture: String?, chatTemplate: String?): ChatPromptStyle {
        val tmpl = chatTemplate.orEmpty()
        val arch = architecture.orEmpty().lowercase()

        return when {
            "<|start_header_id|>" in tmpl -> ChatPromptStyle.LLAMA3
            "<|im_start|>" in tmpl -> ChatPromptStyle.CHATML
            "<start_of_turn>" in tmpl -> ChatPromptStyle.GEMMA
            "<|user|>" in tmpl && "<|end|>" in tmpl -> ChatPromptStyle.PHI3
            "[INST]" in tmpl -> ChatPromptStyle.LLAMA2_INST
            arch == "qwen" || arch == "qwen2" || arch == "qwen2moe" -> ChatPromptStyle.CHATML
            arch == "gemma" || arch == "gemma2" -> ChatPromptStyle.GEMMA
            arch == "phi3" -> ChatPromptStyle.PHI3
            else -> ChatPromptStyle.ALPACA_DEFAULT
        }
    }

    fun formatPrompt(
        systemInstruction: String,
        history: List<ChatMessage>,
        style: ChatPromptStyle,
        maxHistoryMessages: Int = 12
    ): String {
        val recentHistory = history
            .filter { it.text.isNotBlank() }
            .takeLast(maxHistoryMessages)

        return when (style) {
            ChatPromptStyle.CHATML -> formatChatMl(systemInstruction, recentHistory)
            ChatPromptStyle.LLAMA3 -> formatLlama3(systemInstruction, recentHistory)
            ChatPromptStyle.GEMMA -> formatGemma(systemInstruction, recentHistory)
            ChatPromptStyle.PHI3 -> formatPhi3(systemInstruction, recentHistory)
            ChatPromptStyle.LLAMA2_INST -> formatLlama2(systemInstruction, recentHistory)
            ChatPromptStyle.ALPACA_DEFAULT -> formatAlpaca(systemInstruction, recentHistory)
        }
    }

    private fun formatChatMl(systemInstruction: String, messages: List<ChatMessage>): String {
        return buildString {
            if (systemInstruction.isNotBlank()) {
                append("<|im_start|>system\n").append(systemInstruction.trim()).append("<|im_end|>\n")
            }
            for (msg in messages) {
                val role = if (msg.sender == MessageSender.USER) "user" else "assistant"
                append("<|im_start|>").append(role).append('\n')
                    .append(msg.text.trim())
                    .append("<|im_end|>\n")
            }
            append("<|im_start|>assistant\n")
        }
    }

    private fun formatLlama3(systemInstruction: String, messages: List<ChatMessage>): String {
        return buildString {
            if (systemInstruction.isNotBlank()) {
                append("<|start_header_id|>system<|end_header_id|>\n\n")
                    .append(systemInstruction.trim())
                    .append("<|eot_id|>")
            }
            for (msg in messages) {
                val role = if (msg.sender == MessageSender.USER) "user" else "assistant"
                append("<|start_header_id|>").append(role).append("<|end_header_id|>\n\n")
                    .append(msg.text.trim())
                    .append("<|eot_id|>")
            }
            append("<|start_header_id|>assistant<|end_header_id|>\n\n")
        }
    }

    private fun formatGemma(systemInstruction: String, messages: List<ChatMessage>): String {
        return buildString {
            var prependedSystem = false
            for (msg in messages) {
                val role = if (msg.sender == MessageSender.USER) "user" else "model"
                append("<start_of_turn>").append(role).append('\n')
                if (!prependedSystem && msg.sender == MessageSender.USER && systemInstruction.isNotBlank()) {
                    append(systemInstruction.trim()).append("\n\n")
                    prependedSystem = true
                }
                append(msg.text.trim()).append("<end_of_turn>\n")
            }
            append("<start_of_turn>model\n")
        }
    }

    private fun formatPhi3(systemInstruction: String, messages: List<ChatMessage>): String {
        return buildString {
            if (systemInstruction.isNotBlank()) {
                append("<|system|>\n").append(systemInstruction.trim()).append("<|end|>\n")
            }
            for (msg in messages) {
                val tag = if (msg.sender == MessageSender.USER) "<|user|>" else "<|assistant|>"
                append(tag).append('\n').append(msg.text.trim()).append("<|end|>\n")
            }
            append("<|assistant|>\n")
        }
    }

    private fun formatLlama2(systemInstruction: String, messages: List<ChatMessage>): String {
        return buildString {
            var pendingSystem = systemInstruction.trim()
            for (msg in messages) {
                if (msg.sender == MessageSender.USER) {
                    append("[INST] ")
                    if (pendingSystem.isNotEmpty()) {
                        append("<<SYS>>\n").append(pendingSystem).append("\n<</SYS>>\n\n")
                        pendingSystem = ""
                    }
                    append(msg.text.trim()).append(" [/INST] ")
                } else {
                    append(msg.text.trim()).append(" ")
                }
            }
        }
    }

    private fun formatAlpaca(systemInstruction: String, messages: List<ChatMessage>): String {
        return buildString {
            if (systemInstruction.isNotBlank()) {
                append("### System:\n").append(systemInstruction.trim()).append("\n\n")
            }
            for (msg in messages) {
                if (msg.sender == MessageSender.USER) {
                    append("### User:\n").append(msg.text.trim()).append("\n\n")
                } else {
                    append("### Assistant:\n").append(msg.text.trim()).append("\n\n")
                }
            }
            append("### Assistant:\n")
        }
    }
}
