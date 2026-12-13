package com.voicepad.app.transcription

import com.voicepad.app.llm.LlmChoice
import com.voicepad.app.speech.LocalVoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelPinsTest {
    private val archives = EngineChoice.entries.filter { it.kind != EngineChoice.Kind.AUTO }.map { it.source } +
        LocalVoice.entries.map { it.source } + LocalVoice.ENGLISH_LEXICON
    private val all = archives + LlmChoice.entries.map { it.source }

    @Test fun `every download has a size and any hash is a SHA-256`() {
        for (source in all) {
            assertTrue(source.url, source.bytes!! > 0)
            source.sha256?.let { assertTrue(source.url, Regex("[0-9a-f]{64}").matches(it)) }
        }
        assertEquals(all.size, all.map { it.url }.toSet().size)
    }

    @Test fun `LLM links name the commit their hash belongs to`() {
        for (choice in LlmChoice.entries) {
            assertTrue(Regex(".*/resolve/[0-9a-f]{40}/.*").matches(choice.source.url))
            assertTrue(choice.source.url.endsWith("/" + choice.fileName))
        }
    }

    @Test fun `the folder leaves out unfinished files and notes`() {
        for (name in listOf("model.int8.onnx", "tokens.txt", "a.gguf")) assertTrue(name, ModelFolder.isModelFile(name))
        for (name in listOf(".complete", "a.gguf.part", "a.gguf.part.from", "a.gguf.checked", "a.gguf.unchecked", "a.gguf.restoring")) {
            assertFalse(name, ModelFolder.isModelFile(name))
        }
    }
}
