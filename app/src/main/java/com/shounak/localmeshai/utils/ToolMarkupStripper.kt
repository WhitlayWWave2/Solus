package com.shounak.localmeshai.utils

/**
 * Removes plain-text tool-call markup that small models print into the visible answer: `<tools>` and
 * `<tool_call>` blocks, `<web_search>`-style tags named after a tool, and bare `{"type":"function",...}` /
 * `{"name":...,"arguments":...}` JSON. Real tool calls are parsed by the runtime before the text gets here, so
 * anything that still looks like a call is leaked markup.
 *
 * Only these known shapes are touched; a literal "<" in code or maths is left alone, and fenced code blocks are
 * never edited. An unfinished block is dropped to the end of the text, which keeps it from flashing on screen
 * while it streams.
 */
object ToolMarkupStripper {
    private val wrapperTags = listOf(
        "tools", "tool_call", "tool_calls", "function_call", "function_calls", "functions", "tool_response",
        "tool_result", "tool_code", "tool_use"
    )
    private val toolNameTags = listOf(
        "web_search", "search_documents", "calculator", "get_current_datetime", "run_javascript", "use_skill",
        "generate_image", "save_skill", "save_memory"
    )
    private val allTags = wrapperTags + toolNameTags

    private val tagAlternation = allTags.joinToString("|") { Regex.escape(it) }
    private val closingTagAlternation = (wrapperTags + toolNameTags + listOf("query", "arguments", "name", "parameters"))
        .joinToString("|") { Regex.escape(it) }

    /** An opening tag, then everything up to a closing wrapper/tool tag, or to the end of the text. */
    private val blockRegex = Regex(
        """<(?:$tagAlternation)\b[^>]*>.*?(?:</\s*(?:$tagAlternation)\s*>|\z)""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val strayTagRegex = Regex(
        """</?\s*(?:$closingTagAlternation)\s*/?>""",
        RegexOption.IGNORE_CASE
    )
    private val callJsonStartRegex = Regex(
        """\{\s*"(?:type"\s*:\s*"function"|name"\s*:\s*"[A-Za-z_][\w.-]*"\s*,\s*"(?:arguments|parameters)")"""
    )
    private val partialTagTail = Regex("""<\s*/?[A-Za-z_]{1,24}$""")
    private val partialJsonTails = listOf("{\"type\":\"function\"", "{\"name\":\"")

    fun strip(text: String): String {
        if (text.isEmpty() || (!text.contains('<') && !text.contains('{'))) return text
        val parts = text.split("```")
        if (parts.size == 1) return stripPlain(text)
        return parts.mapIndexed { index, part -> if (index % 2 == 0) stripPlain(part) else part }.joinToString("```")
    }

    private fun stripPlain(segment: String): String {
        var result = segment
        if (result.contains('<')) {
            result = blockRegex.replace(result, "")
            result = strayTagRegex.replace(result) { match ->
                // Bare closers and arguments left over from a half-printed call; plain <name> tags of other kinds survive.
                val body = match.value.trim('<', '>', '/', ' ')
                if (body.lowercase() in allTags || match.value.startsWith("</")) "" else match.value
            }
        }
        if (result.contains('{')) result = stripCallJson(result)
        return if (result == segment) segment else result.replace(Regex("""\n{3,}"""), "\n\n")
    }

    private fun stripCallJson(text: String): String {
        var out = text
        while (true) {
            val start = callJsonStartRegex.find(out)?.range?.first ?: return out
            out = out.removeRange(start, balancedEnd(out, start))
        }
    }

    /** Index just past the object that opens at [start], or the text end when it never closes. */
    private fun balancedEnd(text: String, start: Int): Int {
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until text.length) {
            val c = text[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
            } else when (c) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> { depth--; if (depth == 0) return i + 1 }
            }
        }
        return text.length
    }

    /**
     * While streaming, holds back a trailing piece that may become tool markup ("<to", "</tool", `{"ty`) so it
     * does not show for a moment before [strip] can remove it.
     */
    fun holdIncompleteTail(text: String): String {
        val lt = text.lastIndexOf('<')
        if (lt >= 0 && text.substring(lt).count { it == '>' } == 0) {
            val tail = text.substring(lt)
            if (partialTagTail.matches(tail)) {
                val name = tail.trimStart('<', ' ', '/').lowercase()
                if (name.length >= 2 && allTags.any { it.startsWith(name) }) return text.substring(0, lt)
            }
        }
        val brace = text.lastIndexOf('{')
        if (brace >= 0) {
            val compact = text.substring(brace).filterNot { it.isWhitespace() }
            if (compact.length < 24 && partialJsonTails.any { it.startsWith(compact) && compact.length >= 2 }) {
                return text.substring(0, brace)
            }
        }
        return text
    }
}
