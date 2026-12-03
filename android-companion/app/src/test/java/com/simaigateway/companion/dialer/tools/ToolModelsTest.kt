package com.simaigateway.companion.dialer.tools

import org.junit.Assert.*
import org.junit.Test

class ToolModelsTest {

    @Test
    fun `ArgSchema toJson includes all fields`() {
        val schema = ArgSchema(
            name = "query",
            type = "string",
            description = "Search query",
            required = true,
            choices = listOf("a", "b"),
            maxLength = 100,
        )
        val json = schema.toJson()
        assertEquals("query", json.getString("name"))
        assertEquals("string", json.getString("type"))
        assertEquals("Search query", json.getString("description"))
        assertTrue(json.getBoolean("required"))
        assertEquals(100, json.getInt("max_length"))
        assertEquals(2, json.getJSONArray("choices").length())
    }

    @Test
    fun `ToolDefinition toCompactJson excludes args`() {
        val def = makeToolDef("phone.search_contacts", "search_contacts", "phone")
        val json = def.toCompactJson()
        assertEquals("phone.search_contacts", json.getString("tool_id"))
        assertEquals("search_contacts", json.getString("name"))
        assertEquals("phone", json.getString("group_id"))
        assertFalse(json.has("args"))
    }

    @Test
    fun `ToolDefinition toFullJson includes args`() {
        val def = makeToolDef("phone.search_contacts", "search_contacts", "phone").copy(
            args = listOf(ArgSchema("query", "string", "Search query", required = true))
        )
        val json = def.toFullJson()
        assertTrue(json.has("args"))
        assertEquals(1, json.getJSONArray("args").length())
    }

    @Test
    fun `GatewayError make produces structured error`() {
        val err = GatewayError.make(GatewayError.TOOL_NOT_FOUND, "Not found")
        assertEquals("Not found", err.getString("error"))
        assertEquals(GatewayError.TOOL_NOT_FOUND, err.getString("code"))
    }

    private fun makeToolDef(qid: String, name: String, group: String) = ToolDefinition(
        qualifiedId = qid,
        nativeName = name,
        groupId = group,
        name = name,
        description = "Test tool",
        schemaVersion = "1.0",
    )
}
