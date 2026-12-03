package com.simaigateway.companion.dialer.tools

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class ToolRegistryTest {

    private lateinit var registry: ToolRegistry

    @Before
    fun setUp() {
        registry = ToolRegistry()
        registry.registerGroup(ToolGroup("phone", "Phone", "Call and contact tools"), authorized = true)
        registry.registerGroup(ToolGroup("filesystem", "Files", "File tools"), authorized = true)
        registry.registerGroup(ToolGroup("internet", "Internet", "Web tools"), authorized = false)
    }

    @Test
    fun `registerTool succeeds for known group`() {
        registry.registerTool(makeTool("phone.search_contacts", "search_contacts", "phone"))
        assertEquals(1, registry.toolsInGroup("phone").size)
    }

    @Test
    fun `registerTool fails for simCallAiOnly tools`() {
        val tool = makeTool("phone.sim_tool", "sim_tool", "phone").copy(
            definition = makeDef("phone.sim_tool", "sim_tool", "phone").copy(
                policy = ToolExecutionPolicy(simCallAiOnly = true)
            )
        )
        assertThrows(IllegalArgumentException::class.java) {
            registry.registerTool(tool)
        }
    }

    @Test
    fun `registerTool fails for unknown group`() {
        assertThrows(IllegalArgumentException::class.java) {
            registry.registerTool(makeTool("unknown.tool", "tool", "unknown"))
        }
    }

    @Test
    fun `isAuthorized reflects initial authorization`() {
        assertTrue(registry.isAuthorized("phone"))
        assertTrue(registry.isAuthorized("filesystem"))
        assertFalse(registry.isAuthorized("internet"))
    }

    @Test
    fun `authorize and revoke group`() {
        registry.revokeGroup("phone")
        assertFalse(registry.isAuthorized("phone"))
        registry.authorizeGroup("phone")
        assertTrue(registry.isAuthorized("phone"))
    }

    @Test
    fun `findById returns correct tool`() {
        val tool = makeTool("phone.search_contacts", "search_contacts", "phone")
        registry.registerTool(tool)
        val found = registry.findById("phone.search_contacts")
        assertNotNull(found)
        assertEquals("phone.search_contacts", found!!.definition.qualifiedId)
    }

    @Test
    fun `findById returns null for unknown id`() {
        assertNull(registry.findById("not.real"))
    }

    @Test
    fun `allGroups returns all registered groups`() {
        assertEquals(3, registry.allGroups().size)
    }

    @Test
    fun `isAvailableAndAuthorized returns false for unauthorized group`() {
        registry.registerTool(RegisteredTool(
            definition = makeDef("internet.search", "web_search", "internet"),
            handler = { JSONObject() }
        ))
        val tool = registry.findById("internet.search")!!
        val (avail, reason) = registry.isAvailableAndAuthorized(tool)
        assertFalse(avail)
        assertNotNull(reason)
    }

    @Test
    fun `isAvailableAndAuthorized returns false when availability condition fails`() {
        registry.registerTool(RegisteredTool(
            definition = makeDef("phone.search_contacts", "search_contacts", "phone"),
            availability = { "No contacts permission" },
            handler = { JSONObject() }
        ))
        val tool = registry.findById("phone.search_contacts")!!
        val (avail, reason) = registry.isAvailableAndAuthorized(tool)
        assertFalse(avail)
        assertEquals("No contacts permission", reason)
    }

    private fun makeDef(qid: String, name: String, group: String) = ToolDefinition(
        qualifiedId = qid, nativeName = name, groupId = group,
        name = name, description = "Test", schemaVersion = "1.0"
    )

    private fun makeTool(qid: String, name: String, group: String) = RegisteredTool(
        definition = makeDef(qid, name, group),
        handler = { JSONObject().put("ok", true) }
    )
}
