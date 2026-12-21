package com.shounak.localmeshai.ai.tools

import android.content.Context
import com.shounak.localmeshai.rag.RagManager
import com.shounak.localmeshai.utils.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/** Snapshot tool availability at conversation creation, shared by text and vision. */
internal object LocalTools {
    /** The first MCP call of a session also performs the initialize handshake. */
    private const val MCP_TIMEOUT_MILLIS = 25_000L

    fun conversationConfig(base: com.google.ai.edge.litertlm.ConversationConfig?,
        tools: List<com.google.ai.edge.litertlm.ToolProvider>) = (base ?: com.google.ai.edge.litertlm.ConversationConfig()).copy(
        tools = tools, automaticToolCalling = true
    )

    fun forConversation(context: Context, settings: ConversationToolSettings = ConversationToolSettings.from(AppSettings.getInstance(context).settings.value),
        documentIds: () -> Set<String> = { emptySet() },
        /** True only on paths where [ToolCallingLoop] shows permission cards; unapproved MCP tools and MCP resources are exposed only there. */
        permissionGated: Boolean = false, isCancelled: () -> Boolean): List<ChatTool> = buildList {
        if ("calculator" in settings.skills) add(CalculatorTool())
        if ("get_current_datetime" in settings.skills) add(CurrentDateTimeTool())
        if (JavaScriptTool.NAME in settings.skills) add(BoundedSkillTool(JavaScriptTool(context), isCancelled))
        if (ImageGenerationTool.NAME in settings.skills) add(BoundedSkillTool(ImageGenerationTool(context), isCancelled))
        if ("web_search" in settings.skills) add(WebSearchTool(context, isCancelled))
        if (settings.documentSearch && "search_documents" in settings.skills) {
            add(DocumentSearchTool(isCancelled = isCancelled) search@ { query ->
                val scope = documentIds().toSet()
                if (scope.isEmpty()) return@search JSONObject().put("status", "no_context_for_question")
                    .put("note", "No document was matched to this question, so nothing was searched. This does not establish whether this chat or the document library contains documents; do not claim that none exist. If the user means a document, ask which one, by name or by referring to it (for example \"in the contract\"), or to attach it if it is not in this chat.")
                    .put("matches", JSONArray()).toString()
                runBlocking(Dispatchers.IO) {
                    val settings = AppSettings.getInstance(context).settings.value
                    val retrieval = RagManager.getInstance(context).retrieveForChat(query,
                        topK = settings.ragTopK.coerceIn(1, 5), minScore = settings.ragMinSimilarity, timeoutMillis = 4_000L,
                        allowedDocumentIds = scope, allowGlobalSearch = false)
                    JSONObject().put("status", if (retrieval.unavailableReason == null) "ready" else "temporarily_unavailable")
                        .put("note", retrieval.unavailableReason ?: if (scope.isEmpty()) "No document search context is available for this question in the current chat. Do not use documents from other chats." else "Search completed within this chat's uploads")
                        .put("matches", JSONArray().apply {
                        retrieval.matches.forEach { match -> put(JSONObject()
                            .put("document", match.chunk.documentName).put("chunk", match.chunk.chunkIndex)
                            .put("text", match.chunk.text.take(2000))) }
                    }).toString()
                }
            })
        }
        val services = AndroidSkillServices(context, isCancelled)
        SkillCatalog.builtins.filter { it.id in settings.skills }.forEach {
            add(BoundedSkillTool(it.tool(services), isCancelled))
        }
        CustomSkillCodec.decode(settings.customSkills).filter { it.id in settings.skills }.forEach {
            add(BoundedSkillTool(it.definition().tool(services), isCancelled))
        }
        if (SkillPackageTools.USE_SKILL in settings.skills && settings.skillPackages.isNotEmpty()) {
            val store = SkillPackageStore.get(context)
            val enabled = SkillPackageFormat.parseEnabled(settings.skillPackages)
            val installed = store.list().filter { it.name in enabled }
            SkillPackageTools.tools(installed, store) { code ->
                JavaScriptTool(context).execute(JSONObject().put("code", code).toString())
            }.forEach { add(BoundedSkillTool(it, isCancelled)) }
        }
        if (permissionGated && settings.hardwareTools) {
            HardwareTools.create(context).forEach { add(BoundedSkillTool(it, isCancelled, HardwareTools.TIMEOUT_MILLIS)) }
        }
        if (settings.mcpEnabled) {
            val perCall = permissionGated && settings.mcpPerCall
            if (perCall || settings.approvedMcpTools.isNotEmpty()) {
                McpToolRegistry.approvedToolsForConversation(context, settings.approvedMcpTools, exposeAll = perCall).forEach { tool ->
                    add(BoundedSkillTool(tool, isCancelled, MCP_TIMEOUT_MILLIS))
                }
            }
            if (perCall) {
                McpToolRegistry.resourceTools(context).forEach { tool ->
                    add(BoundedSkillTool(tool, isCancelled, MCP_TIMEOUT_MILLIS))
                }
            }
        }
    }
}
