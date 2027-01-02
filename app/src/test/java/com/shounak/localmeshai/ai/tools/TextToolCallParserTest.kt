package com.shounak.localmeshai.ai.tools

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class TextToolCallParserTest {
    private val offered = setOf("web_search", "calculator")

    @Test
    fun toolsBlockFromTheScreenshotBecomesARealCall() {
        val text = "<tools>\n  {\"type\": \"function\", \"name\": \"web_search\", \"arguments\": {\"query\": \"Alibaba Cloud user interface\"}\n}</tools>"
        val found = TextToolCallParser.extract(text, offered)
        assertEquals(1, found.calls.length())
        val fn = found.calls.getJSONObject(0).getJSONObject("function")
        assertEquals("web_search", fn.getString("name"))
        assertEquals("Alibaba Cloud user interface", JSONObject(fn.getString("arguments")).getString("query"))
        assertEquals("", found.text)
    }

    @Test
    fun toolCallTagAndNamedTagAndBareJsonAreRecognised() {
        assertEquals(1, TextToolCallParser.extract("<tool_call>{\"name\": \"calculator\", \"arguments\": {\"expression\": \"2+2\"}}</tool_call>", offered).calls.length())
        val named = TextToolCallParser.extract("Looking.<web_search>{\"query\": \"x\"}</web_search>", offered)
        assertEquals(1, named.calls.length())
        assertEquals("Looking.", named.text)
        assertEquals(1, TextToolCallParser.extract("{\"name\": \"web_search\", \"parameters\": {\"query\": \"q\"}}", offered).calls.length())
    }

    @Test
    fun callsToToolsThatAreNotOfferedAreNeverRun() {
        val text = "<tool_call>{\"name\": \"delete_everything\", \"arguments\": {}}</tool_call>"
        val found = TextToolCallParser.extract(text, offered)
        assertEquals(0, found.calls.length())
        assertEquals(text, found.text)
        assertEquals(0, TextToolCallParser.extract("<tool_call>{\"name\": \"web_search\", \"arguments\": {}}</tool_call>", emptySet()).calls.length())
    }

    @Test
    fun ordinaryJsonAndCodeAreLeftAlone() {
        val json = "Here: {\"name\": \"Ann\", \"age\": 3}"
        assertEquals(0, TextToolCallParser.extract(json, offered).calls.length())
        val fenced = "```\n{\"name\": \"web_search\", \"arguments\": {\"query\": \"x\"}}\n```"
        assertEquals(0, TextToolCallParser.extract(fenced, offered).calls.length())
    }

    @Test
    fun recoverAddsCallsOnlyWhenTheRuntimeFoundNoneAndCallsAreAllowed() {
        val content = "<tool_call>{\"name\": \"calculator\", \"arguments\": {\"expression\": \"1+1\"}}</tool_call>"
        val a = JSONObject().put("content", content)
        TextToolCallParser.recover(a, JSONObject().put("allow_calls", true).toString(), offered)
        assertEquals(1, a.getJSONArray("tool_calls").length())
        assertEquals("", a.getString("content"))
        val b = JSONObject().put("content", content)
        TextToolCallParser.recover(b, JSONObject().put("allow_calls", false).toString(), offered)
        assertFalse(b.has("tool_calls"))
    }
}
