package com.shounak.localmeshai.ai.tools

import com.shounak.localmeshai.models.state.McpConfigCodec
import com.shounak.localmeshai.models.state.McpEndpointConfig
import com.shounak.localmeshai.utils.AppSettingsData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

class StarterPackTest {
    private fun assetsDir(name: String): File {
        val candidates = listOf(File("src/main/assets/$name"), File("app/src/main/assets/$name"))
        return candidates.firstOrNull { it.isDirectory } ?: error("assets/$name not found from ${File(".").absolutePath}")
    }

    private fun bundledFiles() = assetsDir("starter-packs").listFiles { f -> f.name.endsWith(".json") }!!.sortedBy { it.name }

    private fun pack(extra: String = "", servers: String = "[]", tools: String = "[\"calculator\"]", skills: String = "[]", settings: String = "{}") =
        """{"schema":1,"id":"test","label":"Test","description":"d","tools":$tools,"skillPackages":$skills,"mcpServers":$servers,"settings":$settings$extra}"""

    private fun failure(block: () -> Unit): String = try { block(); fail("expected StarterPackException"); "" }
        catch (e: StarterPackException) { e.message.orEmpty() }

    @Test fun everyBundledPackParsesWithOnlyKnownToolsAndHttpsServers() {
        val files = bundledFiles()
        assertEquals(setOf("general", "developer", "maker", "study", "creative"), files.map { it.nameWithoutExtension }.toSet())
        for (file in files) {
            val pack = StarterPackFormat.parse(file.readText())
            assertEquals(file.nameWithoutExtension, pack.id)
            assertTrue("${pack.id} has unknown tools ${pack.unknownTools}", pack.unknownTools.isEmpty())
            assertNotNull("${pack.id} needs an advisor", pack.advisor)
            assertTrue(pack.tools.isNotEmpty())
            pack.mcpServers.forEach { assertTrue(it.url.startsWith("https://")) }
            pack.mcpServers.filter { it.needsToken }.forEach { assertFalse("${it.name} needs a token so it must start off", it.enabled) }
            // The export format round-trips.
            assertEquals(pack, StarterPackFormat.parse(StarterPackFormat.toJson(pack)))
        }
    }

    @Test fun bundledMcpServersMatchTheDesign() {
        val servers = bundledFiles().flatMap { StarterPackFormat.parse(it.readText()).mcpServers }.associateBy { it.name }
        assertEquals("https://mcp.context7.com/mcp", servers.getValue("Context7").url)
        assertEquals("https://mcp.deepwiki.com/mcp", servers.getValue("DeepWiki").url)
        assertEquals("https://api.githubcopilot.com/mcp/", servers.getValue("GitHub").url)
        assertEquals("https://huggingface.co/mcp", servers.getValue("Hugging Face").url)
        assertTrue(servers.getValue("Context7").enabled && !servers.getValue("Context7").needsToken)
        assertTrue(!servers.getValue("GitHub").enabled && servers.getValue("GitHub").needsToken)
    }

    @Test fun everyBundledSkillIsReferencedAndBuildsAsAValidPackage() {
        val skillsDir = assetsDir("starter-skills")
        val referenced = bundledFiles().flatMap { StarterPackFormat.parse(it.readText()).skillPackages }.toSet()
        val dirs = skillsDir.listFiles { f -> f.isDirectory }!!.map { it.name }.toSet()
        assertEquals(referenced, dirs)
        for (name in dirs) {
            val dir = File(skillsDir, name)
            val raw = dir.walkTopDown().filter { it.isFile }.associate { it.relativeTo(dir).invariantSeparatorsPath to it.readBytes() }
            val parsed = SkillPackageFormat.build(raw)
            assertEquals(name, parsed.info.name)
            assertTrue(parsed.files.size == raw.size)
        }
    }

    @Test fun rejectsNonHttpsAndUnsafeUrls() {
        listOf("http://example.com/mcp", "ftp://example.com", "javascript:alert(1)", "file:///etc/passwd", "https:///nohost",
            "https://user:pw@example.com/mcp", "example.com/mcp", "").forEach { url ->
            failure { StarterPackFormat.parse(pack(servers = """[{"name":"X","url":"$url","enabled":true}]""")) }
        }
        val ok = StarterPackFormat.parse(pack(servers = """[{"name":"X","url":"https://example.com/mcp","enabled":true}]"""))
        assertEquals("https://example.com/mcp", ok.mcpServers.single().url)
    }

    @Test fun rejectsUnknownSchemaBadIdAndBadAdvisor() {
        failure { StarterPackFormat.parse(pack().replace("\"schema\":1", "\"schema\":2")) }
        failure { StarterPackFormat.parse("""{"id":"a","label":"A"}""") }
        failure { StarterPackFormat.parse(pack().replace("\"id\":\"test\"", "\"id\":\"Bad Id\"")) }
        failure { StarterPackFormat.parse("not json") }
        failure { StarterPackFormat.parse(pack(extra = ""","advisor":{"useCase":"Nope","style":""}""")) }
        failure { StarterPackFormat.parse(pack(skills = """["../evil"]""")) }
        failure { StarterPackFormat.parse(pack(servers = """[{"name":"A","url":"https://a.com/x"},{"name":"B","url":"https://A.com/x/"}]""")) }
        StarterPackFormat.parse(pack(extra = ""","advisor":{"useCase":"Code","style":"Coder"}"""))
    }

    @Test fun unknownToolsAreReportedAndNeverApplied() {
        val parsed = StarterPackFormat.parse(pack(tools = """["calculator","rm_rf","web_search"]"""))
        assertEquals(listOf("calculator", "web_search"), parsed.tools)
        assertEquals(listOf("rm_rf"), parsed.unknownTools)
        val merged = StarterPackMerge.merge(AppSettingsData(), parsed, emptySet()).settings
        assertFalse("rm_rf" in merged.enabledToolSkills)
        assertFalse("web_search" in merged.enabledToolSkills)
        assertTrue(merged.enableWebSearch)
    }

    private val developer get() = StarterPackFormat.parse(bundledFiles().first { it.name == "developer.json" }.readText())

    @Test fun applyingTwiceDoesNotDuplicateEndpointsOrSkills() {
        val installed = setOf("code-review", "explain-error")
        val first = StarterPackMerge.merge(AppSettingsData(), developer, installed)
        val second = StarterPackMerge.merge(first.settings, developer, installed)
        assertEquals(first.settings, second.settings)
        assertEquals(3, first.addedMcpServers.size)
        assertTrue(second.addedMcpServers.isEmpty())
        val endpoints = McpConfigCodec.decode(second.settings.mcpEndpointsJson)
        assertEquals(3, endpoints.size)
        assertEquals(3, endpoints.map { it.id }.toSet().size)
        assertEquals("code-review,explain-error", second.settings.enabledSkillPackages)
        assertEquals("developer", second.settings.starterProfileId)
    }

    @Test fun mergeOnlyAddsAndKeepsUserData() {
        val mine = McpEndpointConfig("mine", "Mine", "https://my.example.com/mcp", true, bearerToken = "secret")
        val base = AppSettingsData(
            enabledToolSkills = setOf("calculator", "text_statistics"), enabledSkillPackages = "my-skill",
            mcpEndpointsJson = McpConfigCodec.encode(listOf(mine)), mcpEnabled = false, huggingFaceToken = "hf_x"
        )
        val result = StarterPackMerge.merge(base, developer, setOf("code-review")).settings
        assertTrue(result.enabledToolSkills.containsAll(setOf("calculator", "text_statistics", "run_javascript", "use_skill")))
        assertEquals("code-review,my-skill", result.enabledSkillPackages)
        assertEquals("hf_x", result.huggingFaceToken)
        val endpoints = McpConfigCodec.decode(result.mcpEndpointsJson)
        assertEquals(mine, endpoints.first())
        assertEquals(4, endpoints.size)
        assertTrue(result.mcpEnabled)
        assertTrue(result.enableToolCalling)
    }

    @Test fun serverTheUserAddedByHandIsNotAddedAgain() {
        val manual = McpEndpointConfig("mcp_1234", "Docs", "https://mcp.context7.com/mcp/", false)
        val base = AppSettingsData(mcpEndpointsJson = McpConfigCodec.encode(listOf(manual)))
        val result = StarterPackMerge.merge(base, developer, emptySet())
        assertFalse("Context7" in result.addedMcpServers)
        val endpoints = McpConfigCodec.decode(result.settings.mcpEndpointsJson)
        assertEquals(manual, endpoints.first { it.id == "mcp_1234" })
        assertEquals(1, endpoints.count { it.url.lowercase().trimEnd('/') == "https://mcp.context7.com/mcp" })
    }

    @Test fun tokenServersStartOffAndIdsAreDerivedFromTheUrl() {
        val endpoints = McpConfigCodec.decode(StarterPackMerge.merge(AppSettingsData(), developer, emptySet()).settings.mcpEndpointsJson)
        val github = endpoints.first { it.name == "GitHub" }
        assertFalse(github.enabled)
        assertTrue(github.bearerToken.isEmpty())
        assertEquals(StarterPackFormat.endpointIdFor("https://api.githubcopilot.com/mcp/"), github.id)
        assertEquals(StarterPackFormat.endpointIdFor("HTTPS://api.githubcopilot.com/mcp"), github.id)
        assertTrue(github.id.matches(Regex("[a-zA-Z0-9_-]{1,64}")))
    }

    @Test fun onlyDisabledServersDoNotSwitchMcpOn() {
        val study = StarterPackFormat.parse(bundledFiles().first { it.name == "study.json" }.readText())
        val result = StarterPackMerge.merge(AppSettingsData(), study, emptySet())
        assertFalse(result.settings.mcpEnabled)
        assertEquals(1, McpConfigCodec.decode(result.settings.mcpEndpointsJson).size)
    }

    @Test fun missingSkillsAreReportedNotEnabled() {
        val result = StarterPackMerge.merge(AppSettingsData(), developer, setOf("code-review"))
        assertEquals(listOf("explain-error"), result.missingSkillPackages)
        assertEquals("code-review", result.settings.enabledSkillPackages)
    }

    @Test fun packNeverLowersSafetySettingsAndHardwareRequiresPermissionCards() {
        val unsafePack = StarterPackFormat.parse(pack(settings = """{"askBeforeSensitiveTools":false,"enableHardwareTools":false}"""))
        val kept = StarterPackMerge.merge(AppSettingsData(askBeforeSensitiveTools = true), unsafePack, emptySet()).settings
        assertTrue(kept.askBeforeSensitiveTools)
        val maker = StarterPackFormat.parse(bundledFiles().first { it.name == "maker.json" }.readText())
        val hardware = StarterPackMerge.merge(AppSettingsData(askBeforeSensitiveTools = false), maker, emptySet()).settings
        assertTrue(hardware.enableHardwareTools && hardware.askBeforeSensitiveTools)
        assertFalse(hardware.enabledToolSkills.any { it.startsWith("usb_") || it.startsWith("ble_") })
        val general = StarterPackFormat.parse(bundledFiles().first { it.name == "general.json" }.readText())
        assertFalse(StarterPackMerge.merge(AppSettingsData(), general, emptySet()).settings.enableHardwareTools)
    }

    @Test fun mergeRespectsTheEndpointLimit() {
        val full = (1..16).map { McpEndpointConfig("e$it", "E$it", "https://e$it.example.com/mcp") }
        val result = StarterPackMerge.merge(AppSettingsData(mcpEndpointsJson = McpConfigCodec.encode(full)), developer, emptySet())
        assertTrue(result.addedMcpServers.isEmpty())
        assertEquals(3, result.skippedMcpServers.size)
        assertEquals(16, McpConfigCodec.decode(result.settings.mcpEndpointsJson).size)
    }

    @Test fun importedPacksStartWithEveryServerOff() {
        val imported = StarterPackFormat.parse(pack(servers = """[{"name":"X","url":"https://example.com/mcp","enabled":true,"needsToken":false}]""")).withMcpServersDisabled()
        val result = StarterPackMerge.merge(AppSettingsData(), imported, emptySet())
        assertFalse(result.settings.mcpEnabled)
        assertFalse(McpConfigCodec.decode(result.settings.mcpEndpointsJson).single().enabled)
    }

    @Test fun exportNeverContainsTokensAndRoundTrips() {
        val endpoints = listOf(
            McpEndpointConfig("a", "Has token", "https://a.example.com/mcp", true, bearerToken = "TOPSECRET"),
            McpEndpointConfig("b", "Plain http", "http://192.168.1.5/mcp", true)
        )
        val settings = AppSettingsData(
            enabledToolSkills = setOf("calculator", "bogus_id"), enableWebSearch = true, enabledSkillPackages = "summarize",
            mcpEndpointsJson = McpConfigCodec.encode(endpoints), huggingFaceToken = "hf_secret", braveApiKey = "brave_secret"
        )
        val json = StarterPackFormat.toJson(StarterPackFormat.fromSettings(settings))
        assertFalse(json.contains("TOPSECRET") || json.contains("hf_secret") || json.contains("brave_secret"))
        val back = StarterPackFormat.parse(json)
        assertEquals(listOf("calculator", "web_search"), back.tools)
        assertEquals(listOf("summarize"), back.skillPackages)
        val server = back.mcpServers.single()
        assertEquals("https://a.example.com/mcp", server.url)
        assertTrue(server.needsToken)
    }
}
