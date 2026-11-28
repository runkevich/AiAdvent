package day16

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

internal fun Route.day16Routes(agent: Day16Agent = Day16Agent()) {
    get("/api/day16/tools") {
        runCatching { agent.availableTools() }.fold(
            { tools -> call.respondText(JsonArray(tools.map(::toolJson)).toString(), ContentType.Application.Json) },
            { error -> failure(call, error.message ?: "Не удалось подключиться к MCP-серверу.") },
        )
    }
    post("/api/day16/chat") {
        val message = runCatching { Json.parseToJsonElement(call.receiveText()).jsonObject["message"]?.jsonPrimitive?.contentOrNull?.trim() }.getOrNull()
        if (message.isNullOrBlank() || message.length > 4_000) return@post failure(call, "Введите сообщение длиной до 4000 символов.")
        runCatching { agent.respond(message) }.fold(
            { result ->
                val body = buildJsonObject {
                    put("answer", result.answer)
                    put("tools", JsonArray(result.availableTools.map(::toolJson)))
                    put("toolCalls", JsonArray(result.toolCalls.map { call -> buildJsonObject {
                        put("name", call.name); put("source", call.source); put("arguments", call.arguments); put("result", call.result); put("succeeded", call.succeeded)
                    } }))
                    put("modelRequest", result.modelRequest)
                }
                call.respondText(body.toString(), ContentType.Application.Json)
            },
            { error -> failure(call, error.message ?: "Не удалось выполнить запрос агента.", HttpStatusCode.BadGateway) },
        )
    }
}

private fun toolJson(tool: Day16CatalogTool) = buildJsonObject {
    put("name", tool.name); put("source", tool.source); put("description", tool.description); put("parameters", tool.parameters)
}

private suspend fun failure(call: io.ktor.server.application.ApplicationCall, message: String, status: HttpStatusCode = HttpStatusCode.BadGateway) {
    call.respondText(buildJsonObject { put("error", message.take(700)) }.toString(), ContentType.Application.Json, status)
}
