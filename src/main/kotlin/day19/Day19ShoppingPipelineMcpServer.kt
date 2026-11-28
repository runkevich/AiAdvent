package day19

import day17.Day17CatalogApi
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
import java.util.UUID

@Serializable data class Day19List(val id: String, val createdAt: String, val summary: String, val productNames: List<String>)

class Day19ListStore(private val file: File = File(System.getProperty("user.dir"), "data/day19-shopping-lists.json")) {
    private val lock = Mutex()
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }
    suspend fun save(summary: String, productNames: List<String>): Day19List = lock.withLock {
        val next = Day19List(UUID.randomUUID().toString().take(8), Instant.now().toString(), summary, productNames)
        val all = loadUnsafe() + next
        file.parentFile.mkdirs(); file.writeText(json.encodeToString(all)); next
    }
    private fun loadUnsafe(): List<Day19List> = if (!file.exists()) emptyList() else runCatching { json.decodeFromString<List<Day19List>>(file.readText()) }.getOrDefault(emptyList())
}

/** Three composable tools on one MCP server: search → summarize → save. */
class Day19ShoppingPipelineMcpServer(private val store: Day19ListStore) {
    val server = Server(
        serverInfo = Implementation("aiadvent-shopping-pipeline", "1.0.0"),
        options = ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools(listChanged = false))),
    ).apply {
        addTool(
            name = "search_products",
            description = "Ищет доступные продукты для запроса в каталоге продуктовой корзины.",
            inputSchema = ToolSchema(properties = buildJsonObject { put("query", schema("string", "Потребность, например: веганский завтрак или макароны")) }, required = listOf("query")),
        ) { request ->
            val query = request.arguments?.get("query")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (query.isBlank()) return@addTool toolError("query обязателен")
            val products = Day17CatalogApi.search(query, null).filter { it.inStock }
            val structured = buildJsonObject { put("query", query); put("products", JsonArray(products.map(::productJson))) }
            val text = if (products.isEmpty()) "Подходящих доступных товаров не найдено." else "Найдено товаров: ${products.size}."
            CallToolResult(content = listOf(TextContent(text)), structuredContent = structured)
        }
        addTool(
            name = "summarize_products",
            description = "Формирует краткий список покупок из найденных товаров. Не вызывайте без непустого результата поиска.",
            inputSchema = ToolSchema(properties = buildJsonObject {
                put("products", buildJsonObject { put("type", "array") })
                put("simulate_error", schema("boolean", "Только для теста отказа второго шага"))
            }, required = listOf("products")),
        ) { request ->
            val arguments = request.arguments ?: JsonObject(emptyMap())
            if (arguments["simulate_error"]?.jsonPrimitive?.contentOrNull == "true") return@addTool toolError("Симуляция ошибки: summary-сервис недоступен.")
            val products = arguments["products"]?.jsonArray.orEmpty()
            if (products.isEmpty()) return@addTool toolError("Нельзя сформировать список: поиск вернул пустой результат.")
            val names = products.mapNotNull { it.jsonObject["name"]?.jsonPrimitive?.contentOrNull }
            if (names.isEmpty()) return@addTool toolError("В результате поиска нет названий продуктов.")
            val total = products.sumOf { it.jsonObject["price_pln"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull() ?: 0.0 }
            val summary = "Купить: ${names.joinToString(", ")}. Ориентировочная сумма: ${"%.2f".format(java.util.Locale.US, total)} PLN."
            CallToolResult(content = listOf(TextContent(summary)), structuredContent = buildJsonObject { put("summary", summary); put("product_names", JsonArray(names.map(::JsonPrimitive))) })
        }
        addTool(
            name = "save_shopping_list",
            description = "Сохраняет подтверждённый список покупок в JSON-архив.",
            inputSchema = ToolSchema(properties = buildJsonObject { put("summary", schema("string", "Текст подтверждённого списка")); put("product_names", buildJsonObject { put("type", "array") }) }, required = listOf("summary", "product_names")),
        ) { request ->
            val arguments = request.arguments ?: JsonObject(emptyMap())
            val summary = arguments["summary"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val names = arguments["product_names"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
            if (summary.isBlank() || names.isEmpty()) return@addTool toolError("summary и product_names обязательны для сохранения.")
            val saved = store.save(summary, names)
            CallToolResult(content = listOf(TextContent("Список ${saved.id} сохранён.")), structuredContent = buildJsonObject { put("id", saved.id); put("saved", true) })
        }
    }

    private fun schema(type: String, description: String) = buildJsonObject { put("type", type); put("description", description) }
    private fun toolError(message: String) = CallToolResult(content = listOf(TextContent("Ошибка: $message")), isError = true)
    private fun productJson(product: day17.GroceryProduct) = buildJsonObject { put("name", product.name); put("price_pln", product.pricePln); put("category", product.category) }
}
