package com.shounak.localmeshai.ai

import android.content.Context
import android.os.Build

/**
 * Short in-memory history of per-request latency breakdowns, copyable from the chat header.
 * Lines hold timings, token counts, backend and model file name only: no prompt or reply text.
 */
object TtftReport {
    private const val MAX_LINES = 20
    private val lines = ArrayDeque<String>()

    @Synchronized
    fun add(line: String) {
        lines.addLast(line)
        while (lines.size > MAX_LINES) lines.removeFirst()
    }

    @Synchronized
    fun isEmpty(): Boolean = lines.isEmpty()

    @Synchronized
    fun text(context: Context): String {
        val version = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull() ?: "?"
        val header = "Solus $version | ${Build.MANUFACTURER} ${Build.MODEL} | Android ${Build.VERSION.RELEASE} | SoC ${if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL else Build.HARDWARE}"
        val legend = "Fields: firstVisMs = send to first visible text (shown in header); firstTokMs = send to first generated token; path/toolPassMs/toolFallback = whether a tool pass ran and how long it took; ackMs/prepMs/queueMs/loadMs = app-side waits; " +
            "prefillMs = native prompt processing; promptToks/reusedToks/evalToks = prompt size, cache hits, tokens processed; " +
            "systemChars/memoryChars/toolsChars/ragChars = prompt parts."
        return buildString {
            appendLine(header)
            appendLine(legend)
            if (lines.isEmpty()) appendLine("(no requests recorded yet)") else lines.forEach { appendLine(it) }
        }
    }
}
