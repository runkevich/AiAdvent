package day22

import day21.Day21EmbeddingClient
import day21.Day21OpenAiEmbeddingClient
import day21.Day21Strategy
import day6.requestOpenAi
import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.float
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

data class Day22RetrievedChunk(
    val chunkId: String,
    val source: String,
    val title: String,
    val section: String,
    val text: String,
    val score: Double,
)

data class Day22Answer(val answer: String, val usedRag: Boolean, val retrieved: List<Day22RetrievedChunk>)

data class Day22ControlQuestion(
    val id: String,
    val question: String,
    val expectation: String,
    val source: String,
    val anchor: String,
    val requiredTerms: List<String>,
)

data class Day22EvaluationRow(
    val question: Day22ControlQuestion,
    val sourceHit: Boolean,
    val withoutRag: Day22Answer,
    val withRag: Day22Answer,
    val withoutRagCorrect: Boolean,
    val withRagCorrect: Boolean,
    val errorGroup: String?,
)

data class Day22Evaluation(
    val strategy: Day21Strategy,
    val rows: List<Day22EvaluationRow>,
    val ragCorrect: Int,
    val sourceMisses: Int,
    val generationMisses: Int,
    val createdAt: String,
)

/** Fixed questions make the retrieval and generation outcomes comparable from run to run. */
object Day22ControlQuestions {
    val all = listOf(
        Day22ControlQuestion("memory-policy", "Какие две политики фактов определяет Day15FactPolicy?", "Названы REPLACE и REMOVE_WHEN_DONE.", "src/main/kotlin/day15/Day15MemoryStore.kt", "enum class Day15FactPolicy", listOf("replace", "remove_when_done")),
        Day22ControlQuestion("memory-complete", "Какие поля меняет Day15Agent.complete при завершении задачи?", "Рабочая память очищается, а completed становится true.", "src/main/kotlin/day15/Day15Agent.kt", "fun complete", listOf("working", "completed")),
        Day22ControlQuestion("memory-path", "В каком каталоге Day15MemoryStore хранит память?", "В results/day15/memory.", "src/main/kotlin/day15/Day15MemoryStore.kt", "results\", \"day15\", \"memory", listOf("results", "day15", "memory")),
        Day22ControlQuestion("memory-server", "Какой npm-пакет запускает внешний memory MCP-сервер в Дне 16?", "@modelcontextprotocol/server-memory.", "src/main/kotlin/day16/Day16Mcp.kt", "@modelcontextprotocol/server-memory", listOf("@modelcontextprotocol/server-memory")),
        Day22ControlQuestion("catalog-tool", "Как называется инструмент MCP-каталога продуктов и какой у него параметр ценового ограничения?", "search_groceries и max_price_pln.", "src/main/kotlin/day17/Day17CatalogMcpServer.kt", "search_groceries", listOf("search_groceries", "max_price_pln")),
        Day22ControlQuestion("scheduler-range", "Каковы минимальное и максимальное значения интервала DAY18_INTERVAL_SECONDS?", "От 5 до 3600 секунд.", "src/main/kotlin/day18/Day18Scheduler.kt", "coerceIn(5, 3_600)", listOf("5", "3600")),
        Day22ControlQuestion("pipeline-save", "Какие данные Day19PipelineAgent проверяет перед вызовом save_shopping_list?", "Непустые summary и product_names.", "src/main/kotlin/day19/Day19PipelineAgent.kt", "summaryText.isBlank() || names.isEmpty()", listOf("summary", "product_names")),
        Day22ControlQuestion("tool-namespace", "По какой схеме Day20Registry формирует публичное имя MCP-инструмента?", "serverId__toolName, то есть id сервера, два подчёркивания и имя инструмента.", "src/main/kotlin/day20/Day20Orchestrator.kt", "publicName =", listOf("__")),
        Day22ControlQuestion("agent-limit", "Сколько раундов вызова инструментов допускает Day20Agent до ошибки?", "12 раундов.", "src/main/kotlin/day20/Day20Orchestrator.kt", "repeat(12)", listOf("12")),
        Day22ControlQuestion("mcp-transport", "Какой транспорт использует Day17McpCatalogGateway для соединения с MCP-сервером?", "StreamableHttpClientTransport.", "src/main/kotlin/day17/Day17Agent.kt", "StreamableHttpClientTransport", listOf("streamablehttpclienttransport")),
    )
}

interface Day22Retriever {
    fun search(strategy: Day21Strategy, query: List<Float>, limit: Int): List<Day22RetrievedChunk>
}

/** Exact cosine scan is sufficient for the small course corpus and keeps the index portable. */
class Day22SqliteRetriever(private val root: Path = Path.of("results", "day21")) : Day22Retriever {
    override fun search(strategy: Day21Strategy, query: List<Float>, limit: Int): List<Day22RetrievedChunk> {
        val path = root.resolve("index-${strategy.id}.sqlite")
        require(Files.isRegularFile(path)) { "Индекс Дня 21 не найден. Сначала постройте оба индекса." }
        Class.forName("org.sqlite.JDBC")
        return DriverManager.getConnection("jdbc:sqlite:${path.toAbsolutePath()}").use { connection ->
            connection.prepareStatement("SELECT chunk_id, source, title, section, text, embedding_json FROM chunks").use { statement ->
                statement.executeQuery().use { rows ->
                    generateSequence {
                        if (!rows.next()) null else {
                            val vector = Json.parseToJsonElement(rows.getString("embedding_json")).jsonArray.map { it.jsonPrimitive.float }
                            Day22RetrievedChunk(rows.getString("chunk_id"), rows.getString("source"), rows.getString("title"), rows.getString("section"), rows.getString("text"), cosine(query, vector))
                        }
                    }.sortedByDescending { it.score }.take(limit).toList()
                }
            }
        }
    }

    private fun cosine(left: List<Float>, right: List<Float>): Double {
        require(left.size == right.size) { "Размерность запроса не совпадает с индексом." }
        var dot = 0.0; var leftNorm = 0.0; var rightNorm = 0.0
        left.indices.forEach { index ->
            dot += left[index] * right[index]; leftNorm += left[index] * left[index]; rightNorm += right[index] * right[index]
        }
        return if (leftNorm == 0.0 || rightNorm == 0.0) 0.0 else dot / kotlin.math.sqrt(leftNorm * rightNorm)
    }
}

interface Day22CompletionClient { suspend fun complete(instructions: String, input: String): String }

class Day22OpenAiCompletionClient(private val model: String = "gpt-4.1") : Day22CompletionClient {
    override suspend fun complete(instructions: String, input: String): String {
        val response = requestOpenAi(buildJsonObject { put("model", model); put("instructions", instructions); put("input", input); put("max_output_tokens", 500) })
        return response["output"]?.jsonArray.orEmpty().flatMap { item -> item.jsonObject["content"]?.jsonArray.orEmpty() }
            .filter { it.jsonObject["type"]?.jsonPrimitive?.contentOrNull == "output_text" }
            .mapNotNull { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull }.joinToString("\n").ifBlank { "Модель не вернула текстовый ответ." }
    }
}

class Day22EvaluationStore(private val root: Path = Path.of("results", "day22")) {
    fun save(evaluation: Day22Evaluation) {
        Files.createDirectories(root)
        Files.writeString(root.resolve("evaluation-${evaluation.strategy.id}.json"), evaluation.toJson().toString())
    }
    fun load(strategy: Day21Strategy): JsonObject? {
        val path = root.resolve("evaluation-${strategy.id}.json")
        return path.takeIf(Files::isRegularFile)?.let { Json.parseToJsonElement(Files.readString(it)).jsonObject }
    }
}

class Day22RagAgent(
    private val embeddings: Day21EmbeddingClient = Day21OpenAiEmbeddingClient(),
    private val retriever: Day22Retriever = Day22SqliteRetriever(),
    private val completion: Day22CompletionClient = Day22OpenAiCompletionClient(),
    private val evaluationStore: Day22EvaluationStore = Day22EvaluationStore(),
) {
    suspend fun answer(question: String, strategy: Day21Strategy, useRag: Boolean): Day22Answer {
        require(question.isNotBlank()) { "Введите вопрос." }
        val retrieved = if (useRag) retriever.search(strategy, embeddings.embed(listOf(question)).single(), limit = 4) else emptyList()
        val input = if (useRag) buildString {
            append("Вопрос: ").append(question).append("\n\nКонтекст из локальной базы:\n")
            retrieved.forEachIndexed { index, chunk -> append("[${index + 1}] ${chunk.source} · ${chunk.section}\n${chunk.text}\n\n") }
        } else question
        val instructions = if (useRag) {
            "Отвечай по-русски только на основе предоставленного контекста. Если ответа в нём нет, прямо скажи «не знаю». Не выдумывай детали. Ответь кратко и точно."
        } else {
            "Отвечай по-русски на вопрос без доступа к локальной базе кода. Не утверждай детали исходного кода, если не уверен. Ответь кратко."
        }
        return Day22Answer(completion.complete(instructions, input), useRag, retrieved)
    }

    suspend fun evaluate(strategy: Day21Strategy): Day22Evaluation {
        val rows = Day22ControlQuestions.all.map { control ->
            val without = answer(control.question, strategy, useRag = false)
            val with = answer(control.question, strategy, useRag = true)
            val sourceHit = with.retrieved.any { it.source == control.source && it.text.contains(control.anchor) }
            val withoutCorrect = isCorrect(without.answer, control)
            val withCorrect = isCorrect(with.answer, control)
            val error = when {
                !sourceHit -> "Не нашли нужный кусок"
                !withCorrect -> "Нашли, но ответили неверно"
                else -> null
            }
            Day22EvaluationRow(control, sourceHit, without, with, withoutCorrect, withCorrect, error)
        }
        return Day22Evaluation(
            strategy = strategy, rows = rows, ragCorrect = rows.count { it.withRagCorrect },
            sourceMisses = rows.count { !it.sourceHit }, generationMisses = rows.count { it.sourceHit && !it.withRagCorrect },
            createdAt = java.time.Instant.now().toString(),
        ).also(evaluationStore::save)
    }

    fun savedEvaluation(strategy: Day21Strategy): JsonObject? = evaluationStore.load(strategy)

    private fun isCorrect(answer: String, control: Day22ControlQuestion): Boolean {
        val normalized = answer.lowercase()
        return control.requiredTerms.all { term -> normalized.contains(term.lowercase()) }
    }
}

fun Day22Answer.toJson(): JsonObject = buildJsonObject {
    put("answer", answer); put("usedRag", usedRag)
    put("retrieved", JsonArray(retrieved.map(::retrievedJson)))
}

fun Day22Evaluation.toJson(): JsonObject = buildJsonObject {
    put("strategy", strategy.id); put("ragCorrect", ragCorrect); put("sourceMisses", sourceMisses); put("generationMisses", generationMisses); put("createdAt", createdAt)
    put("rows", JsonArray(rows.map { row -> buildJsonObject {
        put("id", row.question.id); put("question", row.question.question); put("expectation", row.question.expectation); put("source", row.question.source)
        put("sourceHit", row.sourceHit); put("withoutRag", row.withoutRag.toJson()); put("withRag", row.withRag.toJson()); put("withoutRagCorrect", row.withoutRagCorrect); put("withRagCorrect", row.withRagCorrect); row.errorGroup?.let { put("errorGroup", it) }
    } }))
}

private fun retrievedJson(chunk: Day22RetrievedChunk) = buildJsonObject {
    put("chunkId", chunk.chunkId); put("source", chunk.source); put("title", chunk.title); put("section", chunk.section); put("score", chunk.score); put("text", chunk.text)
}
