package com.voicepad.app.coder

import com.voicepad.app.llm.LlamaJni
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.util.Locale

/** A spoken idea after structuring: [text] is what gets sent to the agent. */
data class Spec(
    val text: String,
    /** True only when [text] came from the model (the raw idea is the fallback). */
    val usedModel: Boolean,
    /** The GGUF that wrote [text], for a "sharpened by …" label. */
    val modelName: String?,
)

/**
 * Sharpens a spoken app idea into a short engineering brief with a small
 * on-device instruct model (Qwen2.5-0.5B-Instruct GGUF, or any q4 GGUF when
 * that one isn't installed).
 *
 * Nothing here is required for the coder to work: with no model, or a model
 * that fails to load or answers nonsense, [structure] hands back the spoken
 * idea untouched and `usedModel = false`.
 *
 * [modelsDir] is searched for `*.gguf` directly and in a `models/` subfolder,
 * so `<filesDir>/models` (and `<filesDir>/llm`, if the Qwen file is kept
 * there) both work. [nativeLibDir] defaults to discovery from the class
 * loader; the wiring step should pass `context.applicationInfo.nativeLibraryDir`
 * because that is the only reliable source on every OEM build.
 *
 * The engine handle is cached per instance and calls are serialised with a
 * [Mutex]; the first [structure] pays the model load. Nothing runs on the
 * caller's thread: the JNI call happens on [Dispatchers.Default]. Call [close]
 * when the screen goes away (and not while a [structure] is in flight).
 */
class PromptStructurer(
    private val modelsDir: File,
    private val nativeLibDir: String? = null,
) : Closeable {

    private val mutex = Mutex()

    @Volatile private var handle: Long = 0L

    @Volatile private var loadedModel: File? = null

    @Volatile private var closed = false

    /**
     * The brief the model is asked to write. Pure so it can be checked
     * without a model; the reply budget ([MAX_TOKENS]) leaves room for the
     * three sections plus a little slack.
     */
    fun systemPrompt(): String = SYSTEM_PROMPT

    /**
     * The spoken idea, verbatim, as the user message. Trimming only — the
     * model is told to keep the speaker's nouns, so the words must arrive
     * unedited.
     */
    fun userPrompt(rawIdea: String): String =
        "Spoken idea (verbatim, may be messy):\n${rawIdea.trim()}\n\nWrite the brief now."

    /**
     * Turns [rawIdea] into a [Spec]. Never throws and never blocks the caller:
     * model failures, a missing model and unusable replies all fall back to
     * the raw idea.
     */
    suspend fun structure(rawIdea: String): Spec = withContext(Dispatchers.Default) {
        val fallback = Spec(rawIdea, usedModel = false, modelName = null)
        if (rawIdea.isBlank() || closed) return@withContext fallback
        val model = findModel() ?: return@withContext fallback

        val output: String? = try {
            mutex.withLock {
                if (closed) {
                    null
                } else {
                    val engine = ensureHandle(model)
                    LlamaJni.complete(engine, systemPrompt(), userPrompt(rawIdea), MAX_TOKENS)
                        ?.toString(Charsets.UTF_8)
                }
            }
        } catch (e: CancellationException) {
            throw e // a cancelled caller must stay cancelled
        } catch (e: Throwable) {
            null // no native lib, corrupt GGUF, out of memory: the idea still gets sent
        }

        val cleaned = output?.let(::cleanOutput)
        if (cleaned == null) {
            fallback
        } else {
            Spec(cleaned, usedModel = true, modelName = model.name)
        }
    }

    /** The GGUF to structure with, or null when none is installed. */
    internal fun findModel(): File? {
        val dirs = listOf(modelsDir, File(modelsDir, "models"))
        val candidates = dirs.flatMap { dir ->
            dir.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".gguf", ignoreCase = true) }
                ?.sortedBy { it.name.lowercase(Locale.ROOT) }
                ?: emptyList()
        }
        if (candidates.isEmpty()) return null
        // A 0.5B instruct model is what this prompt was written for; any q4
        // file is the next best thing, since bigger models are far too slow
        // to hold up a spoken idea.
        val small = candidates.filter { "0.5b" in it.name.lowercase(Locale.ROOT) }
        return small.firstOrNull { "instruct" in it.name.lowercase(Locale.ROOT) }
            ?: small.firstOrNull()
            ?: candidates.firstOrNull { "q4" in it.name.lowercase(Locale.ROOT) }
    }

    /**
     * The model reply as a brief, or null when it isn't usable (empty, shorter
     * than [MIN_CHARS] or longer than [MAX_CHARS]). Fences and a "Here is the
     * brief:" lead-in are removed first: a 0.5B model produces them often.
     */
    internal fun cleanOutput(output: String): String? {
        val withoutFences = output.replace("\r\n", "\n")
            .lineSequence()
            .filterNot { it.trimStart().startsWith("```") }
            .map { it.replace(BOLD, "").trimEnd() }
            .joinToString("\n")

        val stripped = withoutFences.trim().replaceFirst(PREAMBLE, "")
        val tidy = stripped.lineSequence()
            .map { it.trimEnd() }
            .joinToString("\n")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()

        return tidy.takeIf { it.length in MIN_CHARS..MAX_CHARS }
    }

    /** [cleanOutput] of [output], or the spoken idea when the reply is unusable. */
    internal fun adopt(output: String?, rawIdea: String): String =
        output?.let(::cleanOutput) ?: rawIdea

    private fun ensureHandle(model: File): Long {
        val existing = handle
        if (existing != 0L && loadedModel == model) return existing
        if (existing != 0L) {
            handle = 0L
            loadedModel = null
            runCatching { LlamaJni.release(existing) }
        }
        val libDir = nativeLibDir ?: discoverNativeLibDir()
            ?: error("No native library directory for the on-device LLM.")
        if (!LlamaJni.init(libDir)) error("llama.cpp found no CPU backend in $libDir.")
        val created = LlamaJni.create(model.absolutePath, THREADS)
        if (created == 0L) error("Couldn't load ${model.name}.")
        handle = created
        loadedModel = model
        return created
    }

    /**
     * Best-effort lookup of the extracted native library directory, for
     * callers that didn't pass one. [PromptStructurer] gets it from the class
     * loader's `findLibrary`; the wiring step should pass
     * `applicationInfo.nativeLibraryDir` instead.
     */
    private fun discoverNativeLibDir(): String? {
        System.getProperty(NATIVE_DIR_PROPERTY)?.takeIf { it.isNotBlank() }?.let { return it }
        return runCatching {
            val method = ClassLoader::class.java.getDeclaredMethod("findLibrary", String::class.java)
            method.isAccessible = true
            val path = method.invoke(PromptStructurer::class.java.classLoader, "voicepad_llm") as? String
            path?.let { File(it).parentFile }?.takeIf { it.isDirectory }?.path
        }.getOrNull()
    }

    /** Frees the model. Only call it when no [structure] is running. */
    override fun close() {
        closed = true
        val stale = handle
        handle = 0L
        loadedModel = null
        if (stale != 0L) runCatching { LlamaJni.release(stale) }
    }

    private companion object {
        /** Reply budget: 120 words is ~180 tokens; the rest is slack for a section label. */
        const val MAX_TOKENS = 320

        /** Two threads, like the text transformer: the speech model needs its own cores. */
        const val THREADS = 2

        const val MIN_CHARS = 20
        const val MAX_CHARS = 1400

        /** Lets a test (or a host that knows better) point at the native libraries. */
        const val NATIVE_DIR_PROPERTY = "voicepad.nativeLibDir"

        val BOLD = Regex("\\*\\*")

        /** "Here is the brief:", "Sure —", "Certainly:" and friends, up to the first line break or colon. */
        val PREAMBLE = Regex(
            "^(?:here(?:'s| is| are)|sure|certainly|of course|okay|ok)\\b[^\\n:]{0,160}?(?:[:\\n]|\\.\\s)\\s*",
            RegexOption.IGNORE_CASE,
        )
    }
}

/** The brief's shape: three short sections, no preamble, the speaker's own nouns kept. */
private val SYSTEM_PROMPT = """
    You turn a spoken app idea into a compact engineering brief for another engineer.

    Reply with exactly three sections, in this order, each label on its own line:
    GOAL: one sentence on what the app does and who it is for.
    MUST: up to four short points on what it must do.
    DONE WHEN: one sentence on how we know it works.

    Rules:
    - Under 120 words in total.
    - No preamble, no closing line, no markdown fences, no headings other than the three labels.
    - Keep the speaker's own nouns (names, products, places) exactly as spoken.
    - Do not invent features the idea does not imply.
""".trimIndent()
