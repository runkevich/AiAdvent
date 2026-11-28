package day18

import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

@Serializable data class Day18BasketItem(val name: String, val pricePln: Double)
@Serializable data class Day18Observation(val capturedAt: String, val run: Int, val totalPln: Double, val items: List<Day18BasketItem>)
data class Day18Report(val count: Int, val latest: Double?, val min: Double?, val max: Double?, val average: Double?)

/** A small deterministic stand-in for a price-provider API. Each fetch is a new external snapshot. */
object Day18PriceApi {
    private val run = AtomicInteger(0)
    fun fetchSnapshot(): Day18Observation {
        val sequence = run.incrementAndGet()
        val offset = when (sequence % 4) { 1 -> -0.25; 2 -> 0.0; 3 -> 0.35; else -> 0.15 }
        val items = listOf(
            Day18BasketItem("Płatki owsiane", 6.49 + offset),
            Day18BasketItem("Napój owsiany", 9.99 + offset),
            Day18BasketItem("Banany", 7.50 + offset),
        )
        return Day18Observation(Instant.now().toString(), sequence, items.sumOf { it.pricePln }, items)
    }
}

class Day18ObservationStore(private val file: File = File(System.getProperty("user.dir"), "data/day18-observations.json")) {
    private val lock = Mutex()
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }

    suspend fun append(observation: Day18Observation) = lock.withLock {
        val next = readUnsafe() + observation
        file.parentFile.mkdirs()
        file.writeText(json.encodeToString(next))
        next.size
    }

    suspend fun read(hours: Int = 24): List<Day18Observation> = lock.withLock {
        val threshold = Instant.now().minusSeconds(hours.coerceIn(1, 24 * 365).toLong() * 3_600)
        readUnsafe().filter { runCatching { Instant.parse(it.capturedAt) }.getOrNull()?.isAfter(threshold) ?: false }
    }

    private fun readUnsafe(): List<Day18Observation> = if (!file.exists()) emptyList() else runCatching { json.decodeFromString<List<Day18Observation>>(file.readText()) }.getOrDefault(emptyList())
}

fun day18Report(observations: List<Day18Observation>): Day18Report = Day18Report(
    count = observations.size,
    latest = observations.lastOrNull()?.totalPln,
    min = observations.minOfOrNull { it.totalPln },
    max = observations.maxOfOrNull { it.totalPln },
    average = observations.takeIf { it.isNotEmpty() }?.map { it.totalPln }?.average(),
)

/** Our Day 18 MCP server exposes collection, persistence and history as independent tools. */
class Day18PriceMonitorMcpServer(private val store: Day18ObservationStore) {
    val server = Server(
        serverInfo = Implementation("aiadvent-price-monitor", "1.0.0"),
        options = ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools(listChanged = false))),
    ).apply {
        addTool("fetch_basket_snapshot", "Получает актуальный снимок цен продуктовой корзины из mock API.", ToolSchema()) {
            val snapshot = Day18PriceApi.fetchSnapshot()
            CallToolResult(content = listOf(TextContent("Снимок #${snapshot.run}: ${format(snapshot.totalPln)} PLN.")), structuredContent = observationJson(snapshot))
        }
        addTool(
            "save_basket_snapshot",
            "Сохраняет снимок цен в JSON-хранилище. Возвращает число накопленных наблюдений.",
            ToolSchema(properties = observationProperties(), required = listOf("captured_at", "run", "total_pln", "items")),
        ) { request ->
            val observation = runCatching { parseObservation(request.arguments ?: JsonObject(emptyMap())) }.getOrElse {
                return@addTool CallToolResult(content = listOf(TextContent("Ошибка сохранения: ${it.message}")), isError = true)
            }
            val count = store.append(observation)
            CallToolResult(content = listOf(TextContent("Снимок #${observation.run} сохранён. Всего наблюдений: $count.")), structuredContent = buildJsonObject { put("saved", true); put("count", count) })
        }
        addTool(
            "read_basket_history",
            "Читает все накопленные снимки корзины за указанный период. Используйте результат для отчёта, а не только последний снимок.",
            ToolSchema(properties = buildJsonObject { put("hours", buildJsonObject { put("type", "integer"); put("description", "Период в часах, от 1 до 8760. По умолчанию 24") }) }),
        ) { request ->
            val hours = request.arguments?.get("hours")?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 24
            val observations = store.read(hours)
            CallToolResult(
                content = listOf(TextContent("Прочитано наблюдений: ${observations.size}.")),
                structuredContent = buildJsonObject { put("hours", hours); put("observations", JsonArray(observations.map(::observationJson))) },
            )
        }
    }

    private fun observationProperties() = buildJsonObject {
        put("captured_at", buildJsonObject { put("type", "string") }); put("run", buildJsonObject { put("type", "integer") }); put("total_pln", buildJsonObject { put("type", "number") }); put("items", buildJsonObject { put("type", "array") })
    }

    private fun parseObservation(value: JsonObject): Day18Observation {
        val capturedAt = value["captured_at"]?.jsonPrimitive?.contentOrNull ?: error("captured_at обязателен")
        val run = value["run"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: error("run обязателен")
        val total = value["total_pln"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull() ?: error("total_pln обязателен")
        val items = value["items"]?.jsonArray?.map { item -> Day18BasketItem(item.jsonObject["name"]?.jsonPrimitive?.contentOrNull ?: error("name обязателен"), item.jsonObject["price_pln"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull() ?: error("price_pln обязателен")) } ?: error("items обязательны")
        return Day18Observation(capturedAt, run, total, items)
    }

    private fun observationJson(value: Day18Observation) = buildJsonObject {
        put("captured_at", value.capturedAt); put("run", value.run); put("total_pln", value.totalPln); put("items", buildJsonArray { value.items.forEach { item -> add(buildJsonObject { put("name", item.name); put("price_pln", item.pricePln) }) } })
    }
    private fun format(value: Double) = "%.2f".format(java.util.Locale.US, value)
}
