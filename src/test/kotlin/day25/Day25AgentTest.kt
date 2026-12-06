package day25

import day21.Day21Strategy
import day22.Day22CompletionClient
import day22.Day22RetrievedChunk
import day23.Day23Match
import day23.Day23SearchMode
import day23.Day23SearchResult
import day23.Day23SearchSettings
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Day25AgentTest {
    @Test
    fun `chat restores question persists memory and keeps verified sources`() = runBlocking {
        val temp = Files.createTempDirectory("day25-test")
        val chunk = Day22RetrievedChunk("c1", "src/main/kotlin/day15/Day15Agent.kt", "Day15Agent", "complete", "fun complete(id: String): Day15MemoryState", 0.9)
        val agent = Day25Agent(
            contextualizer = object : Day25Contextualizer {
                override suspend fun restore(message: String, history: List<Day25Message>, memory: Day25TaskMemory) = Day25Context("Что делает Day15Agent после завершения задачи?", listOf("не терять рабочие факты"), listOf("обсуждаем Day15Agent"))
            },
            search = object : Day25Search {
                override suspend fun search(query: String, strategy: Day21Strategy, mode: Day23SearchMode, settings: Day23SearchSettings) = Day23SearchResult(mode, strategy, query, query, settings, 1, 1, listOf(Day23Match(chunk, 0.9)))
            },
            completion = object : Day22CompletionClient {
                override suspend fun complete(instructions: String, input: String) = """{"answer":"Рабочая память очищается.","citations":[{"chunk_id":"c1","quote":"fun complete(id: String): Day15MemoryState"}]}"""
            },
            store = Day25ConversationStore(temp),
        )

        val first = agent.chat(null, "Разбираем Day15Agent. Цель: понять жизненный цикл.", Day21Strategy.STRUCTURAL, Day23SearchMode.HYBRID, Day23SearchSettings())
        val second = agent.chat(first.conversation.id, "А что происходит после завершения?", Day21Strategy.STRUCTURAL, Day23SearchMode.HYBRID, Day23SearchSettings())

        assertEquals("Разбираем Day15Agent. Цель: понять жизненный цикл.", second.conversation.memory.goal)
        assertTrue(second.restoredQuery.contains("Day15Agent"))
        assertTrue(second.citations.single().verified)
        assertFalse(second.abstained)
        assertTrue(second.answer.contains("Источники:"))
        assertEquals(4, agent.conversation(first.conversation.id)?.messages?.size)
        assertTrue(agent.conversation(first.conversation.id)?.memory?.constraints?.contains("не терять рабочие факты") == true)
    }

    @Test
    fun `built in evaluation has two scenarios with five indirect questions each`() {
        assertEquals(2, Day25Scenarios.all.size)
        assertTrue(Day25Scenarios.all.all { it.questions.size == 5 })
        assertEquals(15, Day25Scenarios.all.first().questions.size * 2 + 5)
    }
}
