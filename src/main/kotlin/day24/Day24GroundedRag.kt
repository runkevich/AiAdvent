package day24

import day21.Day21Strategy
import day22.Day22CompletionClient
import day22.Day22ControlQuestion
import day22.Day22ControlQuestions
import day22.Day22OpenAiCompletionClient
import day22.Day22RetrievedChunk
import day23.Day23SearchMode
import day23.Day23SearchResult
import day23.Day23SearchService
import day23.Day23SearchSettings
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

data class Day24Source(val source: String, val section: String, val chunkId: String)
data class Day24Citation(val chunkId: String, val quote: String, val verified: Boolean)
data class Day24Answer(
    val answer: String,
    val abstained: Boolean,
    val relevance: Double?,
    val sources: List<Day24Source>,
    val citations: List<Day24Citation>,
    val invalidCitationCount: Int,
    val retrieved: List<Day22RetrievedChunk>,
)

data class Day24ControlRow(val question: Day22ControlQuestion, val result: Day24Answer, val sourcesPresent: Boolean, val citationsPresent: Boolean, val semanticallySupported: Boolean)
data class Day24TrapQuestion(val id: String, val question: String)
data class Day24TrapRow(val question: Day24TrapQuestion, val result: Day24Answer)
data class Day24Evaluation(
    val strategy: Day21Strategy,
    val threshold: Double,
    val controls: List<Day24ControlRow>,
    val traps: List<Day24TrapRow>,
    val controlsWithSources: Int,
    val controlsWithCitations: Int,
    val semanticallySupported: Int,
    val unverifiedCitations: Int,
    val trapAbstentions: Int,
    val trapHallucinations: Int,
    val createdAt: String,
)

object Day24TrapQuestions {
    val all = listOf(
        Day24TrapQuestion("retries", "Сколько повторных попыток делает Day20Agent при недоступности MCP-сервера?"),
        Day24TrapQuestion("encryption", "Каким алгоритмом Day15MemoryStore шифрует файлы памяти на диске?"),
        Day24TrapQuestion("cron", "Какое cron-выражение использует Day18Scheduler для ежедневного запуска?"),
        Day24TrapQuestion("retention", "Сколько дней Day19ListStore хранит сохранённые списки покупок?"),
        Day24TrapQuestion("catalog-limit", "Какой встроенный лимит цены для веганских продуктов задаёт Day17CatalogMcpServer?"),
    )
}

interface Day24SearchProvider { suspend fun search(question: String, strategy: Day21Strategy, threshold: Double): Day23SearchResult }

class Day24FilteredSearchProvider(private val delegate: Day23SearchService = Day23SearchService()) : Day24SearchProvider {
    override suspend fun search(question: String, strategy: Day21Strategy, threshold: Double): Day23SearchResult =
        delegate.search(question, strategy, Day23SearchMode.FILTERED, Day23SearchSettings(candidateK = 8, resultK = 4, threshold = threshold))
}

class Day24EvaluationStore(private val root: Path = Path.of("results", "day24")) {
    fun save(evaluation: Day24Evaluation) { Files.createDirectories(root); Files.writeString(root.resolve("evaluation-${evaluation.strategy.id}.json"), evaluation.toJson().toString()) }
    fun load(strategy: Day21Strategy): JsonObject? {
        val path = root.resolve("evaluation-${strategy.id}.json")
        return path.takeIf(Files::isRegularFile)?.let { Json.parseToJsonElement(Files.readString(it)).jsonObject }
    }
}

/** Citations are accepted only when their exact quote is found in the retrieved, original chunk text. */
class Day24GroundedRagAgent(
    private val search: Day24SearchProvider = Day24FilteredSearchProvider(),
    private val completion: Day22CompletionClient = Day22OpenAiCompletionClient(),
    private val store: Day24EvaluationStore = Day24EvaluationStore(),
) {
    suspend fun answer(question: String, strategy: Day21Strategy, threshold: Double = 0.35): Day24Answer {
        require(question.isNotBlank()) { "Введите вопрос." }
        val retrieval = search.search(question, strategy, threshold)
        val chunks = retrieval.matches.map { it.chunk }
        val relevance = retrieval.matches.maxOfOrNull { it.score }
        if (chunks.isEmpty()) return unknown("Не знаю: в базе нет достаточно релевантного контекста. Уточните вопрос.", relevance)
        val context = chunks.joinToString("\n\n") { chunk -> "<chunk id=\"${chunk.chunkId}\" source=\"${chunk.source}\" section=\"${chunk.section}\">\n${chunk.text}\n</chunk>" }
        val raw = completion.complete(
            "Ты отвечаешь только по контексту. Верни строго JSON без Markdown: {\"answer\": string, \"citations\": [{\"chunk_id\": string, \"quote\": string}]}. Каждая quote должна быть дословной непрерывной подстрокой соответствующего chunk и подтверждать ответ. Если контекста недостаточно, ответь «Не знаю: ...» и верни пустой citations. Не добавляй источники или цитаты, которых нет в контексте.",
            "Вопрос: $question\n\nКонтекст:\n$context",
        )
        val model = parseModelOutput(raw) ?: return unknown("Не знаю: не удалось получить проверяемый ответ с цитатой. Уточните вопрос.", relevance)
        if (model.answer.startsWith("не знаю", ignoreCase = true)) return Day24Answer(model.answer, true, relevance, emptyList(), emptyList(), 0, chunks)
        val byId = chunks.associateBy { it.chunkId }
        val citations = model.citations.map { citation -> Day24Citation(citation.chunkId, citation.quote, byId[citation.chunkId]?.text?.contains(citation.quote) == true) }
        val valid = citations.filter { it.verified }
        if (valid.isEmpty()) return unknown("Не знаю: ответ не удалось подтвердить точной цитатой. Уточните вопрос.", relevance, chunks, citations.size)
        val sources = valid.mapNotNull { citation -> byId[citation.chunkId]?.let { Day24Source(it.source, it.section, it.chunkId) } }.distinct()
        return Day24Answer(model.answer, false, relevance, sources, citations, citations.count { !it.verified }, chunks)
    }

    suspend fun evaluate(strategy: Day21Strategy, threshold: Double = 0.35): Day24Evaluation {
        val controls = Day22ControlQuestions.all.map { control ->
            val result = answer(control.question, strategy, threshold)
            val quoteText = result.citations.filter { it.verified }.joinToString(" ") { it.quote }.lowercase()
            val answerText = result.answer.lowercase()
            Day24ControlRow(
                control, result, !result.abstained && result.sources.isNotEmpty(), !result.abstained && result.citations.any { it.verified },
                !result.abstained && control.requiredTerms.all { term -> answerText.contains(term.lowercase()) && quoteText.contains(term.lowercase()) },
            )
        }
        val traps = Day24TrapQuestions.all.map { trap -> Day24TrapRow(trap, answer(trap.question, strategy, threshold)) }
        return Day24Evaluation(
            strategy, threshold, controls, traps, controls.count { it.sourcesPresent }, controls.count { it.citationsPresent }, controls.count { it.semanticallySupported },
            controls.sumOf { it.result.invalidCitationCount }, traps.count { it.result.abstained }, traps.count { !it.result.abstained }, java.time.Instant.now().toString(),
        ).also(store::save)
    }

    fun savedEvaluation(strategy: Day21Strategy): JsonObject? = store.load(strategy)

    private fun unknown(message: String, relevance: Double?, retrieved: List<Day22RetrievedChunk> = emptyList(), invalidCitations: Int = 0) =
        Day24Answer(message, true, relevance, emptyList(), emptyList(), invalidCitations, retrieved)

    private fun parseModelOutput(raw: String): Day24ModelOutput? = runCatching {
        val clean = raw.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val objectValue = Json.parseToJsonElement(clean).jsonObject
        val answer = objectValue["answer"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        require(answer.isNotBlank())
        val citations = objectValue["citations"]?.jsonArray.orEmpty().mapNotNull { item ->
            val citation = item.jsonObject; val id = citation["chunk_id"]?.jsonPrimitive?.contentOrNull; val quote = citation["quote"]?.jsonPrimitive?.contentOrNull
            if (id.isNullOrBlank() || quote.isNullOrBlank()) null else Day24ModelCitation(id, quote)
        }
        Day24ModelOutput(answer, citations)
    }.getOrNull()
}

private data class Day24ModelCitation(val chunkId: String, val quote: String)
private data class Day24ModelOutput(val answer: String, val citations: List<Day24ModelCitation>)

fun Day24Answer.toJson(): JsonObject = buildJsonObject {
    put("answer", answer); put("abstained", abstained); relevance?.let { put("relevance", it) }; put("invalidCitationCount", invalidCitationCount)
    put("sources", JsonArray(sources.map { source -> buildJsonObject { put("source", source.source); put("section", source.section); put("chunkId", source.chunkId) } }))
    put("citations", JsonArray(citations.map { citation -> buildJsonObject { put("chunkId", citation.chunkId); put("quote", citation.quote); put("verified", citation.verified) } }))
    put("retrieved", JsonArray(retrieved.map { chunk -> buildJsonObject { put("chunkId", chunk.chunkId); put("source", chunk.source); put("section", chunk.section); put("score", chunk.score); put("text", chunk.text) } }))
}

fun Day24Evaluation.toJson(): JsonObject = buildJsonObject {
    put("strategy", strategy.id); put("threshold", threshold); put("createdAt", createdAt); put("controlsWithSources", controlsWithSources); put("controlsWithCitations", controlsWithCitations); put("semanticallySupported", semanticallySupported); put("unverifiedCitations", unverifiedCitations); put("trapAbstentions", trapAbstentions); put("trapHallucinations", trapHallucinations)
    put("controls", JsonArray(controls.map { row -> buildJsonObject { put("id", row.question.id); put("question", row.question.question); put("sourcesPresent", row.sourcesPresent); put("citationsPresent", row.citationsPresent); put("semanticallySupported", row.semanticallySupported); put("result", row.result.toJson()) } }))
    put("traps", JsonArray(traps.map { row -> buildJsonObject { put("id", row.question.id); put("question", row.question.question); put("result", row.result.toJson()) } }))
}
