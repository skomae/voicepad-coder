package com.voicepad.app.coder

/**
 * The prompt-against-repo composer, kept pure so it can be tested without a phone.
 *
 * The mic and the text field write to the same place: what was spoken folds in
 * after whatever was typed, and the composed text becomes the agent's message
 * for the repo it was written against.
 */
object RepoPrompt {

    /** Appends [said] after any typed text, with a single space. Blank speech changes nothing. */
    fun fold(existing: String, said: String): String {
        val typed = existing.trimEnd()
        val heard = said.trim()
        return when {
            heard.isEmpty() -> existing
            typed.isEmpty() -> heard
            else -> "$typed $heard"
        }
    }

    /**
     * The agent's message: which repo (and branch) it is working in, then the
     * user's words verbatim — no rewriting, since these are their own words.
     */
    fun message(fullName: String, branch: String?, instruction: String): String = buildString {
        append("Work in ").append(fullName)
        if (!branch.isNullOrBlank()) append(" (").append(branch).append(')')
        appendLine(".")
        appendLine("The user's instruction, in their words:")
        append(instruction.trim())
    }
}
