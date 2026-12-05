package day21

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager
import kotlin.io.path.exists
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import shared.ApiKeyProvider

enum class Day21Strategy(val id: String, val label: String) {
    FIXED("fixed", "Фиксированный размер"),
    STRUCTURAL("structural", "По структуре"),
}

enum class Day21DocumentKind { MARKDOWN, KOTLIN }

data class Day21Document(
    val source: String,
    val title: String,
    val kind: Day21DocumentKind,
    val text: String,
)

data class Day21Section(val start: Int, val end: Int, val title: String)

data class Day21Chunk(
    val chunkId: String,
    val source: String,
    val title: String,
    val section: String,
    val text: String,
    val strategy: Day21Strategy,
    val originalStart: Int,
    val originalEnd: Int,
    val contextMissing: Boolean,
)

data class Day21QualityMetrics(
    val chunks: Int,
    val averageChars: Int,
    val minChars: Int,
    val maxChars: Int,
    val sentenceBreaks: Int,
    val functionBreaks: Int,
    val listOrTableBreaks: Int,
    val contextlessChunks: Int,
)

data class Day21IndexSummary(
    val strategy: Day21Strategy,
    val indexFile: String,
    val documentCount: Int,
    val chunkCount: Int,
    val embeddingDimensions: Int,
    val metrics: Day21QualityMetrics,
)

data class Day21BuildReport(
    val corpusDocuments: Int,
    val corpusCharacters: Int,
    val builtAt: String,
    val indexes: List<Day21IndexSummary>,
)

/** A deliberately fixed corpus keeps the later retrieval comparisons reproducible. */
class Day21CorpusLoader(private val projectRoot: Path = Path.of(System.getProperty("user.dir"))) {
    fun load(): List<Day21Document> {
        val documents = mutableListOf<Day21Document>()
        val readme = projectRoot.resolve("README.md")
        if (readme.exists()) documents += document(readme, Day21DocumentKind.MARKDOWN)

        val sourceRoot = projectRoot.resolve("src/main/kotlin")
        if (sourceRoot.exists()) {
            val files = Files.walk(sourceRoot).use { stream ->
                stream.filter { path -> Files.isRegularFile(path) && path.fileName.toString().endsWith(".kt") }
                    .filter { path -> path.parent?.fileName?.toString()?.matches(Regex("day(1[5-9]|20)")) == true }
                    .sorted()
                    .toList()
            }
            documents += files.map { document(it, Day21DocumentKind.KOTLIN) }
        }
        require(documents.isNotEmpty()) { "Корпус Дня 21 не найден." }
        return documents
    }

    private fun document(path: Path, kind: Day21DocumentKind): Day21Document {
        val text = Files.readString(path).replace("\r\n", "\n").trim()
        require(text.isNotBlank()) { "Документ ${path.fileName} пуст." }
        val title = if (kind == Day21DocumentKind.MARKDOWN) {
            Regex("(?m)^#\\s+(.+)$").find(text)?.groupValues?.get(1) ?: path.fileName.toString()
        } else path.fileName.toString()
        return Day21Document(projectRoot.relativize(path).toString(), title, kind, text)
    }
}

/** Both chunkers expose their boundaries so the comparison does not rely on subjective inspection. */
class Day21Chunker(
    private val fixedSize: Int = 1_200,
    private val fixedOverlap: Int = 160,
    private val structuralMaxSize: Int = 1_600,
) {
    init {
        require(fixedSize > fixedOverlap && fixedOverlap >= 0)
        require(structuralMaxSize >= 400)
    }

    fun chunk(documents: List<Day21Document>, strategy: Day21Strategy): List<Day21Chunk> = documents.flatMapIndexed { documentIndex, document ->
        when (strategy) {
            Day21Strategy.FIXED -> fixedChunks(document, documentIndex)
            Day21Strategy.STRUCTURAL -> structuralChunks(document, documentIndex)
        }
    }

    fun sections(document: Day21Document): List<Day21Section> {
        val starts = when (document.kind) {
            Day21DocumentKind.MARKDOWN -> Regex("(?m)^#{1,6}\\s+(.+)$").findAll(document.text)
                .map { it.range.first to it.groupValues[1].trim() }.toList()
            Day21DocumentKind.KOTLIN -> Regex("(?m)^\\s*(?:(?:public|private|internal|protected|open|abstract|final|sealed|data|suspend|inline|operator|override)\\s+)*(?:class|object|interface|enum\\s+class|fun)\\s+([A-Za-z_][A-Za-z0-9_]*)")
                .findAll(document.text).map { it.range.first to it.groupValues[1] }.toList()
        }
        if (starts.isEmpty()) return listOf(Day21Section(0, document.text.length, "Документ"))
        val result = mutableListOf<Day21Section>()
        if (starts.first().first > 0) result += Day21Section(0, starts.first().first, "Преамбула файла")
        starts.forEachIndexed { index, (start, title) ->
            result += Day21Section(start, starts.getOrElse(index + 1) { document.text.length to "" }.first, title)
        }
        return result.filter { it.start < it.end }
    }

    private fun fixedChunks(document: Day21Document, documentIndex: Int): List<Day21Chunk> {
        val sections = sections(document)
        val chunks = mutableListOf<Day21Chunk>()
        var start = 0
        var sequence = 0
        while (start < document.text.length) {
            val end = minOf(start + fixedSize, document.text.length)
            val section = sections.firstOrNull { start in it.start until it.end } ?: sections.last()
            val text = document.text.substring(start, end)
            chunks += Day21Chunk(
                chunkId = "fixed-$documentIndex-${sequence++}", source = document.source, title = document.title,
                section = section.title, text = text, strategy = Day21Strategy.FIXED, originalStart = start,
                originalEnd = end, contextMissing = lacksLocalContext(document, text),
            )
            if (end == document.text.length) break
            start = end - fixedOverlap
        }
        return chunks
    }

    private fun structuralChunks(document: Day21Document, documentIndex: Int): List<Day21Chunk> {
        val chunks = mutableListOf<Day21Chunk>()
        var sequence = 0
        sections(document).forEach { section ->
            val raw = document.text.substring(section.start, section.end).trim()
            splitAtSafeBoundaries(raw).forEach { piece ->
                // Repeating this compact context makes every sub-part independently understandable in retrieval.
                val context = when (document.kind) {
                    Day21DocumentKind.MARKDOWN -> "# ${document.title}\n## ${section.title}\n\n"
                    Day21DocumentKind.KOTLIN -> "// source: ${document.source}\n// section: ${section.title}\n\n"
                }
                val offset = document.text.indexOf(piece, section.start).coerceAtLeast(section.start)
                chunks += Day21Chunk(
                    chunkId = "structural-$documentIndex-${sequence++}", source = document.source, title = document.title,
                    section = section.title, text = context + piece, strategy = Day21Strategy.STRUCTURAL,
                    originalStart = offset, originalEnd = offset + piece.length, contextMissing = false,
                )
            }
        }
        return chunks
    }

    private fun splitAtSafeBoundaries(text: String): List<String> {
        if (text.length <= structuralMaxSize) return listOf(text)
        val result = mutableListOf<String>()
        var start = 0
        while (start < text.length) {
            val idealEnd = minOf(start + structuralMaxSize, text.length)
            if (idealEnd == text.length) {
                result += text.substring(start).trim(); break
            }
            val paragraph = text.lastIndexOf("\n\n", idealEnd).takeIf { it > start + 200 }
            val line = text.lastIndexOf('\n', idealEnd).takeIf { it > start + 120 }
            val sentence = text.lastIndexOf(". ", idealEnd).takeIf { it > start + 200 }?.plus(1)
            val end = paragraph ?: line ?: sentence ?: idealEnd
            result += text.substring(start, end).trim()
            start = end
            while (start < text.length && text[start].isWhitespace()) start++
        }
        return result.filter { it.isNotBlank() }
    }

    private fun lacksLocalContext(document: Day21Document, text: String): Boolean {
        val beginning = text.take(260)
        return when (document.kind) {
            Day21DocumentKind.MARKDOWN -> !Regex("(?m)^#{1,6}\\s+").containsMatchIn(beginning)
            Day21DocumentKind.KOTLIN -> !Regex("(?m)^\\s*(?:class|object|interface|enum\\s+class|fun)\\b").containsMatchIn(beginning)
        }
    }
}

object Day21Comparison {
    fun metrics(documents: List<Day21Document>, chunks: List<Day21Chunk>, strategy: Day21Strategy, chunker: Day21Chunker): Day21QualityMetrics {
        val bySource = documents.associateBy { it.source }
        var sentenceBreaks = 0
        var functionBreaks = 0
        var listOrTableBreaks = 0
        if (strategy == Day21Strategy.FIXED) chunks.forEach { chunk ->
            val document = bySource.getValue(chunk.source)
            val boundaries = listOf(chunk.originalStart, chunk.originalEnd).filter { it in 1 until document.text.length }
            if (document.kind == Day21DocumentKind.MARKDOWN && boundaries.any { splitsSentence(document.text, it) }) sentenceBreaks++
            if (document.kind == Day21DocumentKind.KOTLIN && boundaries.any { boundary -> chunker.sections(document).any { boundary in (it.start + 1) until it.end && it.title != "Преамбула файла" } }) functionBreaks++
            if (document.kind == Day21DocumentKind.MARKDOWN && boundaries.any { splitsListOrTable(document.text, it) }) listOrTableBreaks++
        }
        val sizes = chunks.map { it.text.length }
        return Day21QualityMetrics(
            chunks = chunks.size, averageChars = if (sizes.isEmpty()) 0 else sizes.average().toInt(),
            minChars = sizes.minOrNull() ?: 0, maxChars = sizes.maxOrNull() ?: 0,
            sentenceBreaks = sentenceBreaks, functionBreaks = functionBreaks,
            listOrTableBreaks = listOrTableBreaks, contextlessChunks = chunks.count { it.contextMissing },
        )
    }

    private fun splitsSentence(text: String, boundary: Int): Boolean {
        val before = text[boundary - 1]
        val after = text[boundary]
        return before.isLetterOrDigit() && after.isLetterOrDigit()
    }

    private fun splitsListOrTable(text: String, boundary: Int): Boolean {
        fun lineAt(position: Int): String {
            val start = text.lastIndexOf('\n', position - 1).plus(1)
            val end = text.indexOf('\n', position).let { if (it < 0) text.length else it }
            return text.substring(start, end).trim()
        }
        val marker = Regex("^(?:[-*+] |\\d+[.)] )|\\|")
        return marker.containsMatchIn(lineAt(boundary - 1)) || marker.containsMatchIn(lineAt(boundary))
    }
}

interface Day21EmbeddingClient {
    suspend fun embed(texts: List<String>): List<List<Float>>
}

class Day21OpenAiEmbeddingClient(private val model: String = "text-embedding-3-small") : Day21EmbeddingClient {
    override suspend fun embed(texts: List<String>): List<List<Float>> {
        require(texts.isNotEmpty())
        val apiKey = ApiKeyProvider.get()
        val client = HttpClient(CIO)
        try {
            val body = buildJsonObject {
                put("model", model)
                put("input", buildJsonArray { texts.forEach { add(JsonPrimitive(it)) } })
                put("encoding_format", "float")
            }
            val response = client.post("https://api.openai.com/v1/embeddings") {
                header("Authorization", "Bearer $apiKey")
                contentType(ContentType.Application.Json)
                setBody(body.toString())
            }
            val safeText = response.bodyAsText().replace(apiKey, "[REDACTED]")
            val parsed = Json.parseToJsonElement(safeText).jsonObject
            if (response.status.value !in 200..299) {
                val message = parsed["error"]?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull
                error("OpenAI API вернул HTTP ${response.status.value}" + (message?.let { ": $it" } ?: "."))
            }
            return parsed["data"]!!.jsonArray.sortedBy { it.jsonObject["index"]!!.jsonPrimitive.int }
                .map { item -> item.jsonObject["embedding"]!!.jsonArray.map { it.jsonPrimitive.float } }
        } finally {
            client.close()
        }
    }
}

/** SQLite keeps all data local and also reserves an FTS5 table for Day 23 hybrid retrieval. */
class Day21SqliteStore(private val root: Path = Path.of("results", "day21")) {
    fun save(strategy: Day21Strategy, chunks: List<Day21Chunk>, embeddings: List<List<Float>>): Path {
        require(chunks.size == embeddings.size) { "Количество эмбеддингов не совпадает с количеством чанков." }
        Files.createDirectories(root)
        val path = root.resolve("index-${strategy.id}.sqlite")
        Class.forName("org.sqlite.JDBC")
        DriverManager.getConnection("jdbc:sqlite:${path.toAbsolutePath()}").use { connection ->
            connection.createStatement().use { statement ->
                statement.executeUpdate("DROP TABLE IF EXISTS chunks")
                statement.executeUpdate("DROP TABLE IF EXISTS chunks_fts")
                statement.executeUpdate("DROP TABLE IF EXISTS index_meta")
                statement.executeUpdate("CREATE TABLE chunks (chunk_id TEXT PRIMARY KEY, source TEXT NOT NULL, title TEXT NOT NULL, section TEXT NOT NULL, strategy TEXT NOT NULL, chunk_index INTEGER NOT NULL, original_start INTEGER NOT NULL, original_end INTEGER NOT NULL, text TEXT NOT NULL, embedding_json TEXT NOT NULL)")
                statement.executeUpdate("CREATE VIRTUAL TABLE chunks_fts USING fts5(chunk_id UNINDEXED, text, title, section, source)")
                statement.executeUpdate("CREATE TABLE index_meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
            }
            connection.autoCommit = false
            connection.prepareStatement("INSERT INTO chunks VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)").use { insert ->
                connection.prepareStatement("INSERT INTO chunks_fts VALUES (?, ?, ?, ?, ?)").use { fts ->
                    chunks.zip(embeddings).forEachIndexed { index, (chunk, vector) ->
                        insert.setString(1, chunk.chunkId); insert.setString(2, chunk.source); insert.setString(3, chunk.title)
                        insert.setString(4, chunk.section); insert.setString(5, strategy.id); insert.setInt(6, index)
                        insert.setInt(7, chunk.originalStart); insert.setInt(8, chunk.originalEnd); insert.setString(9, chunk.text)
                        insert.setString(10, vector.joinToString(prefix = "[", postfix = "]")); insert.addBatch()
                        fts.setString(1, chunk.chunkId); fts.setString(2, chunk.text); fts.setString(3, chunk.title)
                        fts.setString(4, chunk.section); fts.setString(5, chunk.source); fts.addBatch()
                    }
                    insert.executeBatch(); fts.executeBatch()
                }
            }
            connection.prepareStatement("INSERT INTO index_meta VALUES (?, ?)").use { meta ->
                listOf("strategy" to strategy.id, "chunks" to chunks.size.toString(), "embedding_dimensions" to (embeddings.firstOrNull()?.size ?: 0).toString()).forEach { (key, value) ->
                    meta.setString(1, key); meta.setString(2, value); meta.addBatch()
                }
                meta.executeBatch()
            }
            connection.commit()
        }
        return path
    }

    fun reportPath(): Path = root.resolve("comparison.json")
    fun loadReport(): JsonObject? = reportPath().takeIf { Files.isRegularFile(it) }?.let { Json.parseToJsonElement(Files.readString(it)).jsonObject }
    fun saveReport(report: Day21BuildReport) { Files.createDirectories(root); Files.writeString(reportPath(), report.toJson().toString()) }

    fun embeddingDimensions(strategy: Day21Strategy): Int {
        val path = root.resolve("index-${strategy.id}.sqlite")
        if (!Files.isRegularFile(path)) return 0
        Class.forName("org.sqlite.JDBC")
        return DriverManager.getConnection("jdbc:sqlite:${path.toAbsolutePath()}").use { connection ->
            connection.prepareStatement("SELECT value FROM index_meta WHERE key = 'embedding_dimensions'").use { statement ->
                statement.executeQuery().use { rows -> if (rows.next()) rows.getString(1).toIntOrNull() ?: 0 else 0 }
            }
        }
    }
}

class Day21Indexer(
    private val loader: Day21CorpusLoader = Day21CorpusLoader(),
    private val chunker: Day21Chunker = Day21Chunker(),
    private val embeddings: Day21EmbeddingClient = Day21OpenAiEmbeddingClient(),
    private val store: Day21SqliteStore = Day21SqliteStore(),
) {
    suspend fun build(): Day21BuildReport {
        val documents = loader.load()
        val summaries = Day21Strategy.entries.map { strategy ->
            val chunks = chunker.chunk(documents, strategy)
            val vectors = chunks.chunked(64).flatMap { batch -> embeddings.embed(batch.map { chunk -> "${chunk.title}\n${chunk.section}\n\n${chunk.text}" }) }
            val indexPath = store.save(strategy, chunks, vectors)
            Day21IndexSummary(strategy, indexPath.fileName.toString(), documents.size, chunks.size, vectors.firstOrNull()?.size ?: 0, Day21Comparison.metrics(documents, chunks, strategy, chunker))
        }
        return Day21BuildReport(documents.size, documents.sumOf { it.text.length }, java.time.Instant.now().toString(), summaries).also(store::saveReport)
    }

    fun savedReport(): JsonObject? = store.loadReport()

    /** Recounts comparison metrics from the fixed corpus without requesting embeddings a second time. */
    fun refreshReport(): Day21BuildReport {
        val documents = loader.load()
        val summaries = Day21Strategy.entries.map { strategy ->
            val chunks = chunker.chunk(documents, strategy)
            Day21IndexSummary(
                strategy, "index-${strategy.id}.sqlite", documents.size, chunks.size, store.embeddingDimensions(strategy),
                Day21Comparison.metrics(documents, chunks, strategy, chunker),
            )
        }
        val builtAt = store.loadReport()?.get("builtAt")?.jsonPrimitive?.contentOrNull ?: java.time.Instant.now().toString()
        return Day21BuildReport(documents.size, documents.sumOf { it.text.length }, builtAt, summaries).also(store::saveReport)
    }
}

fun Day21BuildReport.toJson(): JsonObject = buildJsonObject {
    put("corpusDocuments", corpusDocuments); put("corpusCharacters", corpusCharacters); put("builtAt", builtAt)
    put("indexes", JsonArray(indexes.map { index -> buildJsonObject {
        put("strategy", index.strategy.id); put("label", index.strategy.label); put("indexFile", index.indexFile)
        put("documentCount", index.documentCount); put("chunkCount", index.chunkCount); put("embeddingDimensions", index.embeddingDimensions)
        put("metrics", buildJsonObject {
            put("chunks", index.metrics.chunks); put("averageChars", index.metrics.averageChars); put("minChars", index.metrics.minChars); put("maxChars", index.metrics.maxChars)
            put("sentenceBreaks", index.metrics.sentenceBreaks); put("functionBreaks", index.metrics.functionBreaks); put("listOrTableBreaks", index.metrics.listOrTableBreaks); put("contextlessChunks", index.metrics.contextlessChunks)
        })
    } }))
}
