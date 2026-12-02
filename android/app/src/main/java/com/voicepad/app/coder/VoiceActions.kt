package com.voicepad.app.coder

/**
 * One thing the user asked for, parsed from a single spoken sentence.
 *
 * Deliberately Android-free: [VoiceActions.parse] is a pure function so the
 * whole grammar (and its quirks) is unit-testable on the JVM.
 */
sealed interface VoiceIntent {
    /** "make me an app that …" — [idea] keeps the speaker's words (and case). */
    data class NewApp(val idea: String) : VoiceIntent

    /** "work on repo foo/bar", "fix the bugs in owner/name". Null means "this/the repo". */
    data class OpenRepo(val target: String?) : VoiceIntent

    /** A defect report. [screenshot] is set when the sentence also asked for a grab. */
    data class Observe(val note: String, val screenshot: Boolean = false) : VoiceIntent

    /** A bare "screenshot" / "take a screenshot". */
    object Screenshot : VoiceIntent

    /** "build it", optional branch ("build it on branch fix/login"). */
    data class Build(val branch: String? = null) : VoiceIntent

    /** "install it", "deploy it", "put it on the phone". */
    object Install : VoiceIntent

    /** "stop", "halt", "stop the agent", "cancel". */
    object Halt : VoiceIntent

    /** "status", "what are you doing", "any progress" — a check-in, not a task. */
    object Status : VoiceIntent

    /** Anything else; [text] is the utterance untouched. */
    data class Chat(val text: String) : VoiceIntent
}

/**
 * Turns a spoken sentence into a [VoiceIntent].
 *
 * Matching is case-, punctuation- and filler-insensitive ("hey, can you please
 * build it?"). Whatever survives that is the sentence's content, and the rules
 * are ordered so the most specific reading wins: a repo name beats the word
 * "fix", "build me an app" is a new app rather than a build, and "stop" only
 * halts when it stands alone.
 */
object VoiceActions {

    fun parse(raw: String): VoiceIntent {
        if (raw.isBlank()) return VoiceIntent.Chat(raw)

        // Indices in `n` line up with `raw`, so matched ranges can be sliced
        // straight out of the original (which keeps the speaker's casing).
        val n = normalize(raw)

        if (HALT_RE.matches(n)) return VoiceIntent.Halt

        NEW_APP_RE.find(n)?.let { match ->
            val idea = cleanIdea(raw.substring(minOf(match.range.last + 1, raw.length)))
            return if (idea.isNotBlank()) VoiceIntent.NewApp(idea) else VoiceIntent.Chat(raw)
        }

        parseRepo(raw, n)?.let { return it }

        if (STATUS_RE.matches(n)) return VoiceIntent.Status

        val words = words(raw)

        shotSpan(words)?.let { span ->
            val startChar = words[span.first].start
            val endChar = words[span.second].end
            val leftover = cleanNote(raw.substring(0, startChar) + " " + raw.substring(endChar))
            val leftoverWords = leftover.split(' ')
                .map { it.trim().trim('.', ',', ';', ':', '!', '?', '-').lowercase() }
                .filter { w -> w.any { it.isLetterOrDigit() } }
            return if (leftoverWords.isEmpty() || leftoverWords.all { it in SHOT_STOP }) {
                VoiceIntent.Screenshot
            } else {
                VoiceIntent.Observe(leftover, screenshot = true)
            }
        }

        if (hasDefect(words)) return VoiceIntent.Observe(cleanNote(raw))

        parseBuild(n)?.let { return it }

        if (INSTALL_RE.matches(n)) return VoiceIntent.Install

        return VoiceIntent.Chat(raw)
    }

    // ---------------------------------------------------------------- new app

    private val NEW_APP_RE = Regex(
        "^$FILLER(?:" +
            "new\\s+app\\b\\s*" +
            "|(?:make|build|create|code|generate)(?:\\s+me)?\\s+(?:a|an)\\s+app\\b\\s*" +
            "(?:(?:that|which)\\s+is\\b|(?:that|which|to|for|about|where|so\\s+that)\\b)?" +
            "|i\\s+(?:want|need|would\\s+like)(?:\\s+you\\s+to)?\\s*(?:make|build|create)?\\s*(?:a|an)\\s+app\\b\\s*" +
            "(?:(?:that|which)\\s+is\\b|(?:that|which|to|for|about|where)\\b)?" +
            "|(?:a|an)\\s+app\\s+(?:that|which|to|for|where)\\b" +
            ")\\s*",
    )

    private fun cleanIdea(text: String): String {
        var idea = text.trim().trimStart(':', ',', ';', '-', '–', '—', '.', ' ')
        idea = idea.replace(
            Regex("^(?:that|which|to|for|about|where|so\\s+that|so|please)\\b\\s*", RegexOption.IGNORE_CASE),
            "",
        )
        idea = idea.replace(Regex("\\s+(?:please|thanks)$", RegexOption.IGNORE_CASE), "")
        return idea.trim().trimEnd('.', ',', ';', '!', '?', ' ')
    }

    // ------------------------------------------------------------------ repos

    private const val VERBS = "work\\s+on|open|fix|improve|continue|resume|load|use|look\\s+at|check\\s+out|pull\\s+up|debug|start|clone"

    private val VERB_RE = Regex("\\b(?:$VERBS)\\b")

    private val REPO_WORD_RE = Regex("\\brepo(?:sitory)?\\b")

    private val REPO_TARGET_RE =
        Regex("^\\s*(?:(?:called|named)\\s+)?([a-z0-9_][a-z0-9_.\\-]*(?:/[a-z0-9_][a-z0-9_.\\-]*)?)")

    private val SLASH_TARGET_RE =
        Regex("\\b(?:in|on|repo|for|at)\\s+([a-z0-9_][a-z0-9_.\\-]*/[a-z0-9_][a-z0-9_.\\-]*)")

    private val REPO_STOP = setOf(
        "this", "the", "my", "our", "it", "here", "again", "in", "on", "to", "for",
        "with", "now", "please", "and", "called", "named", "that", "which", "is",
        "from", "at", "of", "a", "an", "today", "right", "quick", "same", "one",
    )

    private fun parseRepo(raw: String, n: String): VoiceIntent.OpenRepo? {
        val repoWord = REPO_WORD_RE.find(n)
        if (repoWord != null) {
            val before = n.substring(0, repoWord.range.first)
            val standalone = before.isBlank() || before.trim().isEmpty()
            // "the repo is broken" is a defect report, not a request to open it.
            if (!standalone && !VERB_RE.containsMatchIn(before)) return null
            val rest = n.substring(repoWord.range.last + 1)
            val candidate = REPO_TARGET_RE.find(rest)?.groupValues?.get(1)
            val target = candidate
                ?.takeIf { it !in REPO_STOP }
                ?.trimEnd('.', '-')
                ?.takeIf { it.isNotEmpty() }
            return VoiceIntent.OpenRepo(target?.let { casedIn(raw, it) })
        }

        // "fix the bugs in owner/name": a slash-shaped target next to a verb.
        if (!VERB_RE.containsMatchIn(n)) return null
        val slash = SLASH_TARGET_RE.find(n) ?: return null
        val target = slash.groups[1] ?: return null
        return VoiceIntent.OpenRepo(raw.substring(target.range).trimEnd('.', '-'))
    }

    private fun casedIn(raw: String, lower: String): String {
        val idx = raw.lowercase().indexOf(lower)
        return if (idx >= 0) raw.substring(idx, idx + lower.length) else lower
    }

    // -------------------------------------------------------------- screenshot

    private data class Token(val text: String, val start: Int, val end: Int)

    private val SHOT_NOUNS = setOf("screenshot", "screenshots", "screencap", "screengrab", "screengrabs")

    private val SHOT_VERBS = setOf("take", "grab", "snap", "capture")

    private val DETERMINERS = setOf("the", "a", "an", "my", "your", "our", "this", "that", "its", "his", "her")

    /** Words that turn "screenshot" into a noun ("the screenshot button"). */
    private val SHOT_NOUN_FOLLOWERS = setOf(
        "button", "buttons", "icon", "icons", "mode", "feature", "option", "setting",
        "settings", "file", "files", "list", "view", "tool", "button.", "menu", "tab",
    )

    private val LEAD_FILLER = setOf(
        "hey", "ok", "okay", "oh", "so", "um", "uh", "please", "now", "voicepad", "coder",
        "alright", "well", "just", "can", "could", "would", "will", "you", "and", "then",
        "go", "ahead",
    )

    private val SHOT_STOP = LEAD_FILLER + setOf(
        "the", "a", "an", "screen", "screens", "shot", "shots", "screenshot", "screenshots",
        "app", "ui", "whole", "entire", "current", "my", "for", "me", "of", "it", "this",
        "that", "here", "again", "thanks", "real", "quick", "right", "take", "capture",
        "grab", "snap", "on", "phone", "please", "one", "quickly", "now",
    )

    private fun words(raw: String): List<Token> {
        val tokens = ArrayList<Token>()
        var i = 0
        while (i < raw.length) {
            if (isWordChar(raw[i])) {
                val start = i
                while (i < raw.length && isWordChar(raw[i])) i++
                var end = i
                while (end > start && !raw[end - 1].isLetterOrDigit()) end--
                if (end > start) tokens.add(Token(raw.substring(start, end).lowercase(), start, end))
            } else {
                i++
            }
        }
        return tokens
    }

    private fun isWordChar(c: Char) = c.isLetterOrDigit() || c == '\'' || c == '’' || c == '.' || c == '-' || c == '_' || c == '/'

    /** First token index that actually carries the request (skips "hey", "can you", …). */
    private fun firstContent(words: List<Token>): Int {
        var i = 0
        while (i < words.size && words[i].text in LEAD_FILLER) i++
        return i
    }

    private fun shotSpan(words: List<Token>): Pair<Int, Int>? {
        for (i in words.indices) {
            val w = words[i].text

            if (w in SHOT_VERBS) {
                var j = i + 1
                while (j < words.size && words[j].text in setOf("a", "an", "the", "another", "quick", "new", "fresh")) j++
                val target = words.getOrNull(j)?.text
                if (target in SHOT_NOUNS) return i to extendTail(words, j)
                if (target == "screen" || target == "shot" || target == "shots") return i to extendTail(words, j)
                if (target == "picture" || target == "photo" || target == "pic") {
                    if (words.drop(j).take(5).any { it.text == "screen" }) return i to extendTail(words, j)
                }
            }

            if (w in SHOT_NOUNS) {
                val prev = words.getOrNull(i - 1)?.text
                val next = words.getOrNull(i + 1)?.text
                // "the screenshot button is broken" is a defect, not a request.
                if (prev in DETERMINERS) continue
                if (next in SHOT_NOUN_FOLLOWERS) continue
                return i to extendTail(words, i)
            }

            if (w == "screen") {
                val next = words.getOrNull(i + 1)?.text
                if (next == "shot" || next == "shots" || next == "capture" || next == "grab") {
                    return i to extendTail(words, i + 1)
                }
            }
        }
        return null
    }

    /** Swallows the object of a screenshot request: "… screenshot __it__", "… __of the screen__". */
    private fun extendTail(words: List<Token>, end: Int): Int {
        var e = end
        while (e + 1 < words.size) {
            when (val t = words[e + 1].text) {
                "it", "this", "that", "now", "please", "again", "here", "thanks", "already" -> e++
                "of", "from" -> {
                    val a = words.getOrNull(e + 2)?.text
                    val b = words.getOrNull(e + 3)?.text
                    if (a == "the" && b in setOf("screen", "app", "ui", "phone", "display")) {
                        e += 3
                    } else if (a in setOf("it", "this", "that", "screen", "app", "ui")) {
                        e += 2
                    } else {
                        return e
                    }
                }
                "for" -> if (words.getOrNull(e + 2)?.text == "me") e += 2 else return e
                "right" -> if (words.getOrNull(e + 2)?.text == "now") e += 2 else return e
                "real" -> if (words.getOrNull(e + 2)?.text == "quick") e += 2 else return e
                else -> {
                    if (t in SHOT_STOP && t != "the") e++ else return e
                }
            }
        }
        return e
    }

    // ---------------------------------------------------------------- observe

    private val DEFECT_WORDS = setOf(
        "note", "notes", "notice", "noticed", "observation", "bug", "bugs", "broken",
        "clipped", "wrong", "should", "doesn't", "doesnt", "isn't", "isnt", "fix",
        "looks", "issue", "issues", "problem", "problems", "glitch", "glitchy", "ugly",
        "missing", "overlap", "overlaps", "overlapping", "misaligned", "cramped",
        "squished", "squashed", "tiny", "oversized", "weird", "janky", "laggy",
        "flicker", "flickers", "stuck", "overflow", "overflows", "crooked", "blurry",
    )

    private val POSITIVE_AFTER_LOOKS = setOf(
        "good", "fine", "great", "nice", "correct", "right", "ok", "okay", "better",
        "perfect", "clean", "solid",
    )

    private fun hasDefect(words: List<Token>): Boolean {
        for ((i, token) in words.withIndex()) {
            if (token.text == "looks") {
                val next = words.getOrNull(i + 1)?.text
                if (next in POSITIVE_AFTER_LOOKS) continue
                return true
            }
            if (token.text in DEFECT_WORDS) return true
        }
        return false
    }

    private fun cleanNote(text: String): String {
        var note = text.replace(Regex("\\s+"), " ").trim().trimStart(',', ';', ':', '.', '-', ' ')
        note = note.replace(
            Regex(
                "^(?:(?:hey|ok|okay|so|um|uh|please|alright|and\\s+then|and|then|go\\s+ahead|can\\s+you|could\\s+you|would\\s+you|just)[,\\s]+)+",
                RegexOption.IGNORE_CASE,
            ),
            "",
        )
        note = note.replace(
            Regex(
                "^(?:note|notice|noticed|observation|noted|bug|bugs|issue|problem)\\s*(?:that\\b)?\\s*[:,\\-]?\\s*",
                RegexOption.IGNORE_CASE,
            ),
            "",
        )
        note = note.replace(Regex("[\\s,;]*(?:please|thanks)[.!]?$", RegexOption.IGNORE_CASE), "")
        return note.trim().trim(':', ',', ';', '-', '–', '—', ' ')
    }

    // ------------------------------------------------------------ build/install

    private val BUILD_RE = Regex(
        "^$FILLER(?:" +
            "(?:run|start|do|kick\\s+off|trigger)\\s+(?:the\\s+|a\\s+)?build\\b" +
            "|(?:re)?build\\b(?:\\s+(?:it|this|that|the\\s+app|app|again|now))*" +
            ")(?:\\s+(?:again|now|please|for\\s+me|real\\s+quick))*\\s*$",
    )

    private val BRANCH_AFTER_RE = Regex("\\bbranch\\s+([a-z0-9_][a-z0-9_.\\-/]*)")

    private val BRANCH_BEFORE_RE = Regex("\\bon\\s+the\\s+([a-z0-9_][a-z0-9_.\\-/]*)\\s+branch\\b")

    private fun parseBuild(n: String): VoiceIntent.Build? {
        val after = BRANCH_AFTER_RE.find(n)
        val before = if (after == null) BRANCH_BEFORE_RE.find(n) else null
        if (after == null && before == null) {
            return if (BUILD_RE.matches(n)) VoiceIntent.Build(null) else null
        }
        val branch = after?.groupValues?.get(1) ?: before!!.groupValues[1]
        val body = when {
            after != null -> n.replaceRange(after.range, " ").replace(Regex("\\bon\\s*$"), " ")
            else -> n.replaceRange(before!!.range, " ")
        }.replace(Regex("\\s+"), " ").trim()

        // "build it on the phone" is not a build; keep the branch words out of the match.
        val cleaned = body.replace(Regex("on\\s+$"), "").trim()
        return if (BUILD_RE.matches(cleaned)) VoiceIntent.Build(branch) else null
    }

    private val INSTALL_RE = Regex(
        "^$FILLER(?:install|reinstall|deploy|sideload|ship|push|put)\\b" +
            "(?:\\s+(?:it|this|that|them|the\\s+app|app|the\\s+apk|apk|the\\s+build|again|now|please" +
            "|on\\s+(?:the|my)\\s+phone|to\\s+(?:the|my)\\s+phone|onto\\s+(?:the|my)\\s+phone" +
            "|to\\s+(?:the|my)\\s+device|on\\s+(?:the|my)\\s+device|for\\s+me))*\\s*$",
    )

    // ------------------------------------------------------------------- halt

    private val HALT_RE = Regex(
        "^$FILLER(?:stop|halt|cancel|abort|quit)\\b" +
            "(?:\\s+(?:it|this|that|now|please|the\\s+agent|agent|coder|everything|all|them|the\\s+build|build))*\\s*$",
    )

    // ----------------------------------------------------------------- status

    /**
     * A check-in about the agent, not a task for it: "status", "what's it doing",
     * "any progress". Matched whole, so "update the button" stays a request.
     */
    private val STATUS_RE = Regex(
        "^$FILLER" +
            "(?:" +
            "(?:(?:what'?s|what\\s+(?:is|are))\\s+)?" +
            "(?:(?:the|your|its|my)\\s+)?" +
            "status(?:\\s+(?:now|update|report|please|check))*" +
            "|(?:what'?s|what\\s+(?:is|are))\\s+(?:it|you|he|she|the\\s+agent|the\\s+coder)\\s+" +
            "(?:doing|up\\s+to|working\\s+on|been\\s+up\\s+to)" +
            "|(?:what'?s|what\\s+is)\\s+(?:happening|going\\s+on|up)" +
            "|how'?s\\s+(?:it|that)\\s+going" +
            "|(?:any\\s+)?(?:progress|update|news)(?:\\s+(?:update|report|on\\s+it|yet))*" +
            "|(?:is\\s+it\\s+)?(?:still\\s+)?working(?:\\s+(?:on\\s+it|yet))?" +
            ")\\s*$",
    )

    // -------------------------------------------------------------- plumbing

    /**
     * Leading noise: greetings, politeness, "can you". Kept as a regex prefix
     * so every pattern tolerates the same filler.
     */
    private const val FILLER =
        "\\s*(?:(?:hey|ok|okay|oh|so|um|uh|please|now|voicepad|coder|alright|well|just)\\s+)*" +
            "(?:(?:can|could|would|will)\\s+you\\s+)?" +
            "(?:(?:please|just|now)\\s+)*"

    /**
     * Lowercases and turns punctuation into spaces **without changing the
     * string's length**, so a regex match on the result can be sliced out of
     * the original utterance (with its casing intact).
     */
    private fun normalize(raw: String): String {
        val out = StringBuilder(raw.length)
        for (i in raw.indices) {
            val c = raw[i]
            val prev = raw.getOrNull(i - 1)
            val next = raw.getOrNull(i + 1)
            val internal = prev != null && next != null && prev.isLetterOrDigit() && next.isLetterOrDigit()
            when {
                c.isLetterOrDigit() -> out.append(c.lowercaseChar())
                (c == '\'' || c == '’') && internal -> out.append('\'')
                (c == '.' || c == '-' || c == '_' || c == '/' || c == '@' || c == '+') && internal -> out.append(c)
                else -> out.append(' ')
            }
        }
        return out.toString()
    }
}
