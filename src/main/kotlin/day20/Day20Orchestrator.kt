package day20

import day16.Day16McpCallResult
import day16.Day16McpGateway
import day16.Day16MemoryMcpGateway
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

data class Day20Tool(val name: String, val description: String, val parameters: JsonObject)
data class Day20ServerStatus(val id: String, val label: String, val available: Boolean, val detail: String, val toolCount: Int)
data class Day20ToolCall(val name: String, val server: String, val arguments: String, val result: String, val succeeded: Boolean)
data class Day20Result(val answer: String, val statuses: List<Day20ServerStatus>, val tools: List<Day20Tool>, val calls: List<Day20ToolCall>, val modelRequest: JsonObject)

interface Day20McpGateway {
    suspend fun listTools(): List<Day20Tool>
    suspend fun call(name: String, arguments: JsonObject): Day20GatewayResult
}
data class Day20GatewayResult(val text: String, val isError: Boolean)
data class Day20ServerConnection(val id: String, val label: String, val gateway: Day20McpGateway)

/** Generic MCP client for our HTTP servers. Each request owns and closes its short-lived session. */
class Day20HttpMcpGateway(private val endpoint: String, private val clientName: String) : Day20McpGateway {
    override suspend fun listTools(): List<Day20Tool> = withClient { client ->
        client.listTools().tools.map { tool ->
            Day20Tool(
                name = tool.name,
                description = tool.description ?: "Инструмент MCP-сервера.",
                parameters = buildJsonObject {
                    put("type", tool.inputSchema.type)
                    put("properties", tool.inputSchema.properties ?: JsonObject(emptyMap()))
                    put("required", JsonArray((tool.inputSchema.required ?: emptyList()).map(::JsonPrimitive)))
                    put("additionalProperties", false)
                },
            )
        }
    }

    override suspend fun call(name: String, arguments: JsonObject): Day20GatewayResult = withClient { client ->
        val result = client.callTool(CallToolRequest(CallToolRequestParams(name = name, arguments = arguments)))
        val text = result.content.filterIsInstance<TextContent>().joinToString("\n") { it.text }
            .ifBlank { result.structuredContent?.toString().orEmpty() }
            .ifBlank { "MCP-сервер не вернул текстового результата." }
        Day20GatewayResult(text, result.isError == true)
    }

    private suspend fun <T> withClient(block: suspend (Client) -> T): T {
        val http = HttpClient(CIO) { install(SSE) }
        val transport = StreamableHttpClientTransport(http, endpoint)
        val client = Client(Implementation(clientName, "1.0.0"))
        return try { client.connect(transport); block(client) } finally { runCatching { transport.terminateSession() }; http.close() }
    }
}

class Day20MemoryGateway(private val delegate: Day16McpGateway = Day16MemoryMcpGateway()) : Day20McpGateway {
    override suspend fun listTools() = delegate.listTools().map { Day20Tool(it.name, it.description, it.inputSchema) }
    override suspend fun call(name: String, arguments: JsonObject): Day20GatewayResult {
        val result: Day16McpCallResult = delegate.callTool(name, arguments)
        return Day20GatewayResult(result.text, result.isError)
    }
}

/**
 * Host-owned registry. The model gets only namespaced tools; routing stays entirely here.
 * A failed connection affects that server alone and leaves the remaining catalogue usable.
 */
class Day20Registry(private val connections: List<Day20ServerConnection>) {
    suspend fun discover(unavailableServer: String? = null): Day20Discovery {
        val statuses = mutableListOf<Day20ServerStatus>()
        val routes = mutableMapOf<String, Day20Route>()
        connections.forEach { connection ->
            if (connection.id == unavailableServer) {
                statuses += Day20ServerStatus(connection.id, connection.label, false, "Недоступность смоделирована для проверки отказа.", 0)
                return@forEach
            }
            runCatching { connection.gateway.listTools() }.fold(
                onSuccess = { tools ->
                    tools.forEach { tool ->
                        val publicName = "${connection.id}__${tool.name}"
                        routes[publicName] = Day20Route(connection, tool)
                    }
                    statuses += Day20ServerStatus(connection.id, connection.label, true, "Соединение установлено; tools/list получен.", tools.size)
                },
                onFailure = { error -> statuses += Day20ServerStatus(connection.id, connection.label, false, error.message ?: "Не удалось подключиться.", 0) },
            )
        }
        return Day20Discovery(statuses, routes)
    }
}

data class Day20Route(val connection: Day20ServerConnection, val tool: Day20Tool)
data class Day20Discovery(val statuses: List<Day20ServerStatus>, val routes: Map<String, Day20Route>)

class Day20Agent(
    private val registry: Day20Registry = defaultRegistry(),
    private val model: String = "gpt-4.1",
    private val request: suspend (JsonObject) -> JsonObject = ::requestOpenAi,
) {
    suspend fun catalogue(unavailableServer: String? = null): Day20Catalogue = catalogueFrom(registry.discover(unavailableServer))

    suspend fun respond(prompt: String, unavailableServer: String? = null): Day20Result {
        require(prompt.isNotBlank()) { "Введите запрос." }
        val discovery = registry.discover(unavailableServer)
        val catalogue = catalogueFrom(discovery)
        val firstRequest = initialRequest(prompt, catalogue)
        var response = request(firstRequest)
        val calls = mutableListOf<Day20ToolCall>()
        repeat(12) { round ->
            val output = response["output"]?.jsonArray.orEmpty()
            val functionCalls = output.mapNotNull { it.jsonObject.takeIf { item -> item["type"]?.jsonPrimitive?.contentOrNull == "function_call" } }
            if (functionCalls.isEmpty()) return Day20Result(extractText(output), catalogue.statuses, catalogue.tools, calls, firstRequest)
            if (round == 11) error("Агент достиг лимита вызовов инструментов.")
            val previousId = response["id"]?.jsonPrimitive?.contentOrNull ?: error("API не вернул id ответа.")
            val outputs = functionCalls.map { function ->
                val name = function["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val arguments = function["arguments"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val call = execute(discovery.routes, name, arguments)
                calls += call
                buildJsonObject { put("type", "function_call_output"); put("call_id", function["call_id"]?.jsonPrimitive?.contentOrNull.orEmpty()); put("output", call.result) }
            }
            response = request(continueRequest(previousId, outputs, catalogue))
        }
        error("Агент не завершил запрос.")
    }

    private fun catalogueFrom(discovery: Day20Discovery): Day20Catalogue {
        val tools = discovery.routes.map { (publicName, route) ->
            Day20Tool(publicName, "${route.connection.label}. ${route.tool.description}", route.tool.parameters)
        }
        return Day20Catalogue(discovery.statuses, tools)
    }

    private suspend fun execute(routes: Map<String, Day20Route>, name: String, rawArguments: String): Day20ToolCall {
        val route = routes[name] ?: return Day20ToolCall(name, "Неизвестный сервер", rawArguments, "Ошибка host: инструмент отсутствует в доступном каталоге.", false)
        val arguments = runCatching { Json.parseToJsonElement(rawArguments).jsonObject }.getOrElse {
            return Day20ToolCall(name, route.connection.label, rawArguments, "Ошибка host: аргументы должны быть JSON-объектом.", false)
        }
        return runCatching { route.connection.gateway.call(route.tool.name, arguments) }.fold(
            { result -> Day20ToolCall(name, route.connection.label, rawArguments, result.text, !result.isError) },
            { error -> Day20ToolCall(name, route.connection.label, rawArguments, "Ошибка MCP ${route.connection.id}: ${error.message ?: "сервер недоступен"}", false) },
        )
    }

    private fun initialRequest(prompt: String, catalogue: Day20Catalogue) = buildJsonObject {
        put("model", model)
        put("instructions", instructions(catalogue.statuses))
        put("input", prompt)
        put("tools", openAiTools(catalogue.tools))
        put("tool_choice", "auto")
    }
    private fun continueRequest(previousId: String, outputs: List<JsonObject>, catalogue: Day20Catalogue) = buildJsonObject {
        put("model", model); put("instructions", instructions(catalogue.statuses)); put("previous_response_id", previousId); put("input", JsonArray(outputs.map { it as JsonElement })); put("tools", openAiTools(catalogue.tools)); put("tool_choice", "auto")
    }
    private fun instructions(statuses: List<Day20ServerStatus>): String {
        val unavailable = statuses.filterNot { it.available }.joinToString("; ") { "${it.label}: ${it.detail}" }
        return "Ты помощник продуктовой корзины с несколькими MCP-серверами. Для поиска используй catalog__search_groceries; для формирования и сохранения списка — pipeline__summarize_products и pipeline__save_shopping_list; для запоминания подтверждённого результата — memory__create_entities. Инструменты имеют префикс сервера, а host сам маршрутизирует их. Утверждай результат только после успешного ответа инструмента. " + if (unavailable.isBlank()) "Все зарегистрированные серверы доступны." else "Недоступные серверы: $unavailable. Не выдумывай их результат; продолжай доступными инструментами и сообщи о недоступности."
    }
    private fun openAiTools(tools: List<Day20Tool>) = buildJsonArray { tools.forEach { tool -> add(buildJsonObject { put("type", "function"); put("name", tool.name); put("description", tool.description); put("parameters", tool.parameters); put("strict", false) }) } }
    private fun extractText(output: List<JsonElement>) = output.flatMap { it.jsonObject["content"]?.jsonArray.orEmpty() }.filter { it.jsonObject["type"]?.jsonPrimitive?.contentOrNull == "output_text" }.mapNotNull { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull }.joinToString("\n").ifBlank { "Модель не вернула текстовый ответ." }

    companion object {
        private fun defaultRegistry(): Day20Registry {
            val port = System.getenv("PORT") ?: "8080"
            return Day20Registry(listOf(
                Day20ServerConnection("memory", "Внешний MCP · memory", Day20MemoryGateway()),
                Day20ServerConnection("catalog", "Собственный MCP · product-catalog", Day20HttpMcpGateway("http://127.0.0.1:$port/api/day17/mcp", "aiadvent-day20-catalog")),
                Day20ServerConnection("pipeline", "Собственный MCP · shopping-pipeline", Day20HttpMcpGateway("http://127.0.0.1:$port/api/day19/mcp", "aiadvent-day20-pipeline")),
            ))
        }
    }
}

data class Day20Catalogue(val statuses: List<Day20ServerStatus>, val tools: List<Day20Tool>)
