package day22

import day21.Day21Strategy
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

internal fun Route.day22Routes(agent: Day22RagAgent = Day22RagAgent()) {
    get("/api/day22/questions") {
        call.respondText(JsonArray(Day22ControlQuestions.all.map { question -> buildJsonObject {
            put("id", question.id); put("question", question.question); put("expectation", question.expectation); put("source", question.source)
        } }).toString(), ContentType.Application.Json)
    }
    get("/api/day22/evaluation") {
        val strategy = call.request.queryParameters["strategy"].toStrategy()
        val evaluation = agent.savedEvaluation(strategy)
        call.respondText(buildJsonObject { put("available", evaluation != null); evaluation?.let { put("evaluation", it) } }.toString(), ContentType.Application.Json)
    }
    post("/api/day22/chat") {
        val body = parse(call.receiveText())
        val question = body["question"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val strategy = body["strategy"]?.jsonPrimitive?.contentOrNull.toStrategy()
        val useRag = body["useRag"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() ?: true
        if (question.isBlank() || question.length > 4_000) return@post fail(call, "Введите вопрос длиной до 4000 символов.")
        runCatching { agent.answer(question, strategy, useRag) }.fold(
            { answer -> call.respondText(answer.toJson().toString(), ContentType.Application.Json) },
            { error -> fail(call, error.message ?: "Запрос не выполнен.", HttpStatusCode.BadGateway) },
        )
    }
    post("/api/day22/evaluation") {
        val strategy = parse(call.receiveText())["strategy"]?.jsonPrimitive?.contentOrNull.toStrategy()
        runCatching { agent.evaluate(strategy) }.fold(
            { evaluation -> call.respondText(evaluation.toJson().toString(), ContentType.Application.Json) },
            { error -> fail(call, error.message ?: "Контрольный прогон не выполнен.", HttpStatusCode.BadGateway) },
        )
    }
}

private fun String?.toStrategy() = Day21Strategy.entries.firstOrNull { it.id == this } ?: Day21Strategy.STRUCTURAL
private fun parse(text: String) = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrDefault(kotlinx.serialization.json.JsonObject(emptyMap()))
private suspend fun fail(call: io.ktor.server.application.ApplicationCall, message: String, status: HttpStatusCode = HttpStatusCode.BadRequest) {
    call.respondText(buildJsonObject { put("error", message.take(700)) }.toString(), ContentType.Application.Json, status)
}
