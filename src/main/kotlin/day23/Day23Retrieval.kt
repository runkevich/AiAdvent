package day23

import day21.Day21EmbeddingClient
import day21.Day21OpenAiEmbeddingClient
import day21.Day21Strategy
import day22.Day22CompletionClient
import day22.Day22ControlQuestion
import day22.Day22ControlQuestions
import day22.Day22OpenAiCompletionClient
import day22.Day22RetrievedChunk
import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.float
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

enum class Day23SearchMode(val id: String, val label: String) {
    VECTOR("vector", "Только вектор"),
    FILTERED("filtered", "Вектор + порог"),
    HYBRID("hybrid", "Вектор + лексический"),
    REWRITTEN("rewritten", "Query rewrite + вектор"),
}

data class Day23SearchSettings(val candidateK: Int = 8, val resultK: Int = 4, val threshold: Double = 0.35) {
    init { require(candidateK in 1..20); require(resultK in 1..candidateK); require(threshold in -1.0..1.0) }
}

data class Day23Match(
    val chunk: Day22RetrievedChunk,
    val score: Double,
    val vectorRank: Int? = null,
    val lexicalRank: Int? = null,
)

data class Day23SearchResult(
    val mode: Day23SearchMode,
    val strategy: Day21Strategy,
    val originalQuery: String,
    val queryUsed: String,
    val settings: Day23SearchSettings,
    val candidatesBefore: Int,
    val candidatesAfter: Int,
    val matches: List<Day23Match>,
)

data class Day23EvaluationRow(val question: Day22ControlQuestion, val sourceHit: Boolean, val noisyChunks: Int, val result: Day23SearchResult)
data class Day23ModeSummary(val mode: Day23SearchMode, val hits: Int, val noisyChunks: Int, val rows: List<Day23EvaluationRow>)
data class Day23Evaluation(val strategy: Day21Strategy, val settings: Day23SearchSettings, val summaries: List<Day23ModeSummary>, val createdAt: String)

interface Day23Index {
    fun vector(strategy: Day21Strategy, query: List<Float>, limit: Int): List<Day22RetrievedChunk>
    fun lexical(strategy: Day21Strategy, query: String, limit: Int): List<Day22RetrievedChunk>
}

/** The Day 21 SQLite files already contain both vectors and the FTS5 table needed for hybrid retrieval. */
class Day23SqliteIndex(private val root: Path = Path.of("results", "day21")) : Day23Index {
    override fun vector(strategy: Day21Strategy, query: List<Float>, limit: Int): List<Day22RetrievedChunk> {
        val path = path(strategy); Class.forName("org.sqlite.JDBC")
        return DriverManager.getConnection("jdbc:sqlite:${path.toAbsolutePath()}").use { connection ->
            connection.prepareStatement("SELECT chunk_id, source, title, section, text, embedding_json FROM chunks").use { statement ->
                statement.executeQuery().use { rows ->
                    val chunks = mutableListOf<Day22RetrievedChunk>()
                    while (rows.next()) {
                        val vector = Json.parseToJsonElement(rows.getString("embedding_json")).jsonArray.map { it.jsonPrimitive.float }
                        chunks += Day22RetrievedChunk(rows.getString("chunk_id"), rows.getString("source"), rows.getString("title"), rows.getString("section"), rows.getString("text"), cosine(query, vector))
                    }
                    chunks.sortedByDescending { it.score }.take(limit)
                }
            }
        }
    }

    override fun lexical(strategy: Day21Strategy, query: String, limit: Int): List<Day22RetrievedChunk> {
        val path = path(strategy); val ftsQuery = lexicalQuery(query)
        if (ftsQuery.isBlank()) return emptyList()
        Class.forName("org.sqlite.JDBC")
        return DriverManager.getConnection("jdbc:sqlite:${path.toAbsolutePath()}").use { connection ->
            connection.prepareStatement("SELECT c.chunk_id, c.source, c.title, c.section, c.text, bm25(chunks_fts) AS score FROM chunks_fts JOIN chunks c ON c.chunk_id = chunks_fts.chunk_id WHERE chunks_fts MATCH ? ORDER BY score LIMIT ?").use { statement ->
                statement.setString(1, ftsQuery); statement.setInt(2, limit)
                statement.executeQuery().use { rows -> rowsToChunks(rows, scoreColumn = "score", invertFtsScore = true) }
            }
        }
    }

    private fun rowsToChunks(rows: java.sql.ResultSet, scoreColumn: String? = null, invertFtsScore: Boolean = false): List<Day22RetrievedChunk> {
        val chunks = mutableListOf<Day22RetrievedChunk>()
        while (rows.next()) {
            val rawScore = scoreColumn?.let(rows::getDouble) ?: 0.0
            chunks += Day22RetrievedChunk(rows.getString("chunk_id"), rows.getString("source"), rows.getString("title"), rows.getString("section"), rows.getString("text"), if (invertFtsScore) -rawScore else rawScore)
        }
        return chunks
    }

    private fun path(strategy: Day21Strategy): Path {
        val path = root.resolve("index-${strategy.id}.sqlite")
        require(Files.isRegularFile(path)) { "Индекс Дня 21 не найден. Сначала постройте оба индекса." }
        return path
    }

    private fun lexicalQuery(query: String): String = Regex("[\\p{L}\\p{N}_@.]+")
        .findAll(query).map { it.value.replace("\"", "") }.filter { it.length > 1 }.joinToString(" OR ") { "\"$it\"" }

    private fun cosine(left: List<Float>, right: List<Float>): Double {
        require(left.size == right.size) { "Размерность запроса не совпадает с индексом." }
        var dot = 0.0; var leftNorm = 0.0; var rightNorm = 0.0
        left.indices.forEach { index -> dot += left[index] * right[index]; leftNorm += left[index] * left[index]; rightNorm += right[index] * right[index] }
        return if (leftNorm == 0.0 || rightNorm == 0.0) 0.0 else dot / kotlin.math.sqrt(leftNorm * rightNorm)
    }
}

interface Day23QueryRewriter { suspend fun rewrite(question: String): String }

class Day23OpenAiQueryRewriter(private val completion: Day22CompletionClient = Day22OpenAiCompletionClient()) : Day23QueryRewriter {
    override suspend fun rewrite(question: String): String = completion.complete(
        "Перепиши вопрос пользователя в короткий поисковый запрос для поиска по Kotlin-коду. Сохрани точные имена классов, функций, переменных, версий и ошибок. Верни только запрос без пояснений.",
        question,
    ).trim().ifBlank { question }
}

class Day23EvaluationStore(private val root: Path = Path.of("results", "day23")) {
    fun save(evaluation: Day23Evaluation) { Files.createDirectories(root); Files.writeString(root.resolve("evaluation-${evaluation.strategy.id}.json"), evaluation.toJson().toString()) }
    fun load(strategy: Day21Strategy): JsonObject? {
        val path = root.resolve("evaluation-${strategy.id}.json")
        return path.takeIf(Files::isRegularFile)?.let { Json.parseToJsonElement(Files.readString(it)).jsonObject }
    }
}

class Day23SearchService(
    private val embeddings: Day21EmbeddingClient = Day21OpenAiEmbeddingClient(),
    private val index: Day23Index = Day23SqliteIndex(),
    private val rewriter: Day23QueryRewriter = Day23OpenAiQueryRewriter(),
    private val store: Day23EvaluationStore = Day23EvaluationStore(),
) {
    suspend fun search(question: String, strategy: Day21Strategy, mode: Day23SearchMode, settings: Day23SearchSettings = Day23SearchSettings()): Day23SearchResult {
        require(question.isNotBlank()) { "Введите вопрос." }
        val queryUsed = if (mode == Day23SearchMode.REWRITTEN) rewriter.rewrite(question) else question
        val vector = index.vector(strategy, embeddings.embed(listOf(queryUsed)).single(), settings.candidateK)
        return when (mode) {
            Day23SearchMode.VECTOR, Day23SearchMode.REWRITTEN -> result(mode, strategy, question, queryUsed, settings, vector.size, vector.size, vector.take(settings.resultK).mapIndexed { rank, chunk -> Day23Match(chunk, chunk.score, vectorRank = rank + 1) })
            Day23SearchMode.FILTERED -> {
                val filtered = vector.filter { it.score >= settings.threshold }.take(settings.resultK)
                result(mode, strategy, question, queryUsed, settings, vector.size, filtered.size, filtered.mapIndexed { rank, chunk -> Day23Match(chunk, chunk.score, vectorRank = rank + 1) })
            }
            Day23SearchMode.HYBRID -> hybrid(question, strategy, queryUsed, settings, vector)
        }
    }

    suspend fun evaluate(strategy: Day21Strategy, settings: Day23SearchSettings = Day23SearchSettings()): Day23Evaluation {
        val summaries = Day23SearchMode.entries.map { mode ->
            val rows = Day22ControlQuestions.all.map { control ->
                val result = search(control.question, strategy, mode, settings)
                val hit = result.matches.any { it.chunk.source == control.source && it.chunk.text.contains(control.anchor) }
                Day23EvaluationRow(control, hit, result.matches.count { !it.chunk.text.contains(control.anchor) }, result)
            }
            Day23ModeSummary(mode, rows.count { it.sourceHit }, rows.sumOf { it.noisyChunks }, rows)
        }
        return Day23Evaluation(strategy, settings, summaries, java.time.Instant.now().toString()).also(store::save)
    }

    fun savedEvaluation(strategy: Day21Strategy): JsonObject? = store.load(strategy)

    private fun hybrid(question: String, strategy: Day21Strategy, queryUsed: String, settings: Day23SearchSettings, vector: List<Day22RetrievedChunk>): Day23SearchResult {
        val lexical = index.lexical(strategy, queryUsed, settings.candidateK)
        val ranked = linkedMapOf<String, Day23Match>()
        vector.forEachIndexed { rank, chunk -> ranked[chunk.chunkId] = Day23Match(chunk, 1.0 / (60 + rank + 1), vectorRank = rank + 1) }
        lexical.forEachIndexed { rank, chunk ->
            val previous = ranked[chunk.chunkId]
            ranked[chunk.chunkId] = Day23Match(previous?.chunk ?: chunk, (previous?.score ?: 0.0) + 1.0 / (60 + rank + 1), previous?.vectorRank, rank + 1)
        }
        val merged = ranked.values.sortedByDescending { it.score }.take(settings.resultK)
        return result(Day23SearchMode.HYBRID, strategy, question, queryUsed, settings, ranked.size, merged.size, merged)
    }

    private fun result(mode: Day23SearchMode, strategy: Day21Strategy, original: String, used: String, settings: Day23SearchSettings, before: Int, after: Int, matches: List<Day23Match>) =
        Day23SearchResult(mode, strategy, original, used, settings, before, after, matches)
}

fun Day23SearchResult.toJson(): JsonObject = buildJsonObject {
    put("mode", mode.id); put("strategy", strategy.id); put("originalQuery", originalQuery); put("queryUsed", queryUsed); put("candidatesBefore", candidatesBefore); put("candidatesAfter", candidatesAfter)
    put("settings", buildJsonObject { put("candidateK", settings.candidateK); put("resultK", settings.resultK); put("threshold", settings.threshold) })
    put("matches", JsonArray(matches.map { match -> buildJsonObject {
        put("chunkId", match.chunk.chunkId); put("source", match.chunk.source); put("title", match.chunk.title); put("section", match.chunk.section); put("text", match.chunk.text); put("score", match.score)
        match.vectorRank?.let { put("vectorRank", it) }; match.lexicalRank?.let { put("lexicalRank", it) }
    } }))
}

fun Day23Evaluation.toJson(): JsonObject = buildJsonObject {
    put("strategy", strategy.id); put("createdAt", createdAt); put("settings", buildJsonObject { put("candidateK", settings.candidateK); put("resultK", settings.resultK); put("threshold", settings.threshold) })
    put("summaries", JsonArray(summaries.map { summary -> buildJsonObject {
        put("mode", summary.mode.id); put("label", summary.mode.label); put("hits", summary.hits); put("noisyChunks", summary.noisyChunks)
        put("rows", JsonArray(summary.rows.map { row -> buildJsonObject {
            put("id", row.question.id); put("question", row.question.question); put("source", row.question.source); put("sourceHit", row.sourceHit); put("noisyChunks", row.noisyChunks); put("queryUsed", row.result.queryUsed)
        } }))
    } }))
}
