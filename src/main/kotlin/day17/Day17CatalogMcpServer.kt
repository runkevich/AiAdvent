package day17

import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

data class GroceryProduct(
    val id: String,
    val name: String,
    val category: String,
    val pricePln: Double,
    val inStock: Boolean,
    val tags: Set<String>,
)

/** A predictable mock API which Day 17's MCP server wraps. */
object Day17CatalogApi {
    private val products = listOf(
        GroceryProduct("oats", "Płatki owsiane", "śniadanie", 6.49, true, setOf("śniadanie", "wegańskie", "owsianka", "завтрак", "веганский")),
        GroceryProduct("oat-milk", "Napój owsiany", "nabiał roślinny", 9.99, true, setOf("śniadanie", "wegańskie", "mleko", "завтрак", "веганский", "молоко")),
        GroceryProduct("bananas", "Banany", "owoce", 7.50, true, setOf("śniadanie", "owoce", "wegańskie", "завтрак", "фрукты", "веганский")),
        GroceryProduct("pasta", "Makaron pełnoziarnisty", "makarony", 8.99, true, setOf("obiad", "makaron", "wegańskie", "ужин", "макароны", "веганский")),
        GroceryProduct("tomato-sauce", "Sos pomidorowy", "przetwory", 7.29, true, setOf("obiad", "makaron", "wegańskie", "ужин", "макароны", "веганский")),
        GroceryProduct("mozzarella", "Mozzarella", "nabiał", 10.99, false, setOf("obiad", "makaron", "mleczne", "ужин", "макароны", "молочное")),
        GroceryProduct("lentils", "Czerwona soczewica", "strączki", 6.99, true, setOf("obiad", "wegańskie", "białko", "ужин", "веганский", "белок")),
    )

    fun search(query: String, maxPricePln: Double?): List<GroceryProduct> {
        val words = query.lowercase().split(Regex("\\s+")).filter { it.length >= 2 }
        return products.filter { product ->
            (words.isEmpty() || words.all { word -> product.name.lowercase().contains(word) || product.category.lowercase().contains(word) || product.tags.any { it.contains(word) } }) &&
                (maxPricePln == null || product.pricePln <= maxPricePln)
        }
    }
}

/**
 * Our Day 17 MCP server. It owns the catalogue API and exposes only its declared tool contract.
 * The LLM does not call this class directly: the host connects using a regular MCP client.
 */
class Day17CatalogMcpServer {
    val server = Server(
        serverInfo = Implementation(name = "aiadvent-product-catalog", version = "1.0.0"),
        options = ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools(listChanged = false))),
    ).apply {
        addTool(
            name = "search_groceries",
            description = "Ищет доступные продукты в mock-каталоге для продуктовой корзины. Возвращает название, категорию, цену в PLN и наличие.",
            inputSchema = ToolSchema(
                properties = buildJsonObject {
                    put("query", buildJsonObject { put("type", "string"); put("description", "Потребность или продукт, например: завтрак, макароны, веганское") })
                    put("max_price_pln", buildJsonObject { put("type", "number"); put("description", "Необязательная максимальная цена одного товара в PLN") })
                },
                required = listOf("query"),
            ),
        ) { request ->
            val arguments = request.arguments ?: JsonObject(emptyMap())
            val query = arguments["query"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
            if (query.isBlank()) return@addTool CallToolResult(content = listOf(TextContent("Ошибка: параметр query обязателен.")), isError = true)
            val maxPrice = arguments["max_price_pln"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()
            val found = Day17CatalogApi.search(query, maxPrice)
            val structured = buildJsonObject {
                put("query", query)
                maxPrice?.let { put("max_price_pln", it) }
                put("items", JsonArray(found.map(::productJson)))
            }
            val text = if (found.isEmpty()) "В каталоге нет доступных товаров для «$query»." else found.joinToString("\n") { product ->
                "${product.name} — ${"%.2f".format(java.util.Locale.US, product.pricePln)} PLN, ${product.category}, в наличии"
            }
            CallToolResult(content = listOf(TextContent(text)), structuredContent = structured)
        }
    }

    private fun productJson(product: GroceryProduct) = buildJsonObject {
        put("id", product.id); put("name", product.name); put("category", product.category); put("price_pln", product.pricePln); put("in_stock", product.inStock)
        put("tags", buildJsonArray { product.tags.sorted().forEach { add(JsonPrimitive(it)) } })
    }
}
