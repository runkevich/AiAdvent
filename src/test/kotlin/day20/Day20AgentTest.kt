package day20

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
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

class Day20AgentTest {
    @Test
    fun `registry namespaces identical tool names and keeps routes separate`() = runBlocking {
        val alpha = FakeGateway("alpha", listOf("search"))
        val beta = FakeGateway("beta", listOf("search"))
        val registry = Day20Registry(listOf(connection("alpha", alpha), connection("beta", beta)))

        val discovery = registry.discover()

        assertEquals(setOf("alpha__search", "beta__search"), discovery.routes.keys)
        assertEquals("search", discovery.routes.getValue("alpha__search").tool.name)
        assertEquals("search", discovery.routes.getValue("beta__search").tool.name)
    }

    @Test
    fun `agent routes a long flow across catalog pipeline and external memory`() = runBlocking {
        val catalog = FakeGateway("catalog", listOf("search_groceries"))
        val pipeline = FakeGateway("pipeline", listOf("summarize_products", "save_shopping_list"))
        val memory = FakeGateway("memory", listOf("create_entities"))
        val requests = mutableListOf<JsonObject>()
        val agent = Day20Agent(
            registry = Day20Registry(listOf(connection("catalog", catalog), connection("pipeline", pipeline), connection("memory", memory))),
            request = { body ->
                requests += body
                when (requests.size) {
                    1 -> toolResponse("r1", "c1", "catalog__search_groceries", "{\"query\":\"веганский завтрак\"}")
                    2 -> { assertToolOutput(body, "catalog result"); toolResponse("r2", "p1", "pipeline__summarize_products", "{\"products\":[{\"name\":\"Płatki owsiane\",\"price_pln\":6.49}]}") }
                    3 -> { assertToolOutput(body, "pipeline summary"); toolResponse("r3", "p2", "pipeline__save_shopping_list", "{\"summary\":\"Купить овсянку\",\"product_names\":[\"Płatki owsiane\"]}") }
                    4 -> { assertToolOutput(body, "pipeline saved"); toolResponse("r4", "m1", "memory__create_entities", "{\"entities\":[{\"name\":\"shopping_list\",\"entityType\":\"list\",\"observations\":[\"Купить овсянку\"]}]}") }
                    else -> { assertToolOutput(body, "memory saved"); finalResponse("r5", "Список сохранён и запомнен.") }
                }
            },
        )

        val result = agent.respond("Собери список и запомни его")

        assertEquals("Список сохранён и запомнен.", result.answer)
        assertEquals(listOf("catalog__search_groceries", "pipeline__summarize_products", "pipeline__save_shopping_list", "memory__create_entities"), result.calls.map { it.name })
        assertEquals(listOf("search_groceries"), catalog.called)
        assertEquals(listOf("summarize_products", "save_shopping_list"), pipeline.called)
        assertEquals(listOf("create_entities"), memory.called)
        assertTrue(result.calls.all { it.succeeded })
    }

    @Test
    fun `unavailable server is excluded while remaining tools stay usable`() = runBlocking {
        val catalog = FakeGateway("catalog", listOf("search_groceries"))
        val pipeline = FakeGateway("pipeline", listOf("save_shopping_list"))
        val memory = FakeGateway("memory", listOf("create_entities"))
        val agent = Day20Agent(
            registry = Day20Registry(listOf(connection("catalog", catalog), connection("pipeline", pipeline), connection("memory", memory))),
            request = { body ->
                assertFalse(body["tools"]!!.jsonArray.any { it.jsonObject["name"]!!.jsonPrimitive.content.startsWith("pipeline__") })
                assertTrue(body["instructions"]!!.jsonPrimitive.content.contains("Недоступные серверы"))
                finalResponse("r1", "Сервер сохранения недоступен; поиск и память продолжают работать.")
            },
        )

        val result = agent.respond("Сохрани список", unavailableServer = "pipeline")

        assertFalse(result.statuses.single { it.id == "pipeline" }.available)
        assertTrue(result.tools.any { it.name == "catalog__search_groceries" })
        assertTrue(result.tools.none { it.name.startsWith("pipeline__") })
        assertTrue(result.answer.contains("недоступен", ignoreCase = true))
        assertTrue(pipeline.called.isEmpty())
    }

    @Test
    fun `a real connection failure does not remove tools from healthy servers`() = runBlocking {
        val catalog = FakeGateway("catalog", listOf("search_groceries"))
        val pipeline = FakeGateway("pipeline", listOf("save_shopping_list"), listFails = true)
        val memory = FakeGateway("memory", listOf("create_entities"))

        val discovery = Day20Registry(listOf(connection("catalog", catalog), connection("pipeline", pipeline), connection("memory", memory))).discover()

        assertFalse(discovery.statuses.single { it.id == "pipeline" }.available)
        assertTrue(discovery.routes.containsKey("catalog__search_groceries"))
        assertTrue(discovery.routes.containsKey("memory__create_entities"))
        assertTrue(discovery.routes.none { it.key.startsWith("pipeline__") })
    }

    private fun connection(id: String, gateway: FakeGateway) = Day20ServerConnection(id, "Сервер $id", gateway)

    private inner class FakeGateway(private val id: String, names: List<String>, private val listFails: Boolean = false) : Day20McpGateway {
        private val definitions = names.map { name -> Day20Tool(name, "$id $name", schema()) }
        val called = mutableListOf<String>()
        override suspend fun listTools(): List<Day20Tool> {
            if (listFails) throw IllegalStateException("connection refused")
            return definitions
        }
        override suspend fun call(name: String, arguments: JsonObject): Day20GatewayResult {
            called += name
            val text = when (name) {
                "search_groceries" -> "catalog result"
                "summarize_products" -> "pipeline summary"
                "save_shopping_list" -> "pipeline saved"
                "create_entities" -> "memory saved"
                else -> "$id result for $name"
            }
            return Day20GatewayResult(text, false)
        }
    }

    private fun schema() = buildJsonObject { put("type", "object"); put("properties", buildJsonObject {}); put("required", buildJsonArray {}) }
    private fun assertToolOutput(body: JsonObject, expected: String) { assertTrue(body["input"]!!.jsonArray.single().jsonObject["output"]!!.jsonPrimitive.content.contains(expected)) }
    private fun finalResponse(id: String, text: String) = buildJsonObject { put("id", id); put("output", buildJsonArray { add(buildJsonObject { put("type", "message"); put("content", buildJsonArray { add(buildJsonObject { put("type", "output_text"); put("text", text) }) }) }) }) }
    private fun toolResponse(id: String, callId: String, name: String, arguments: String) = buildJsonObject { put("id", id); put("output", buildJsonArray { add(buildJsonObject { put("type", "function_call"); put("call_id", callId); put("name", name); put("arguments", arguments) }) }) }
}
