package day17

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

internal fun Route.day17Routes(agent: Day17Agent = Day17Agent()) {
    get("/api/day17/tools") {
        runCatching { agent.tools() }.fold(
            { tools -> call.respondText(JsonArray(tools.map(::toolJson)).toString(), ContentType.Application.Json) },
            { error -> error(call, error.message ?: "Не удалось получить каталог MCP-сервера.") },
        )
    }
    post("/api/day17/chat") {
        val message = runCatching { Json.parseToJsonElement(call.receiveText()).jsonObject["message"]?.jsonPrimitive?.contentOrNull?.trim() }.getOrNull()
        if (message.isNullOrBlank() || message.length > 4_000) return@post error(call, "Введите запрос длиной до 4000 символов.", HttpStatusCode.BadRequest)
        runCatching { agent.respond(message) }.fold(
            { result -> call.respondText(buildJsonObject {
                put("answer", result.answer); put("tools", JsonArray(result.tools.map(::toolJson))); put("calls", JsonArray(result.calls.map { call -> buildJsonObject { put("name", call.name); put("arguments", call.arguments); put("result", call.result); put("succeeded", call.succeeded) } }))
            }.toString(), ContentType.Application.Json) },
            { failure -> error(call, failure.message ?: "Агент не смог выполнить запрос.", HttpStatusCode.BadGateway) },
        )
    }
}

private fun toolJson(tool: Day17Tool) = buildJsonObject { put("name", tool.name); put("description", tool.description); put("parameters", tool.parameters) }
private suspend fun error(call: io.ktor.server.application.ApplicationCall, message: String, status: HttpStatusCode = HttpStatusCode.BadGateway) { call.respondText(buildJsonObject { put("error", message.take(700)) }.toString(), ContentType.Application.Json, status) }
