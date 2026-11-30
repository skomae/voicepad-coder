package com.voicepad.app.coder

import org.junit.Assert.assertEquals
import org.junit.Test

class RepoPromptTest {

    @Test fun speakingWithNothingTypedSetsTheField() {
        assertEquals("add a share button", RepoPrompt.fold("", "  add a share button "))
    }

    @Test fun spokenWordsLandAfterTypedTextWithOneSpace() {
        assertEquals("fix the crash when I share", RepoPrompt.fold("fix the crash", "  when I share"))
        assertEquals("fix the crash when I share", RepoPrompt.fold("fix the crash   ", "when I share"))
    }

    @Test fun silenceLeavesTheFieldExactlyAsItWas() {
        assertEquals("", RepoPrompt.fold("", "   "))
        assertEquals("keep the list sorted  ", RepoPrompt.fold("keep the list sorted  ", "\n\t"))
    }

    @Test fun twoTurnsOfSpeechAccumulate() {
        val once = RepoPrompt.fold("", "the export button")
        val twice = RepoPrompt.fold(once, "doesn't do anything")
        assertEquals("the export button doesn't do anything", twice)
    }

    @Test fun messageNamesTheRepoAndBranchThenTheWordsVerbatim() {
        val said = "Make the settings screen scroll, and keep the dark theme."
        assertEquals(
            "Work in skomae/voicepad-coder (main).\n" +
                "The user's instruction, in their words:\n" +
                said,
            RepoPrompt.message("skomae/voicepad-coder", "main", said),
        )
    }

    @Test fun messageWithoutABranchStillReadsCleanly() {
        assertEquals(
            "Work in skomae/x.\nThe user's instruction, in their words:\nadd tests",
            RepoPrompt.message("skomae/x", null, "add tests"),
        )
    }
}
