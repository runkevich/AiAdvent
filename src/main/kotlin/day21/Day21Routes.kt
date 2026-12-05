package day21

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal fun Route.day21Routes(indexer: Day21Indexer = Day21Indexer()) {
    get("/api/day21/status") {
        val report = indexer.savedReport()
        val response = buildJsonObject {
            put("built", report != null)
            report?.let { put("report", it) }
        }
        call.respondText(response.toString(), ContentType.Application.Json)
    }

    post("/api/day21/build") {
        runCatching { indexer.build() }.fold(
            onSuccess = { report -> call.respondText(buildJsonObject { put("report", report.toJson()) }.toString(), ContentType.Application.Json) },
            onFailure = { error ->
                call.respondText(
                    buildJsonObject { put("error", (error.message ?: "Не удалось построить индексы.").take(700)) }.toString(),
                    ContentType.Application.Json,
                    HttpStatusCode.BadGateway,
                )
            },
        )
    }

    post("/api/day21/report/refresh") {
        runCatching { indexer.refreshReport() }.fold(
            onSuccess = { report -> call.respondText(buildJsonObject { put("report", report.toJson()) }.toString(), ContentType.Application.Json) },
            onFailure = { error -> call.respondText(buildJsonObject { put("error", (error.message ?: "Не удалось обновить отчёт.").take(700)) }.toString(), ContentType.Application.Json, HttpStatusCode.BadGateway) },
        )
    }
}
