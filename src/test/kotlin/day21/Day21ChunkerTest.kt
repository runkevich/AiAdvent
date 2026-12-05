package day21

import java.nio.file.Files
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Day21ChunkerTest {
    @Test
    fun `fixed chunks preserve source metadata and expose a sentence break`() {
        val document = Day21Document(
            source = "README.md", title = "Guide", kind = Day21DocumentKind.MARKDOWN,
            text = "# Guide\n\nThis sentence is deliberately long enough to be split in the middle by the fixed window.",
        )
        val chunker = Day21Chunker(fixedSize = 44, fixedOverlap = 8, structuralMaxSize = 400)

        val chunks = chunker.chunk(listOf(document), Day21Strategy.FIXED)
        val metrics = Day21Comparison.metrics(listOf(document), chunks, Day21Strategy.FIXED, chunker)

        assertTrue(chunks.size > 1)
        assertTrue(chunks.all { it.source == "README.md" && it.section == "Guide" })
        assertTrue(metrics.sentenceBreaks > 0)
        assertTrue(metrics.sentenceBreaks <= chunks.size)
        assertTrue(metrics.contextlessChunks > 0)
    }

    @Test
    fun `structural chunks repeat their heading or code section and do not lose context`() {
        val markdown = Day21Document("notes.md", "Notes", Day21DocumentKind.MARKDOWN, "# Intro\n\nUseful details.\n\n# Setup\n\nMore useful details.")
        val kotlin = Day21Document("Agent.kt", "Agent.kt", Day21DocumentKind.KOTLIN, "package example\n\nclass Agent\n\nfun answer() = \"ok\"")
        val chunker = Day21Chunker(fixedSize = 100, fixedOverlap = 10, structuralMaxSize = 400)

        val chunks = chunker.chunk(listOf(markdown, kotlin), Day21Strategy.STRUCTURAL)

        assertEquals(5, chunks.size)
        assertTrue(chunks.any { it.text.startsWith("# Notes\n## Intro") })
        assertTrue(chunks.any { it.text.startsWith("// source: Agent.kt\n// section: Agent") })
        assertFalse(chunks.any { it.contextMissing })
    }

    @Test
    fun `sqlite index persists metadata embeddings and a full text row`() {
        val root = Files.createTempDirectory("day21-index-test")
        val chunk = Day21Chunk("fixed-0-0", "README.md", "Guide", "Intro", "A searchable chunk.", Day21Strategy.FIXED, 0, 19, false)

        val path = Day21SqliteStore(root).save(Day21Strategy.FIXED, listOf(chunk), listOf(listOf(0.1f, 0.2f)))

        DriverManager.getConnection("jdbc:sqlite:${path.toAbsolutePath()}").use { connection ->
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT source, section, embedding_json FROM chunks").use { rows ->
                    assertTrue(rows.next())
                    assertEquals("README.md", rows.getString("source"))
                    assertEquals("Intro", rows.getString("section"))
                    assertEquals("[0.1, 0.2]", rows.getString("embedding_json"))
                }
                statement.executeQuery("SELECT chunk_id FROM chunks_fts WHERE chunks_fts MATCH 'searchable'").use { rows -> assertTrue(rows.next()) }
            }
        }
    }
}
