package day22

import day21.Day21EmbeddingClient
import day21.Day21Strategy
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Day22RagAgentTest {
    @Test
    fun `rag sends retrieved context while baseline sends only question`() = kotlinx.coroutines.runBlocking {
        val control = Day22ControlQuestions.all.first()
        val completion = FakeCompletion()
        val agent = Day22RagAgent(FakeEmbeddings(), FakeRetriever(), completion, Day22EvaluationStore(Files.createTempDirectory("day22-test")))

        val baseline = agent.answer(control.question, Day21Strategy.STRUCTURAL, useRag = false)
        val rag = agent.answer(control.question, Day21Strategy.STRUCTURAL, useRag = true)

        assertTrue(baseline.retrieved.isEmpty())
        assertEquals(control.question, completion.inputs.first())
        assertEquals(1, rag.retrieved.size)
        assertTrue(completion.inputs.last().contains(control.anchor))
        assertTrue(rag.answer.contains("replace", ignoreCase = true))
    }

    @Test
    fun `evaluation separates retrieval misses from generation misses`() = kotlinx.coroutines.runBlocking {
        val store = Day22EvaluationStore(Files.createTempDirectory("day22-evaluation"))
        val agent = Day22RagAgent(FakeEmbeddings(), FakeRetriever(missQuestionId = "agent-limit"), FakeCompletion(wrongQuestionId = "pipeline-save"), store)

        val result = agent.evaluate(Day21Strategy.STRUCTURAL)

        assertEquals(10, result.rows.size)
        assertEquals(1, result.sourceMisses)
        assertEquals(1, result.generationMisses)
        assertEquals("Не нашли нужный кусок", result.rows.single { it.question.id == "agent-limit" }.errorGroup)
        assertEquals("Нашли, но ответили неверно", result.rows.single { it.question.id == "pipeline-save" }.errorGroup)
        assertFalse(result.rows.single { it.question.id == "pipeline-save" }.withRagCorrect)
        assertTrue(store.load(Day21Strategy.STRUCTURAL) != null)
    }

    private class FakeEmbeddings : Day21EmbeddingClient {
        override suspend fun embed(texts: List<String>) = texts.map { text -> listOf((Day22ControlQuestions.all.indexOfFirst { it.question == text } + 1).toFloat()) }
    }

    private class FakeRetriever(private val missQuestionId: String? = null) : Day22Retriever {
        override fun search(strategy: Day21Strategy, query: List<Float>, limit: Int): List<Day22RetrievedChunk> {
            val control = Day22ControlQuestions.all[query.single().toInt() - 1]
            val source = if (control.id == missQuestionId) "other.kt" else control.source
            val text = if (control.id == missQuestionId) "irrelevant context" else control.anchor
            return listOf(Day22RetrievedChunk("chunk-${control.id}", source, "Title", "Section", text, 0.99))
        }
    }

    private class FakeCompletion(private val wrongQuestionId: String? = null) : Day22CompletionClient {
        val inputs = mutableListOf<String>()
        override suspend fun complete(instructions: String, input: String): String {
            inputs += input
            val control = Day22ControlQuestions.all.firstOrNull { input.contains(it.question) }
            return when {
                control == null -> "не знаю"
                input == control.question -> "не знаю"
                control.id == wrongQuestionId -> "не знаю"
                else -> control.requiredTerms.joinToString(" ")
            }
        }
    }
}
