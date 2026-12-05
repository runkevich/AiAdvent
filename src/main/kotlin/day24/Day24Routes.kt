package day24

import day21.Day21Strategy
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

internal fun Route.day24Routes(agent: Day24GroundedRagAgent = Day24GroundedRagAgent()) {
    get("/api/day24/evaluation") {
        val strategy = call.request.queryParameters["strategy"].strategy()
        val saved = agent.savedEvaluation(strategy)
        call.respondText(buildJsonObject { put("available", saved != null); saved?.let { put("evaluation", it) } }.toString(), ContentType.Application.Json)
    }
    post("/api/day24/chat") {
        val body = parse(call.receiveText()); val question = body["question"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty(); val strategy = body["strategy"]?.jsonPrimitive?.contentOrNull.strategy(); val threshold = body["threshold"]?.jsonPrimitive?.doubleOrNull ?: 0.35
        if (question.isBlank() || question.length > 4_000) return@post bad(call, "Введите вопрос длиной до 4000 символов.")
        runCatching { agent.answer(question, strategy, threshold) }.fold(
            { answer -> call.respondText(answer.toJson().toString(), ContentType.Application.Json) },
            { error -> bad(call, error.message ?: "Запрос не выполнен.", HttpStatusCode.BadGateway) },
        )
    }
    post("/api/day24/evaluation") {
        val body = parse(call.receiveText()); val strategy = body["strategy"]?.jsonPrimitive?.contentOrNull.strategy(); val threshold = body["threshold"]?.jsonPrimitive?.doubleOrNull ?: 0.35
        runCatching { agent.evaluate(strategy, threshold) }.fold(
            { evaluation -> call.respondText(evaluation.toJson().toString(), ContentType.Application.Json) },
            { error -> bad(call, error.message ?: "Проверка не выполнена.", HttpStatusCode.BadGateway) },
        )
    }
}

private fun String?.strategy() = Day21Strategy.entries.firstOrNull { it.id == this } ?: Day21Strategy.STRUCTURAL
private fun parse(text: String) = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrDefault(JsonObject(emptyMap()))
private suspend fun bad(call: io.ktor.server.application.ApplicationCall, message: String, status: HttpStatusCode = HttpStatusCode.BadRequest) { call.respondText(buildJsonObject { put("error", message.take(700)) }.toString(), ContentType.Application.Json, status) }
