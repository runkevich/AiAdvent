package day19

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.sse.SSE
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.client.StreamableHttpClientTransport
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequest
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequestParams
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

data class Day19McpResult(val text: String, val structured: JsonObject?, val isError: Boolean)
interface Day19PipelineGateway { suspend fun call(name: String, arguments: JsonObject): Day19McpResult }

class Day19McpGateway(
    private val endpoint: String = "http://127.0.0.1:${System.getenv("PORT") ?: "8080"}/api/day19/mcp",
) : Day19PipelineGateway {
    override suspend fun call(name: String, arguments: JsonObject): Day19McpResult = withClient { client ->
        val result = client.callTool(CallToolRequest(CallToolRequestParams(name = name, arguments = arguments)))
        Day19McpResult(result.content.filterIsInstance<TextContent>().joinToString("\n") { it.text }, result.structuredContent, result.isError == true)
    }
    private suspend fun <T> withClient(block: suspend (Client) -> T): T {
        val http = HttpClient(CIO) { install(SSE) }; val transport = StreamableHttpClientTransport(http, endpoint); val client = Client(Implementation("aiadvent-day19-host", "1.0.0"))
        return try { client.connect(transport); block(client) } finally { runCatching { transport.terminateSession() }; http.close() }
    }
}

enum class Day19Scenario { NORMAL, SUMMARY_ERROR, EMPTY_SEARCH }
data class Day19Step(val name: String, val status: String, val detail: String)
data class Day19PipelineResult(val completed: Boolean, val answer: String, val stoppedAt: String?, val steps: List<Day19Step>)

/** Host-side guards make the MCP composition deterministic even when a later step is unavailable. */
class Day19PipelineAgent(private val gateway: Day19PipelineGateway = Day19McpGateway()) {
    suspend fun run(query: String, scenario: Day19Scenario = Day19Scenario.NORMAL): Day19PipelineResult {
        require(query.isNotBlank()) { "Введите потребность для поиска." }
        val steps = mutableListOf<Day19Step>()
        val searchQuery = if (scenario == Day19Scenario.EMPTY_SEARCH) "несуществующий продукт" else query
        val search = safeCall("search_products", buildJsonObject { put("query", searchQuery) })
        steps += Day19Step("search_products", if (search.isError) "error" else "success", search.text)
        if (search.isError) return stopped("search_products", "Поиск не подтвердил данные: цепочка остановлена.", steps)
        val products = search.structured?.get("products")?.jsonArray.orEmpty()
        if (products.isEmpty()) {
            steps += Day19Step("summarize_products", "skipped", "Пропущен: поиск вернул пустой результат.")
            steps += Day19Step("save_shopping_list", "skipped", "Пропущен: нет подтверждённого списка для сохранения.")
            return stopped("search_products", "Товары не найдены. Следующие инструменты не вызывались.", steps)
        }
        val summary = safeCall("summarize_products", buildJsonObject { put("products", JsonArray(products)); if (scenario == Day19Scenario.SUMMARY_ERROR) put("simulate_error", true) })
        steps += Day19Step("summarize_products", if (summary.isError) "error" else "success", summary.text)
        if (summary.isError) {
            steps += Day19Step("save_shopping_list", "skipped", "Пропущен: summary не подтвердил список.")
            return stopped("summarize_products", "Список не сформирован: сохранение не запускалось.", steps)
        }
        val summaryText = summary.structured?.get("summary")?.jsonPrimitive?.contentOrNull.orEmpty()
        val names = summary.structured?.get("product_names")?.jsonArray.orEmpty()
        if (summaryText.isBlank() || names.isEmpty()) {
            steps += Day19Step("save_shopping_list", "skipped", "Пропущен: summary вернул неполные данные.")
            return stopped("summarize_products", "Суммаризация не дала сохраняемого результата.", steps)
        }
        val saved = safeCall("save_shopping_list", buildJsonObject { put("summary", summaryText); put("product_names", JsonArray(names)) })
        steps += Day19Step("save_shopping_list", if (saved.isError) "error" else "success", saved.text)
        if (saved.isError) return stopped("save_shopping_list", "Список сформирован, но сервер не подтвердил сохранение.", steps)
        return Day19PipelineResult(true, "$summaryText ${saved.text}", null, steps)
    }

    private suspend fun safeCall(name: String, arguments: JsonObject) = runCatching { gateway.call(name, arguments) }.getOrElse { Day19McpResult("Ошибка MCP: ${it.message ?: "сервер недоступен"}", null, true) }
    private fun stopped(step: String, answer: String, steps: List<Day19Step>) = Day19PipelineResult(false, answer, step, steps)
}
