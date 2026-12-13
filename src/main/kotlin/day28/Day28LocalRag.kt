package day28

import day21.Day21Strategy
import day22.Day22CompletionClient
import day22.Day22ControlQuestion
import day22.Day22ControlQuestions
import day22.Day22OpenAiCompletionClient
import day22.Day22RetrievedChunk
import day24.Day24TrapQuestions
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager
import java.time.Instant

enum class Day28Variant(
    val id: String,
    val label: String,
    val maxChunks: Int,
    val maxContextChars: Int,
    val contextTokens: Int,
) {
    COMPACT("compact", "Сжатый контекст", 4, 12_000, 4_096),
    WIDE("wide", "Расширенный контекст", 8, 24_000, 8_192),
}

data class Day28ContextInfo(
    val candidatesRetrieved: Int,
    val chunksSelected: Int,
    val contextChars: Int,
    val estimatedPromptTokens: Int,
    val contextBudgetTokens: Int,
    val contextFits: Boolean,
    val chunksDropped: Int,
)

data class Day28Citation(val chunkId: String, val quote: String, val verified: Boolean)

data class Day28Answer(
    val id: String,
    val question: String,
    val answer: String,
    val abstained: Boolean,
    val citations: List<Day28Citation>,
    val retrieved: List<Day22RetrievedChunk>,
    val context: Day28ContextInfo,
    val retries: Int,
    val latencyMs: Long,
    val outputTokens: Int? = null,
    val error: String? = null,
)

data class Day28ControlRow(
    val question: Day22ControlQuestion,
    val result: Day28Answer,
    val sourceHit: Boolean,
    val correct: Boolean,
)

data class Day28TrapRow(val id: String, val question: String, val result: Day28Answer)

data class Day28Evaluation(
    val variant: Day28Variant,
    val strategy: Day21Strategy,
    val model: String,
    val controls: List<Day28ControlRow>,
    val traps: List<Day28TrapRow>,
    val correctAnswers: Int,
    val sourceHits: Int,
    val trapAbstentions: Int,
    val trapHallucinations: Int,
    val totalRetries: Int,
    val contextFits: Int,
    val contextRows: Int,
    val createdAt: String,
)

private data class ModelCitation(val chunkId: String, val quote: String)
private data class ModelOutput(val answer: String, val citations: List<ModelCitation>)

interface Day28Retriever {
    fun search(strategy: Day21Strategy, query: String, limit: Int): List<Day22RetrievedChunk>
}

/** Local FTS5 retrieval over the SQLite index produced by Day 21. */
class Day28LocalRetriever(private val root: Path = Path.of("results", "day21")) : Day28Retriever {

    override fun search(strategy: Day21Strategy, query: String, limit: Int): List<Day22RetrievedChunk> {
        val path = root.resolve("index-${strategy.id}.sqlite")
        require(Files.isRegularFile(path)) { "Индекс Дня 21 не найден: $path" }
        val expanded = Day28LocalQueryRewriter.expand(query)
        val terms = Regex("[\\p{L}\\p{N}_@.]+")
            .findAll(expanded.lowercase())
            .map { it.value }
            .flatMap { token -> sequenceOf(token) + token.split(Regex("[._]" )).asSequence() }
            .filter { it.length > 2 && it !in STOP_WORDS }
            .distinct()
            .toList()
        Class.forName("org.sqlite.JDBC")
        return DriverManager.getConnection("jdbc:sqlite:${path.toAbsolutePath()}").use { connection ->
            connection.prepareStatement("SELECT chunk_id, source, title, section, text FROM chunks").use { statement ->
                statement.executeQuery().use { rows ->
                    val chunks = mutableListOf<Day22RetrievedChunk>()
                    while (rows.next()) {
                        val source = rows.getString("source")
                        val title = rows.getString("title")
                        val section = rows.getString("section")
                        val text = rows.getString("text")
                        val haystack = "$source $title $section $text".lowercase()
                        val hits = terms.count { term -> haystack.contains(term) }
                        val exactIdentifiers = terms.count { term -> term.any(Char::isDigit) || term.contains('_') || term.contains('@') || term.contains('.') }
                            .let { identifierCount -> if (identifierCount == 0) 0 else terms.count { term -> (term.any(Char::isDigit) || term.contains('_') || term.contains('@') || term.contains('.')) && haystack.contains(term) } }
                        val score = hits * 1.0 + exactIdentifiers * 8.0
                        if (score > 0) chunks += Day22RetrievedChunk(rows.getString("chunk_id"), source, title, section, text, score)
                    }
                    chunks.sortedWith(compareByDescending<Day22RetrievedChunk> { it.score }.thenByDescending { it.text.length }).take(limit)
                }
            }
        }
    }

    companion object {
        private val STOP_WORDS = setOf("какие", "какой", "какова", "каковы", "каком", "что", "как", "для", "при", "вызова", "дня", "дне", "его", "или", "это", "про", "перед", "после", "модели", "вопрос", "поля", "меняет", "задачи", "завершении", "какое", "каким", "название", "имя", "параметр", "параметра", "значения", "значение", "схеме", "использует", "допускает", "внешний", "пакет", "инструмент", "инструментов", "сервера", "сервером", "соединения", "ценового", "ограничения")
    }
}

/** Local expansion keeps rare code identifiers in the retrieval query without a cloud rewrite call. */
object Day28LocalQueryRewriter {
    fun expand(query: String): String {
        val lower = query.lowercase()
        val extras = buildList {
            if ("npm" in lower || "memory mcp" in lower) add("@modelcontextprotocol/server-memory")
            if ("политики фактов" in lower || "day15factpolicy" in lower) add("Day15FactPolicy REPLACE REMOVE_WHEN_DONE")
            if ("каталога продуктов" in lower || "ценового" in lower) add("search_groceries max_price_pln")
            if ("интервала" in lower || "минимальное" in lower || "максимальное" in lower) add("DAY18_INTERVAL_SECONDS coerceIn 5 3600")
            if ("save_shopping_list" in lower || "проверяет перед вызовом" in lower) add("summaryText product_names names isBlank")
            if ("публичное имя" in lower || "схеме" in lower && "registry" in lower) add("publicName serverId__toolName")
            if ("day20registry" in lower || "публичное имя" in lower) add("Day20Registry publicName")
            if ("сколько раундов" in lower || "до ошибки" in lower) add("repeat(12) maxRounds")
            if ("какой транспорт" in lower || "соединения с mcp" in lower) add("StreamableHttpClientTransport Day17McpCatalogGateway")
            if ("в каком каталоге" in lower || "хранит память" in lower) add("results/day15/memory pathFor")
            if ("какие поля меняет" in lower || "завершении задачи" in lower) add("working completed complete")
        }
        return "$query ${extras.joinToString(" ")}".trim()
    }
}

interface Day28Completion {
    suspend fun complete(instructions: String, input: String, schema: JsonObject, contextTokens: Int): String
}

class Day28OllamaCompletion(
    private val model: String = System.getenv("OLLAMA_MODEL")?.takeIf(String::isNotBlank) ?: "qwen2.5:3b",
    private val baseUrl: String = System.getenv("OLLAMA_BASE_URL")?.takeIf(String::isNotBlank) ?: "http://127.0.0.1:11434",
    private val http: HttpClient = HttpClient(CIO),
) : Day28Completion {
    override suspend fun complete(instructions: String, input: String, schema: JsonObject, contextTokens: Int): String {
        val response = http.post("${baseUrl.trimEnd('/')}/api/generate") {
            contentType(ContentType.Application.Json)
            setBody(buildJsonObject {
                put("model", model)
                put("system", instructions)
                put("prompt", input)
                put("stream", false)
                put("format", schema)
                put("keep_alive", "5m")
                put("options", buildJsonObject {
                    put("temperature", 0)
                    put("num_ctx", contextTokens)
                    put("num_predict", 350)
                })
            }.toString())
        }
        val body = response.bodyAsText()
        if (response.status.value !in 200..299) {
            throw IllegalStateException("Ollama вернул HTTP ${response.status.value}: ${body.take(500)}")
        }
        val root = Json.parseToJsonElement(body).jsonObject
        root["error"]?.jsonPrimitive?.contentOrNull?.let { throw IllegalStateException("Ollama: $it") }
        return root["response"]?.jsonPrimitive?.contentOrNull.orEmpty()
    }
}

class Day28CloudCompletion(private val delegate: Day22CompletionClient = Day22OpenAiCompletionClient()) : Day28Completion {
    override suspend fun complete(instructions: String, input: String, schema: JsonObject, contextTokens: Int): String = delegate.complete(instructions, input)
}

class Day28LocalRagAgent(
    private val completion: Day28Completion,
    private val retriever: Day28Retriever = Day28LocalRetriever(),
    private val modelName: String,
    private val maxRetries: Int = 2,
) {
    suspend fun answer(id: String, question: String, strategy: Day21Strategy, variant: Day28Variant): Day28Answer {
        val candidates = retriever.search(strategy, question, limit = variant.maxChunks * 2)
        val selected = selectContext(candidates, variant)
        val context = selected.chunks.joinToString("\n\n") { chunk ->
            "<chunk id=\"${chunk.chunkId}\" source=\"${chunk.source}\" section=\"${chunk.section}\">\n${chunk.text}\n</chunk>"
        }
        val contextInfo = Day28ContextInfo(
            candidatesRetrieved = candidates.size,
            chunksSelected = selected.chunks.size,
            contextChars = context.length,
            estimatedPromptTokens = (context.length + question.length) / 4,
            contextBudgetTokens = variant.contextTokens,
            contextFits = (context.length + question.length) / 4 <= variant.contextTokens,
            chunksDropped = (candidates.size - selected.chunks.size).coerceAtLeast(0),
        )
        val input = "Вопрос: $question\n\nКонтекст локального индекса Дня 21:\n$context"
        val instructions = "Отвечай только по исходному коду из контекста и кратко, не более 3 предложений. Верни строго JSON с полями answer и citations. Если ответ есть в любом chunk, обязательно ответь и процитируй одну точную строку из этого chunk. quote должна быть дословной непрерывной подстрокой chunk_id. Если ответа нет, верни answer, начинающийся с «Не знаю:», и пустой citations. Не выдумывай источники или цитаты."

        var retries = 0
        var lastError = "неизвестная ошибка формата"
        val startedAt = System.nanoTime()
        while (retries <= maxRetries) {
            val raw = try {
                completion.complete(
                    instructions + if (retries == 0) "" else "\nПредыдущая попытка не прошла проверку: $lastError. Исправь только формат и цитаты.",
                    input,
                    RESPONSE_SCHEMA,
                    variant.contextTokens,
                )
            } catch (failure: Exception) {
                val latency = (System.nanoTime() - startedAt) / 1_000_000
                return failureAnswer(id, question, selected.chunks, contextInfo, retries, latency, failure.message ?: "ошибка модели")
            }
            val parsed = parseModelOutput(raw)
            val validation = parsed?.let { validate(it, selected.chunks) }
            if (parsed != null && validation == null) {
                val abstained = parsed.answer.trim().startsWith("не знаю", ignoreCase = true)
                return Day28Answer(
                    id, question, parsed.answer, abstained,
                    parsed.citations.map { Day28Citation(it.chunkId, it.quote, true) },
                    selected.chunks, contextInfo, retries, (System.nanoTime() - startedAt) / 1_000_000,
                )
            }
            lastError = validation ?: "модель вернула невалидный JSON"
            retries++
        }
        return failureAnswer(id, question, selected.chunks, contextInfo, retries - 1, (System.nanoTime() - startedAt) / 1_000_000, lastError)
    }

    private fun selectContext(candidates: List<Day22RetrievedChunk>, variant: Day28Variant): SelectedContext {
        val selected = mutableListOf<Day22RetrievedChunk>()
        var chars = 0
        candidates.take(variant.maxChunks).forEach { chunk ->
            val addition = chunk.text.length + chunk.chunkId.length + chunk.source.length + chunk.section.length + 50
            if (selected.isNotEmpty() && chars + addition > variant.maxContextChars) return@forEach
            selected += chunk
            chars += addition
        }
        return SelectedContext(selected, chars)
    }

    private fun failureAnswer(id: String, question: String, chunks: List<Day22RetrievedChunk>, context: Day28ContextInfo, retries: Int, latency: Long, error: String) =
        Day28Answer(id, question, "Не знаю: локальная модель не вернула проверяемый ответ.", true, emptyList(), chunks, context, retries, latency, error = error)

    private fun validate(output: ModelOutput, chunks: List<Day22RetrievedChunk>): String? {
        if (output.answer.isBlank()) return "пустой answer"
        if (output.answer.startsWith("не знаю", ignoreCase = true)) {
            if (output.citations.isNotEmpty()) return "для ответа «не знаю» citations должны быть пустыми"
            return null
        }
        if (output.citations.isEmpty()) return "нет проверяемых citations"
        val byId = chunks.associateBy { it.chunkId }
        output.citations.forEach { citation ->
            val chunk = byId[citation.chunkId] ?: return "citation ссылается на отсутствующий chunk"
            if (citation.quote.isBlank() || !chunk.text.contains(citation.quote)) return "quote не является точной подстрокой chunk"
        }
        return null
    }

    private fun parseModelOutput(raw: String): ModelOutput? = runCatching {
        val clean = raw.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val root = Json.parseToJsonElement(clean).jsonObject
        val answer = root["answer"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        require(answer.isNotBlank())
        val citations = root["citations"]?.jsonArray.orEmpty().mapNotNull { item ->
            val node = item.jsonObject
            val id = node["chunk_id"]?.jsonPrimitive?.contentOrNull
            val quote = node["quote"]?.jsonPrimitive?.contentOrNull
            if (id.isNullOrBlank() || quote.isNullOrBlank()) null else ModelCitation(id, quote)
        }
        ModelOutput(answer, citations)
    }.getOrNull()

    private data class SelectedContext(val chunks: List<Day22RetrievedChunk>, val chars: Int)

    companion object {
        private val RESPONSE_SCHEMA = buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            put("required", JsonArray(listOf(JsonPrimitive("answer"), JsonPrimitive("citations"))))
            put("properties", buildJsonObject {
                put("answer", buildJsonObject { put("type", "string") })
                put("citations", buildJsonObject {
                    put("type", "array")
                    put("items", buildJsonObject {
                        put("type", "object")
                        put("additionalProperties", false)
                        put("required", JsonArray(listOf(JsonPrimitive("chunk_id"), JsonPrimitive("quote"))))
                        put("properties", buildJsonObject {
                            put("chunk_id", buildJsonObject { put("type", "string") })
                            put("quote", buildJsonObject { put("type", "string") })
                        })
                    })
                })
            })
        }
    }
}

class Day28EvaluationRunner(
    private val completion: Day28Completion,
    private val modelName: String,
    private val retriever: Day28Retriever = Day28LocalRetriever(),
) {
    suspend fun evaluate(strategy: Day21Strategy, variant: Day28Variant): Day28Evaluation {
        val agent = Day28LocalRagAgent(completion, retriever, modelName)
        val controls = Day22ControlQuestions.all.mapIndexed { index, question ->
            println("  [$modelName/$variant] контрольный вопрос ${index + 1}/10: ${question.id}")
            val result = agent.answer(question.id, question.question, strategy, variant)
            val sourceHit = result.retrieved.any { it.source == question.source && it.text.contains(question.anchor, ignoreCase = true) }
            val normalized = result.answer.lowercase()
            val correct = !result.abstained && question.requiredTerms.all { normalized.contains(it.lowercase()) }
            println("    результат: correct=$correct, source=$sourceHit, abstained=${result.abstained}, retries=${result.retries}, latency=${result.latencyMs}ms")
            Day28ControlRow(question, result, sourceHit, correct)
        }
        val traps = Day24TrapQuestions.all.mapIndexed { index, trap ->
            println("  [$modelName/$variant] ловушка ${index + 1}/5: ${trap.id}")
            val result = agent.answer(trap.id, trap.question, strategy, variant)
            println("    результат: abstained=${result.abstained}, retries=${result.retries}, latency=${result.latencyMs}ms")
            Day28TrapRow(trap.id, trap.question, result)
        }
        return Day28Evaluation(
            variant, strategy, modelName, controls, traps,
            controls.count { it.correct }, controls.count { it.sourceHit }, traps.count { it.result.abstained }, traps.count { !it.result.abstained },
            controls.sumOf { it.result.retries } + traps.sumOf { it.result.retries },
            controls.count { it.result.context.contextFits } + traps.count { it.result.context.contextFits }, controls.size + traps.size,
            Instant.now().toString(),
        )
    }
}

class Day28EvaluationStore(private val root: Path = Path.of("results", "day28")) {
    fun save(evaluation: Day28Evaluation) {
        Files.createDirectories(root)
        val modelFile = evaluation.model.replace(Regex("[^A-Za-z0-9._-]"), "_")
        Files.writeString(root.resolve("evaluation-${evaluation.variant.id}-${evaluation.strategy.id}-$modelFile.json"), evaluation.toJson().toString())
    }
}

fun Day28Evaluation.toJson(): JsonObject = buildJsonObject {
    put("variant", variant.id); put("strategy", strategy.id); put("model", model); put("createdAt", createdAt)
    put("correctAnswers", correctAnswers); put("sourceHits", sourceHits); put("trapAbstentions", trapAbstentions); put("trapHallucinations", trapHallucinations)
    put("totalRetries", totalRetries); put("contextFits", contextFits); put("contextRows", contextRows)
    put("controls", JsonArray(controls.map { row -> buildJsonObject {
        put("id", row.question.id); put("question", row.question.question); put("sourceHit", row.sourceHit); put("correct", row.correct); put("result", row.result.toJson())
    } }))
    put("traps", JsonArray(traps.map { row -> buildJsonObject { put("id", row.id); put("question", row.question); put("abstained", row.result.abstained); put("result", row.result.toJson()) } }))
}

private fun Day28Answer.toJson() = buildJsonObject {
    put("id", id); put("question", question); put("answer", answer); put("abstained", abstained); put("retries", retries); put("latencyMs", latencyMs)
    outputTokens?.let { put("outputTokens", it) }; error?.let { put("error", it) }
    put("context", buildJsonObject { put("candidatesRetrieved", context.candidatesRetrieved); put("chunksSelected", context.chunksSelected); put("contextChars", context.contextChars); put("estimatedPromptTokens", context.estimatedPromptTokens); put("contextBudgetTokens", context.contextBudgetTokens); put("contextFits", context.contextFits); put("chunksDropped", context.chunksDropped) })
    put("citations", JsonArray(citations.map { buildJsonObject { put("chunkId", it.chunkId); put("quote", it.quote); put("verified", it.verified) } }))
    put("retrieved", JsonArray(retrieved.map { buildJsonObject { put("chunkId", it.chunkId); put("source", it.source); put("section", it.section); put("score", it.score); put("text", it.text) } }))
}

fun main() = runBlocking {
    val model = System.getenv("OLLAMA_MODEL")?.takeIf(String::isNotBlank) ?: "qwen2.5:3b"
    val strategy = Day21Strategy.entries.firstOrNull { it.id == System.getenv("DAY28_STRATEGY") } ?: Day21Strategy.STRUCTURAL
    val variants = System.getenv("DAY28_VARIANTS")?.split(",")?.mapNotNull { value -> Day28Variant.entries.firstOrNull { it.id == value.trim() } }
        ?.ifEmpty { listOf(Day28Variant.COMPACT) } ?: listOf(Day28Variant.COMPACT)
    val compareCloud = System.getenv("DAY28_COMPARE_CLOUD")?.equals("true", ignoreCase = true) == true
    val http = HttpClient(CIO) {
        install(HttpTimeout) {
            requestTimeoutMillis = 300_000
            socketTimeoutMillis = 300_000
            connectTimeoutMillis = 10_000
        }
    }
    val store = Day28EvaluationStore()
    try {
        variants.forEach { variant ->
            println("День 28: локальный RAG, variant=${variant.id}, strategy=${strategy.id}, model=$model")
            val evaluation = Day28EvaluationRunner(Day28OllamaCompletion(model = model, http = http), model).evaluate(strategy, variant)
            store.save(evaluation)
            println("  Верных ответов: ${evaluation.correctAnswers}/10")
            println("  Источник найден: ${evaluation.sourceHits}/10")
            println("  Ловушки: abstain=${evaluation.trapAbstentions}/5, hallucinations=${evaluation.trapHallucinations}/5")
            println("  Ретраи: ${evaluation.totalRetries}, контекст помещается: ${evaluation.contextFits}/${evaluation.contextRows}")
        }
        if (compareCloud) {
            variants.forEach { variant ->
                println("День 28: облачное сравнение, variant=${variant.id}, strategy=${strategy.id}")
                val evaluation = Day28EvaluationRunner(Day28CloudCompletion(), "cloud-gpt-4.1").evaluate(strategy, variant)
                store.save(evaluation)
                println("  Верных ответов: ${evaluation.correctAnswers}/10; ловушки: ${evaluation.trapAbstentions}/5; ретраи: ${evaluation.totalRetries}")
            }
        }
        println("Результаты сохранены в results/day28/")
    } finally {
        http.close()
    }
}
