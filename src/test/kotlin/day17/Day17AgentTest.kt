package day17

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Day17AgentTest {
    @Test
    fun `catalog API returns only matching products below price limit`() {
        val products = Day17CatalogApi.search("śniadanie wegańskie", 9.0)

        assertEquals(listOf("Płatki owsiane", "Banany"), products.map { it.name })
        assertTrue(products.all { it.inStock && it.pricePln <= 9.0 })
    }

    @Test
    fun `agent forwards model-selected arguments to own MCP server`() = runBlocking {
        val mcp = FakeCatalog()
        val agent = Day17Agent(catalog = mcp, request = { body ->
            if (body["previous_response_id"] == null) toolResponse("response_1", "catalog_1", "mcp_catalog__search_groceries", "{\"query\":\"wegańskie śniadanie\",\"max_price_pln\":10}")
            else {
                val returned = body["input"]!!.jsonArray.single().jsonObject["output"]!!.jsonPrimitive.content
                assertTrue(returned.contains("Płatki owsiane"))
                finalResponse("response_2", "Dostępne są płatki owsiane za 6,49 PLN.")
            }
        })

        val result = agent.respond("Подбери веганский завтрак")

        assertEquals("search_groceries", mcp.calledName)
        assertEquals("wegańskie śniadanie", mcp.calledArguments!!["query"]!!.jsonPrimitive.content)
        assertEquals("Dostępne są płatki owsiane za 6,49 PLN.", result.answer)
        assertTrue(result.calls.single().succeeded)
    }

    @Test
    fun `agent exposes MCP failure instead of confirming a product`() = runBlocking {
        val agent = Day17Agent(catalog = FakeCatalog(failing = true), request = { body ->
            if (body["previous_response_id"] == null) toolResponse("response_1", "catalog_1", "mcp_catalog__search_groceries", "{\"query\":\"makaron\"}")
            else {
                val returned = body["input"]!!.jsonArray.single().jsonObject["output"]!!.jsonPrimitive.content
                assertTrue(returned.contains("сервер недоступен"))
                finalResponse("response_2", "Не могу подтвердить наличие: сервер каталога недоступен.")
            }
        })

        val result = agent.respond("Найди макароны")

        assertFalse(result.calls.single().succeeded)
        assertTrue(result.answer.contains("не могу", ignoreCase = true))
    }

    private inner class FakeCatalog(private val failing: Boolean = false) : Day17CatalogGateway {
        var calledName: String? = null
        var calledArguments: JsonObject? = null
        override suspend fun listTools() = listOf(Day17Tool("search_groceries", "Ищет продукты.", schema()))
        override suspend fun callTool(name: String, arguments: JsonObject): Day17ToolCall {
            calledName = name; calledArguments = arguments
            if (failing) throw IllegalStateException("сервер недоступен")
            return Day17ToolCall("mcp_catalog__$name", arguments.toString(), "Płatki owsiane — 6.49 PLN, śniadanie, в наличии", true)
        }
    }

    private fun schema() = buildJsonObject {
        put("type", "object"); put("properties", buildJsonObject { put("query", buildJsonObject { put("type", "string") }) }); put("required", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("query")) }); put("additionalProperties", false)
    }
    private fun finalResponse(id: String, text: String) = buildJsonObject { put("id", id); put("output", buildJsonArray { add(buildJsonObject { put("type", "message"); put("content", buildJsonArray { add(buildJsonObject { put("type", "output_text"); put("text", text) }) }) }) }) }
    private fun toolResponse(id: String, callId: String, name: String, arguments: String) = buildJsonObject { put("id", id); put("output", buildJsonArray { add(buildJsonObject { put("type", "function_call"); put("call_id", callId); put("name", name); put("arguments", arguments) }) }) }
}
