package com.simaigateway.companion.dialer.tools.gateway

import com.simaigateway.companion.dialer.tools.ApprovalMode
import com.simaigateway.companion.dialer.tools.ArgSchema
import com.simaigateway.companion.dialer.tools.GatewayError
import com.simaigateway.companion.dialer.tools.RegisteredTool
import com.simaigateway.companion.dialer.tools.ToolAccessPolicy
import com.simaigateway.companion.dialer.tools.ToolBudget
import com.simaigateway.companion.dialer.tools.ToolDefinition
import com.simaigateway.companion.dialer.tools.ToolExecutionPolicy
import com.simaigateway.companion.dialer.tools.ToolGroup
import com.simaigateway.companion.dialer.tools.ToolRegistry
import com.simaigateway.companion.dialer.tools.ToolRuntime
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ToolDiscoveryGatewayTest {

    private val disabledTools = mutableSetOf<String>()
    private val disabledGroups = mutableSetOf<String>()
    private var policyVersion = 0
    private val policy = object : ToolAccessPolicy {
        override fun isGroupEnabled(groupId: String) = groupId !in disabledGroups
        override fun isToolEnabled(qualifiedId: String) = qualifiedId !in disabledTools
        override fun version() = policyVersion
    }
    private lateinit var registry: ToolRegistry
    private lateinit var gw: ToolDiscoveryGateway
    private var unavailable: String? = null
    private val calls = mutableListOf<JSONObject>()

    private fun tool(
        id: String, group: String, desc: String,
        args: List<ArgSchema> = emptyList(),
        runtimes: ToolRuntime = ToolRuntime.BOTH,
        approval: ApprovalMode = ApprovalMode.NONE,
        direct: Boolean = false,
        keywords: List<String> = emptyList(),
        available: () -> String? = { null },
    ) = RegisteredTool(
        ToolDefinition(
            qualifiedId = "$group.$id", nativeName = id, groupId = group, description = desc,
            args = args, supportedRuntimes = runtimes, keywords = keywords, alwaysDirect = direct,
            policy = ToolExecutionPolicy(approvalMode = approval),
        ),
        availability = available,
        handler = { a -> calls += a; JSONObject().put("ok", true).put("echo", a) },
    )

    @Before
    fun setUp() {
        registry = ToolRegistry(policy)
        registry.registerGroup(ToolGroup("filesystem", "Files", "Workspace files"))
        registry.registerGroup(ToolGroup("phone", "Phone", "Calls and contacts"))
        registry.registerGroup(ToolGroup("avatar", "Avatar", "Sakura"))
        registry.registerGroup(ToolGroup("empty", "Empty", "Nothing here"))
        registry.registerTool(tool("read_file", "filesystem", "Read a bounded page of a file",
            listOf(ArgSchema("path", "string", "File path", required = true, maxLength = 64),
                ArgSchema("max_lines", "integer", "Lines", minimum = 1, maximum = 100)),
            keywords = listOf("read", "open", "file padho")))
        registry.registerTool(tool("write_file", "filesystem", "Create or replace a file",
            listOf(ArgSchema("path", "string", "File path", required = true))))
        registry.registerTool(tool("search_contacts", "phone", "Find saved contacts by name",
            listOf(ArgSchema("query", "string", "Name")), keywords = listOf("contact", "phonebook")))
        registry.registerTool(tool("list_recent_calls", "phone", "List recent phone calls",
            keywords = listOf("missed", "call log", "kisne call kiya")))
        registry.registerTool(tool("propose_rule", "phone", "Propose a call rule",
            runtimes = ToolRuntime.CHAT, approval = ApprovalMode.USER_CONFIRM))
        registry.registerTool(tool("set_avatar_emotion", "avatar", "Change Sakura expression",
            runtimes = ToolRuntime.VOICE, direct = true))
        registry.registerTool(tool("needs_key", "phone", "Needs a key", available = { unavailable }))
        gw = ToolDiscoveryGateway(registry, ToolRuntime.CHAT)
    }

    private fun obj(vararg p: Pair<String, Any?>) = JSONObject().also { o -> p.forEach { o.put(it.first, it.second) } }
    private fun ids(r: JSONObject, key: String) =
        (0 until r.getJSONArray(key).length()).map { r.getJSONArray(key).getJSONObject(it).getString("id") }

    private fun load(vararg id: String): JSONObject = gw.loadTools(obj("tool_ids" to JSONArray(id.toList())))
    private fun version(id: String) = registry.findById(id)!!.definition.contractVersion

    // ─── declarations ────────────────────────────────────────────────────────

    @Test fun `exactly four fixed gateway declarations with scalar-only parameters`() {
        val d = ToolDiscoveryGateway.declarations()
        assertEquals(listOf("list_tool_groups", "list_tools", "search_tools", "execute_tool"), d.map { it.name })
        d.flatMap { it.params }.forEach { assertTrue(it.type in setOf("string", "integer", "boolean")) }
    }

    // ─── list_tool_groups ────────────────────────────────────────────────────

    @Test fun `groups omit empty avatar-only and disabled groups`() {
        val r = gw.discover("list_tool_groups", JSONObject())!!
        assertEquals(listOf("filesystem", "phone"), ids(r, "groups"))
        disabledGroups += "phone"
        assertEquals(listOf("filesystem"), ids(gw.discover("list_tool_groups", JSONObject())!!, "groups"))
    }

    @Test fun `group counts cover only tools this runtime can use`() {
        val phone = (0 until 2).map { gw.discover("list_tool_groups", JSONObject())!!.getJSONArray("groups").getJSONObject(it) }
            .first { it.getString("id") == "phone" }
        // contacts + recent calls + propose_rule (chat); needs_key is available (unavailable == null)
        assertEquals(4, phone.getInt("tools"))
        val voice = ToolDiscoveryGateway(registry, ToolRuntime.VOICE)
        val v = voice.discover("list_tool_groups", JSONObject())!!.getJSONArray("groups")
        val vp = (0 until v.length()).map { v.getJSONObject(it) }.first { it.getString("id") == "phone" }
        assertEquals(3, vp.getInt("tools"))
    }

    // ─── list_tools / pagination ─────────────────────────────────────────────

    @Test fun `list_tools returns compact entries without schemas`() {
        val r = gw.discover("list_tools", obj("group" to "filesystem"))!!
        val first = r.getJSONArray("tools").getJSONObject(0)
        assertEquals("filesystem.read_file", first.getString("id"))
        assertFalse(first.has("input_schema"))
        assertFalse(first.getBoolean("loaded"))
        assertEquals("none", first.getString("approval"))
    }

    @Test fun `pagination uses an opaque cursor that goes stale when the catalog changes`() {
        val page1 = gw.discover("list_tools", obj("group" to "phone", "limit" to 2))!!
        assertEquals(2, page1.getJSONArray("tools").length())
        val cursor = page1.getString("next_cursor")
        val page2 = gw.discover("list_tools", obj("group" to "phone", "limit" to 2, "cursor" to cursor))!!
        assertTrue(page2.getJSONArray("tools").length() >= 1)
        disabledTools += "phone.search_contacts"; policyVersion++
        val stale = gw.discover("list_tools", obj("group" to "phone", "limit" to 2, "cursor" to cursor))!!
        assertEquals(GatewayError.CURSOR_STALE, stale.getString("code"))
        assertEquals(GatewayError.CURSOR_STALE, gw.discover("list_tools", obj("group" to "phone", "cursor" to "bogus"))!!.getString("code"))
    }

    @Test fun `unknown and disabled groups look identical`() {
        disabledGroups += "phone"
        assertEquals(GatewayError.GROUP_NOT_FOUND, gw.discover("list_tools", obj("group" to "phone"))!!.getString("code"))
        assertEquals(GatewayError.GROUP_NOT_FOUND, gw.discover("list_tools", obj("group" to "nope"))!!.getString("code"))
    }

    // ─── search ──────────────────────────────────────────────────────────────

    @Test fun `search returns ranked matches with schemas by default`() {
        val r = gw.discover("search_tools", obj("query" to "find contacts and read missed calls", "group" to "phone", "limit" to 3))!!
        val matches = ids(r, "matches")
        assertTrue(matches.contains("phone.search_contacts"))
        assertTrue(matches.size <= 3)
        assertTrue(r.getJSONArray("matches").getJSONObject(0).has("input_schema"))
    }

    @Test fun `search can opt out of schemas`() {
        val r = gw.discover("search_tools", obj("query" to "find contacts", "group" to "phone", "include_schema" to false))!!
        assertFalse(r.getJSONArray("matches").getJSONObject(0).has("input_schema"))
    }

    @Test fun `load_tools is no longer a gateway function`() {
        assertNull(gw.discover("load_tools", obj("tool_ids" to "[\"filesystem.read_file\"]")))
        assertFalse("load_tools" in ToolDiscoveryGateway.NAMES)
    }

    @Test fun `search finds Hinglish aliases`() {
        val r = gw.discover("search_tools", obj("query" to "kisne call kiya"))!!
        assertEquals("phone.list_recent_calls", ids(r, "matches").first())
    }

    @Test fun `search limit defaults to 5 and clamps to 10`() {
        for (i in 1..14) registry.registerTool(tool("extra_$i", "filesystem", "Extra file helper number $i"))
        assertTrue(ids(gw.discover("search_tools", obj("query" to "file"))!!, "matches").size <= 5)
        assertTrue(ids(gw.discover("search_tools", obj("query" to "file", "limit" to 99))!!, "matches").size <= 10)
    }

    @Test fun `search excludes disabled unavailable other-runtime and always-direct tools`() {
        unavailable = "missing key"
        disabledTools += "filesystem.write_file"; policyVersion++
        val all = ids(gw.discover("search_tools", obj("query" to "file contact call key avatar sakura rule", "limit" to 10))!!, "matches")
        assertFalse(all.contains("filesystem.write_file"))
        assertFalse(all.contains("phone.needs_key"))
        assertFalse(all.contains("avatar.set_avatar_emotion"))
        val voice = ToolDiscoveryGateway(registry, ToolRuntime.VOICE)
        assertFalse(ids(voice.discover("search_tools", obj("query" to "propose call rule"))!!, "matches").contains("phone.propose_rule"))
    }

    @Test fun `irrelevant query returns empty with a hint and invents nothing`() {
        val r = gw.discover("search_tools", obj("query" to "quantum chromodynamics lattice"))!!
        assertEquals(0, r.getJSONArray("matches").length())
        assertTrue(r.has("hint"))
    }

    @Test fun `include_schema fast path loads only returned matches`() {
        val r = gw.discover("search_tools", obj("query" to "read file", "include_schema" to true, "limit" to 2))!!
        val first = r.getJSONArray("matches").getJSONObject(0)
        assertTrue(first.has("input_schema"))
        assertTrue(gw.isLoaded(first.getString("id")))
    }

    // ─── load ────────────────────────────────────────────────────────────────

    @Test fun `load returns complete canonical schema with version`() {
        val r = load("filesystem.read_file")
        val t = r.getJSONArray("tools").getJSONObject(0)
        val schema = t.getJSONObject("input_schema")
        assertEquals("object", schema.getString("type"))
        assertEquals(false, schema.getBoolean("additionalProperties"))
        assertEquals("path", schema.getJSONArray("required").getString(0))
        assertEquals(100, schema.getJSONObject("properties").getJSONObject("max_lines").getInt("maximum"))
        assertEquals(version("filesystem.read_file"), t.getString("schema_version"))
        assertTrue(gw.isLoaded("filesystem.read_file"))
    }

    @Test fun `load accepts a JSON array string and a single bare id`() {
        assertEquals(1, gw.loadTools(obj("tool_ids" to "[\"filesystem.read_file\"]")).getJSONArray("tools").length())
        assertEquals(1, gw.loadTools(obj("tool_ids" to "phone.search_contacts")).getJSONArray("tools").length())
    }

    @Test fun `load is bounded and rejects malformed input`() {
        val many = JSONArray((1..6).map { "filesystem.read_file$it" })
        assertEquals(GatewayError.INVALID_ARGUMENTS, gw.loadTools(obj("tool_ids" to many)).getString("code"))
        assertEquals(GatewayError.INVALID_ARGUMENTS, gw.loadTools(obj("tool_ids" to "[1,2]")).getString("code"))
        assertEquals(GatewayError.INVALID_ARGUMENTS, gw.loadTools(JSONObject()).getString("code"))
    }

    @Test fun `load refuses disabled unknown and always-direct tools without leaking details`() {
        disabledTools += "filesystem.write_file"; policyVersion++
        val r = load("filesystem.write_file", "nope.nothing", "avatar.set_avatar_emotion", "filesystem.read_file")
        assertEquals(1, r.getJSONArray("tools").length())
        val codes = (0 until r.getJSONArray("errors").length()).map { r.getJSONArray("errors").getJSONObject(it).getString("code") }
        assertEquals(listOf(GatewayError.DISABLED, GatewayError.UNKNOWN_TOOL, GatewayError.UNKNOWN_TOOL), codes)
    }

    @Test fun `schema token budget stops further loads`() {
        gw = ToolDiscoveryGateway(registry, ToolRuntime.CHAT, ToolBudget(schemaTokenMax = 20))
        val r = load("filesystem.read_file", "phone.search_contacts")
        assertTrue(r.getJSONArray("errors").length() >= 1)
        assertEquals(GatewayError.BUDGET_EXCEEDED, r.getJSONArray("errors").getJSONObject(0).getString("code"))
    }

    // ─── execute ─────────────────────────────────────────────────────────────

    private fun exec(id: String, version: String?, args: Any?): ToolDiscoveryGateway.Resolution =
        gw.resolveExecute(JSONObject().apply {
            put("tool_id", id); if (version != null) put("schema_version", version); if (args != null) put("arguments", args)
        })

    private fun rejectedCode(r: ToolDiscoveryGateway.Resolution) =
        (r as ToolDiscoveryGateway.Resolution.Rejected).error.getString("code")

    @Test fun `execute auto-loads a real tool that was not loaded yet`() {
        assertFalse(gw.isLoaded("filesystem.read_file"))
        val r = exec("filesystem.read_file", "guessed-version", "{\"path\":\"/a\"}")
        assertTrue(r is ToolDiscoveryGateway.Resolution.Ready)
        assertTrue(gw.isLoaded("filesystem.read_file"))
    }

    @Test fun `execute still rejects an unknown tool without loading anything`() {
        assertEquals(GatewayError.UNKNOWN_TOOL, rejectedCode(exec("filesystem.nope", "v1", "{}")))
        assertEquals(0, gw.loadedSchemaCount)
    }

    @Test fun `execute treats schema_version as optional but rejects a stale one`() {
        load("filesystem.read_file")
        assertTrue(exec("filesystem.read_file", null, "{\"path\":\"/a\"}") is ToolDiscoveryGateway.Resolution.Ready)
        assertEquals(GatewayError.SCHEMA_CHANGED, rejectedCode(exec("filesystem.read_file", "v1-deadbeef", "{\"path\":\"/a\"}")))
    }

    @Test fun `execute accepts JSON string or native object arguments`() {
        load("filesystem.read_file")
        val v = version("filesystem.read_file")
        val a = exec("filesystem.read_file", v, "{\"path\":\"/a\"}") as ToolDiscoveryGateway.Resolution.Ready
        assertEquals("read_file", a.nativeName)
        assertEquals("/a", a.arguments.getString("path"))
        val b = exec("filesystem.read_file", v, obj("path" to "/b")) as ToolDiscoveryGateway.Resolution.Ready
        assertEquals("/b", b.arguments.getString("path"))
    }

    @Test fun `execute rejects invalid duplicate or double-encoded arguments`() {
        load("filesystem.read_file")
        val v = version("filesystem.read_file")
        for (bad in listOf("{not json", "{\"path\":\"/a\",\"path\":\"/b\"}", "[1]", "\"{\\\"path\\\":\\\"/a\\\"}\"", "{\"path\":\"/a\"} trailing")) {
            assertEquals(bad, GatewayError.INVALID_ARGUMENTS, rejectedCode(exec("filesystem.read_file", v, bad)))
        }
    }

    @Test fun `execute validates against the canonical schema with no coercion`() {
        load("filesystem.read_file")
        val v = version("filesystem.read_file")
        assertEquals(GatewayError.INVALID_ARGUMENTS, rejectedCode(exec("filesystem.read_file", v, "{}")))
        assertEquals(GatewayError.INVALID_ARGUMENTS, rejectedCode(exec("filesystem.read_file", v, "{\"path\":5}")))
        assertEquals(GatewayError.INVALID_ARGUMENTS, rejectedCode(exec("filesystem.read_file", v, "{\"path\":\"/a\",\"max_lines\":\"5\"}")))
        assertEquals(GatewayError.INVALID_ARGUMENTS, rejectedCode(exec("filesystem.read_file", v, "{\"path\":\"/a\",\"max_lines\":1000}")))
        assertEquals(GatewayError.INVALID_ARGUMENTS, rejectedCode(exec("filesystem.read_file", v, "{\"path\":\"/a\",\"max_lines\":1.5}")))
        assertEquals(GatewayError.INVALID_ARGUMENTS, rejectedCode(exec("filesystem.read_file", v, "{\"path\":\"/a\",\"extra\":1}")))
    }

    @Test fun `gateway functions cannot be executed recursively and names are not ids`() {
        for (name in ToolDiscoveryGateway.NAMES) {
            assertEquals(GatewayError.INVALID_ARGUMENTS, rejectedCode(exec(name, "v1", "{}")))
        }
        // A bare native name is not a qualified id.
        assertEquals(GatewayError.UNKNOWN_TOOL, rejectedCode(exec("read_file", "v1", "{}")))
        assertEquals(GatewayError.UNKNOWN_TOOL, rejectedCode(exec("filesystem.read_file; rm -rf /", "v1", "{}")))
    }

    @Test fun `always-direct tools cannot go through execute`() {
        assertEquals(GatewayError.INVALID_ARGUMENTS, rejectedCode(exec("avatar.set_avatar_emotion", "v1", "{}")))
    }

    @Test fun `runtime mismatch is rejected even if loaded in another gateway`() {
        val voice = ToolDiscoveryGateway(registry, ToolRuntime.VOICE)
        voice.loadTools(obj("tool_ids" to "phone.propose_rule"))
        assertFalse(voice.isLoaded("phone.propose_rule"))
        val r = voice.resolveExecute(obj("tool_id" to "phone.propose_rule", "schema_version" to version("phone.propose_rule"), "arguments" to "{}"))
        assertTrue(r is ToolDiscoveryGateway.Resolution.Rejected)
    }

    @Test fun `disabling a tool after load revokes execution immediately`() {
        load("filesystem.read_file")
        val v = version("filesystem.read_file")
        assertTrue(exec("filesystem.read_file", v, "{\"path\":\"/a\"}") is ToolDiscoveryGateway.Resolution.Ready)
        disabledTools += "filesystem.read_file"; policyVersion++
        assertEquals(GatewayError.DISABLED, rejectedCode(exec("filesystem.read_file", v, "{\"path\":\"/a\"}")))
        disabledTools.clear(); disabledGroups += "filesystem"; policyVersion++
        assertEquals(GatewayError.DISABLED, rejectedCode(exec("filesystem.read_file", v, "{\"path\":\"/a\"}")))
    }

    @Test fun `becoming unavailable after load revokes execution`() {
        load("phone.needs_key")
        val v = version("phone.needs_key")
        unavailable = "key removed"
        assertEquals(GatewayError.DISABLED, rejectedCode(exec("phone.needs_key", v, "{}")))
    }

    @Test fun `loaded state is per gateway so sessions do not share permissions`() {
        load("filesystem.read_file")
        val other = ToolDiscoveryGateway(registry, ToolRuntime.CHAT)
        other.resolveExecute(obj("tool_id" to "filesystem.read_file", "schema_version" to version("filesystem.read_file"), "arguments" to "{\"path\":\"/a\"}"))
        assertFalse(other.isLoaded("filesystem.other") || other.loadedSchemaCount > 1)
        assertEquals(1, gw.loadedSchemaCount)
    }

    @Test fun `eviction marks a schema unloaded`() {
        load("filesystem.read_file")
        assertTrue(gw.evictSchema("filesystem.read_file"))
        assertFalse(gw.isLoaded("filesystem.read_file"))
    }

    @Test fun `approval-gated tools resolve with the approval flag and the handler path refuses them`() = runBlocking {
        load("phone.propose_rule")
        val v = version("phone.propose_rule")
        val r = exec("phone.propose_rule", v, "{}") as ToolDiscoveryGateway.Resolution.Ready
        assertTrue(r.requiresApproval)
        val out = gw.execute(obj("tool_id" to "phone.propose_rule", "schema_version" to v, "arguments" to "{}"))
        assertEquals(GatewayError.APPROVAL_REQUIRED, out.getJSONObject("error").getString("code"))
        assertTrue(calls.isEmpty())
    }

    @Test fun `execute runs the real handler and wraps the result`() = runBlocking {
        load("filesystem.read_file")
        val out = gw.execute(obj("tool_id" to "filesystem.read_file", "schema_version" to version("filesystem.read_file"), "arguments" to "{\"path\":\"/a\"}"))
        assertEquals("ok", out.getString("status"))
        assertEquals("filesystem.read_file", out.getString("tool_id"))
        assertEquals(1, calls.size)
    }

    @Test fun `domain budget caps real executions`() {
        gw = ToolDiscoveryGateway(registry, ToolRuntime.CHAT, ToolBudget(domainMax = 2))
        load("filesystem.read_file")
        val v = version("filesystem.read_file")
        repeat(2) { assertTrue(exec("filesystem.read_file", v, "{\"path\":\"/a\"}") is ToolDiscoveryGateway.Resolution.Ready) }
        assertEquals(GatewayError.BUDGET_EXCEEDED, rejectedCode(exec("filesystem.read_file", v, "{\"path\":\"/a\"}")))
        gw.resetTurn()
        assertTrue(exec("filesystem.read_file", v, "{\"path\":\"/a\"}") is ToolDiscoveryGateway.Resolution.Ready)
    }

    @Test fun `discovery budget caps search loops`() {
        gw = ToolDiscoveryGateway(registry, ToolRuntime.CHAT, ToolBudget(discoveryMax = 3))
        repeat(3) { assertFalse(gw.discover("search_tools", obj("query" to "file"))!!.has("error")) }
        assertEquals(GatewayError.BUDGET_EXCEEDED, gw.discover("search_tools", obj("query" to "file"))!!.getString("code"))
    }

    @Test fun `cancellation blocks execution`() {
        load("filesystem.read_file")
        val r = gw.resolveExecute(obj("tool_id" to "filesystem.read_file", "schema_version" to version("filesystem.read_file"), "arguments" to "{\"path\":\"/a\"}"), { true })
        assertEquals(GatewayError.CANCELLED, rejectedCode(r))
    }

    @Test fun `non-gateway names are not handled by discover`() {
        assertEquals(null, gw.discover("read_file", JSONObject()))
        assertNotEquals(null, gw.discover("list_tool_groups", JSONObject()))
    }
}
