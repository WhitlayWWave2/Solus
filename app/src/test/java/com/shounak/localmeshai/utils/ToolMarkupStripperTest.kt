package com.shounak.localmeshai.utils

import org.junit.Assert.assertEquals
import org.junit.Test

class ToolMarkupStripperTest {
    private fun streamed(full: String, chunk: Int = 3): List<String> =
        (chunk..full.length step chunk).map { ModelOutputSanitizer.holdIncompleteSpecialToken(ModelOutputSanitizer.clean(full.take(it))) } +
            ModelOutputSanitizer.clean(full)

    @Test
    fun toolsBlockAndFakeSearchBlockFromTheScreenshotAreRemoved() {
        val raw = "<tools>\n  {\"type\": \"function\", \"name\": \"web_search\", \"arguments\": {\"query\": \"Alibaba Cloud user interface\"}\n}</tools>\n\n" +
            "Alibaba Cloud is a platform.\n<web_search>Query:</Alibaba Cloud user interface</query></tools>\n\nDone."
        assertEquals("Alibaba Cloud is a platform.\n\nDone.", ModelOutputSanitizer.clean(raw).trim().replace(Regex("\n{3,}"), "\n\n"))
    }

    @Test
    fun toolCallTagsAndBareJsonAreRemoved() {
        assertEquals("Sure.", ModelOutputSanitizer.clean("Sure.<tool_call>{\"name\": \"calculator\", \"arguments\": {\"expression\": \"1+1\"}}</tool_call>"))
        assertEquals("Sure.", ModelOutputSanitizer.clean("Sure.\n<function_call>{\"name\":\"x\"}</function_call>"))
        assertEquals("", ModelOutputSanitizer.clean("{\"type\": \"function\", \"name\": \"web_search\", \"arguments\": {\"query\": \"a {b}\"}}"))
        assertEquals("Hi", ModelOutputSanitizer.clean("Hi\n{\"name\": \"web_search\", \"arguments\": {\"query\": \"q\"}}"))
    }

    @Test
    fun unfinishedBlockIsHiddenWhileStreaming() {
        assertEquals("Let me look.", ModelOutputSanitizer.clean("Let me look.<tool_call>{\"name\": \"web_sea"))
        assertEquals("Let me look.", ModelOutputSanitizer.clean("Let me look.\n{\"type\": \"function\", \"name\": \"web_"))
    }

    @Test
    fun partialTagIsHeldBack() {
        assertEquals("Hi", ModelOutputSanitizer.holdIncompleteSpecialToken("Hi<tool"))
        assertEquals("Hi", ModelOutputSanitizer.holdIncompleteSpecialToken("Hi</to"))
        assertEquals("Hi", ModelOutputSanitizer.holdIncompleteSpecialToken("Hi{\"ty"))
        assertEquals("a <b", ModelOutputSanitizer.holdIncompleteSpecialToken("a <b"))
    }

    @Test
    fun normalTextCodeAndJsonStaySafe() {
        val code = "Use `if (a < b)` and <div>text</div> and {\"name\": \"Ann\", \"age\": 3}."
        assertEquals(code, ModelOutputSanitizer.clean(code))
        val fenced = "Example:\n```\n<tool_call>{\"name\":\"x\",\"arguments\":{}}</tool_call>\n```\nDone"
        assertEquals(fenced, ModelOutputSanitizer.clean(fenced))
        assertEquals("1 < 2 and 3 > 2", ModelOutputSanitizer.clean("1 < 2 and 3 > 2"))
    }

    @Test
    fun streamedInSmallChunksNeverShowsMarkup() {
        val full = "Checking.<tool_call>{\"name\": \"web_search\", \"arguments\": {\"query\": \"x\"}}</tool_call> Result."
        for (chunk in listOf(1, 2, 3, 5)) {
            streamed(full, chunk).forEach {
                assertEquals("markup visible in: $it", false, it.contains("tool_call") || it.contains("web_search") || it.contains("{\""))
            }
        }
    }
}
