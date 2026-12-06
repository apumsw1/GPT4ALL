package com.example.chat

import com.example.viewmodel.ChatMessage
import com.example.viewmodel.MessageSender
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatPromptFormatterTest {

    @Test
    fun `detects chatml and formats multi-turn conversation`() {
        val style = ChatPromptFormatter.detectStyle("qwen2", "<|im_start|>user\n")
        assertEquals(ChatPromptStyle.CHATML, style)

        val prompt = ChatPromptFormatter.formatPrompt(
            systemInstruction = "Be concise.",
            history = listOf(
                ChatMessage(sender = MessageSender.USER, text = "Hi"),
                ChatMessage(sender = MessageSender.MODEL, text = "Hello!"),
                ChatMessage(sender = MessageSender.USER, text = "2+2?")
            ),
            style = style
        )

        assertTrue(prompt.contains("<|im_start|>system\nBe concise.<|im_end|>"))
        assertTrue(prompt.contains("<|im_start|>user\nHi<|im_end|>"))
        assertTrue(prompt.contains("<|im_start|>assistant\nHello!<|im_end|>"))
        assertTrue(prompt.endsWith("<|im_start|>assistant\n"))
    }

    @Test
    fun `detects llama3 template`() {
        val style = ChatPromptFormatter.detectStyle("llama", "{{ '<|start_header_id|>' }}")
        assertEquals(ChatPromptStyle.LLAMA3, style)
    }

    @Test
    fun `falls back to alpaca format when template absent`() {
        val style = ChatPromptFormatter.detectStyle("llama", null)
        assertEquals(ChatPromptStyle.ALPACA_DEFAULT, style)

        val prompt = ChatPromptFormatter.formatPrompt(
            systemInstruction = "System",
            history = listOf(ChatMessage(sender = MessageSender.USER, text = "Test")),
            style = style
        )
        assertTrue(prompt.contains("### System:\nSystem"))
        assertTrue(prompt.contains("### User:\nTest"))
        assertTrue(prompt.endsWith("### Assistant:\n"))
    }
}
