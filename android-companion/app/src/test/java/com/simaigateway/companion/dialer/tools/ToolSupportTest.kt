package com.simaigateway.companion.dialer.tools

import com.simaigateway.companion.dialer.AssistantProposals
import com.simaigateway.companion.dialer.Persona
import com.simaigateway.companion.dialer.AssistantTools
import com.simaigateway.companion.dialer.SakuraTools
import com.simaigateway.companion.dialer.filesystem.FileTools
import com.simaigateway.companion.dialer.tools.gateway.ToolDiscoveryGateway
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ToolSupportTest {

    // ─── StrictJson ──────────────────────────────────────────────────────────

    @Test fun `strict json parses nested objects once`() {
        val o = StrictJson.parseObject("{\"a\":[1,2,{\"b\":\"x\"}],\"c\":true,\"d\":null,\"e\":1.5}")
        assertEquals(3, o.getJSONArray("a").length())
        assertEquals(1.5, o.getDouble("e"), 0.0)
    }

    @Test fun `strict json does not coerce string values`() {
        val o = StrictJson.parseObject("{\"a\":\"{\\\"x\\\":1}\"}")
        assertTrue(o.get("a") is String)
    }

    @Test fun `strict json rejects duplicates trailing text depth and size`() {
        for (bad in listOf("{\"a\":1,\"a\":2}", "{} x", "{\"a\":", "[1]", "{'a':1}", "{\"a\":01x}", "{\"a\":\"\u0001\"}")) {
            try { StrictJson.parseObject(bad); fail("accepted: $bad") } catch (_: StrictJson.Rejected) {}
        }
        val deep = "{\"a\":".repeat(StrictJson.MAX_DEPTH + 2) + "1" + "}".repeat(StrictJson.MAX_DEPTH + 2)
        try { StrictJson.parseObject(deep); fail("deep accepted") } catch (_: StrictJson.Rejected) {}
        try { StrictJson.parseObject("{\"a\":\"" + "x".repeat(StrictJson.MAX_CHARS) + "\"}"); fail("big accepted") } catch (_: StrictJson.Rejected) {}
    }

    // ─── Settings ────────────────────────────────────────────────────────────

    private class MemStore : ToolPrefsStore {
        val map = mutableMapOf<String, Any?>()
        override fun getString(key: String) = map[key] as? String
        override fun getAll(): Map<String, Any?> = map.toMap()
        override fun edit(block: ToolPrefsStore.Editor.() -> Unit) {
            object : ToolPrefsStore.Editor {
                override fun putString(key: String, value: String) { map[key] = value }
                override fun putBoolean(key: String, value: Boolean) { map[key] = value }
                override fun remove(key: String) { map.remove(key) }
            }.block()
        }
    }

    @Test fun `settings persist across instances and bump the version`() {
        val store = MemStore()
        val a = ToolLoadingSettings(store)
        val v0 = a.version()
        a.setGroupEnabled("phone", false)
        a.setToolEnabled("filesystem.write_file", false)
        assertTrue(a.version() > v0)
        val b = ToolLoadingSettings(store) // "app restart"
        assertFalse(b.isGroupEnabled("phone"))
        assertFalse(b.isToolEnabled("filesystem.write_file"))
        assertTrue(b.isToolEnabled("filesystem.read_file"))
        b.setGroupEnabled("phone", true)
        assertTrue(ToolLoadingSettings(store).isGroupEnabled("phone"))
    }

    @Test fun `group disable overrides an individually enabled tool`() {
        val reg = DefaultToolRegistry.createCatalogOnly()
        val s = ToolLoadingSettings(MemStore())
        reg.accessPolicy = s
        s.setGroupEnabled(ToolGroups.PHONE, false)
        assertFalse(reg.eligibleTools(ToolRuntime.CHAT).any { it.definition.groupId == ToolGroups.PHONE })
        val gw = ToolDiscoveryGateway(reg, ToolRuntime.CHAT)
        val r = gw.loadTools(JSONObject().put("tool_ids", "phone.search_contacts"))
        assertEquals(GatewayError.DISABLED, r.getJSONArray("errors").getJSONObject(0).getString("code"))
    }

    // ─── Registry vs the real native tool definitions (drift guard) ─────────

    private fun catalog() = DefaultToolRegistry.createCatalogOnly()

    private fun assertSameContract(native: com.simaigateway.companion.dialer.ToolDef, reg: ToolRegistry) {
        val r = reg.findByName(native.name)?.definition ?: fail("${native.name} missing from registry").let { return }
        assertEquals("${native.name} params", native.params.map { it.name to it.required }, r.args.map { it.name to it.required })
        assertEquals("${native.name} types", native.params.map { it.type }, r.args.map { it.type })
    }

    @Test fun `registry matches existing native tool definitions`() {
        val reg = catalog()
        (AssistantTools.defs + AssistantProposals.toolDefs + FileTools.defsFor(true, true) + SakuraTools.definitions)
            .filter { it.name != "update_profile" }
            .forEach { assertSameContract(it, reg) }
    }

    @Test fun `voice sees exactly the tools it exposed before the gateway`() {
        val reg = catalog()
        val expected = (AssistantTools.defs + FileTools.defsFor(true, true) + SakuraTools.definitions).map { it.name }.toSet() +
            setOf(
                "web_search", "get_weather", "generate_image", "edit_image",
                "get_contact_details", "compose_sms",
                "list_calendars", "list_events", "search_events", "check_availability",
                "get_notifications", "search_notifications", "summarize_notifications",
                "list_apps", "search_apps", "open_app",
                "set_alarm", "set_timer", "show_alarms",
                "search_location", "start_navigation",
                "get_device_status", "open_settings",
                "search_call_history", "search_library", "list_library_docs", "get_doc_outline", "read_library_doc",
            )
        val actual = reg.enabledTools(ToolRuntime.VOICE).map { it.definition.nativeName }.toSet()
        assertEquals(expected, actual)
    }

    @Test fun `call setup tools save directly and only sensitive mutations require approval`() {
        val reg = catalog()
        val gated = reg.allTools().filter { it.definition.policy.approvalMode != ApprovalMode.NONE }.map { it.definition.nativeName }.toSet()
        assertEquals(
            setOf(
                "prepare_ai_call",
                "create_event", "update_event", "delete_event",
                "prepare_notification_reply",
                "create_contact", "update_contact",
            ),
            gated
        )
        val setupTools = reg.toolsInGroup("call_assistant").map { it.definition }
        assertEquals(7, setupTools.size)
        setupTools.forEach {
            assertEquals(ToolRuntime.CHAT, it.supportedRuntimes)
            assertEquals(ApprovalMode.NONE, it.policy.approvalMode)
            assertTrue(it.qualifiedId.startsWith("call_assistant."))
        }
        assertTrue(AssistantProposals.savesSettings(reg.findById("call_assistant.set_persona")!!.definition.nativeName))
    }

    @Test fun `call assistant name persists separately from owner name`() {
        val legacy = Persona.fromJson(JSONObject().put("owner", "Raiya"))
        assertEquals("", legacy.assistantName)
        val named = legacy.copy(assistantName = "Test Assistant")
        assertEquals(named, Persona.fromJson(named.toJson()))
    }

    @Test fun `SIM call tools are never registered and gateway names are reserved`() {
        val reg = catalog()
        for (sim in listOf("note", "set_caller", "set_outcome", "flag_for_user", "end_call")) {
            assertEquals(null, reg.findByName(sim))
        }
        for (name in ToolDiscoveryGateway.NAMES) assertEquals(null, reg.findByName(name))
        try {
            reg.registerTool(RegisteredTool(ToolDefinition("x.list_tools", "list_tools", ToolGroups.PHONE, description = "d")) { JSONObject() })
            fail("reserved name accepted")
        } catch (_: IllegalArgumentException) {}
    }

    @Test fun `avatar tools stay direct and are not discoverable`() {
        val reg = catalog()
        val voice = ToolDiscoveryGateway(reg, ToolRuntime.VOICE)
        val groups = voice.discover("list_tool_groups", JSONObject())!!.getJSONArray("groups")
        for (i in 0 until groups.length()) assertFalse(groups.getJSONObject(i).getString("id") == ToolGroups.AVATAR)
        val declared = GatewayBridge.declarations(reg, ToolRuntime.VOICE, SakuraTools.definitions + AssistantTools.defs).map { it.name }
        assertEquals(ToolDiscoveryGateway.DISCOVERY_NAMES + "execute_tool" + SakuraTools.definitions.map { it.name }, declared.toSet())
    }

    @Test fun `chat declares only the four gateway functions`() {
        val reg = catalog()
        val declared = GatewayBridge.declarations(reg, ToolRuntime.CHAT, AssistantTools.defs + FileTools.defsFor(true, true))
        assertEquals(listOf("list_tool_groups", "list_tools", "search_tools", "execute_tool"), declared.map { it.name })
    }

    @Test fun `wrapper calls unwrap to the real tool`() {
        val reg = catalog()
        val args = JSONObject().put("tool_id", "filesystem.read_file").put("arguments", "{\"path\":\"/workspace/a.md\"}")
        // registryOrNull is only set by the app; unwrap falls back to the id suffix.
        val (name, inner) = GatewayBridge.unwrapCall("execute_tool", args)
        assertEquals("read_file", name)
        assertEquals("/workspace/a.md", inner.getString("path"))
        assertEquals("read_file", GatewayBridge.nativeNameOfResult("execute_tool", "{\"tool_id\":\"filesystem.read_file\"}"))
        assertEquals("grep", GatewayBridge.nativeNameOfResult("grep", "{}"))
        assertTrue(reg.findById("filesystem.read_file") != null)
    }

    @Test fun `schema versions change when the contract changes`() {
        val a = ToolDefinition("g.t", "t", "g", description = "d", args = listOf(ArgSchema("x", "string", "d")))
        val b = a.copy(args = listOf(ArgSchema("x", "string", "d", maxLength = 5)))
        assertTrue(a.contractVersion != b.contractVersion)
        assertEquals(a.contractVersion, a.copy().contractVersion)
    }

    // ─── Search quality & performance on synthetic catalogs ─────────────────

    private fun synthetic(n: Int): ToolRegistry {
        val reg = ToolRegistry()
        val groups = (0 until 10).map { "g$it" }
        groups.forEach { reg.registerGroup(ToolGroup(it, it, "synthetic group $it")) }
        val verbs = listOf("read", "write", "list", "send", "delete", "create", "find", "sync", "export", "import")
        val nouns = listOf("calendar", "email", "contact", "invoice", "note", "photo", "task", "message", "report", "bookmark")
        for (i in 0 until n) {
            val v = verbs[i % verbs.size]; val noun = nouns[(i / verbs.size) % nouns.size]
            reg.registerTool(RegisteredTool(ToolDefinition("${groups[i % 10]}.${v}_${noun}_$i", "${v}_${noun}_$i", groups[i % 10],
                description = "$v a $noun item number $i for the user", keywords = listOf(noun, v))) { JSONObject() })
        }
        return reg
    }

    @Test fun `search latency and top-k on 40 100 and 500 tool catalogs`() {
        val report = StringBuilder()
        for (n in listOf(40, 100, 500)) {
            val reg = synthetic(n)
            val gw = ToolDiscoveryGateway(reg, ToolRuntime.CHAT, ToolBudget(discoveryMax = Int.MAX_VALUE, totalMax = Int.MAX_VALUE))
            val t0 = System.nanoTime()
            gw.discover("search_tools", JSONObject().put("query", "warm up"))
            val coldMs = (System.nanoTime() - t0) / 1e6
            // Representative queries: each targets one tool by verb + noun + number.
            val targets = (0 until minOf(n, 40)).map { it * (n / minOf(n, 40)) }
            var top1 = 0; var top5 = 0
            val times = mutableListOf<Double>()
            for (i in targets) {
                val verbs = listOf("read", "write", "list", "send", "delete", "create", "find", "sync", "export", "import")
                val nouns = listOf("calendar", "email", "contact", "invoice", "note", "photo", "task", "message", "report", "bookmark")
                val expected = "g${i % 10}.${verbs[i % 10]}_${nouns[(i / 10) % 10]}_$i"
                val q = "${verbs[i % 10]} ${nouns[(i / 10) % 10]} item number $i"
                val s = System.nanoTime()
                val r = gw.discover("search_tools", JSONObject().put("query", q).put("limit", 5))!!
                times += (System.nanoTime() - s) / 1e6
                val ids = (0 until r.getJSONArray("matches").length()).map { r.getJSONArray("matches").getJSONObject(it).getString("id") }
                if (ids.firstOrNull() == expected) top1++
                if (expected in ids) top5++
            }
            times.sort()
            val p95 = times[(times.size * 0.95).toInt().coerceAtMost(times.size - 1)]
            report.append("catalog=$n cold_build_ms=%.1f p95_ms=%.2f top1=%d/%d top5=%d/%d\n".format(coldMs, p95, top1, targets.size, top5, targets.size))
            assertTrue("top-5 recall on $n tools: $top5/${targets.size}", top5 >= targets.size * 0.9)
        }
        println("SEARCH_BENCH\n$report")
    }

    @Test fun `initial schema footprint of the gateway vs the full catalog`() {
        val reg = catalog()
        fun tokens(defs: List<com.simaigateway.companion.dialer.ToolDef>) =
            defs.sumOf { d -> (d.name.length + d.description.length + d.params.sumOf { it.name.length + it.description.length + it.type.length + 8 }) / 4 }
        val gateway = tokens(ToolDiscoveryGateway.declarations())
        val chatFull = tokens(reg.enabledTools(ToolRuntime.CHAT).map { it.definition.toToolDef() })
        println("SCHEMA_BENCH gateway_declared_tokens~$gateway full_chat_catalog_tokens~$chatFull tools=${reg.enabledTools(ToolRuntime.CHAT).size}")
        assertTrue(gateway < chatFull)
    }

    @Test fun `directory prompt lists only reachable groups and teaches the workflow`() {
        val reg = catalog()
        val settings = ToolLoadingSettings(MemStore())
        reg.accessPolicy = settings
        val chat = GatewayBridge.directoryPrompt(reg, ToolRuntime.CHAT)
        assertTrue(chat.contains("- phone ("))
        assertTrue(chat.contains("- filesystem ("))
        assertFalse(chat.contains("avatar"))
        for (word in listOf("search_tools", "execute_tool", "input_schema")) assertTrue(word, chat.contains(word))
        assertTrue("bounded (len=${chat.length})", chat.length < 2_400)
        settings.setGroupEnabled(ToolGroups.PHONE, false)
        assertFalse(GatewayBridge.directoryPrompt(reg, ToolRuntime.CHAT).contains("- phone ("))
        ToolGroups.ALL_GROUP_IDS.forEach { settings.setGroupEnabled(it, false) }
        assertEquals("", GatewayBridge.directoryPrompt(reg, ToolRuntime.CHAT))
    }

    @Test fun `outbound call searches find the phone tool with automation off`() {
        val reg = catalog()
        val settings = ToolLoadingSettings(MemStore())
        reg.accessPolicy = settings
        settings.setGroupEnabled(ToolGroups.AUTOMATION, false)
        val gateway = ToolDiscoveryGateway(reg, ToolRuntime.CHAT)
        for (query in listOf("prepare an outbound phone call", "phone lagao")) {
            val result = gateway.searchTools(JSONObject().put("query", query).put("include_schema", true))
            val tool = result.getJSONArray("matches").getJSONObject(0)
            assertEquals(ToolGroups.PHONE, tool.getString("group"))
            assertEquals(reg.findByName("prepare_ai_call")!!.definition.qualifiedId, tool.getString("id"))
            assertEquals("user_confirm", tool.getString("approval"))
            assertTrue(tool.getJSONObject("input_schema").getJSONObject("properties").has("number"))
        }
    }

    @Test fun `every user-managed tool has a plain-language label and the AI call tool is clear`() {
        val reg = catalog()
        for (t in reg.allTools().filter { !it.definition.alwaysDirect }) {
            val l = ToolLabels.of(t.definition)
            assertTrue("${t.definition.nativeName} has no label", ToolLabels.has(t.definition.nativeName))
            assertFalse(l.title.contains('_'))
        }
        val call = ToolLabels.of(reg.findByName("prepare_ai_call")!!.definition)
        assertEquals("Start an AI call", call.title)
        assertTrue(call.summary.contains("confirm"))
        assertEquals("Needs call log permission", ToolLabels.friendlyStatus("READ_CALL_LOG permission not granted"))
        assertEquals(null, ToolLabels.friendlyStatus(null))
    }

    @Test fun `descriptions have a space after sentence joins`() {
        for (t in catalog().allTools()) {
            val sanitized = t.definition.description.replace("CalendarContract.Instances", "CalendarContract Instances")
            assertFalse("${t.definition.nativeName} is missing a space after a period",
                Regex("[a-z][.][A-Z]").containsMatchIn(sanitized))
        }
    }
}
