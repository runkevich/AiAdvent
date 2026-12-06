package day25

import day21.Day21Strategy
import day23.Day23SearchMode
import day23.Day23SearchSettings
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import io.ktor.server.routing.get
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

internal fun Route.day25Routes(agent: Day25Agent = Day25Agent()) {
    get("/api/day25/chat/{conversationId}") {
        val conversation = call.parameters["conversationId"]?.let { runCatching { agent.conversation(it) }.getOrNull() }
        if (conversation == null) call.respondText("""{"error":"Диалог не найден."}""", ContentType.Application.Json, HttpStatusCode.NotFound)
        else call.respondText(conversation.toJson().toString(), ContentType.Application.Json)
    }
    post("/api/day25/chat") {
        val body = parse(call.receiveText())
        val message = body["message"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val conversationId = body["conversationId"]?.jsonPrimitive?.contentOrNull?.takeIf(String::isNotBlank)
        if (message.isBlank() || message.length > 4_000) return@post error(call, "Введите сообщение длиной до 4000 символов.", HttpStatusCode.BadRequest)
        runCatching { agent.chat(conversationId, message, body["strategy"].strategy(), body["mode"].mode(), body.settings()) }.fold(
            { turn -> call.respondText(turn.toJson().toString(), ContentType.Application.Json) },
            { failure -> error(call, failure.message ?: "Чат не смог обработать сообщение.", HttpStatusCode.BadGateway) },
        )
    }
    post("/api/day25/evaluation") {
        val body = parse(call.receiveText())
        runCatching { agent.evaluate(body["strategy"].strategy(), body["mode"].mode(), body.settings()) }.fold(
            { evaluation -> call.respondText(evaluation.toJson().toString(), ContentType.Application.Json) },
            { failure -> error(call, failure.message ?: "Сценарии не удалось выполнить.", HttpStatusCode.BadGateway) },
        )
    }
}

private fun JsonElement?.strategy() = Day21Strategy.entries.firstOrNull { it.id == this?.jsonPrimitive?.contentOrNull } ?: Day21Strategy.STRUCTURAL
private fun JsonElement?.mode() = Day23SearchMode.entries.firstOrNull { it.id == this?.jsonPrimitive?.contentOrNull } ?: Day23SearchMode.HYBRID
private fun JsonObject.settings(): Day23SearchSettings = runCatching {
    val candidateK = this["candidateK"]?.jsonPrimitive?.intOrNull ?: 8
    val resultK = this["resultK"]?.jsonPrimitive?.intOrNull ?: 4
    val threshold = this["threshold"]?.jsonPrimitive?.doubleOrNull ?: 0.35
    Day23SearchSettings(candidateK, resultK, threshold)
}.getOrElse { Day23SearchSettings() }
private fun parse(raw: String) = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrDefault(JsonObject(emptyMap()))
private suspend fun error(call: io.ktor.server.application.ApplicationCall, message: String, status: HttpStatusCode) {
    call.respondText(buildJsonObject { put("error", message.take(700)) }.toString(), ContentType.Application.Json, status)
}
