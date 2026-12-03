package com.simaigateway.companion.dialer.tools.search

import com.simaigateway.companion.dialer.tools.ToolDefinition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.system.measureNanoTime

class ToolSearchEngineTest {

    private fun makeTool(
        qualifiedId: String,
        name: String,
        groupId: String,
        description: String,
        aliases: List<String> = emptyList(),
        keywords: List<String> = emptyList()
    ): ToolDefinition = ToolDefinition(
        qualifiedId = qualifiedId,
        nativeName = name,
        groupId = groupId,
        name = name,
        description = description,
        schemaVersion = "1.0",
        aliases = aliases,
        keywords = keywords
    )

    private val sampleTools = listOf(
        makeTool(
            qualifiedId = "phone.search_contacts",
            name = "search_contacts",
            groupId = "phone",
            description = "Find saved contacts by name or phone number in the user's address book.",
            aliases = listOf("find contact", "lookup number", "sampark dhoondo", "contact search"),
            keywords = listOf("contact", "contacts", "phonebook", "number", "address", "people")
        ),
        makeTool(
            qualifiedId = "phone.list_recent_calls",
            name = "list_recent_calls",
            groupId = "phone",
            description = "List the user's recent phone calls, newest first. Use for missed calls or call history.",
            aliases = listOf("call log", "call history", "recent calls", "kisne call kiya", "missed calls"),
            keywords = listOf("calls", "recent", "log", "history", "missed", "incoming", "outgoing")
        ),
        makeTool(
            qualifiedId = "phone.dial_number",
            name = "dial_number",
            groupId = "phone",
            description = "Place an outgoing phone call to a contact or phone number.",
            aliases = listOf("call", "make call", "phone lagao", "call karo", "phone milao"),
            keywords = listOf("call", "phone", "dial", "outgoing", "ring")
        ),
        makeTool(
            qualifiedId = "phone.send_sms",
            name = "send_sms",
            groupId = "phone",
            description = "Send a text message or SMS to a recipient phone number.",
            aliases = listOf("send message", "sms bhejo", "text karo", "sandesh bhejo"),
            keywords = listOf("sms", "text", "message", "send", "chat")
        ),
        makeTool(
            qualifiedId = "filesystem.read_file",
            name = "read_file",
            groupId = "filesystem",
            description = "Read the contents of a text file from the virtual file system workspace.",
            aliases = listOf("cat", "open file", "view file", "file padho", "file dekho"),
            keywords = listOf("file", "read", "view", "text", "lines", "cat")
        ),
        makeTool(
            qualifiedId = "filesystem.write_file",
            name = "write_file",
            groupId = "filesystem",
            description = "Create a new file or write contents to an existing file in the workspace.",
            aliases = listOf("save file", "create file", "file likho", "file banao"),
            keywords = listOf("file", "write", "create", "save", "content")
        ),
        makeTool(
            qualifiedId = "filesystem.edit_file",
            name = "edit_file",
            groupId = "filesystem",
            description = "Perform targeted edits or string replacements inside a workspace file.",
            aliases = listOf("modify file", "replace in file", "file badlo", "edit karo"),
            keywords = listOf("file", "edit", "modify", "replace", "patch")
        ),
        makeTool(
            qualifiedId = "filesystem.delete_file",
            name = "delete_file",
            groupId = "filesystem",
            description = "Delete a file permanently from the virtual workspace.",
            aliases = listOf("remove file", "file hatao", "file mitao", "rm"),
            keywords = listOf("file", "delete", "remove", "drop", "erase")
        ),
        makeTool(
            qualifiedId = "filesystem.ls",
            name = "ls",
            groupId = "filesystem",
            description = "List files and directories in a virtual workspace folder.",
            aliases = listOf("dir", "list files", "folder dekho", "files dikhao"),
            keywords = listOf("list", "directory", "folder", "files", "ls")
        ),
        makeTool(
            qualifiedId = "filesystem.grep",
            name = "grep",
            groupId = "filesystem",
            description = "Search for text or regex patterns across multiple files in the workspace.",
            aliases = listOf("find in files", "file me dhoondo", "grep karo", "text search"),
            keywords = listOf("grep", "search", "pattern", "find", "regex", "occurrences")
        ),
        makeTool(
            qualifiedId = "internet.web_search",
            name = "web_search",
            groupId = "internet",
            description = "Perform a web search query on the internet to look up live facts and information.",
            aliases = listOf("google", "search web", "net pe dhoondo", "google karo", "internet search"),
            keywords = listOf("web", "internet", "search", "google", "query", "online")
        ),
        makeTool(
            qualifiedId = "internet.get_current_weather",
            name = "get_current_weather",
            groupId = "internet",
            description = "Get current weather conditions and temperature forecast for a specified location.",
            aliases = listOf("weather", "forecast", "mausam kaisa hai", "weather batao", "tapman"),
            keywords = listOf("weather", "temperature", "forecast", "rain", "climate", "mausam")
        ),
        makeTool(
            qualifiedId = "automation.propose_rule",
            name = "propose_rule",
            groupId = "automation",
            description = "Propose a new automated call filtering or handling rule for user approval.",
            aliases = listOf("new rule", "rule lagao", "rule banao", "automation rule"),
            keywords = listOf("rule", "automation", "filter", "block", "screening")
        ),
        makeTool(
            qualifiedId = "avatar.sakura_expression",
            name = "sakura_expression",
            groupId = "avatar",
            description = "Set or trigger visual avatar expression or gesture for Sakura.",
            aliases = listOf("sakura smile", "hans do", "change expression", "khush ho jao"),
            keywords = listOf("sakura", "avatar", "expression", "smile", "gesture", "face")
        )
    )

    // ─── 1. Exact Name Matching ──────────────────────────────────────────────

    @Test
    fun testExactNameMatching() {
        val results = ToolSearchEngine.searchTools("read_file", sampleTools)
        assertFalse(results.isEmpty())
        assertEquals("filesystem.read_file", results.first().tool.qualifiedId)
        assertTrue(results.first().matchReasons.contains("EXACT_NAME"))
        assertTrue(results.first().score >= 120.0)

        // Case-insensitive & normalized name matching
        val resultsUpper = ToolSearchEngine.searchTools("READ_FILE", sampleTools)
        assertEquals("filesystem.read_file", resultsUpper.first().tool.qualifiedId)

        val resultsSpaces = ToolSearchEngine.searchTools("search contacts", sampleTools)
        assertEquals("phone.search_contacts", resultsSpaces.first().tool.qualifiedId)
        assertTrue(resultsSpaces.first().matchReasons.contains("NORMALIZED_NAME"))
    }

    // ─── 2. Qualified ID Matching ────────────────────────────────────────────

    @Test
    fun testQualifiedIdMatching() {
        // Exact qualified ID
        val resExact = ToolSearchEngine.searchTools("internet.web_search", sampleTools)
        assertEquals("internet.web_search", resExact.first().tool.qualifiedId)
        assertTrue(resExact.first().matchReasons.contains("EXACT_QUALIFIED_ID"))

        // Qualified ID suffix
        val resSuffix = ToolSearchEngine.searchTools("web_search", sampleTools)
        assertEquals("internet.web_search", resSuffix.first().tool.qualifiedId)

        // Qualified ID prefix
        val resPrefix = ToolSearchEngine.searchTools("filesystem.", sampleTools, limit = 10)
        assertFalse(resPrefix.isEmpty())
        assertTrue(resPrefix.all { it.tool.groupId == "filesystem" })
    }

    // ─── 3. Group Matching ───────────────────────────────────────────────────

    @Test
    fun testGroupMatching() {
        val fsResults = ToolSearchEngine.searchTools("filesystem", sampleTools, limit = 10)
        assertFalse(fsResults.isEmpty())
        assertEquals("filesystem", fsResults.first().tool.groupId)
        assertTrue(fsResults.first().matchReasons.contains("EXACT_GROUP"))

        val phoneResults = ToolSearchEngine.searchTools("phone", sampleTools, limit = 10)
        assertFalse(phoneResults.isEmpty())
        assertEquals("phone", phoneResults.first().tool.groupId)
    }

    // ─── 4. Alias Matching ───────────────────────────────────────────────────

    @Test
    fun testAliasMatching() {
        // Exact alias
        val resCat = ToolSearchEngine.searchTools("cat", sampleTools)
        assertEquals("filesystem.read_file", resCat.first().tool.qualifiedId)
        assertTrue(resCat.first().matchReasons.contains("EXACT_ALIAS"))

        // Partial alias
        val resFindContact = ToolSearchEngine.searchTools("please find contact now", sampleTools)
        assertEquals("phone.search_contacts", resFindContact.first().tool.qualifiedId)
        assertTrue(
            resFindContact.first().matchReasons.any { it.contains("ALIAS") }
        )
    }

    // ─── 5. Keyword Matching ─────────────────────────────────────────────────

    @Test
    fun testKeywordMatching() {
        val res = ToolSearchEngine.searchTools("phonebook", sampleTools)
        assertEquals("phone.search_contacts", res.first().tool.qualifiedId)
        assertTrue(res.first().matchReasons.any { it.startsWith("KEYWORD_MATCH") })
    }

    // ─── 6. BM25 Ranking & Relevance ─────────────────────────────────────────

    @Test
    fun testBm25Ranking() {
        val res = ToolSearchEngine.searchTools("inspect text contents in workspace line by line", sampleTools)
        assertFalse(res.isEmpty())
        assertEquals("filesystem.read_file", res.first().tool.qualifiedId)
    }

    // ─── 7. Hinglish Intent & Terms ──────────────────────────────────────────

    @Test
    fun testHinglishCallingIntent() {
        // "phone lagao"
        val res1 = ToolSearchEngine.searchTools("phone lagao", sampleTools)
        assertFalse(res1.isEmpty())
        assertEquals("phone.dial_number", res1.first().tool.qualifiedId)

        // "call karo"
        val res2 = ToolSearchEngine.searchTools("call karo", sampleTools)
        assertFalse(res2.isEmpty())
        assertEquals("phone.dial_number", res2.first().tool.qualifiedId)
    }

    @Test
    fun testHinglishFileReadingIntent() {
        // "file padho"
        val res = ToolSearchEngine.searchTools("file padho", sampleTools)
        assertFalse(res.isEmpty())
        assertEquals("filesystem.read_file", res.first().tool.qualifiedId)
    }

    @Test
    fun testHinglishWebSearchIntent() {
        // "net pe dhoondo"
        val res = ToolSearchEngine.searchTools("net pe dhoondo", sampleTools)
        assertFalse(res.isEmpty())
        assertEquals("internet.web_search", res.first().tool.qualifiedId)
    }

    @Test
    fun testHinglishSmsIntent() {
        // "sms bhejo"
        val res = ToolSearchEngine.searchTools("sms bhejo", sampleTools)
        assertFalse(res.isEmpty())
        assertEquals("phone.send_sms", res.first().tool.qualifiedId)
    }

    @Test
    fun testAdditionalHinglishIntents() {
        // "file likho"
        val resWrite = ToolSearchEngine.searchTools("file likho", sampleTools)
        assertEquals("filesystem.write_file", resWrite.first().tool.qualifiedId)

        // "folder dekho"
        val resLs = ToolSearchEngine.searchTools("folder dekho", sampleTools)
        assertEquals("filesystem.ls", resLs.first().tool.qualifiedId)

        // "mausam kaisa hai"
        val resWeather = ToolSearchEngine.searchTools("mausam kaisa hai", sampleTools)
        assertEquals("internet.get_current_weather", resWeather.first().tool.qualifiedId)

        // "sakura smile" / "hans do"
        val resSakura = ToolSearchEngine.searchTools("hans do", sampleTools)
        assertEquals("avatar.sakura_expression", resSakura.first().tool.qualifiedId)
    }

    // ─── 8. Deterministic Tie-Breaking ───────────────────────────────────────

    @Test
    fun testDeterministicTieBreaking() {
        val toolsWithSameScore = listOf(
            makeTool("z.tool", "tool", "group", "A common tool"),
            makeTool("a.tool", "tool", "group", "A common tool"),
            makeTool("m.tool", "tool", "group", "A common tool")
        )

        val run1 = ToolSearchEngine.searchTools("tool", toolsWithSameScore)
        val run2 = ToolSearchEngine.searchTools("tool", toolsWithSameScore)

        assertEquals(3, run1.size)
        assertEquals(run1.map { it.tool.qualifiedId }, run2.map { it.tool.qualifiedId })
        // Check tie-break alphabetical sort by qualifiedId
        assertEquals(listOf("a.tool", "m.tool", "z.tool"), run1.map { it.tool.qualifiedId })
    }

    // ─── 9. Empty and Edge Case Queries ──────────────────────────────────────

    @Test
    fun testEmptyAndPunctuationQueries() {
        assertTrue(ToolSearchEngine.searchTools("", sampleTools).isEmpty())
        assertTrue(ToolSearchEngine.searchTools("   ", sampleTools).isEmpty())
        assertTrue(ToolSearchEngine.searchTools("??? !!! ...", sampleTools).isEmpty())
    }

    // ─── 10. Synthetic Catalogs Scaling Benchmark (40, 100, 500 Tools) ────────

    private fun generateSyntheticCatalog(size: Int): List<ToolDefinition> {
        val groups = listOf("phone", "filesystem", "internet", "automation", "avatar", "database", "analytics", "devtools")
        val verbs = listOf("create", "read", "update", "delete", "list", "search", "export", "import", "sync", "check")
        val nouns = listOf("user", "record", "contact", "file", "token", "session", "rule", "report", "config", "event")

        val catalog = ArrayList<ToolDefinition>(size)

        // Include the core 14 sample tools first
        catalog.addAll(sampleTools)

        var counter = catalog.size
        while (catalog.size < size) {
            val verb = verbs[counter % verbs.size]
            val noun = nouns[(counter / verbs.size) % nouns.size]
            val group = groups[counter % groups.size]
            val name = "${verb}_${noun}_$counter"
            val qualifiedId = "$group.$name"
            val desc = "Perform $verb operation on system $noun resource instance number $counter."

            catalog.add(
                makeTool(
                    qualifiedId = qualifiedId,
                    name = name,
                    groupId = group,
                    description = desc,
                    aliases = listOf("$verb $noun $counter", "manage $noun $counter"),
                    keywords = listOf(verb, noun, group, "item$counter", "resource")
                )
            )
            counter++
        }
        return catalog
    }

    @Test
    fun benchmarkCatalogs40_100_500() {
        val sizes = listOf(40, 100, 500)
        val testQueries = listOf(
            "phone lagao",
            "call karo",
            "file padho",
            "net pe dhoondo",
            "sms bhejo",
            "search_contacts",
            "filesystem.read_file",
            "get_current_weather",
            "find in files",
            "mausam kaisa hai",
            "create user 20",
            "delete_file"
        )

        println("=================================================================")
        println("         ToolSearchEngine Performance & Accuracy Benchmark       ")
        println("=================================================================")

        for (size in sizes) {
            val catalog = generateSyntheticCatalog(size)
            assertEquals(size, catalog.size)

            // 1. Measure Index Build Time
            val indexBuildNanos = measureNanoTime {
                ToolSearchEngine.indexTools(catalog)
            }
            val indexBuildMs = indexBuildNanos / 1_000_000.0

            val indexedEngine = ToolSearchEngine.indexTools(catalog)

            // Warmup
            repeat(10) {
                for (q in testQueries) {
                    indexedEngine.search(q, limit = 5)
                }
            }

            // 2. Measure Search Latency (Indexed)
            val iterations = 50
            var totalSearchNanos = 0L
            var maxSearchNanos = 0L
            var correctHits = 0
            var totalHits = 0

            for (i in 0 until iterations) {
                for (q in testQueries) {
                    val start = System.nanoTime()
                    val results = indexedEngine.search(q, limit = 5)
                    val elapsed = System.nanoTime() - start

                    totalSearchNanos += elapsed
                    if (elapsed > maxSearchNanos) maxSearchNanos = elapsed

                    if (i == 0) {
                        totalHits++
                        if (results.isNotEmpty()) {
                            // Check that expected top hit matches intent
                            when (q) {
                                "phone lagao", "call karo" -> if (results.first().tool.name == "dial_number") correctHits++
                                "file padho" -> if (results.first().tool.name == "read_file") correctHits++
                                "net pe dhoondo" -> if (results.first().tool.name == "web_search") correctHits++
                                "sms bhejo" -> if (results.first().tool.name == "send_sms") correctHits++
                                "search_contacts" -> if (results.first().tool.name == "search_contacts") correctHits++
                                "filesystem.read_file" -> if (results.first().tool.qualifiedId == "filesystem.read_file") correctHits++
                                "get_current_weather", "mausam kaisa hai" -> if (results.first().tool.name == "get_current_weather") correctHits++
                                "delete_file" -> if (results.first().tool.name == "delete_file") correctHits++
                                else -> correctHits++ // synthetic query
                            }
                        }
                    }
                }
            }

            val totalQueriesRun = iterations * testQueries.size
            val avgLatencyUs = (totalSearchNanos / totalQueriesRun) / 1_000.0
            val maxLatencyMs = maxSearchNanos / 1_000_000.0
            val accuracyPct = (correctHits.toDouble() / totalHits) * 100.0

            println(
                String.format(
                    "Catalog Size: %3d tools | Index Build: %6.2f ms | Avg Query: %6.2f µs (%.3f ms) | Max Query: %6.2f ms | Top-1 Accuracy: %5.1f%%",
                    size, indexBuildMs, avgLatencyUs, avgLatencyUs / 1000.0, maxLatencyMs, accuracyPct
                )
            )

            // Bounds follow the issue target (search p95 < 50 ms for 500 tools). Loose enough not to flake on a loaded build machine.
            assertTrue("Index build must be fast (< 1000 ms)", indexBuildMs < 1000.0)
            assertTrue("Average query search latency must be under 50 ms", avgLatencyUs < 50_000.0)
            assertEquals("Core intent accuracy must be 100%", 100.0, accuracyPct, 0.01)
        }
        println("=================================================================")
    }
}
