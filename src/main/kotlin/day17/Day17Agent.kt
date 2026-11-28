package day17

import day6.requestOpenAi
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.sse.SSE
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.client.StreamableHttpClientTransport
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequest
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequestParams
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

data class Day17Tool(val name: String, val description: String, val parameters: JsonObject)
data class Day17ToolCall(val name: String, val arguments: String, val result: String, val succeeded: Boolean)
data class Day17Result(val answer: String, val tools: List<Day17Tool>, val calls: List<Day17ToolCall>)

interface Day17CatalogGateway {
    suspend fun listTools(): List<Day17Tool>
    suspend fun callTool(name: String, arguments: JsonObject): Day17ToolCall
}

/** MCP client for our own Day 17 server; it still talks over the protocol, not Kotlin method calls. */
class Day17McpCatalogGateway(
    private val endpoint: String = "http://127.0.0.1:${System.getenv("PORT") ?: "8080"}/api/day17/mcp",
) : Day17CatalogGateway {
    override suspend fun listTools(): List<Day17Tool> = withClient { client ->
        client.listTools().tools.map { tool ->
            Day17Tool(
                name = tool.name,
                description = tool.description ?: "Инструмент product-catalog.",
                parameters = buildJsonObject {
                    put("type", tool.inputSchema.type)
                    put("properties", tool.inputSchema.properties ?: JsonObject(emptyMap()))
                    put("required", JsonArray((tool.inputSchema.required ?: emptyList()).map(::JsonPrimitive)))
                    put("additionalProperties", false)
                },
            )
        }
    }

    override suspend fun callTool(name: String, arguments: JsonObject): Day17ToolCall = withClient { client ->
        val result = client.callTool(CallToolRequest(CallToolRequestParams(name = name, arguments = arguments)))
        val text = result.content.filterIsInstance<TextContent>().joinToString("\n") { it.text }
            .ifBlank { result.structuredContent?.toString().orEmpty() }
            .ifBlank { "MCP-сервер не вернул текстовый результат." }
        Day17ToolCall("mcp_catalog__$name", arguments.toString(), text, result.isError != true)
    }

    private suspend fun <T> withClient(block: suspend (Client) -> T): T {
        val http = HttpClient(CIO) { install(SSE) }
        val transport = StreamableHttpClientTransport(client = http, url = endpoint)
        val client = Client(clientInfo = Implementation(name = "aiadvent-day17-host", version = "1.0.0"))
        return try {
            client.connect(transport)
            block(client)
        } finally {
            runCatching { transport.terminateSession() }
            http.close()
        }
    }
}

class Day17Agent(
    private val catalog: Day17CatalogGateway = Day17McpCatalogGateway(),
    private val model: String = "gpt-4.1",
    private val request: suspend (JsonObject) -> JsonObject = ::requestOpenAi,
) {
    suspend fun tools(): List<Day17Tool> = catalog.listTools().map { it.copy(name = "mcp_catalog__${it.name}") }

    suspend fun respond(prompt: String): Day17Result {
        require(prompt.isNotBlank()) { "Введите запрос." }
        val tools = tools()
        var response = request(initialRequest(prompt, tools))
        val calls = mutableListOf<Day17ToolCall>()
        repeat(8) { round ->
            val output = response["output"]?.jsonArray.orEmpty()
            val requested = output.mapNotNull { it.jsonObject.takeIf { node -> node["type"]?.jsonPrimitive?.contentOrNull == "function_call" } }
            if (requested.isEmpty()) return Day17Result(extractText(output), tools, calls)
            if (round == 7) error("Агент достиг лимита вызовов MCP-инструментов.")
            val previousId = response["id"]?.jsonPrimitive?.contentOrNull ?: error("API не вернул id ответа.")
            val returned = requested.map { call ->
                val fullName = call["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val arguments = call["arguments"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val toolCall = execute(fullName, arguments)
                calls += toolCall
                buildJsonObject { put("type", "function_call_output"); put("call_id", call["call_id"]?.jsonPrimitive?.contentOrNull.orEmpty()); put("output", toolCall.result) }
            }
            response = request(continueRequest(previousId, returned, tools))
        }
        error("Агент не завершил запрос.")
    }

    private suspend fun execute(fullName: String, rawArguments: String): Day17ToolCall {
        if (!fullName.startsWith("mcp_catalog__")) return Day17ToolCall(fullName, rawArguments, "Ошибка host: инструмент не принадлежит product-catalog.", false)
        val arguments = runCatching { Json.parseToJsonElement(rawArguments).jsonObject }.getOrElse {
            return Day17ToolCall(fullName, rawArguments, "Ошибка host: аргументы должны быть JSON-объектом.", false)
        }
        return runCatching { catalog.callTool(fullName.removePrefix("mcp_catalog__"), arguments) }.getOrElse {
            Day17ToolCall(fullName, rawArguments, "Ошибка MCP product-catalog: ${it.message ?: "сервер недоступен"}", false)
        }
    }

    private fun initialRequest(prompt: String, tools: List<Day17Tool>) = buildJsonObject {
        put("model", model); put("instructions", "Ты помощник продуктовой корзины. Для поиска товаров используй MCP-инструмент product-catalog. Не сообщай, что товары найдены, пока host не вернёт результат MCP-инструмента."); put("input", prompt); put("tools", openAiTools(tools)); put("tool_choice", "auto")
    }
    private fun continueRequest(previousId: String, outputs: List<JsonObject>, tools: List<Day17Tool>) = buildJsonObject {
        put("model", model); put("instructions", "Опирайся только на результат product-catalog. Если он пустой или с ошибкой, скажи об этом прямо."); put("previous_response_id", previousId); put("input", JsonArray(outputs.map { it as JsonElement })); put("tools", openAiTools(tools)); put("tool_choice", "auto")
    }
    private fun openAiTools(tools: List<Day17Tool>) = buildJsonArray { tools.forEach { tool -> add(buildJsonObject { put("type", "function"); put("name", tool.name); put("description", "Собственный MCP-инструмент product-catalog. ${tool.description}"); put("parameters", tool.parameters); put("strict", false) }) } }
    private fun extractText(output: List<JsonElement>) = output.flatMap { it.jsonObject["content"]?.jsonArray.orEmpty() }.filter { it.jsonObject["type"]?.jsonPrimitive?.contentOrNull == "output_text" }.mapNotNull { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull }.joinToString("\n").ifBlank { "Модель не вернула текстовый ответ." }
}
