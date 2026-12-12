package com.voicepad.app.coder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoderLogicTest {

    @Test fun slugKeepsItShortAndShellSafe() {
        assertEquals("notes-with-tags", Slugs.slug("Notes with tags!"))
        assertEquals("app", Slugs.slug("!!!"))
        assertEquals("a-shopping-list-where", Slugs.slug("A shopping list where I add items by speaking, grouped by shop"))
        assertFalse(Slugs.slug("Ünïcode — ok").contains(" "))
    }

    @Test fun appIdNeverCollides() {
        val id = Slugs.appId("notes", emptySet())
        assertEquals("dev.vibed.notes", id)
        assertEquals("dev.vibed.notes2", Slugs.appId("notes", setOf(id)))
        // A leading digit is not a legal package segment.
        assertTrue(Slugs.appId("3d-viewer", emptySet()).split('.').last().startsWith("a3d"))
    }

    @Test fun displayNameComesFromTheIdea() {
        assertEquals("A shopping list", Slugs.displayName("a shopping list, sorted by shop"))
        assertEquals("Untitled app", Slugs.displayName("   "))
    }

    @Test fun shellQuoteSurvivesQuotes() {
        assertEquals("'it'\\''s'", shellQuote("it's"))
        assertTrue(shellQuote("line\nbreak").startsWith("'"))
    }

    @Test fun projectTemplateHasEverythingTheBuildNeeds() {
        val files = ProjectTemplate.files("Notes", "com.voicepad.coder.apps.notes", "notes with tags")
        val paths = files.map { it.path }.toSet()
        assertTrue("app/src/main/java/com/voicepad/coder/apps/notes/MainActivity.kt" in paths)
        assertTrue(ProjectTemplate.WORKFLOW in paths)
        val build = files.first { it.path == "app/build.gradle.kts" }.text
        assertTrue(build.contains("applicationId = \"com.voicepad.coder.apps.notes\""))
        assertTrue(build.contains("VP_VERSION_CODE"))
        // Deliberately unsigned: the phone owns the only signing key, so a CI
        // build and a local build produce the same thing to install.
        assertFalse(build.contains("signingConfig"))
        assertFalse(build.contains("VP_KEYSTORE_PATH"))
        val workflow = files.first { it.path == ProjectTemplate.WORKFLOW }.text
        assertTrue(workflow.contains("app/build/outputs/apk/release/app-release-unsigned.apk"))
        assertTrue(workflow.contains("upload-artifact"))
        // No keystore rides along in CI either.
        assertFalse(workflow.contains("secrets.ANDROID_KEYSTORE"))
        assertFalse(workflow.contains("signing.jks"))
    }

    @Test fun templateKeepsTheIdeaInTheCodeAndTheReadme() {
        val files = ProjectTemplate.files("Notes", "com.voicepad.coder.apps.notes", "notes with tags")
        val main = files.first { it.path.endsWith("MainActivity.kt") }.text
        assertTrue(main.contains("package com.voicepad.coder.apps.notes"))
        assertTrue(main.contains("notes with tags"))
        val readme = files.first { it.path == "README.md" }.text
        assertTrue(readme.contains("notes with tags"))
    }

    @Test fun agentCommandsMatchTheProvider() {
        val pi = AgentSettings(kind = AgentKind.PI, provider = Provider.DEEPSEEK, model = "deepseek-chat")
        assertEquals("pi --print --provider deepseek --model 'deepseek-chat'", pi.command())
        assertEquals("DEEPSEEK_API_KEY", Provider.DEEPSEEK.keyEnv)
        val claude = AgentSettings(kind = AgentKind.CLAUDE_CODE, provider = Provider.ANTHROPIC)
        assertEquals("claude -p --permission-mode acceptEdits", claude.command())
    }

    @Test fun tarRoundTrip() {
        val files = mapOf("a.txt" to byteArrayOf(1, 2, 3), "gradle/wrapper/x.jar" to byteArrayOf(9))
        val back = Tars.extractGz(Tars.archive(files))
        assertEquals(files.keys, back.keys)
        assertTrue(back.getValue("a.txt").contentEquals(byteArrayOf(1, 2, 3)))
    }

    @Test fun tarSkipsBuildOutputAndTraversal() {
        val files = mapOf(
            "app/src/Main.kt" to byteArrayOf(1),
            "build/junk" to byteArrayOf(2),
            ".git/config" to byteArrayOf(3),
            "../escape" to byteArrayOf(4),
        )
        val back = Tars.extractGz(Tars.archive(files))
        assertEquals(setOf("app/src/Main.kt"), back.keys)
        assertNotNull(back["app/src/Main.kt"])
    }
}
