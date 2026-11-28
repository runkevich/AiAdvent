package day18

import io.ktor.http.ContentType
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal fun Route.day18Routes(scheduler: Day18Scheduler, store: Day18ObservationStore) {
    get("/api/day18/status") {
        val state = scheduler.state()
        val observations = store.read(24)
        call.respondText(buildJsonObject {
            put("running", state.running); put("successfulRuns", state.successfulRuns); put("failedRuns", state.failedRuns); state.lastRunAt?.let { put("lastRunAt", it) }; state.lastError?.let { put("lastError", it) }
            put("report", reportJson(state.report)); put("observations", JsonArray(observations.map(::observationJson)))
        }.toString(), ContentType.Application.Json)
    }
}

private fun reportJson(report: Day18Report) = buildJsonObject { put("count", report.count); report.latest?.let { put("latest", it) }; report.min?.let { put("min", it) }; report.max?.let { put("max", it) }; report.average?.let { put("average", it) } }
private fun observationJson(value: Day18Observation) = buildJsonObject { put("capturedAt", value.capturedAt); put("run", value.run); put("totalPln", value.totalPln); put("items", JsonArray(value.items.map { item -> buildJsonObject { put("name", item.name); put("pricePln", item.pricePln) } })) }
