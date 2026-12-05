package day23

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
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

internal fun Route.day23Routes(service: Day23SearchService = Day23SearchService()) {
    get("/api/day23/evaluation") {
        val strategy = call.request.queryParameters["strategy"].strategy()
        val saved = service.savedEvaluation(strategy)
        call.respondText(buildJsonObject { put("available", saved != null); saved?.let { put("evaluation", it) } }.toString(), ContentType.Application.Json)
    }
    post("/api/day23/search") {
        val body = parse(call.receiveText()); val question = body["question"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (question.isBlank() || question.length > 4_000) return@post bad(call, "Введите вопрос длиной до 4000 символов.")
        val strategy = body["strategy"]?.jsonPrimitive?.contentOrNull.strategy()
        val mode = body["mode"]?.jsonPrimitive?.contentOrNull.mode()
        val settings = settings(body)
        runCatching { service.search(question, strategy, mode, settings) }.fold(
            { result -> call.respondText(result.toJson().toString(), ContentType.Application.Json) },
            { error -> bad(call, error.message ?: "Поиск не выполнен.", HttpStatusCode.BadGateway) },
        )
    }
    post("/api/day23/evaluation") {
        val body = parse(call.receiveText()); val strategy = body["strategy"]?.jsonPrimitive?.contentOrNull.strategy(); val settings = settings(body)
        runCatching { service.evaluate(strategy, settings) }.fold(
            { evaluation -> call.respondText(evaluation.toJson().toString(), ContentType.Application.Json) },
            { error -> bad(call, error.message ?: "Сравнение не выполнено.", HttpStatusCode.BadGateway) },
        )
    }
    post("/api/day23/evaluation/all") {
        val settings = settings(parse(call.receiveText()))
        runCatching { Day21Strategy.entries.map { service.evaluate(it, settings) } }.fold(
            { evaluations -> call.respondText(buildJsonObject { put("evaluations", kotlinx.serialization.json.JsonArray(evaluations.map { it.toJson() })) }.toString(), ContentType.Application.Json) },
            { error -> bad(call, error.message ?: "Сравнение индексов не выполнено.", HttpStatusCode.BadGateway) },
        )
    }
}

private fun settings(body: JsonObject): Day23SearchSettings = runCatching {
    Day23SearchSettings(body["candidateK"]?.jsonPrimitive?.intOrNull ?: 8, body["resultK"]?.jsonPrimitive?.intOrNull ?: 4, body["threshold"]?.jsonPrimitive?.doubleOrNull ?: 0.35)
}.getOrElse { Day23SearchSettings() }
private fun String?.strategy() = Day21Strategy.entries.firstOrNull { it.id == this } ?: Day21Strategy.STRUCTURAL
private fun String?.mode() = Day23SearchMode.entries.firstOrNull { it.id == this } ?: Day23SearchMode.VECTOR
private fun parse(text: String) = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrDefault(JsonObject(emptyMap()))
private suspend fun bad(call: io.ktor.server.application.ApplicationCall, message: String, status: HttpStatusCode = HttpStatusCode.BadRequest) { call.respondText(buildJsonObject { put("error", message.take(700)) }.toString(), ContentType.Application.Json, status) }
