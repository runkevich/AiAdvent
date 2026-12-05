package day23

import day21.Day21EmbeddingClient
import day21.Day21Strategy
import day22.Day22ControlQuestions
import day22.Day22RetrievedChunk
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class Day23SearchServiceTest {
    @Test
    fun `threshold removes low similarity noise and hybrid records both ranks`() = kotlinx.coroutines.runBlocking {
        val service = service()
        val question = Day22ControlQuestions.all.first().question

        val filtered = service.search(question, Day21Strategy.STRUCTURAL, Day23SearchMode.FILTERED, Day23SearchSettings(candidateK = 8, resultK = 4, threshold = 0.5))
        val hybrid = service.search(question, Day21Strategy.STRUCTURAL, Day23SearchMode.HYBRID)

        assertEquals(2, filtered.candidatesBefore)
        assertEquals(1, filtered.matches.size)
        assertEquals("relevant", filtered.matches.single().chunk.chunkId)
        assertNotNull(hybrid.matches.first { it.chunk.chunkId == "relevant" }.vectorRank)
        assertNotNull(hybrid.matches.first { it.chunk.chunkId == "relevant" }.lexicalRank)
    }

    @Test
    fun `query rewrite changes the embedding query and evaluation compares all modes`() = kotlinx.coroutines.runBlocking {
        val embeddings = FakeEmbeddings(); val service = service(embeddings)
        val question = Day22ControlQuestions.all[1].question

        val rewritten = service.search(question, Day21Strategy.FIXED, Day23SearchMode.REWRITTEN)
        val evaluation = service.evaluate(Day21Strategy.STRUCTURAL)

        assertEquals("exact: $question", rewritten.queryUsed)
        assertTrue(embeddings.texts.contains("exact: $question"))
        assertEquals(4, evaluation.summaries.size)
        assertTrue(evaluation.summaries.all { it.hits == 10 })
        val vectorNoise = evaluation.summaries.single { it.mode == Day23SearchMode.VECTOR }.noisyChunks
        val filteredNoise = evaluation.summaries.single { it.mode == Day23SearchMode.FILTERED }.noisyChunks
        assertTrue(filteredNoise < vectorNoise)
    }

    private fun service(embeddings: FakeEmbeddings = FakeEmbeddings()) = Day23SearchService(
        embeddings = embeddings, index = FakeIndex(), rewriter = object : Day23QueryRewriter { override suspend fun rewrite(question: String) = "exact: $question" },
        store = Day23EvaluationStore(Files.createTempDirectory("day23-test")),
    )

    private class FakeEmbeddings : Day21EmbeddingClient {
        val texts = mutableListOf<String>()
        override suspend fun embed(texts: List<String>): List<List<Float>> = texts.map { text ->
            this.texts += text
            val original = text.removePrefix("exact: ")
            listOf((Day22ControlQuestions.all.indexOfFirst { it.question == original } + 1).toFloat())
        }
    }

    private class FakeIndex : Day23Index {
        override fun vector(strategy: Day21Strategy, query: List<Float>, limit: Int): List<Day22RetrievedChunk> {
            val control = Day22ControlQuestions.all[query.single().toInt() - 1]
            return listOf(
                Day22RetrievedChunk("relevant", control.source, "Title", "Section", control.anchor, 0.91),
                Day22RetrievedChunk("noise", "other.kt", "Other", "Other", "unrelated", 0.22),
            )
        }
        override fun lexical(strategy: Day21Strategy, query: String, limit: Int): List<Day22RetrievedChunk> {
            val control = Day22ControlQuestions.all.first { query.contains(it.question) || query.contains(it.question.removeSuffix("?")) }
            return listOf(Day22RetrievedChunk("relevant", control.source, "Title", "Section", control.anchor, 2.0))
        }
    }
}
