package day19

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

internal fun Route.day19Routes(agent: Day19PipelineAgent = Day19PipelineAgent()) {
    post("/api/day19/run") {
        val body = runCatching { Json.parseToJsonElement(call.receiveText()).jsonObject }.getOrElse { return@post respondError(call, "Нужен JSON-запрос.") }
        val query = body["query"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val scenario = body["scenario"]?.jsonPrimitive?.contentOrNull?.let { runCatching { Day19Scenario.valueOf(it) }.getOrNull() } ?: Day19Scenario.NORMAL
        runCatching { agent.run(query, scenario) }.fold(
            { result -> call.respondText(buildJsonObject { put("completed", result.completed); put("answer", result.answer); result.stoppedAt?.let { put("stoppedAt", it) }; put("steps", JsonArray(result.steps.map { step -> buildJsonObject { put("name", step.name); put("status", step.status); put("detail", step.detail) } })) }.toString(), ContentType.Application.Json) },
            { error -> respondError(call, error.message ?: "Не удалось выполнить пайплайн.", HttpStatusCode.BadGateway) },
        )
    }
}
private suspend fun respondError(call: io.ktor.server.application.ApplicationCall, message: String, status: HttpStatusCode = HttpStatusCode.BadRequest) { call.respondText(buildJsonObject { put("error", message.take(700)) }.toString(), ContentType.Application.Json, status) }
