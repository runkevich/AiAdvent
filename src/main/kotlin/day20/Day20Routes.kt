package day20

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

internal fun Route.day20Routes(agent: Day20Agent = Day20Agent()) {
    get("/api/day20/catalogue") {
        val unavailable = call.request.queryParameters["unavailable"]?.takeIf { it in setOf("memory", "catalog", "pipeline") }
        runCatching { agent.catalogue(unavailable) }.fold(
            { catalogue -> call.respondText(catalogueJson(catalogue).toString(), ContentType.Application.Json) },
            { error -> failure(call, error.message ?: "Не удалось получить каталог серверов.") },
        )
    }
    post("/api/day20/chat") {
        val body = runCatching { Json.parseToJsonElement(call.receiveText()).jsonObject }.getOrElse { return@post failure(call, "Нужен JSON-запрос.", HttpStatusCode.BadRequest) }
        val prompt = body["message"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val unavailable = body["unavailable"]?.jsonPrimitive?.contentOrNull?.takeIf { it in setOf("memory", "catalog", "pipeline") }
        if (prompt.isBlank() || prompt.length > 4_000) return@post failure(call, "Введите сообщение длиной до 4000 символов.", HttpStatusCode.BadRequest)
        runCatching { agent.respond(prompt, unavailable) }.fold(
            { result -> call.respondText(buildJsonObject {
                put("answer", result.answer); put("catalogue", catalogueJson(Day20Catalogue(result.statuses, result.tools)))
                put("calls", JsonArray(result.calls.map { call -> buildJsonObject { put("name", call.name); put("server", call.server); put("arguments", call.arguments); put("result", call.result); put("succeeded", call.succeeded) } }))
                put("modelRequest", result.modelRequest)
            }.toString(), ContentType.Application.Json) },
            { error -> failure(call, error.message ?: "Не удалось выполнить оркестрацию.", HttpStatusCode.BadGateway) },
        )
    }
}

private fun catalogueJson(catalogue: Day20Catalogue) = buildJsonObject {
    put("servers", JsonArray(catalogue.statuses.map { status -> buildJsonObject { put("id", status.id); put("label", status.label); put("available", status.available); put("detail", status.detail); put("toolCount", status.toolCount) } }))
    put("tools", JsonArray(catalogue.tools.map { tool -> buildJsonObject { put("name", tool.name); put("description", tool.description); put("parameters", tool.parameters) } }))
}
private suspend fun failure(call: io.ktor.server.application.ApplicationCall, message: String, status: HttpStatusCode = HttpStatusCode.BadGateway) { call.respondText(buildJsonObject { put("error", message.take(700)) }.toString(), ContentType.Application.Json, status) }
