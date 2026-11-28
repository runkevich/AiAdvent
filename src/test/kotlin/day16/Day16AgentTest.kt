package day16

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Day16AgentTest {
    @Test
    fun `catalog combines local Day 6 and discovered MCP tools`() = runBlocking {
        val agent = Day16Agent(mcp = FakeMcp(), request = { finalResponse("final", "Готово") })

        val tools = agent.availableTools()

        assertTrue(tools.any { it.name == "local_calculator" && it.source == "Локальный · День 6" })
        assertTrue(tools.any { it.name == "mcp_memory__create_entities" && it.source == "MCP · memory" })
    }

    @Test
    fun `host routes local and MCP calls then returns only tool results to model`() = runBlocking {
        val mcp = FakeMcp()
        val requests = mutableListOf<JsonObject>()
        val agent = Day16Agent(mcp = mcp, request = { body ->
            requests += body
            if (body["previous_response_id"] == null) functionCallsResponse(
                "response_1",
                "call_local", "local_calculator", "{\"operation\":\"subtract\",\"a\":180,\"b\":47.5}",
                "call_mcp", "mcp_memory__create_entities", "{\"entities\":[{\"name\":\"weekly_budget\",\"entityType\":\"budget\",\"observations\":[\"180 PLN\"]}]}",
            ) else {
                val outputs = body["input"]!!.jsonArray.map { it.jsonObject["output"]!!.jsonPrimitive.content }
                assertTrue(outputs.any { it == "132.5" })
                assertTrue(outputs.any { it.contains("memory saved") })
                finalResponse("response_2", "Осталось 132,50 PLN; бюджет сохранён.")
            }
        })

        val result = agent.respond("Запомни бюджет и посчитай остаток")

        assertEquals("Осталось 132,50 PLN; бюджет сохранён.", result.answer)
        assertEquals(listOf("local_calculator", "mcp_memory__create_entities"), result.toolCalls.map { it.name })
        assertTrue(result.toolCalls.all { it.succeeded })
        assertEquals("create_entities", mcp.calledName)
        assertEquals("weekly_budget", mcp.calledArguments!!["entities"]!!.jsonArray.single().jsonObject["name"]!!.jsonPrimitive.content)
        assertTrue(result.modelRequest["tools"]!!.jsonArray.any { it.jsonObject["name"]!!.jsonPrimitive.content == "local_calculator" })
        assertTrue(result.modelRequest["tools"]!!.jsonArray.any { it.jsonObject["name"]!!.jsonPrimitive.content == "mcp_memory__create_entities" })
        assertEquals(2, requests.size)
    }

    @Test
    fun `MCP error stays visible and is not treated as confirmation`() = runBlocking {
        val agent = Day16Agent(mcp = FakeMcp(error = true), request = { body ->
            if (body["previous_response_id"] == null) functionCallsResponse(
                "response_1", "call_mcp", "mcp_memory__create_entities", "{\"entities\":[]}",
            ) else {
                val output = body["input"]!!.jsonArray.single().jsonObject["output"]!!.jsonPrimitive.content
                assertTrue(output.contains("memory rejected"))
                finalResponse("response_2", "Память не обновлена: сервер вернул ошибку.")
            }
        })

        val result = agent.respond("Сохрани факт")

        assertFalse(result.toolCalls.single().succeeded)
        assertEquals("Память не обновлена: сервер вернул ошибку.", result.answer)
    }

    private inner class FakeMcp(private val error: Boolean = false) : Day16McpGateway {
        var calledName: String? = null
        var calledArguments: JsonObject? = null
        override suspend fun listTools() = listOf(Day16McpTool("create_entities", "Сохраняет сущности в графе памяти.", entitySchema()))
        override suspend fun callTool(name: String, arguments: JsonObject): Day16McpCallResult {
            calledName = name; calledArguments = arguments
            return Day16McpCallResult(if (error) "memory rejected this request" else "memory saved weekly_budget", error)
        }
    }

    private fun entitySchema() = buildJsonObject {
        put("type", "object"); put("properties", buildJsonObject { put("entities", buildJsonObject { put("type", "array") }) }); put("required", kotlinx.serialization.json.buildJsonArray { add(JsonPrimitive("entities")) }); put("additionalProperties", false)
    }

    private fun finalResponse(id: String, text: String) = buildJsonObject {
        put("id", id); put("output", kotlinx.serialization.json.buildJsonArray { add(buildJsonObject { put("type", "message"); put("content", kotlinx.serialization.json.buildJsonArray { add(buildJsonObject { put("type", "output_text"); put("text", text) }) }) }) })
    }

    private fun functionCallsResponse(id: String, vararg values: String) = buildJsonObject {
        put("id", id); put("output", kotlinx.serialization.json.buildJsonArray {
            values.toList().chunked(3).forEach { (callId, name, arguments) -> add(buildJsonObject { put("type", "function_call"); put("call_id", callId); put("name", name); put("arguments", arguments) }) }
        })
    }
}
