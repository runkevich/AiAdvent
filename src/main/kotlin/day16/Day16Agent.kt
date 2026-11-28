package day16

import day6.Day6Tools
import day6.requestOpenAi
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

data class Day16ToolCall(val name: String, val source: String, val arguments: String, val result: String, val succeeded: Boolean)
data class Day16AgentResult(
    val answer: String,
    val toolCalls: List<Day16ToolCall>,
    val modelRequest: JsonObject,
    val availableTools: List<Day16CatalogTool>,
)
data class Day16CatalogTool(val name: String, val source: String, val description: String, val parameters: JsonObject)

/**
 * Day 6's tool loop, expanded with a runtime MCP catalogue. The model proposes a call;
 * this host owns routing and treats only a successful tool result as confirmed information.
 */
class Day16Agent(
    private val mcp: Day16McpGateway = Day16MemoryMcpGateway(),
    private val model: String = "gpt-4.1",
    private val request: suspend (JsonObject) -> JsonObject = ::requestOpenAi,
    private val maxToolRounds: Int = 8,
) {
    suspend fun availableTools(): List<Day16CatalogTool> = catalog()

    suspend fun respond(prompt: String): Day16AgentResult {
        require(prompt.isNotBlank()) { "Введите сообщение." }
        val tools = catalog()
        val firstRequest = buildRequest(prompt, tools)
        var response = request(firstRequest)
        val calls = mutableListOf<Day16ToolCall>()

        repeat(maxToolRounds + 1) { round ->
            val output = response["output"]?.jsonArray.orEmpty()
            val functionCalls = output.mapNotNull { item ->
                item.jsonObject.takeIf { it["type"]?.jsonPrimitive?.contentOrNull == "function_call" }
            }
            if (functionCalls.isEmpty()) return Day16AgentResult(extractText(output), calls, firstRequest, tools)
            if (round == maxToolRounds) error("Агент достиг лимита вызовов инструментов ($maxToolRounds), но ответ не завершён.")

            val previousId = response["id"]?.jsonPrimitive?.contentOrNull
                ?: error("API не вернул id ответа для продолжения цикла инструментов.")
            val outputs = functionCalls.map { call ->
                val name = call["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val arguments = call["arguments"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val execution = execute(name, arguments)
                calls += execution.call
                buildJsonObject {
                    put("type", "function_call_output")
                    put("call_id", call["call_id"]?.jsonPrimitive?.contentOrNull.orEmpty())
                    put("output", execution.call.result)
                }
            }
            response = request(buildContinueRequest(previousId, outputs, tools))
        }
        error("Агент не смог завершить ответ.")
    }

    private suspend fun catalog(): List<Day16CatalogTool> = localTools() + mcp.listTools().map { tool ->
        Day16CatalogTool(
            name = "mcp_memory__${tool.name}",
            source = "MCP · memory",
            description = "Внешний MCP-инструмент memory. ${tool.description}",
            parameters = tool.inputSchema,
        )
    }

    private fun localTools(): List<Day16CatalogTool> = Day6Tools.schemas.map { schema ->
        val source = schema.jsonObject
        Day16CatalogTool(
            name = "local_${source["name"]!!.jsonPrimitive.content}",
            source = "Локальный · День 6",
            description = "Локальный инструмент из Дня 6. ${source["description"]!!.jsonPrimitive.content}",
            parameters = source["parameters"]!!.jsonObject,
        )
    }

    private suspend fun execute(name: String, arguments: String): Execution {
        val args = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(arguments).jsonObject }.getOrElse {
            return Execution(Day16ToolCall(name, "Не определён", arguments, "Ошибка инструмента: аргументы должны быть JSON-объектом.", false))
        }
        return when {
            name.startsWith("local_") -> {
                val localName = name.removePrefix("local_")
                runCatching { Day6Tools.execute(localName, arguments) }.fold(
                    { value -> Execution(Day16ToolCall(name, "Локальный · День 6", arguments, value, true)) },
                    { error -> Execution(Day16ToolCall(name, "Локальный · День 6", arguments, "Ошибка инструмента: ${error.message ?: "не удалось выполнить"}", false)) },
                )
            }
            name.startsWith("mcp_memory__") -> {
                val mcpName = name.removePrefix("mcp_memory__")
                runCatching { mcp.callTool(mcpName, args) }.fold(
                    { value -> Execution(Day16ToolCall(name, "MCP · memory", arguments, value.text, !value.isError)) },
                    { error -> Execution(Day16ToolCall(name, "MCP · memory", arguments, "Ошибка MCP-инструмента: ${error.message ?: "сервер недоступен"}", false)) },
                )
            }
            else -> Execution(Day16ToolCall(name, "Не определён", arguments, "Ошибка инструмента: имя не входит в каталог host.", false))
        }
    }

    private fun buildRequest(prompt: String, tools: List<Day16CatalogTool>) = buildJsonObject {
        put("model", model)
        put("instructions", "Ты русскоязычный помощник продуктовой корзины. Модель предлагает вызовы, но host подтверждает факты только результатами инструментов. Не утверждай, что память обновлена, расчёт выполнен или действие совершено, пока не получишь успешный результат инструмента. Инструменты с local_ выполняются в приложении Дня 6; инструменты с mcp_memory__ выполняются внешним MCP-сервером memory.")
        put("input", prompt)
        put("tools", openAiTools(tools))
        put("tool_choice", "auto")
    }

    private fun buildContinueRequest(previousId: String, outputs: List<JsonObject>, tools: List<Day16CatalogTool>) = buildJsonObject {
        put("model", model)
        put("instructions", "Подтверждай действия только успешными результатами инструментов. При ошибке прямо сообщи, что факт не подтверждён.")
        put("previous_response_id", previousId)
        put("input", JsonArray(outputs.map { it as JsonElement }))
        put("tools", openAiTools(tools))
        put("tool_choice", "auto")
    }

    private fun openAiTools(tools: List<Day16CatalogTool>) = buildJsonArray {
        tools.forEach { tool -> add(buildJsonObject {
            put("type", "function"); put("name", tool.name); put("description", tool.description); put("parameters", tool.parameters)
            // Local schemas were authored with strict mode in Day 6. A discovered MCP schema can
            // intentionally expose optional fields, so the host preserves it without tightening it.
            put("strict", tool.name.startsWith("local_"))
        }) }
    }

    private fun extractText(output: List<JsonElement>): String = output
        .flatMap { item -> item.jsonObject["content"]?.jsonArray.orEmpty() }
        .filter { it.jsonObject["type"]?.jsonPrimitive?.contentOrNull == "output_text" }
        .mapNotNull { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull }
        .joinToString("\n")
        .ifBlank { "Модель не вернула текстовый ответ." }

    private data class Execution(val call: Day16ToolCall)
}
