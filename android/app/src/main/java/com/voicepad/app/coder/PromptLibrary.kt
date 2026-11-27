package com.voicepad.app.coder

import com.voicepad.app.data.Note
import com.voicepad.app.data.NoteSearch
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.time.LocalDate

/**
 * One note as the prompt library shows it: a title taken from the first line,
 * the text that gets sent, and the library's own tags and manual position.
 */
data class PromptRow(
    val id: String,
    val title: String,
    val text: String,
    val pinned: Boolean = false,
    val pinnedAt: Long? = null,
    val createdAt: Long = 0L,
    val tags: List<String> = emptyList(),
    /** Position inside its group; 0 is the top of the list. */
    val order: Int = 0,
)

/** The pinned prompts that carry [tag] (or [PromptLibrary.UNTAGGED]), in manual order. */
data class PromptGroup(val tag: String, val rows: List<PromptRow>)

/**
 * Prompts built from the user's own notes: searchable, taggable, reorderable.
 *
 * Search reuses [NoteSearch]'s term splitting and accent folding, so "cafe"
 * finds "Café" and "quoted phrases" stay together. Pinned rows come first,
 * then the newest. Tags and the manual order are held by id, so a note that
 * is deleted and re-added starts clean, and the maps survive a restart when
 * persisted as JSON ([tagsJson], [orderJson]).
 *
 * Pure Kotlin (no Context, no Android), so all of it runs under JUnit.
 */
class PromptLibrary(
    private val allRows: List<PromptRow> = emptyList(),
    tags: Map<String, List<String>> = emptyMap(),
    order: Map<String, List<String>> = emptyMap(),
) {
    private val known: Set<String> = allRows.map { it.id }.toSet()

    /** note id -> tags; unknown ids and empty tags are dropped on the way in. */
    private val tagMap: Map<String, List<String>> =
        tags.entries
            .filter { it.key in known }
            .associate { (id, list) -> id to normalize(list) }
            .filterValues { it.isNotEmpty() }

    /** tag (or [UNTAGGED]) -> ids in the order the user dragged them into. */
    private val orderMap: Map<String, List<String>> =
        order.mapValues { (_, ids) -> ids.filter { it in known }.distinct() }
            .filterValues { it.isNotEmpty() }

    /** Every note, with the library's tags applied. */
    val rows: List<PromptRow> = allRows.map { it.copy(tags = tagsOf(it.id)) }

    fun tagsOf(id: String): List<String> = tagMap[id].orEmpty()

    /** Every tag in use, alphabetically. */
    fun allTags(): List<String> = rows.flatMap { tagsOf(it.id) }.distinct().sorted()

    /** Saved prompts: exactly the pinned notes, one group per tag, untagged last. */
    fun groups(): List<PromptGroup> {
        val byTag = LinkedHashMap<String, MutableList<PromptRow>>()
        rows.filter { it.pinned }.forEach { row ->
            // A note with two tags appears in its first group only, so the
            // groups together are exactly the pinned notes — no duplicates.
            val tag = tagsOf(row.id).firstOrNull() ?: UNTAGGED
            byTag.getOrPut(tag) { mutableListOf() } += row
        }
        return byTag.entries
            .sortedWith(compareBy({ it.key == UNTAGGED }, { it.key }))
            .map { (tag, list) -> PromptGroup(tag, orderedRows(tag, list)) }
    }

    /** Notes carrying [tag], in manual order (the tag chips' filter). */
    fun withTag(tag: String): List<PromptRow> {
        val wanted = normalizeTag(tag)
        val members = rows.filter { row -> if (wanted == UNTAGGED) tagsOf(row.id).isEmpty() else wanted in tagsOf(row.id) }
        return orderedRows(wanted, members)
    }

    /**
     * All notes matching [query], pinned first and then newest — the same
     * matching rules as NoteSearch, with the title searched too.
     */
    fun search(query: String): List<PromptRow> {
        val terms = NoteSearch.terms(query)
        val hits = if (terms.isEmpty()) rows else rows.filter { row ->
            val haystack = NoteSearch.fold(row.title + "\n" + row.text)
            terms.all { it in haystack }
        }
        return hits.sortedWith(PINNED_THEN_NEWEST)
    }

    /** Character ranges to highlight in [text] for [query] (delegates to NoteSearch). */
    fun matchRanges(text: String, query: String): List<IntRange> =
        NoteSearch.matchRanges(text, NoteSearch.terms(query))

    fun withTags(id: String, tags: List<String>): PromptLibrary {
        if (id !in known) return this
        val next = normalize(tags)
        val nextTags = tagMap.toMutableMap()
        if (next.isEmpty()) nextTags.remove(id) else nextTags[id] = next
        val nextOrder = orderMap.toMutableMap()
        next.forEach { tag -> nextOrder[tag] = (nextOrder[tag].orEmpty() + id).distinct() }
        nextOrder.keys.toList().forEach { tag -> if (tag !in next) nextOrder[tag] = nextOrder[tag].orEmpty().filterNot { it == id } }
        return PromptLibrary(allRows, nextTags, nextOrder.filterValues { it.isNotEmpty() })
    }

    /** Adds one tag without dropping the others (the tag editor's 'new tag' field). */
    fun withTag(id: String, tag: String): PromptLibrary = withTags(id, tagsOf(id) + tag)

    /**
     * Moves [fromId] to [toId]'s place. Without [tag] the shared manual-order
     * list is used, which is the tag group the drag happened in.
     */
    fun reorder(fromId: String, toId: String, tag: String? = null): PromptLibrary {
        if (fromId == toId) return this
        val key = tag?.let(::normalizeTag)
            ?: orderMap.entries.firstOrNull { fromId in it.value && toId in it.value }?.key
            ?: groups().firstOrNull { group ->
                group.rows.any { it.id == fromId } && group.rows.any { it.id == toId }
            }?.tag
            ?: return this
        val current = orderedRows(key, membersOf(key)).map { it.id }.toMutableList()
        val from = current.indexOf(fromId)
        val to = current.indexOf(toId)
        if (from < 0 || to < 0) return this
        current.removeAt(from)
        current.add(to, fromId)
        return PromptLibrary(allRows, tagMap, orderMap + (key to current))
    }

    /** Tags and order as they are written to the coder preferences. */
    fun tagsJson(): String = JSON.encodeToString(MapSerializer(String.serializer(), ListSerializer(String.serializer())), tagMap)

    fun orderJson(): String = JSON.encodeToString(MapSerializer(String.serializer(), ListSerializer(String.serializer())), orderMap)

    private fun membersOf(key: String): List<PromptRow> = rows.filter { row ->
        if (key == UNTAGGED) tagsOf(row.id).isEmpty() else key in tagsOf(row.id)
    }

    /** Manual order first, then the notes the user never dragged, newest first. */
    private fun orderedRows(key: String, members: List<PromptRow>): List<PromptRow> {
        val rank = orderMap[key].orEmpty().withIndex().associate { (index, id) -> id to index }
        return members.sortedWith(
            compareBy({ rank[it.id] ?: Int.MAX_VALUE }, { -it.createdAt }),
        ).mapIndexed { index, row -> row.copy(order = index) }
    }

    companion object {
        /** The group for notes that carry no tag. */
        const val UNTAGGED = "untagged"
        private const val TITLE_MAX = 56
        private const val MAX_TAGS = 6

        private val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        private val PINNED_THEN_NEWEST =
            compareByDescending<PromptRow> { it.pinned }.thenByDescending { it.createdAt }

        /** Builds the library from the notes, restoring tags and order from their JSON. */
        fun fromNotes(notes: List<Note>, tagsJson: String? = null, orderJson: String? = null): PromptLibrary {
            val rows = notes.mapNotNull { note ->
                val text = note.currentText.ifBlank { note.partialText.orEmpty() }.trim()
                if (text.isEmpty()) null else PromptRow(
                    id = note.id,
                    title = title(text),
                    text = text,
                    pinned = note.pinned,
                    pinnedAt = note.pinnedAt,
                    createdAt = note.createdAt,
                )
            }
            return PromptLibrary(rows, decode(tagsJson), decode(orderJson))
        }

        /** "First line…" — one line of the note, short enough for a row. */
        fun title(text: String): String {
            val line = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
            return if (line.length <= TITLE_MAX) line else line.take(TITLE_MAX - 1).trimEnd() + "…"
        }

        /** "  Product   ideas " and "#product ideas" both become "product-ideas". */
        fun normalizeTag(raw: String): String = raw.trim()
            .trimStart('#')
            .lowercase()
            .replace(Regex("\\s+"), "-")
            .take(24)

        private fun normalize(tags: List<String>): List<String> =
            tags.map(::normalizeTag).filter { it.isNotEmpty() }.distinct().take(MAX_TAGS)

        private fun decode(raw: String?): Map<String, List<String>> {
            if (raw.isNullOrBlank()) return emptyMap()
            return runCatching {
                JSON.decodeFromString(
                    MapSerializer(String.serializer(), ListSerializer(String.serializer())),
                    raw,
                )
            }.getOrDefault(emptyMap())
        }
    }
}

/**
 * The project's direction: markdown that every prompt in the pi session gets
 * appended to its system prompt. Imported notes are appended, never merged
 * over what is already written.
 */
object Direction {
    /** Workspace-relative path of the file pi is pointed at. */
    const val PATH = "docs/direction.md"

    /** `## from: <title>, <yyyy-MM-dd>` plus the note's words, under [current]. */
    fun append(current: String, title: String, text: String, date: String = LocalDate.now().toString()): String {
        val body = text.trim()
        if (body.isEmpty()) return current
        val safeTitle = title.trim().ifBlank { "note" }
        return buildString {
            val before = current.trimEnd()
            if (before.isNotEmpty()) append(before).append("\n\n")
            append("## from: ").append(safeTitle).append(", ").append(date).append("\n\n")
            append(body).append("\n")
        }
    }

    /** The first [lines] non-blank lines, for the card's preview. */
    fun summary(text: String, lines: Int = 2): String =
        text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.take(lines).joinToString("\n")
}
