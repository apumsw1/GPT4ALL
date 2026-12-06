package com.example.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class GgufHeaderReaderTest {

    private fun writeIntLE(out: ByteArrayOutputStream, v: Int) {
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
    }

    private fun writeLongLE(out: ByteArrayOutputStream, v: Long) {
        out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array())
    }

    private fun writeGgufString(out: ByteArrayOutputStream, s: String) {
        val bytes = s.toByteArray(Charsets.UTF_8)
        writeLongLE(out, bytes.size.toLong())
        out.write(bytes)
    }

    private fun buildSyntheticGgufHeader(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("GGUF".toByteArray(Charsets.US_ASCII))
        writeIntLE(out, 3) // GGUF v3
        writeLongLE(out, 10L) // tensor count
        writeLongLE(out, 5L) // kv count

        // 1. general.architecture = "llama"
        writeGgufString(out, "general.architecture")
        writeIntLE(out, 8) // STRING
        writeGgufString(out, "llama")

        // 2. general.name = "TinyTest"
        writeGgufString(out, "general.name")
        writeIntLE(out, 8) // STRING
        writeGgufString(out, "TinyTest")

        // 3. general.file_type = 15 (Q4_K_M)
        writeGgufString(out, "general.file_type")
        writeIntLE(out, 4) // UINT32
        writeIntLE(out, 15)

        // 4. llama.context_length = 4096
        writeGgufString(out, "llama.context_length")
        writeIntLE(out, 4) // UINT32
        writeIntLE(out, 4096)

        // 5. tokenizer.chat_template = "<|start_header_id|>"
        writeGgufString(out, "tokenizer.chat_template")
        writeIntLE(out, 8) // STRING
        writeGgufString(out, "<|start_header_id|>user<|end_header_id|>")

        return out.toByteArray()
    }

    @Test
    fun `parses valid gguf v3 metadata header`() {
        val bytes = buildSyntheticGgufHeader()
        val summary = GgufHeaderReader.inspectStream(ByteArrayInputStream(bytes))

        assertTrue(summary.isValidGguf)
        assertEquals(3, summary.formatVersion)
        assertEquals(10L, summary.tensorCount)
        assertEquals("llama", summary.architecture)
        assertEquals("TinyTest", summary.modelName)
        assertEquals("Q4_K_M", summary.fileTypeLabel)
        assertEquals(4096, summary.contextLength)
        assertEquals("<|start_header_id|>user<|end_header_id|>", summary.chatTemplate)
    }

    @Test
    fun `rejects non-gguf magic bytes`() {
        val bad = "NOT_A_GGUF_FILE_1234567890".toByteArray(Charsets.US_ASCII)
        val summary = GgufHeaderReader.inspectStream(ByteArrayInputStream(bad))
        assertFalse(summary.isValidGguf)
        assertTrue(summary.errorReason?.contains("GGUF") == true)
    }

    @Test
    fun `rejects unsupported gguf version`() {
        val out = ByteArrayOutputStream()
        out.write("GGUF".toByteArray(Charsets.US_ASCII))
        writeIntLE(out, 99)
        writeLongLE(out, 0L)
        writeLongLE(out, 0L)

        val summary = GgufHeaderReader.inspectStream(ByteArrayInputStream(out.toByteArray()))
        assertFalse(summary.isValidGguf)
        assertEquals(99, summary.formatVersion)
    }
}
