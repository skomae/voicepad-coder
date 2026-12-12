package com.voicepad.app.coder

import com.voicepad.app.data.Note
import com.voicepad.app.data.Revision
import com.voicepad.app.data.RevisionSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * The prompt library is what the coder's bookmark sheet shows: search across
 * every note, the pinned ones as saved prompts, tags, drag order. All pure, so
 * the whole sheet's logic runs here.
 */
class PromptLibraryTest {

    private fun note(
        id: String,
        text: String,
        createdAt: Long,
        pinned: Boolean = false,
        pinnedAt: Long? = if (pinned) createdAt else null,
    ) = Note(
        id = id,
        createdAt = createdAt,
        revisions = listOf(Revision(text = text, source = RevisionSource.TRANSCRIPTION)),
        pinned = pinned,
        pinnedAt = pinnedAt,
    )

    private val notes = listOf(
        note("a", "Fix the clipped button\nit sits under the header", createdAt = 1_000),
        note("b", "Café note about maps", createdAt = 2_000, pinned = true, pinnedAt = 2_500),
        note("c", "Build the shopping list", createdAt = 3_000, pinned = true, pinnedAt = 3_500),
        note("d", "  \n ", createdAt = 4_000),
        note("e", "Older idea about maps", createdAt = 500),
    )

    // ---------------------------------------------------------------- rows

    @Test fun rowsComeFromNotesWithAOneLineTitle() {
        val lib = PromptLibrary.fromNotes(notes)
        // A note with no text is not a prompt.
        assertEquals(listOf("a", "b", "c", "e"), lib.rows.map { it.id })
        assertEquals("Fix the clipped button", lib.rows.first { it.id == "a" }.title)
        assertEquals("Café note about maps", lib.rows.first { it.id == "b" }.title)
        assertTrue(lib.rows.first { it.id == "c" }.pinned)
        assertEquals(3_500L, lib.rows.first { it.id == "c" }.pinnedAt)
    }

    @Test fun longTitlesAreCutToFitARow() {
        val lib = PromptLibrary.fromNotes(listOf(note("x", "word ".repeat(40), 1)))
        val title = lib.rows.single().title
        assertTrue(title, title.length <= 56)
        assertTrue(title, title.endsWith("…"))
    }

    // -------------------------------------------------------------- search

    @Test fun searchFindsEveryTermAcrossTitleAndText() {
        val lib = PromptLibrary.fromNotes(notes)
        assertEquals(listOf("a"), lib.search("button header").map { it.id })
        assertEquals(listOf("a"), lib.search("clip").map { it.id })
        assertEquals(listOf("c"), lib.search("shopping list").map { it.id })
        // The title is searched as well as the body.
        assertEquals(listOf("a"), lib.search("Fix").map { it.id })
    }

    @Test fun searchIgnoresCaseAndAccents() {
        val lib = PromptLibrary.fromNotes(notes)
        assertEquals(listOf("b"), lib.search("CAFE").map { it.id })
        assertEquals(listOf("b"), lib.search("café").map { it.id })
    }

    @Test fun quotedPhrasesStayTogether() {
        val lib = PromptLibrary.fromNotes(notes)
        assertEquals(listOf("c"), lib.search("\"shopping list\"").map { it.id })
        assertTrue(lib.search("\"list shopping\"").isEmpty())
    }

    @Test fun searchPutsPinnedFirstThenNewest() {
        val lib = PromptLibrary.fromNotes(notes)
        // c (pinned, newer) before b (pinned, older), then the unpinned newest first.
        assertEquals(listOf("c", "b", "a", "e"), lib.search("").map { it.id })
        assertEquals(listOf("b", "e"), lib.search("maps").map { it.id })
    }

    @Test fun aQueryThatMatchesNothingIsEmpty() {
        assertTrue(PromptLibrary.fromNotes(notes).search("zebra").isEmpty())
    }

    @Test fun matchRangesLineUpWithTheOriginalText() {
        val lib = PromptLibrary.fromNotes(notes)
        val row = lib.rows.first { it.id == "b" }
        val ranges = lib.matchRanges(row.title, "cafe")
        assertEquals(1, ranges.size)
        assertEquals("Café", row.title.substring(ranges.single()))
    }

    // ---------------------------------------------------------------- tags

    @Test fun allTagsIsSortedAndIgnoresIdsThatAreGone() {
        val lib = PromptLibrary.fromNotes(notes)
            .withTags("b", listOf("voice", "build"))
            .withTags("c", listOf("build"))
            .withTags("deleted-note", listOf("ghost"))
        assertEquals(listOf("build", "voice"), lib.allTags())
    }

    @Test fun tagNamesAreNormalised() {
        val lib = PromptLibrary.fromNotes(notes).withTags("b", listOf("  Product   Ideas ", "#Voice"))
        assertEquals(listOf("product-ideas", "voice"), lib.tagsOf("b"))
    }

    @Test fun savedPromptsAreExactlyThePinnedNotesGroupedByFirstTag() {
        val lib = PromptLibrary.fromNotes(notes)
            .withTags("b", listOf("voice"))
            .withTags("c", listOf("build"))
        val groups = lib.groups()
        assertEquals(listOf("build", "voice"), groups.map { it.tag })
        assertEquals(listOf("b", "c"), groups.flatMap { it.rows }.map { it.id }.sorted())
        // A pinned note with no tag lands in the untagged group, last.
        val untagged = PromptLibrary.fromNotes(notes).groups()
        assertEquals(listOf("untagged"), untagged.map { it.tag })
        assertEquals(listOf("c", "b"), untagged.first().rows.map { it.id })
    }

    @Test fun aNoteWithTwoTagsAppearsInOneGroupOnly() {
        val lib = PromptLibrary.fromNotes(listOf(notes[1])).withTags("b", listOf("voice", "build"))
        val groups = lib.groups()
        assertEquals(1, groups.size)
        assertEquals(listOf("b"), groups.single().rows.map { it.id })
    }

    @Test fun withTagFiltersTheChips() {
        val lib = PromptLibrary.fromNotes(notes)
            .withTags("b", listOf("voice"))
            .withTags("c", listOf("build"))
        assertEquals(listOf("c"), lib.withTag("build").map { it.id })
        assertEquals(listOf("b"), lib.withTag("VOICE").map { it.id })
        assertTrue(lib.withTag("nope").isEmpty())
        // Everything that carries no tag, newest first.
        assertEquals(listOf("a", "e"), lib.withTag(PromptLibrary.UNTAGGED).map { it.id })
    }

    @Test fun addingATagKeepsTheOthersAndRemovingClearsTheEntry() {
        val lib = PromptLibrary.fromNotes(notes).withTags("b", listOf("voice")).withTag("b", "build")
        assertEquals(listOf("voice", "build"), lib.tagsOf("b"))
        assertTrue(PromptLibrary.fromNotes(notes).withTags("b", emptyList()).tagsOf("b").isEmpty())
    }

    // --------------------------------------------------------------- order

    @Test fun reorderMovesARowInsideItsTag() {
        val lib = PromptLibrary.fromNotes(notes)
            .withTags("b", listOf("voice"))
            .withTags("c", listOf("voice"))
            .withTags("e", listOf("voice"))
        // Tagging in turn assigns the first manual order, so b, c, e.
        val before = lib.withTag("voice").map { it.id }
        assertEquals(listOf("b", "c", "e"), before)
        val moved = lib.reorder("c", "e", "voice")
        assertEquals(listOf("b", "e", "c"), moved.withTag("voice").map { it.id })
        assertEquals(listOf("c", "b", "e"), moved.reorder("c", "b", "voice").withTag("voice").map { it.id })
    }

    @Test fun reorderFindsTheSharedGroupWithoutATag() {
        val lib = PromptLibrary.fromNotes(notes)
            .withTags("b", listOf("voice"))
            .withTags("c", listOf("voice"))
        assertEquals(listOf("c", "b"), lib.reorder("b", "c").withTag("voice").map { it.id })
    }

    @Test fun reorderToAnUnknownIdChangesNothing() {
        val lib = PromptLibrary.fromNotes(notes).withTags("b", listOf("voice"))
        assertEquals(lib.withTag("voice"), lib.reorder("b", "zzz", "voice").withTag("voice"))
    }

    @Test fun tagsAndOrderSurviveTheJsonRoundTrip() {
        val lib = PromptLibrary.fromNotes(notes)
            .withTags("b", listOf("voice"))
            .withTags("c", listOf("voice"))
            .reorder("b", "c", "voice")
        val restored = PromptLibrary.fromNotes(notes, lib.tagsJson(), lib.orderJson())
        assertEquals(lib.tagsOf("b"), restored.tagsOf("b"))
        assertEquals(lib.withTag("voice").map { it.id }, restored.withTag("voice").map { it.id })
        assertEquals(listOf("c", "b"), restored.withTag("voice").map { it.id })
    }

    @Test fun corruptPersistedJsonIsIgnoredRatherThanCrashing() {
        val lib = PromptLibrary.fromNotes(notes, "{not json", "[]")
        assertTrue(lib.allTags().isEmpty())
        assertEquals(4, lib.rows.size)
    }

    // ----------------------------------------------------- project direction

    @Test fun importingANoteAppendsUnderAHeadingAndNeverOverwrites() {
        val first = Direction.append("", "Fix the button", "It sits under the header.", "2026-11-27")
        assertEquals("## from: Fix the button, 2026-11-27\n\nIt sits under the header.\n", first)

        val second = Direction.append(first, "Café note", "Keep the maps tab.", "2026-11-28")
        assertTrue(second, second.startsWith(first.trimEnd()))
        assertTrue(second, second.contains("## from: Fix the button, 2026-11-27"))
        assertTrue(second, second.contains("## from: Café note, 2026-11-28"))
        assertFalse(second, second.contains("## from: Café note, 2026-11-28\n\nIt sits"))
    }

    @Test fun importingABlankNoteLeavesTheDirectionAlone() {
        assertEquals("keep me", Direction.append("keep me", "Empty", "   "))
    }

    @Test fun anEmptyDirectionStartsWithTheHeadingWithoutALeadingBlank() {
        val text = Direction.append("   ", "Title", "Body")
        assertTrue(text, text.startsWith("## from: Title, "))
        assertFalse(text, text.startsWith("\n"))
    }

    @Test fun directionDatesAreIsoAndDefaultToToday() {
        assertTrue(Direction.append("", "t", "b", LocalDate.of(2026, 1, 5).toString()).contains(", 2026-01-05"))
        assertTrue(Direction.append("", "t", "b").contains(", " + LocalDate.now().toString()))
    }

    @Test fun directionSummaryKeepsTheFirstTwoRealLines() {
        assertEquals("one\ntwo", Direction.summary("\n\none\n \ntwo\nthree", 2))
    }
}
