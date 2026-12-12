package com.voicepad.app.data

import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
enum class RevisionSource(val label: String) {
    TRANSCRIPTION("Transcribed"),
    EDIT("Edited"),
    RESTORE("Restored"),
    RETRANSCRIPTION("Re-transcribed"),
}

/**
 * Where a note's audio is in the transcription pipeline. Saved with the note
 * so that a crash, a failed model or a killed app never loses track of a
 * recording that still needs text.
 */
@Serializable
enum class TranscriptionStatus {
    /** Microphone is (or was, if the app died) writing this note's audio. */
    RECORDING,
    /** Audio is saved and waiting for a model. */
    PENDING,
    /** A model is working on it right now. */
    IN_PROGRESS,
    /** The current text came from a successful model run (or the user). */
    DONE,
    /** The last attempt failed; the audio is kept for a retry. */
    FAILED,
}

/** One saved version of a note's text. */
@Serializable
data class Revision(
    val id: String = UUID.randomUUID().toString(),
    val text: String,
    val timestamp: Long = System.currentTimeMillis(),
    val source: RevisionSource,
    /** Model that produced the text, when it came from a model. */
    val engine: String? = null,
    /** Spoken language the model reported (e.g. "zh"), if any. */
    val language: String? = null,
)

/** The on-device LLM's rewrite of one revision of a note (from "type as keyboard"). */
@Serializable
data class NoteRewrite(
    /** The revision this was made from; a newer revision makes it stale. */
    val revisionId: String,
    val text: String,
    /** Prompt that produced it, for the label (e.g. "Clean up"). */
    val prompt: String? = null,
)

/** A recording plus the full history of its transcript. */
@Serializable
data class Note(
    val id: String = UUID.randomUUID().toString(),
    val createdAt: Long = System.currentTimeMillis(),
    val durationSeconds: Double = 0.0,
    /** File name inside the recordings directory. */
    val audioFileName: String? = null,
    /** Oldest first; the last element is the current text. */
    val revisions: List<Revision> = emptyList(),
    val status: TranscriptionStatus = TranscriptionStatus.DONE,
    /** Model attempts so far; limits automatic retries of a note that keeps failing. */
    val attempts: Int = 0,
    val lastError: String? = null,
    /** Text recovered so far while recording, kept if the final pass fails. */
    val partialText: String? = null,
    val pinned: Boolean = false,
    /** When it was pinned; pinned notes are listed most recently pinned first. */
    val pinnedAt: Long? = null,
    /** Recorded in background-voices mode: its audio is normalised before transcription. */
    val backgroundVoices: Boolean = false,
    /** Moved out of the main list, with its audio compressed (see AudioArchive). */
    val archived: Boolean = false,
    val archivedAt: Long? = null,
    /** The LLM rewrite of the current text (from "type as keyboard"), when there is one. */
    val rewrite: NoteRewrite? = null,
) {
    val currentText: String get() = revisions.lastOrNull()?.text ?: ""

    /** The rewrite, if it matches the current text. */
    val currentRewrite: NoteRewrite?
        get() = rewrite?.takeIf { it.revisionId == revisions.lastOrNull()?.id }

    /** True when this note's audio still needs a successful model run. */
    val needsTranscription: Boolean
        get() = status == TranscriptionStatus.PENDING || status == TranscriptionStatus.FAILED
}
