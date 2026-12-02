package com.voicepad.app.coder

import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Locale
import java.util.UUID

/** Where a build ran. */
@Serializable
enum class BuildKind(val label: String) {
    CI("GitHub Actions"),
    LOCAL("This Mac"),
}

@Serializable
enum class BuildState { RUNNING, SUCCESS, FAILED }

@Serializable
data class BuildRecord(
    val kind: BuildKind,
    val state: BuildState,
    val at: Long = System.currentTimeMillis(),
    val message: String? = null,
    /** The Actions run, when the build went through GitHub. */
    val runUrl: String? = null,
)

/**
 * One app being vibed: its idea, where its code lives (a private GitHub repo
 * or just the workspace), and how the last run went.
 */
@Serializable
data class CoderProject(
    val slug: String,
    val name: String,
    /** Package/applicationId of the app that gets installed on the phone. */
    val appId: String,
    val idea: String,
    /**
     * The project's direction in markdown: what the app should become and stay.
     * Written to docs/direction.md and appended to pi's system prompt for every
     * turn of the session, so it outlives any single prompt.
     */
    val direction: String = "",
    /** "owner/name" once the workspace is backed by a repo. */
    val repo: String? = null,
    val branch: String = "main",
    val createdAt: Long = System.currentTimeMillis(),
    /** Last thing that happened, in words ("Vibing…", "Built", "Push failed"). */
    val status: String = "New",
    val lastBuild: BuildRecord? = null,
    /** Version code handed to the build, bumped so an install replaces the last one. */
    val versionCode: Int = 1,
    /** Commit the workspace was last pushed at, when it is on GitHub. */
    val lastCommit: String? = null,
)

/** What the app tells the agent about its own settings. */
@Serializable
data class AgentSettings(
    val kind: AgentKind = AgentKind.PI,
    val provider: Provider = Provider.DEEPSEEK,
    val model: String = Provider.DEEPSEEK.defaultModel,
    /** Endpoint for [Provider.LOCAL] (OpenAI-compatible), e.g. http://192.168.1.10:1234/v1. */
    val baseUrl: String = "",
    /** Extra arguments appended to the agent command, shell-quoted by the user. */
    val extraArgs: String = "",
) {
    /** The command the agent is run with, before the prompt. */
    fun command(provider: Provider = this.provider): String = when (kind) {
        AgentKind.PI -> "pi --print --provider ${provider.piName}" +
            model.takeIf { it.isNotBlank() }?.let { " --model ${shellQuote(it)}" }.orEmpty()
        AgentKind.CLAUDE_CODE -> "claude -p --permission-mode acceptEdits"
        AgentKind.CODEX -> "codex exec --skip-git-repo-check --full-auto"
        AgentKind.HERMES -> "hermes --yolo -z"
        AgentKind.CUSTOM -> ""
    }
}

/**
 * A coding agent that can run in Termux.
 *
 * [short] is what the prompt deck's chips say. [steerable] is true only for pi,
 * which runs as a long-lived RPC session the app can talk into mid-turn; the
 * others are one process per prompt, so nothing can be said to them while they
 * work and their takes queue instead.
 */
@Serializable
enum class AgentKind(
    val label: String,
    val command: String,
    val short: String,
    val steerable: Boolean = false,
) {
    PI("pi (pi.dev)", "pi", "pi", steerable = true),
    CLAUDE_CODE("claude-code", "claude", "claude"),
    CODEX("codex", "codex", "codex"),
    HERMES("hermes", "hermes", "hermes"),
    CUSTOM("custom command", "", "custom");

    companion object {
        /**
         * What the UI offers: pi, claude-code and hermes. pi is the only steerable
         * session; the other two run one prompt at a time. codex and a custom
         * command stay in the enum so saved settings still load, but they are not
         * offered while these three are being shaken down.
         */
        val offered: List<AgentKind> = listOf(HERMES, PI, CLAUDE_CODE)
    }
}

/**
 * API providers the agents understand. [piName] is pi's provider id; the key
 * is exported as [keyEnv] before the agent runs, so it never appears in the
 * command line or the log.
 */
@Serializable
enum class Provider(
    val label: String,
    val piName: String,
    val keyEnv: String,
    val defaultModel: String,
) {
    DEEPSEEK("DeepSeek", "deepseek", "DEEPSEEK_API_KEY", "deepseek-flash"),
    OPENAI("OpenAI", "openai", "OPENAI_API_KEY", "gpt-5.1-codex"),
    OPENROUTER("OpenRouter", "openrouter", "OPENROUTER_API_KEY", "anthropic/claude-sonnet-4.5"),
    ANTHROPIC("Anthropic (Claude)", "anthropic", "ANTHROPIC_API_KEY", "claude-sonnet-4-5"),
    LOCAL("Local / OpenAI-compatible", "openai", "OPENAI_API_KEY", "qwen3-coder-30b"),
}

/** Slug and package-id rules, kept pure so they can be unit-tested. */
object Slugs {
    private val WORDS = Regex("[a-z0-9]+")

    /** "Notes with tags!" → "notes-with-tags". */
    fun slug(text: String): String {
        val words = WORDS.findAll(text.lowercase(Locale.ROOT)).map { it.value }.take(4).toList()
        val joined = words.joinToString("-").take(32).trim('-')
        return joined.ifBlank { "app" }
    }

    /**
     * A package name that can't collide with the host app or another project.
     *
     * Deliberately *not* under `com.voicepad.coder.*`: ColorOS (OPPO/OnePlus)
     * refuses to install a new package whose name is nested inside an installed
     * one — it reads as a hijack attempt ("PC install attack detected", adb
     * error -99). A sibling namespace installs normally.
     */
    fun appId(slug: String, taken: Set<String>): String {
        val base = "dev.vibed." + slug.replace("-", "").let { if (it.firstOrNull()?.isDigit() == true) "a$it" else it }
        if (base !in taken) return base
        var n = 2
        while ("$base$n" in taken) n++
        return "$base$n"
    }

    /** "notes-with-tags" → "com.voicepad.coder.apps.noteswithtags" split for the source dir. */
    fun sourcePath(appId: String): String = appId.replace('.', '/')

    /** Display name from the idea's first few words. */
    fun displayName(idea: String): String {
        val first = idea.trim().lineSequence().firstOrNull().orEmpty()
        // The first clause, not the whole sentence: "a shopping list, sorted by shop".
        val clause = first.split(',', '.', ':', ';', '\u2014').firstOrNull().orEmpty()
        val name = clause.split(' ').filter { it.isNotBlank() }.take(4).joinToString(" ")
            .trim()
            .trimEnd('.', ',', ';', ':', '!', '?', '"', '\'')
        return name.ifBlank { "Untitled app" }.take(40).replaceFirstChar { it.uppercaseChar() }
    }

    fun newJobId(): String = UUID.randomUUID().toString().take(8)
}

/** Double quotes for the shell; no expansion inside. */
fun shellQuote(text: String): String = "'" + text.replace("'", "'\\''") + "'"

/**
 * The set of repos the coder is allowed to surface and hand to the agent,
 * persisted as a JSON array of "owner/name" in coder prefs.
 */
object RepoAllowlist {
    private val json = Json { ignoreUnknownKeys = true }

    fun encode(watched: Set<String>): String = json.encodeToString(watched.sorted())

    fun decode(text: String?): Set<String> =
        text?.let {
            runCatching { json.decodeFromString<List<String>>(it).toSet() }.getOrNull()
        }.orEmpty()
}
