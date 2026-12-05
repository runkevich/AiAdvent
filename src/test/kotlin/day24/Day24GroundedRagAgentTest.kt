package day24

import day21.Day21Strategy
import day22.Day22CompletionClient
import day22.Day22ControlQuestions
import day22.Day22RetrievedChunk
import day23.Day23Match
import day23.Day23SearchMode
import day23.Day23SearchResult
import day23.Day23SearchSettings
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Day24GroundedRagAgentTest {
    @Test
    fun `answer includes verified citation and derived source`() = kotlinx.coroutines.runBlocking {
        val agent = Day24GroundedRagAgent(FakeSearch(), FakeCompletion(), Day24EvaluationStore(Files.createTempDirectory("day24-test")))
        val result = agent.answer(Day22ControlQuestions.all.first().question, Day21Strategy.STRUCTURAL)

        assertFalse(result.abstained)
        assertEquals(1, result.sources.size)
        assertEquals("chunk-memory-policy", result.sources.single().chunkId)
        assertTrue(result.citations.single().verified)
        assertEquals(0, result.invalidCitationCount)
    }

    @Test
    fun `fabricated quote is rejected and traps require abstention`() = kotlinx.coroutines.runBlocking {
        val agent = Day24GroundedRagAgent(FakeSearch(), FakeCompletion(invalidQuote = true), Day24EvaluationStore(Files.createTempDirectory("day24-invalid")))
        val invalid = agent.answer(Day22ControlQuestions.all.first().question, Day21Strategy.FIXED)
        val evaluation = Day24GroundedRagAgent(FakeSearch(), FakeCompletion(), Day24EvaluationStore(Files.createTempDirectory("day24-eval"))).evaluate(Day21Strategy.STRUCTURAL)

        assertTrue(invalid.abstained)
        assertEquals(1, invalid.invalidCitationCount)
        assertEquals(10, evaluation.controlsWithSources)
        assertEquals(10, evaluation.controlsWithCitations)
        assertEquals(10, evaluation.semanticallySupported)
        assertEquals(5, evaluation.trapAbstentions)
        assertEquals(0, evaluation.trapHallucinations)
    }

    private class FakeSearch : Day24SearchProvider {
        override suspend fun search(question: String, strategy: Day21Strategy, threshold: Double): Day23SearchResult {
            val control = Day22ControlQuestions.all.firstOrNull { it.question == question }
            val matches = if (control == null) emptyList() else {
                val text = "${control.anchor} ${control.requiredTerms.joinToString(" ")}"
                val chunk = Day22RetrievedChunk("chunk-${control.id}", control.source, "Title", "Section", text, 0.9)
                listOf(Day23Match(chunk, 0.9, vectorRank = 1))
            }
            return Day23SearchResult(Day23SearchMode.FILTERED, strategy, question, question, Day23SearchSettings(threshold = threshold), 1, matches.size, matches)
        }
    }

    private class FakeCompletion(private val invalidQuote: Boolean = false) : Day22CompletionClient {
        override suspend fun complete(instructions: String, input: String): String {
            val control = Day22ControlQuestions.all.firstOrNull { input.contains(it.question) } ?: return "{\"answer\":\"Не знаю: нет контекста\",\"citations\":[]}"
            val id = "chunk-${control.id}"
            val quote = if (invalidQuote) "invented quote" else "${control.anchor} ${control.requiredTerms.joinToString(" ")}"
            val safeQuote = quote.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
            return "{\"answer\":\"${control.requiredTerms.joinToString(" ")}\",\"citations\":[{\"chunk_id\":\"$id\",\"quote\":\"$safeQuote\"}]}"
        }
    }
}
