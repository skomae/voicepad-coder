package com.voicepad.app.coder

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * Turns the agent's JSONL stream into short, human lines: what it is doing,
 * which file it is writing, which command it is running.
 *
 * Three shapes arrive here and all of them must render:
 *  - pi RPC / pi `--mode json` session events (`message_update` with an
 *    `assistantMessageEvent`, `tool_execution_*`, `agent_settled`, …),
 *  - pi RPC `response` records (the answer to a command the app sent),
 *  - claude-code `--output-format stream-json` and the older made-up deltas,
 *    so logs written before the RPC session existed still read correctly.
 */
/** In/out token counts as the provider reported them for a message. */
data class TokenUsage(val input: Long, val output: Long)

data class AgentEvent(
    val kind: Kind,
    /** One line, e.g. "write app/src/main/java/…/MainActivity.kt". */
    val title: String,
    /** Longer text (a command, a paragraph of reasoning), when the event has it. */
    val detail: String? = null,
    /** A streamed fragment: [parseAll] joins neighbours of the same kind. */
    val merge: Boolean = false,
    /** Token counts riding on a `message_update`, for the status strip. */
    val usage: TokenUsage? = null,
) {
    enum class Kind { THINKING, TEXT, TOOL, RESULT, ERROR, STATUS }
}

object AgentEvents {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private const val MAX_DETAIL = 400

    /** One line of output; null for blank lines and things not worth showing. */
    fun parse(line: String): AgentEvent? {
        val text = line.trim().trim('\u0000').trim()
        if (text.isEmpty()) return null
        if (!text.startsWith("{")) {
            return AgentEvent(if (text.startsWith("==")) AgentEvent.Kind.STATUS else AgentEvent.Kind.TEXT, text.take(MAX_DETAIL))
        }
        val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
            ?: return AgentEvent(AgentEvent.Kind.TEXT, text.take(MAX_DETAIL))

        val type = stringOf(obj, "type", "event", "kind")?.lowercase().orEmpty()

        // ---- pi RPC session events -------------------------------------------
        when (type) {
            "response" -> return response(obj)
            "agent_start" -> return AgentEvent(AgentEvent.Kind.STATUS, "started working")
            "agent_settled" -> return settledEvent(obj)
            "message_update" -> {
                val usage = usageOf(obj["usage"] as? JsonObject)
                val update = obj["assistantMessageEvent"] as? JsonObject
                if (update != null) return assistantUpdate(update)?.copy(usage = usage)
                // Older pi builds (and the app's own fixtures) put the delta at the top.
                return legacyUpdate(obj)?.copy(usage = usage)
            }
            // Bookkeeping: the feed shows what was said, not that a turn began.
            "message_start", "message_end", "turn_start", "session", "usage",
            "tool_execution_update", "bash_execution_update", "entry_appended",
            "session_info_changed", "thinking_level_changed",
            -> return null
            "turn_end" -> {
                // A provider failure lands here, not as a `response` record: the
                // prompt was accepted, then the model call came back with an error.
                val message = obj["message"] as? JsonObject ?: return null
                if (stringOf(message, "stopReason")?.lowercase() != "error") return null
                val why = stringOf(message, "errorMessage") ?: detailOf(message) ?: "the model call failed"
                return AgentEvent(AgentEvent.Kind.ERROR, summarise(why, 300))
            }
            "tool_execution_start" -> {
                val name = stringOf(obj, "toolName", "tool_name", "tool", "name")
                if (name != null) {
                    val args = (obj["args"] as? JsonObject) ?: (obj["arguments"] as? JsonObject)
                    val target = args?.let { argsOf(it) }.orEmpty()
                    return AgentEvent(AgentEvent.Kind.TOOL, if (target.isBlank()) name else "$name $target", detailOf(obj))
                }
            }
            "tool_execution_end" -> {
                val name = stringOf(obj, "toolName", "tool_name", "name")
                val failed = boolOf(obj, "isError") == true
                val detail = (obj["result"] as? JsonObject)?.let { detailOf(it) } ?: detailOf(obj)
                return if (failed) {
                    AgentEvent(AgentEvent.Kind.ERROR, detail?.take(MAX_DETAIL) ?: "$name failed".trim())
                } else {
                    AgentEvent(AgentEvent.Kind.RESULT, summarise(detail ?: "$name finished".trim(), 120))
                }
            }
            "queue_update" -> {
                val steering = (obj["steering"] as? JsonArray)?.size ?: 0
                val followUp = (obj["followUp"] as? JsonArray)?.size ?: 0
                if (steering == 0 && followUp == 0) return null
                return AgentEvent(AgentEvent.Kind.STATUS, "queued $steering steering, $followUp follow-up")
            }
            "auto_retry_start" -> {
                val attempt = intOf(obj, "attempt") ?: 0
                val max = intOf(obj, "maxAttempts") ?: 0
                val why = stringOf(obj, "errorMessage").orEmpty()
                return AgentEvent(AgentEvent.Kind.STATUS, "retrying $attempt/$max${if (why.isBlank()) "" else ": $why"}")
            }
            "auto_retry_end" -> return if (boolOf(obj, "success") == true) {
                AgentEvent(AgentEvent.Kind.STATUS, "retry worked")
            } else {
                AgentEvent(AgentEvent.Kind.ERROR, stringOf(obj, "finalError") ?: "retries gave up")
            }
            "compaction_start" -> return AgentEvent(AgentEvent.Kind.STATUS, "compacting the context")
            "compaction_end" -> return AgentEvent(
                AgentEvent.Kind.STATUS,
                if (boolOf(obj, "aborted") == true) "compaction aborted" else "context compacted",
            )
            "extension_error" -> return AgentEvent(AgentEvent.Kind.ERROR, stringOf(obj, "error") ?: "extension error")
            "error" -> return AgentEvent(
                AgentEvent.Kind.ERROR,
                detailOf(obj) ?: stringOf(obj, "message", "error") ?: "error",
            )
        }

        // ---- tolerant fallback (claude-code, older pi, extensions) ------------
        val toolName = stringOf(obj, "toolName", "tool_name", "tool", "name")
        if ("tool" in type && toolName != null) {
            val args = (obj["args"] as? JsonObject) ?: (obj["input"] as? JsonObject) ?: (obj["arguments"] as? JsonObject)
            val target = args?.let { argsOf(it) }.orEmpty()
            return AgentEvent(AgentEvent.Kind.TOOL, if (target.isBlank()) toolName else "$toolName $target", detailOf(obj))
        }
        // claude-code nests tool calls in message.content[]: {"type":"tool_use","name":"Edit",…}
        findTool(obj)?.let { return it }
        if ("error" in type) {
            return AgentEvent(AgentEvent.Kind.ERROR, detailOf(obj) ?: stringOf(obj, "message", "error") ?: "error")
        }
        if ("thinking" in type || "reasoning" in type) {
            return detailOf(obj)?.let { AgentEvent(AgentEvent.Kind.THINKING, it) }
        }
        if ("tool" in type && "result" in type) {
            return AgentEvent(AgentEvent.Kind.RESULT, detailOf(obj)?.take(120) ?: "tool finished")
        }
        if ("result" in type) {
            return detailOf(obj)?.let { AgentEvent(AgentEvent.Kind.RESULT, it) }
        }
        // Assistant text arrives as message/update/delta objects.
        return detailOf(obj)?.let { AgentEvent(AgentEvent.Kind.TEXT, it) }
    }

    /** Parses a whole chunk, joining streamed fragments into one line each. */
    fun parseAll(output: String): List<AgentEvent> {
        val out = ArrayList<AgentEvent>()
        for (line in output.lineSequence()) {
            val event = parse(line) ?: continue
            val last = out.lastOrNull()
            if (event.merge && last != null && last.merge && last.kind == event.kind) {
                out[out.size - 1] = last.copy(title = (last.title + event.title).take(MAX_DETAIL))
            } else {
                out += event
            }
        }
        return out
    }

    /**
     * True when [line] is pi's `agent_settled`: the session has no work left
     * (retries, compaction recovery, queued messages are all done).
     */
    fun settled(line: String): Boolean = typeOf(line) == "agent_settled"

    /** True when the settled run ended because it was aborted. */
    fun settledAborted(line: String): Boolean =
        settled(line) && boolOf(objOf(line) ?: JsonObject(emptyMap()), "aborted") == true

    /** The line to show as "now doing": the newest concrete thing. */
    fun headline(events: List<AgentEvent>): String? {
        val newest = events.lastOrNull { it.kind == AgentEvent.Kind.TOOL }
            ?: events.lastOrNull { it.kind == AgentEvent.Kind.TEXT }
            ?: events.lastOrNull { it.kind == AgentEvent.Kind.THINKING }
            ?: events.lastOrNull()
        return newest?.title
    }

    /** What a run has done, in numbers small enough to read at a glance. */
    data class Tally(val steps: Int, val edits: Int, val commands: Int) {
        val line: String
            get() = buildString {
                append(if (steps == 1) "1 step" else "$steps steps")
                if (edits > 0) append(" · $edits edit").append(if (edits == 1) "" else "s")
                if (commands > 0) append(" · $commands command").append(if (commands == 1) "" else "s")
            }
    }

    private val EDIT_TOOL = Regex(
        "^(write|edit|patch|apply_patch|applypatch|str_replace|str_replace_editor|create|multiedit|update_file|notebook_edit)\\b",
        RegexOption.IGNORE_CASE,
    )

    private val COMMAND_TOOL = Regex(
        "^(bash|run|shell|exec|terminal|command|gradle|npm|yarn|make|cargo|python3?)\\b",
        RegexOption.IGNORE_CASE,
    )

    /** Steps, file edits and commands since the run started. */
    fun tally(events: List<AgentEvent>): Tally {
        val tools = events.filter { it.kind == AgentEvent.Kind.TOOL }
        return Tally(
            steps = events.size,
            edits = tools.count { EDIT_TOOL.containsMatchIn(it.title) },
            commands = tools.count { COMMAND_TOOL.containsMatchIn(it.title) },
        )
    }

    /** Never show a whole file being written; the first line says enough. */
    fun summarise(text: String, limit: Int = 160): String {
        val one = text.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        return if (one.length <= limit) one else one.take(limit - 1) + "…"
    }

    /** A tool call nested anywhere in the object (message.content, deltas, …). */
    private fun findTool(element: JsonElement, depth: Int = 0): AgentEvent? {
        if (depth > 3) return null
        return when (element) {
            is JsonObject -> {
                val type = stringOf(element, "type", "event", "kind")?.lowercase().orEmpty()
                val name = stringOf(element, "name", "toolName", "tool_name", "tool")
                if (name != null && ("tool_use" in type || "tool_call" in type || "function_call" in type || "tool_execution" in type)) {
                    val args = (element["input"] as? JsonObject) ?: (element["args"] as? JsonObject)
                        ?: (element["arguments"] as? JsonObject)
                    val target = args?.let { argsOf(it) }.orEmpty()
                    AgentEvent(AgentEvent.Kind.TOOL, if (target.isBlank()) name else "$name $target")
                } else {
                    element.values.firstNotNullOfOrNull { findTool(it, depth + 1) }
                }
            }
            is JsonArray -> element.firstNotNullOfOrNull { findTool(it, depth + 1) }
            else -> null
        }
    }

    /** The tool's most telling argument: a path, a command, a pattern. */
    private fun argsOf(args: JsonObject): String {
        val keys = listOf("path", "file_path", "filePath", "file", "command", "cmd", "pattern", "query", "url", "description")
        for (key in keys) {
            val value = (args[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: continue
            return if (key == "command" || key == "cmd") summarise(value, 100) else value.substringAfterLast('/')
        }
        return args.entries.firstNotNullOfOrNull { (_, v) -> (v as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } }?.let { summarise(it, 80) }.orEmpty()
    }

    /** pi's RPC answer to one command: success is a status line, failure an error. */
    private fun response(obj: JsonObject): AgentEvent {
        val command = stringOf(obj, "command").orEmpty()
        if (boolOf(obj, "success") == false) {
            val why = stringOf(obj, "error")?.let { summarise(it, 200) } ?: "$command failed"
            return AgentEvent(AgentEvent.Kind.ERROR, why)
        }
        val data = obj["data"] as? JsonObject
        val title = when (command) {
            "prompt" -> "prompt ${disposition(data)}"
            "steer" -> "steering ${disposition(data)}"
            "follow_up" -> "follow-up ${disposition(data)}"
            "abort" -> "aborted"
            "clear_queue" -> "queue cleared"
            "get_state" -> state(data)
            else -> command.ifBlank { "ok" }
        }
        return AgentEvent(AgentEvent.Kind.STATUS, title)
    }

    private fun disposition(data: JsonObject?): String =
        data?.let { stringOf(it, "disposition") } ?: "accepted"

    /** "idle · deepseek/deepseek-chat · 4 messages" — what a get_state answer is worth. */
    private fun state(data: JsonObject?): String {
        if (data == null) return "state"
        val streaming = boolOf(data, "isStreaming") == true
        val messages = intOf(data, "messageCount")
        val model = (data["model"] as? JsonObject)?.let { stringOf(it, "provider", "id") }
        return buildList {
            add(if (streaming) "running" else "idle")
            if (model != null) add(model)
            if (messages != null) add("$messages messages")
        }.joinToString(" · ")
    }

    /** `message_update.assistantMessageEvent`: text, thinking and tool-call blocks. */
    private fun assistantUpdate(update: JsonObject): AgentEvent? = when (stringOf(update, "type")?.lowercase()) {
        "text_delta" -> stringOf(update, "delta")?.takeIf { it.isNotEmpty() }
            ?.let { AgentEvent(AgentEvent.Kind.TEXT, it, merge = true) }
        "thinking_delta" -> stringOf(update, "delta")?.takeIf { it.isNotEmpty() }
            ?.let { AgentEvent(AgentEvent.Kind.THINKING, it, merge = true) }
        // Authoritative block ends: show them when nothing streamed (e.g. attached mid-turn).
        "text_end" -> stringOf(update, "content")?.takeIf { it.isNotBlank() }
            ?.let { AgentEvent(AgentEvent.Kind.TEXT, it.take(MAX_DETAIL)) }
        "thinking_end" -> stringOf(update, "content")?.takeIf { it.isNotBlank() }
            ?.let { AgentEvent(AgentEvent.Kind.THINKING, it.take(MAX_DETAIL)) }
        "toolcall_end" -> {
            val call = update["toolCall"] as? JsonObject
            val name = call?.let { stringOf(it, "name", "toolName") }
            if (name == null) {
                null
            } else {
                val args = (call["arguments"] as? JsonObject) ?: (call["args"] as? JsonObject)
                val target = args?.let { argsOf(it) }.orEmpty()
                AgentEvent(AgentEvent.Kind.TOOL, if (target.isBlank()) name else "$name $target")
            }
        }
        else -> null
    }

    /** The pre-RPC pi shape: `{"type":"message_update","delta":{"text":"…"}}`. */
    private fun legacyUpdate(obj: JsonObject): AgentEvent? {
        val text = detailOf(obj) ?: return null
        return AgentEvent(AgentEvent.Kind.TEXT, text)
    }

    private fun settledEvent(obj: JsonObject): AgentEvent =
        AgentEvent(AgentEvent.Kind.STATUS, if (boolOf(obj, "aborted") == true) "aborted" else "finished")

    private fun detailOf(obj: JsonObject): String? {
        for (key in listOf("text", "delta", "content", "message", "result", "output", "summary", "error")) {
            val element = obj[key] ?: continue
            val value = textOf(element) ?: continue
            if (value.isNotBlank()) return summarise(value, MAX_DETAIL)
        }
        // Thinking blocks and nested message objects.
        val delta = obj["delta"] as? JsonObject
        if (delta != null) return detailOf(delta)
        val message = obj["message"] as? JsonObject
        if (message != null) return detailOf(message)
        return null
    }

    private fun textOf(element: JsonElement): String? = when (element) {
        is JsonPrimitive -> element.contentOrNull
        is JsonObject -> detailOf(element)
        is JsonArray -> element.mapNotNull { textOf(it) }.joinToString(" ")
        else -> null
    }

    private fun stringOf(obj: JsonObject, vararg keys: String): String? {
        for (key in keys) {
            val value = (obj[key] as? JsonPrimitive)?.contentOrNull
            if (!value.isNullOrBlank()) return value
        }
        return null
    }

    private fun boolOf(obj: JsonObject, key: String): Boolean? =
        runCatching { (obj[key] as? JsonPrimitive)?.booleanOrNull }.getOrNull()

    private fun intOf(obj: JsonObject, key: String): Int? =
        runCatching { (obj[key] as? JsonPrimitive)?.intOrNull }.getOrNull()

    /** The first numeric key with a value, reading both int and long forms. */
    private fun longOf(obj: JsonObject, vararg keys: String): Long? {
        for (key in keys) {
            val value = obj[key] as? JsonPrimitive ?: continue
            value.longOrNull?.let { return it }
            value.intOrNull?.let { return it.toLong() }
        }
        return null
    }

    /** `usage` rides on message_update as {input,output} or {inputTokens,outputTokens}. */
    private fun usageOf(usage: JsonObject?): TokenUsage? {
        if (usage == null) return null
        val input = longOf(usage, "input", "inputTokens", "promptTokens") ?: return null
        val output = longOf(usage, "output", "outputTokens", "completionTokens") ?: return null
        return TokenUsage(input, output)
    }

    private fun objOf(line: String): JsonObject? = runCatching {
        json.parseToJsonElement(line.trim().trim('\u0000')).jsonObject
    }.getOrNull()

    private fun typeOf(line: String): String =
        objOf(line)?.let { stringOf(it, "type")?.lowercase() }.orEmpty()

    /** The prompt the agent is running under, for the "what is it trying to do" line. */
    fun phase(events: List<AgentEvent>, activity: String): String {
        val tools = events.filter { it.kind == AgentEvent.Kind.TOOL }.map { it.title.substringBefore(' ') }
        return when {
            events.any { it.kind == AgentEvent.Kind.ERROR } -> "Hit an error — reading what went wrong"
            "write" in tools || "edit" in tools -> "Writing the app"
            "bash" in tools -> "Running a command"
            "read" in tools -> "Reading the project"
            tools.isNotEmpty() -> "Working: ${tools.last()}"
            activity.isNotBlank() -> activity
            else -> "Thinking"
        }
    }
}
