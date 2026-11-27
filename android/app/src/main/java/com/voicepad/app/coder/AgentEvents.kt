package com.voicepad.app.coder

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Turns the agent's JSONL stream into short, human lines: what it is doing,
 * which file it is writing, which command it is running. Both pi (`--mode json`)
 * and claude-code (`--output-format stream-json`) emit one JSON object per line
 * with different shapes, so this reads the fields that matter and tolerates the
 * rest instead of pinning a schema.
 */
data class AgentEvent(
    val kind: Kind,
    /** One line, e.g. "write app/src/main/java/…/MainActivity.kt". */
    val title: String,
    /** Longer text (a command, a paragraph of reasoning), when the event has it. */
    val detail: String? = null,
) {
    enum class Kind { THINKING, TEXT, TOOL, RESULT, ERROR, STATUS }
}

object AgentEvents {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private const val MAX_DETAIL = 400

    /** One line of output; null for blank lines and things not worth showing. */
    fun parse(line: String): AgentEvent? {
        val text = line.trim()
        if (text.isEmpty()) return null
        if (!text.startsWith("{")) {
            return AgentEvent(if (text.startsWith("==")) AgentEvent.Kind.STATUS else AgentEvent.Kind.TEXT, text.take(MAX_DETAIL))
        }
        val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
            ?: return AgentEvent(AgentEvent.Kind.TEXT, text.take(MAX_DETAIL))

        val type = stringOf(obj, "type", "event", "kind")?.lowercase().orEmpty()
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
        if ("result" in type || "result" in type) {
            return detailOf(obj)?.let { AgentEvent(AgentEvent.Kind.RESULT, it) }
        }
        // Assistant text arrives as message/update/delta objects.
        val textOut = detailOf(obj)
        return textOut?.let { AgentEvent(if ("delta" in type) AgentEvent.Kind.TEXT else AgentEvent.Kind.TEXT, it) }
    }

    fun parseAll(output: String): List<AgentEvent> =
        output.lineSequence().mapNotNull { parse(it) }.toList()

    /** The line to show as "now doing": the newest concrete thing. */
    fun headline(events: List<AgentEvent>): String? {
        val newest = events.lastOrNull { it.kind == AgentEvent.Kind.TOOL }
            ?: events.lastOrNull { it.kind == AgentEvent.Kind.TEXT }
            ?: events.lastOrNull { it.kind == AgentEvent.Kind.THINKING }
            ?: events.lastOrNull()
        return newest?.title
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
