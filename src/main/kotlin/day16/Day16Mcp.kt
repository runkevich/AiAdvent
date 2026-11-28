package day16

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.sse.SSE
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.client.StreamableHttpClientTransport
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequest
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequestParams
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.Tool
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.util.concurrent.TimeUnit

/** One tool discovered from an MCP server, normalised for the host and the model. */
data class Day16McpTool(
    val name: String,
    val description: String,
    val inputSchema: JsonObject,
)

data class Day16McpCallResult(val text: String, val isError: Boolean)

/** Boundary owned by the host: the agent never knows how a server is connected. */
interface Day16McpGateway {
    suspend fun listTools(): List<Day16McpTool>
    suspend fun callTool(name: String, arguments: JsonObject): Day16McpCallResult
}

/**
 * Runs the official, third-party memory MCP server locally and communicates with it over MCP
 * Streamable HTTP. The process is intentionally separate from the Kotlin host.
 */
class Day16MemoryMcpGateway(
    private val endpoint: String = "http://127.0.0.1:3016/mcp",
    private val process: Day16MemoryServerProcess = Day16MemoryServerProcess(),
) : Day16McpGateway {
    override suspend fun listTools(): List<Day16McpTool> = withClient { client ->
        client.listTools().tools.map(::toMcpTool)
    }

    override suspend fun callTool(name: String, arguments: JsonObject): Day16McpCallResult = withClient { client ->
        val result = client.callTool(CallToolRequest(CallToolRequestParams(name = name, arguments = arguments)))
        val text = result.content.filterIsInstance<TextContent>().joinToString("\n") { it.text }
            .ifBlank { result.structuredContent?.toString().orEmpty() }
            .ifBlank { "MCP-сервер не вернул текстового результата." }
        Day16McpCallResult(text, result.isError == true)
    }

    private suspend fun <T> withClient(block: suspend (Client) -> T): T {
        process.ensureRunning()
        val http = HttpClient(CIO) { install(SSE) }
        val transport = StreamableHttpClientTransport(client = http, url = endpoint)
        val client = Client(clientInfo = Implementation(name = "aiadvent-day16-host", version = "1.0.0"))
        return try {
            client.connect(transport)
            block(client)
        } finally {
            runCatching { transport.terminateSession() }
            http.close()
        }
    }

    private fun toMcpTool(tool: Tool): Day16McpTool = Day16McpTool(
        name = tool.name,
        description = tool.description ?: "Инструмент внешнего MCP-сервера memory.",
        inputSchema = buildJsonObject {
            put("type", tool.inputSchema.type)
            put("properties", tool.inputSchema.properties ?: JsonObject(emptyMap()))
            put("required", JsonArray((tool.inputSchema.required ?: emptyList()).map(::JsonPrimitive)))
            put("additionalProperties", false)
        },
    )
}

/** Starts the public @modelcontextprotocol/server-memory only when the host needs it. */
class Day16MemoryServerProcess(
    private val port: Int = 3016,
    private val command: List<String> = listOf("npx", "-y", "@modelcontextprotocol/server-memory", "--transport", "streamable-http"),
    private val workingDirectory: File = File(System.getProperty("user.dir")),
) {
    private val lock = Mutex()
    @Volatile private var server: Process? = null

    suspend fun ensureRunning() = lock.withLock {
        if (server?.isAlive == true) return@withLock
        val dataDirectory = File(workingDirectory, "data").apply { mkdirs() }
        val memoryFile = File(dataDirectory, "day16-memory.jsonl")
        val started = try {
            val builder = ProcessBuilder(command)
                .directory(workingDirectory)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
            builder.environment().also {
                    it["PORT"] = port.toString()
                    it["HOST"] = "127.0.0.1"
                    it["MEMORY_FILE_PATH"] = memoryFile.absolutePath
                }
            builder.start()
        } catch (error: Exception) {
            throw IllegalStateException("Не удалось запустить внешний MCP memory-сервер. Установите Node.js 24+ и повторите: ${error.message}")
        }
        server = started
        repeat(40) {
            if (!started.isAlive) throw IllegalStateException("Внешний MCP memory-сервер завершился при запуске.")
            delay(150)
        }
        Runtime.getRuntime().addShutdownHook(Thread { close() })
    }

    fun close() {
        val current = server ?: return
        if (current.isAlive) {
            current.destroy()
            current.waitFor(2, TimeUnit.SECONDS)
            if (current.isAlive) current.destroyForcibly()
        }
        server = null
    }
}
