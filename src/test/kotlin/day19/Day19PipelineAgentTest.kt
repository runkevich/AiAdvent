package day19

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Day19PipelineAgentTest {
    @Test
    fun `MCP server registers all three composition tools`() {
        val file = File.createTempFile("day19-tools", ".json").apply { delete() }
        val server = Day19ShoppingPipelineMcpServer(Day19ListStore(file))

        assertEquals(setOf("search_products", "summarize_products", "save_shopping_list"), server.server.tools.keys)
    }

    @Test
    fun `normal chain passes data through all MCP tools and saves`() = runBlocking {
        val gateway = FakePipelineGateway()
        val result = Day19PipelineAgent(gateway).run("веганский завтрак")

        assertTrue(result.completed)
        assertEquals(listOf("search_products", "summarize_products", "save_shopping_list"), gateway.names)
        assertEquals("Płatki owsiane", gateway.summaryArguments!!["products"]!!.let { it as JsonArray }.single().let { it as JsonObject }["name"]!!.jsonPrimitive.content)
        assertEquals("Купить: Płatki owsiane.", gateway.saveArguments!!["summary"]!!.jsonPrimitive.content)
        assertTrue(result.steps.all { it.status == "success" })
    }

    @Test
    fun `summary error stops chain before save`() = runBlocking {
        val gateway = FakePipelineGateway(summaryFails = true)
        val result = Day19PipelineAgent(gateway).run("веганский завтрак", Day19Scenario.SUMMARY_ERROR)

        assertFalse(result.completed)
        assertEquals("summarize_products", result.stoppedAt)
        assertEquals(listOf("search_products", "summarize_products"), gateway.names)
        assertEquals("skipped", result.steps.last().status)
        assertEquals("save_shopping_list", result.steps.last().name)
    }

    @Test
    fun `empty search skips summary and save`() = runBlocking {
        val gateway = FakePipelineGateway(emptySearch = true)
        val result = Day19PipelineAgent(gateway).run("веганский завтрак", Day19Scenario.EMPTY_SEARCH)

        assertFalse(result.completed)
        assertEquals("search_products", result.stoppedAt)
        assertEquals(listOf("search_products"), gateway.names)
        assertEquals(listOf("success", "skipped", "skipped"), result.steps.map { it.status })
    }

    private class FakePipelineGateway(
        private val summaryFails: Boolean = false,
        private val emptySearch: Boolean = false,
    ) : Day19PipelineGateway {
        val names = mutableListOf<String>()
        var summaryArguments: JsonObject? = null
        var saveArguments: JsonObject? = null
        override suspend fun call(name: String, arguments: JsonObject): Day19McpResult {
            names += name
            return when (name) {
                "search_products" -> Day19McpResult("found", buildJsonObject { put("products", if (emptySearch) JsonArray(emptyList()) else JsonArray(listOf(buildJsonObject { put("name", "Płatki owsiane"); put("price_pln", 6.49) }))) }, false)
                "summarize_products" -> {
                    summaryArguments = arguments
                    if (summaryFails) Day19McpResult("summary unavailable", null, true)
                    else Day19McpResult("summary", buildJsonObject { put("summary", "Купить: Płatki owsiane."); put("product_names", JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive("Płatki owsiane")))) }, false)
                }
                "save_shopping_list" -> { saveArguments = arguments; Day19McpResult("saved", buildJsonObject { put("saved", true) }, false) }
                else -> error("Unexpected tool: $name")
            }
        }
    }
}
