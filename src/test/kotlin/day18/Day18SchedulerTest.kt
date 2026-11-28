package day18

import java.io.File
import java.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Day18SchedulerTest {
    @Test
    fun `MCP server registers collection persistence and history tools`() {
        val server = Day18PriceMonitorMcpServer(Day18ObservationStore(File.createTempFile("day18-tools", ".json").apply { delete() }))

        assertEquals(setOf("fetch_basket_snapshot", "save_basket_snapshot", "read_basket_history"), server.server.tools.keys)
    }

    @Test
    fun `store accumulates observations between runs`() = runBlocking {
        val file = File.createTempFile("day18", ".json").apply { delete() }
        val store = Day18ObservationStore(file)
        val now = Instant.now().toString()
        store.append(Day18Observation(now, 1, 22.50, listOf(Day18BasketItem("Oats", 6.50))))
        store.append(Day18Observation(now, 2, 24.00, listOf(Day18BasketItem("Oats", 8.00))))

        val history = store.read(1)

        assertEquals(listOf(1, 2), history.map { it.run })
        assertEquals(23.25, day18Report(history).average)
        file.delete()
    }

    @Test
    fun `scheduler calls fetch save and read through MCP then reports all observations`() = runBlocking {
        val gateway = FakeMonitorGateway()
        val scheduler = Day18Scheduler(gateway, intervalSeconds = 60)

        scheduler.runOnce()

        assertEquals(listOf("fetch_basket_snapshot", "save_basket_snapshot", "read_basket_history"), gateway.names)
        assertEquals("2026-11-28T10:00:00Z", gateway.savedArguments!!["captured_at"]!!.jsonPrimitive.content)
        assertEquals(2, scheduler.state().report.count)
        assertEquals(21.0, scheduler.state().report.average)
        assertEquals(20.0, scheduler.state().report.min)
        assertEquals(22.0, scheduler.state().report.max)
        assertTrue(scheduler.state().lastError == null)
        scheduler.stop()
    }

    private class FakeMonitorGateway : Day18MonitorGateway {
        val names = mutableListOf<String>()
        var savedArguments: JsonObject? = null
        override suspend fun call(name: String, arguments: JsonObject): Day18McpResult {
            names += name
            return when (name) {
                "fetch_basket_snapshot" -> Day18McpResult("snapshot", observation("2026-11-28T10:00:00Z", 1, 20.0), false)
                "save_basket_snapshot" -> { savedArguments = arguments; Day18McpResult("saved", buildJsonObject { put("saved", true) }, false) }
                "read_basket_history" -> Day18McpResult("history", buildJsonObject { put("observations", buildJsonArray { add(observation("2026-11-28T10:00:00Z", 1, 20.0)); add(observation("2026-11-28T10:01:00Z", 2, 22.0)) }) }, false)
                else -> error("Unexpected tool: $name")
            }
        }
        private fun observation(at: String, run: Int, total: Double) = buildJsonObject {
            put("captured_at", at); put("run", run); put("total_pln", total); put("items", buildJsonArray { add(buildJsonObject { put("name", "Oats"); put("price_pln", total) }) })
        }
    }
}
