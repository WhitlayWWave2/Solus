package com.shounak.localmeshai.ai.tools

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/** How much trust a tool call needs before it runs. */
enum class ToolRisk { SAFE, ASK }

/** The user's answer to a [ToolPermissionRequest]. */
enum class PermissionDecision { ALLOW_ONCE, ALLOW_ALWAYS_THIS_CHAT, DENY }

data class ToolPermissionRequest(
    val id: String,
    val toolName: String,
    /** Human readable tool name, shown as "Allow <title>?". */
    val title: String,
    /** Arguments as sent by the model, truncated for display. */
    val argumentsPreview: String,
    /** Extra context such as what the tool talks to. */
    val detail: String
)

/** Classification and wording for permission prompts. Extend [riskOf] when new sensitive tools are added. */
object ToolPermissionPolicy {
    const val PREVIEW_LIMIT = 600
    const val DENIED_RESULT =
        """{"status":"denied_by_user","note":"The user declined this action. Do not retry it; continue without it or ask the user."}"""

    private val askToolNames = setOf(JavaScriptTool.NAME, ImageGenerationTool.NAME, "web_search", SkillPackageTools.RUN_SCRIPT)

    fun riskOf(toolName: String): ToolRisk = when {
        toolName in askToolNames -> ToolRisk.ASK
        toolName.startsWith("mcp_") -> ToolRisk.ASK
        else -> ToolRisk.SAFE
    }

    fun titleOf(toolName: String): String = when {
        toolName == JavaScriptTool.NAME -> "JavaScript"
        toolName == ImageGenerationTool.NAME -> "image generation"
        toolName == "web_search" -> "web search"
        toolName == SkillPackageTools.RUN_SCRIPT -> "skill script"
        toolName.startsWith("mcp_") -> "MCP tool $toolName"
        else -> toolName
    }

    fun detailOf(toolName: String): String = when {
        toolName == JavaScriptTool.NAME -> "Runs the code below in Solus's sandbox on this device."
        toolName == ImageGenerationTool.NAME -> "Generates an image on this device; it takes time and battery."
        toolName == "web_search" -> "Sends this query over the internet to your search provider."
        toolName == SkillPackageTools.RUN_SCRIPT -> "Runs a script from an installed skill package in Solus's offline JavaScript sandbox."
        toolName.startsWith("mcp_") -> "Calls an external MCP server over the network."
        else -> "Runs the tool \"$toolName\"."
    }

    fun preview(argumentsJson: String): String =
        if (argumentsJson.length <= PREVIEW_LIMIT) argumentsJson else argumentsJson.take(PREVIEW_LIMIT) + "…"
}

/**
 * App-scoped bridge between the tool loop (which suspends) and the chat UI (which shows the card).
 * One request is pending at a time; further requests queue behind it.
 */
object ToolPermissionBroker {
    private val queue = Mutex()
    private val lock = Any()
    private val _pending = MutableStateFlow<ToolPermissionRequest?>(null)
    val pending: StateFlow<ToolPermissionRequest?> = _pending.asStateFlow()

    private var current: CompletableDeferred<PermissionDecision>? = null
    private var currentId: String? = null
    private var epoch = 0

    private var allowedChatId: String? = null
    private val allowedTools = mutableSetOf<String>()

    /** Suspends until the user answers. Cancelling the generation completes as [PermissionDecision.DENY]. */
    suspend fun request(request: ToolPermissionRequest): PermissionDecision {
        val startEpoch = synchronized(lock) { epoch }
        return queue.withLock {
            val deferred = CompletableDeferred<PermissionDecision>()
            val cancelledWhileQueued = synchronized(lock) {
                if (epoch != startEpoch) true else {
                    current = deferred
                    currentId = request.id
                    false
                }
            }
            if (cancelledWhileQueued) return@withLock PermissionDecision.DENY
            _pending.value = request
            try {
                deferred.await()
            } finally {
                synchronized(lock) {
                    if (current === deferred) { current = null; currentId = null }
                }
                _pending.compareAndSet(request, null)
            }
        }
    }

    /** Called by the UI buttons. Ignored when [id] is not the pending request. */
    fun answer(id: String, decision: PermissionDecision) {
        val deferred = synchronized(lock) { if (currentId == id) current else null }
        deferred?.complete(decision)
    }

    /** Denies the pending request and every queued one. Call when a generation is stopped or closed. */
    fun cancelAll() {
        val deferred = synchronized(lock) { epoch++; current }
        deferred?.complete(PermissionDecision.DENY)
        _pending.value = null
    }

    fun isAlwaysAllowed(chatId: String, toolName: String): Boolean = synchronized(lock) {
        allowedChatId == chatId && toolName in allowedTools
    }

    /** Remembers [toolName] for [chatId] only; switching chats forgets the previous chat's choices. */
    fun rememberAlways(chatId: String, toolName: String) = synchronized(lock) {
        if (allowedChatId != chatId) { allowedChatId = chatId; allowedTools.clear() }
        allowedTools.add(toolName)
        Unit
    }

    fun forgetChat() = synchronized(lock) { allowedChatId = null; allowedTools.clear() }

    /**
     * Decides whether a tool call may run, asking the user when needed.
     * [askEnabled] is the global "Ask before sensitive tools" setting.
     */
    suspend fun authorize(
        chatId: String,
        toolName: String,
        argumentsJson: String,
        askEnabled: Boolean
    ): PermissionDecision {
        if (!askEnabled || ToolPermissionPolicy.riskOf(toolName) == ToolRisk.SAFE) return PermissionDecision.ALLOW_ONCE
        if (isAlwaysAllowed(chatId, toolName)) return PermissionDecision.ALLOW_ONCE
        val decision = request(
            ToolPermissionRequest(
                id = UUID.randomUUID().toString(),
                toolName = toolName,
                title = ToolPermissionPolicy.titleOf(toolName),
                argumentsPreview = ToolPermissionPolicy.preview(argumentsJson),
                detail = ToolPermissionPolicy.detailOf(toolName)
            )
        )
        if (decision == PermissionDecision.ALLOW_ALWAYS_THIS_CHAT) {
            rememberAlways(chatId, toolName)
            return PermissionDecision.ALLOW_ONCE
        }
        return decision
    }
}
