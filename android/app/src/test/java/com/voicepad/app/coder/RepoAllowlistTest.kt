package com.voicepad.app.coder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RepoAllowlistTest {

    @Test fun roundTripsAndSorts() {
        val encoded = RepoAllowlist.encode(setOf("skomae/Lfc", "skomae/other"))
        val decoded = RepoAllowlist.decode(encoded)
        assertEquals(setOf("skomae/Lfc", "skomae/other"), decoded)
        // Deterministic: sorted in the JSON so a diff-friendly pref.
        assertTrue(encoded.indexOf("Lfc") < encoded.indexOf("other"))
    }

    @Test fun decodesNullAndGarbageToEmpty() {
        assertEquals(emptySet<String>(), RepoAllowlist.decode(null))
        assertEquals(emptySet<String>(), RepoAllowlist.decode("not json"))
        assertEquals(emptySet<String>(), RepoAllowlist.decode("\"nope\""))
    }

    @Test fun stripTopLevelRemovesTheGitHubFolder() {
        val files = mapOf(
            "skomae-Lfc-d5de2bb/README.md" to byteArrayOf(1),
            "skomae-Lfc-d5de2bb/app/build.gradle.kts" to byteArrayOf(2),
        )
        val stripped = Tars.stripTopLevel(files)
        assertEquals(setOf("README.md", "app/build.gradle.kts"), stripped.keys)
    }

    @Test fun stripTopLevelLeavesFlatFilesAlone() {
        val files = mapOf("README.md" to byteArrayOf(1), "app/build.gradle.kts" to byteArrayOf(2))
        assertEquals(files, Tars.stripTopLevel(files))
    }
}
