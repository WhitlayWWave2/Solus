package com.shounak.localmeshai.ai.tools

import org.json.JSONArray
import org.json.JSONObject

/**
 * Fallback for small models that write a tool call as plain text (`<tool_call>{...}</tool_call>`, `<tools>{...}</tools>`,
 * `<web_search>{...}</web_search>` or a bare `{"name": ..., "arguments": ...}` object) when the runtime's own parser
 * returned no call. Only calls to tools that are actually offered this turn are accepted; the markup is cut from the
 * text either way, so it never shows up as the reply.
 */
object TextToolCallParser {
    class Extraction(val text: String, val calls: JSONArray)

    private val tagged = Regex(
        """<(tools|tool_call|tool_calls|function_call|function_calls|web_search|search_documents|calculator|get_current_datetime|run_javascript|use_skill|generate_image)\b[^>]*>(.*?)</\s*\1\s*>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )

    fun extract(text: String, offeredTools: Set<String>): Extraction {
        if (offeredTools.isEmpty() || (!text.contains('{') && !text.contains('<'))) return Extraction(text, JSONArray())
        val calls = JSONArray()
        var remaining = text
        // 1) Tagged blocks whose body holds one or more call objects.
        remaining = tagged.replace(remaining) { m ->
            val before = calls.length()
            val tag = m.groupValues[1].lowercase()
            collect(m.groupValues[2], tag.takeIf { it in offeredTools }, offeredTools, calls)
            if (calls.length() > before) "" else m.value
        }
        // 2) Bare call objects left in the text, outside fenced code.
        val parts = remaining.split("```")
        remaining = parts.mapIndexed { i, part ->
            if (i % 2 == 1) part else stripBare(part, offeredTools, calls)
        }.joinToString("```")
        return Extraction(if (calls.length() == 0) text else remaining.replace(Regex("""\n{3,}"""), "\n\n").trim(), calls)
    }

    /**
     * Turns a call that the model printed as text into a real `tool_calls` entry on [response], when the runtime
     * found none and calls were allowed this round. The leftover text becomes the response content.
     */
    fun recover(response: JSONObject, requestJson: String, offeredTools: Set<String>) {
        if ((response.optJSONArray("tool_calls")?.length() ?: 0) > 0) return
        val allowed = runCatching { JSONObject(requestJson).optBoolean("allow_calls", true) }.getOrDefault(false)
        if (!allowed) return
        val found = extract(response.optString("content", ""), offeredTools)
        if (found.calls.length() == 0) return
        response.put("content", found.text)
        response.put("tool_calls", found.calls)
    }

    private fun collect(body: String, tagTool: String?, offered: Set<String>, out: JSONArray) {
        var i = 0
        while (i < body.length) {
            val start = body.indexOf('{', i)
            if (start < 0) break
            val end = balancedEnd(body, start) ?: break
            val obj = runCatching { JSONObject(body.substring(start, end)) }.getOrNull()
            if (obj != null) toCall(obj, tagTool, offered)?.let { out.put(it) }
            i = end
        }
    }

    private fun stripBare(segment: String, offered: Set<String>, out: JSONArray): String {
        var result = segment
        var from = 0
        while (true) {
            val start = result.indexOf('{', from)
            if (start < 0) return result
            val end = balancedEnd(result, start)
            val obj = end?.let { runCatching { JSONObject(result.substring(start, it)) }.getOrNull() }
            val call = obj?.let { toCall(it, null, offered) }
            if (call != null && end != null) {
                out.put(call)
                result = result.removeRange(start, end)
                from = start
            } else {
                from = start + 1
            }
        }
    }

    /** Accepts {"name","arguments"|"parameters"}, {"type":"function","name",...} and {"type":"function","function":{...}}. */
    private fun toCall(obj: JSONObject, tagTool: String?, offered: Set<String>): JSONObject? {
        val inner = obj.optJSONObject("function") ?: obj
        val name = inner.optString("name", "").ifBlank { tagTool.orEmpty() }
        val hasArgsKey = inner.has("arguments") || inner.has("parameters")
        if (name !in offered) return null
        // A bare object must look like a call; inside a tool-named tag the body itself may be the arguments.
        if (!hasArgsKey && inner.optString("name", "").isBlank() && tagTool == null) return null
        if (!hasArgsKey && inner.optString("name", "").isNotBlank() && obj.optString("type") != "function" && tagTool == null) return null
        val args: Any = when {
            inner.has("arguments") -> inner.get("arguments")
            inner.has("parameters") -> inner.get("parameters")
            else -> JSONObject(obj.toString())
        }
        val argsJson = if (args is String) args else args.toString()
        return JSONObject()
            .put("id", "text_call_${name}_${argsJson.hashCode().toUInt()}")
            .put("type", "function")
            .put("function", JSONObject().put("name", name).put("arguments", argsJson))
    }

    private fun balancedEnd(text: String, start: Int): Int? {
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
        return null
    }
}
