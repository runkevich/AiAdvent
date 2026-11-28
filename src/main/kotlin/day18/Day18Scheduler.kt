package day18

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.sse.SSE
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.client.StreamableHttpClientTransport
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequest
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequestParams
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.time.Instant
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

data class Day18McpResult(val text: String, val structured: JsonObject?, val isError: Boolean)

interface Day18MonitorGateway {
    suspend fun call(name: String, arguments: JsonObject = JsonObject(emptyMap())): Day18McpResult
}

/** The scheduler uses this client for every operation; it never reaches into the store directly. */
class Day18McpGateway(
    private val endpoint: String = "http://127.0.0.1:${System.getenv("PORT") ?: "8080"}/api/day18/mcp",
) : Day18MonitorGateway {
    override suspend fun call(name: String, arguments: JsonObject): Day18McpResult = withClient { client ->
        val result = client.callTool(CallToolRequest(CallToolRequestParams(name = name, arguments = arguments)))
        val text = result.content.filterIsInstance<TextContent>().joinToString("\n") { it.text }
        Day18McpResult(text.ifBlank { result.structuredContent?.toString().orEmpty() }, result.structuredContent, result.isError == true)
    }

    private suspend fun <T> withClient(block: suspend (Client) -> T): T {
        val http = HttpClient(CIO) { install(SSE) }
        val transport = StreamableHttpClientTransport(http, endpoint)
        val client = Client(Implementation("aiadvent-day18-scheduler", "1.0.0"))
        return try { client.connect(transport); block(client) } finally { runCatching { transport.terminateSession() }; http.close() }
    }
}

data class Day18SchedulerState(
    val running: Boolean = false,
    val successfulRuns: Int = 0,
    val failedRuns: Int = 0,
    val lastRunAt: String? = null,
    val lastError: String? = null,
    val report: Day18Report = Day18Report(0, null, null, null, null),
)

class Day18Scheduler(
    private val gateway: Day18MonitorGateway,
    private val intervalSeconds: Long = (System.getenv("DAY18_INTERVAL_SECONDS")?.toLongOrNull() ?: 60L).coerceIn(5, 3_600),
    private val executor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { runnable -> Thread(runnable, "day18-price-monitor").apply { isDaemon = true } },
) {
    @Volatile private var state = Day18SchedulerState()
    fun state(): Day18SchedulerState = state

    fun start() {
        if (state.running) return
        state = state.copy(running = true)
        executor.scheduleWithFixedDelay({ runBlocking { runOnce() } }, 3, intervalSeconds, TimeUnit.SECONDS)
    }

    suspend fun runOnce() {
        try {
            val fetched = gateway.call("fetch_basket_snapshot")
            require(!fetched.isError) { fetched.text.ifBlank { "fetch_basket_snapshot вернул ошибку" } }
            val snapshot = fetched.structured ?: error("fetch_basket_snapshot не вернул структурированные данные")
            val saved = gateway.call("save_basket_snapshot", snapshot)
            require(!saved.isError) { saved.text.ifBlank { "save_basket_snapshot вернул ошибку" } }
            val history = gateway.call("read_basket_history", buildJsonObject { put("hours", 24) })
            require(!history.isError) { history.text.ifBlank { "read_basket_history вернул ошибку" } }
            val observations = history.structured?.get("observations")?.jsonArray?.map(::observationFromJson)
                ?: error("read_basket_history не вернул observations")
            state = state.copy(successfulRuns = state.successfulRuns + 1, lastRunAt = Instant.now().toString(), lastError = null, report = day18Report(observations))
        } catch (error: Throwable) {
            state = state.copy(failedRuns = state.failedRuns + 1, lastRunAt = Instant.now().toString(), lastError = error.message ?: "Неизвестная ошибка планировщика")
        }
    }

    fun stop() { executor.shutdownNow(); state = state.copy(running = false) }
}

private fun observationFromJson(value: kotlinx.serialization.json.JsonElement): Day18Observation {
    val objectValue = value.jsonObject
    val items = objectValue["items"]?.jsonArray?.map { item ->
        val product = item.jsonObject
        Day18BasketItem(product["name"]?.jsonPrimitive?.contentOrNull ?: error("У товара нет name"), product["price_pln"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull() ?: error("У товара нет price_pln"))
    } ?: emptyList()
    return Day18Observation(
        objectValue["captured_at"]?.jsonPrimitive?.contentOrNull ?: error("У наблюдения нет captured_at"),
        objectValue["run"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: error("У наблюдения нет run"),
        objectValue["total_pln"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull() ?: error("У наблюдения нет total_pln"),
        items,
    )
}
