package com.voicepad.app.coder

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The prompt-building and reply-cleaning half of [PromptStructurer], plus the
 * model lookup. No model is loaded: the native engine is absent on the JVM,
 * which is exactly what the fallback tests need.
 */
class PromptStructurerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun structurer(root: File = tmp.root) = PromptStructurer(root)

    @Test fun systemPromptAsksForTheThreeSections() {
        val prompt = structurer().systemPrompt()
        assertTrue(prompt.contains("GOAL:"))
        assertTrue(prompt.contains("MUST:"))
        assertTrue(prompt.contains("DONE WHEN:"))
        assertTrue(prompt.contains("120"))
        assertTrue(prompt.lowercase().contains("no preamble"))
        assertTrue(prompt.lowercase().contains("nouns"))
        // The labels are the only headings the model may use.
        assertTrue(prompt.contains("three sections"))
    }

    @Test fun userPromptCarriesTheIdeaVerbatimButTrimmed() {
        val prompt = structurer().userPrompt("   add items by speaking   ")
        assertTrue(prompt.contains("add items by speaking"))
        assertTrue(prompt.contains("\nadd items by speaking\n"))
        assertFalse(prompt.contains("   add items"))
    }

    @Test fun anEmptyIdeaNeedsNoModel() {
        val spec = runBlocking { structurer().structure("   ") }
        assertEquals("   ", spec.text)
        assertFalse(spec.usedModel)
        assertNull(spec.modelName)
    }

    @Test fun noGgufMeansTheRawIdea() {
        File(tmp.root, "notes.txt").writeText("not a model")
        val spec = runBlocking { structurer().structure("a shopping list, sorted by shop") }
        assertEquals("a shopping list, sorted by shop", spec.text)
        assertFalse(spec.usedModel)
        assertNull(spec.modelName)
    }

    @Test fun anUnloadableModelFallsBackInsteadOfThrowing() {
        // A GGUF-named file with the right magic, but no engine on the JVM:
        // starting it fails, and the spoken idea must still come back.
        val real = File(tmp.root, "qwen2.5-0.5b-instruct-q4_k_m.gguf")
        real.writeBytes("GGUF".toByteArray() + ByteArray(64))
        val spec = runBlocking { structurer().structure("a timer for the kettle") }
        assertEquals("a timer for the kettle", spec.text)
        assertFalse(spec.usedModel)
        assertNull(spec.modelName)
    }

    @Test fun theHalfBillionInstructModelWins() {
        File(tmp.root, "qwen2.5-7b-instruct-q4_k_m.gguf").writeText("x")
        File(tmp.root, "qwen2.5-0.5b-instruct-q8_0.gguf").writeText("x")
        File(tmp.root, "qwen2.5-0.5b-instruct-q4_k_m.gguf").writeText("x")
        assertEquals("qwen2.5-0.5b-instruct-q4_k_m.gguf", structurer().findModel()?.name)
    }

    @Test fun anyQ4IsBetterThanNothing() {
        File(tmp.root, "llama-3.2-3b-q8_0.gguf").writeText("x")
        assertNull(structurer().findModel())
        File(tmp.root, "llama-3.2-3b-instruct-q4_k_m.gguf").writeText("x")
        assertEquals("llama-3.2-3b-instruct-q4_k_m.gguf", structurer().findModel()?.name)
    }

    @Test fun aModelsSubfolderIsSearchedToo() {
        val sub = File(tmp.root, "models").apply { mkdirs() }
        File(sub, "qwen2.5-0.5b-instruct-q4_k_m.gguf").writeText("x")
        assertEquals("qwen2.5-0.5b-instruct-q4_k_m.gguf", structurer().findModel()?.name)
    }

    @Test fun partialAndNonGgufFilesAreIgnored() {
        File(tmp.root, "qwen2.5-0.5b-instruct-q4_k_m.gguf.part").writeText("x")
        File(tmp.root, "qwen2.5-0.5b-instruct-q4_k_m.bin").writeText("x")
        assertNull(structurer().findModel())
    }

    @Test fun fencesAndPreambleAreStripped() {
        val reply = """
            Here is the brief:
            ```
            GOAL: a shopping list you fill by speaking.
            MUST: - add items by voice
            - group them by shop
            DONE WHEN: an item appears as soon as it is spoken.
            ```
        """.trimIndent()
        val cleaned = structurer().cleanOutput(reply)
        assertNotNull(cleaned)
        assertTrue(cleaned!!.startsWith("GOAL:"))
        assertFalse(cleaned.contains("```"))
        assertFalse(cleaned.contains("Here is"))
    }

    @Test fun aPreambleOnTheSameLineIsStripped() {
        val cleaned = structurer().cleanOutput(
            "Sure, here is the brief: **GOAL:** a timer for the kettle. **MUST:** one button. " +
                "**DONE WHEN:** the kettle beeps.",
        )
        assertNotNull(cleaned)
        assertTrue(cleaned!!.startsWith("GOAL:"))
        assertFalse(cleaned.contains("Sure"))
        assertFalse(cleaned.contains("**"))
    }

    @Test fun boldSectionLabelsAreTidied() {
        val cleaned = structurer().cleanOutput(
            "**GOAL:** show the weather at a glance.\n**MUST:** one screen.\n**DONE WHEN:** it loads offline.",
        )
        assertEquals(
            "GOAL: show the weather at a glance.\nMUST: one screen.\nDONE WHEN: it loads offline.",
            cleaned,
        )
    }

    @Test fun anUnusableReplyFallsBackToTheRawIdea() {
        val s = structurer()
        assertNull(s.cleanOutput("too short"))
        assertNull(s.cleanOutput("   "))
        assertNull(s.cleanOutput("x".repeat(1401)))
        assertEquals("a shopping list", s.adopt("too short", "a shopping list"))
        assertEquals("a shopping list", s.adopt(null, "a shopping list"))
    }

    @Test fun aNormalReplySurvivesCleaning() {
        val reply = "GOAL: a shopping list you fill by speaking.\n" +
            "MUST: - add items by voice\n- group them by shop\n" +
            "DONE WHEN: an item appears as soon as it is spoken."
        assertEquals(reply, structurer().cleanOutput(reply))
        assertEquals(reply, structurer().adopt(reply, "raw idea"))
    }

    @Test fun theLengthWindowIsInclusiveAtItsEdges() {
        val s = structurer()
        val exactlyMin = "GOAL: " + "x".repeat(20 - "GOAL: ".length)
        assertEquals(20, exactlyMin.length)
        assertNotNull(s.cleanOutput(exactlyMin))

        val nineteen = exactlyMin.dropLast(1)
        assertNull(s.cleanOutput(nineteen))

        val exactlyMax = "GOAL: " + "y".repeat(1400 - "GOAL: ".length)
        assertEquals(1400, exactlyMax.length)
        assertNotNull(s.cleanOutput(exactlyMax))
        assertNull(s.cleanOutput(exactlyMax + "y"))
    }

    @Test fun windowsLineEndingsAreNormalised() {
        val cleaned = structurer().cleanOutput(
            "GOAL: a shopping list you fill by speaking.\r\nMUST: add by voice.\r\nDONE WHEN: it shows.",
        )
        assertNotNull(cleaned)
        assertFalse(cleaned!!.contains("\r"))
    }
}
