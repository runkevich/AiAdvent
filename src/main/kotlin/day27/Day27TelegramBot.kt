package day27

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.accept
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.contentType
import io.ktor.utils.io.readUTF8Line
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

private val json = Json { ignoreUnknownKeys = true }

private data class TelegramUpdate(val updateId: Long, val chatId: Long, val text: String)

private data class ActiveGeneration(
    val job: Job,
    val messageId: Long,
)

private data class GenerationStats(
    val outputTokens: Int? = null,
    val generationSeconds: Double? = null,
)

private class TelegramBotException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)
private class LocalModelException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

private class TelegramApiClient(
    private val token: String,
    private val http: HttpClient,
) {
    private val endpoint = "https://api.telegram.org/bot$token"

    suspend fun getUpdates(offset: Long?, timeoutSeconds: Int): List<TelegramUpdate> {
        val response = http.submitForm(
            url = "$endpoint/getUpdates",
            formParameters = Parameters.build {
                append("timeout", timeoutSeconds.toString())
                offset?.let { append("offset", it.toString()) }
                append("allowed_updates", "[\"message\"]")
            },
        )
        val root = checked(response, "getUpdates")
        return root["result"]?.jsonArray.orEmpty().mapNotNull { item ->
            val update = item.jsonObject
            val message = update["message"]?.jsonObject ?: return@mapNotNull null
            val chatId = message["chat"]?.jsonObject?.get("id")?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: return@mapNotNull null
            val text = message["text"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            TelegramUpdate(update["update_id"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: return@mapNotNull null, chatId, text)
        }
    }

    suspend fun sendMessage(chatId: Long, text: String): Long {
        val response = http.post("$endpoint/sendMessage") {
            contentType(ContentType.Application.Json)
            setBody(buildJsonObject { put("chat_id", chatId); put("text", text.take(4096)) }.toString())
        }
        val root = checked(response, "sendMessage")
        return root["result"]?.jsonObject?.get("message_id")?.jsonPrimitive?.contentOrNull?.toLongOrNull()
            ?: throw TelegramBotException("Telegram не вернул message_id.")
    }

    suspend fun editMessage(chatId: Long, messageId: Long, text: String) {
        val response = http.post("$endpoint/editMessageText") {
            contentType(ContentType.Application.Json)
            setBody(buildJsonObject {
                put("chat_id", chatId)
                put("message_id", messageId)
                put("text", text.take(4096).ifBlank { "…" })
            }.toString())
        }
        checked(response, "editMessageText")
    }

    private suspend fun checked(response: HttpResponse, operation: String): JsonObject {
        val body = response.bodyAsText()
        val root = runCatching { json.parseToJsonElement(body).jsonObject }
            .getOrElse { throw TelegramBotException("Telegram вернул некорректный JSON для $operation.") }
        if (response.status != HttpStatusCode.OK || root["ok"]?.jsonPrimitive?.contentOrNull != "true") {
            val description = root["description"]?.jsonPrimitive?.contentOrNull ?: "неизвестная ошибка"
            throw TelegramBotException("Telegram $operation: ${response.status.value}, $description")
        }
        return root
    }
}

private class OllamaStreamingClient(
    private val model: String,
    private val baseUrl: String,
    private val http: HttpClient,
) {
    suspend fun generate(prompt: String, onDelta: suspend (String) -> Unit): GenerationStats {
        val response = http.post("${baseUrl.trimEnd('/')}/api/generate") {
            contentType(ContentType.Application.Json)
            accept(ContentType.Application.Json)
            setBody(buildJsonObject {
                put("model", model)
                put("prompt", prompt)
                put("stream", true)
                put("keep_alive", "5m")
                put("options", buildJsonObject { put("temperature", 0); put("num_predict", 512); put("num_ctx", 4096) })
            }.toString())
        }
        if (response.status.value !in 200..299) {
            throw LocalModelException("Ollama вернул HTTP ${response.status.value}: ${response.bodyAsText().take(500)}")
        }

        var outputTokens: Int? = null
        var generationSeconds: Double? = null
        val channel = response.bodyAsChannel()
        while (!channel.isClosedForRead) {
            val line = channel.readUTF8Line() ?: break
            if (line.isBlank()) continue
            val node = runCatching { json.parseToJsonElement(line).jsonObject }
                .getOrElse { throw LocalModelException("Ollama вернул некорректный поток JSON.") }
            node["error"]?.jsonPrimitive?.contentOrNull?.let { throw LocalModelException(it) }
            val delta = node["response"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (delta.isNotEmpty()) onDelta(delta)
            if (node["done"]?.jsonPrimitive?.contentOrNull == "true") {
                outputTokens = node["eval_count"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
                generationSeconds = node["eval_duration"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()?.let { it / 1_000_000_000.0 }
            }
        }
        return GenerationStats(outputTokens, generationSeconds)
    }
}

private class Day27TelegramBot(
    private val telegram: TelegramApiClient,
    private val ollama: OllamaStreamingClient,
    private val scope: CoroutineScope,
) {
    private val active = ConcurrentHashMap<Long, ActiveGeneration>()
    private val generated = AtomicLong(0)

    suspend fun handle(update: TelegramUpdate) {
        val command = update.text.trim()
        when {
            command == "/start" || command == "/help" -> telegram.sendMessage(update.chatId, helpText())
            command == "/status" -> status(update.chatId)
            command == "/cancel" -> cancel(update.chatId)
            command.startsWith("/") -> telegram.sendMessage(update.chatId, "Неизвестная команда. Используйте /help.")
            command.isBlank() -> Unit
            else -> ask(update.chatId, command)
        }
    }

    private suspend fun status(chatId: Long) {
        val current = active[chatId]
        telegram.sendMessage(chatId, if (current == null) "Режим: локальная модель готова к запросу." else "Режим: локальная модель сейчас генерирует ответ.")
    }

    private suspend fun cancel(chatId: Long) {
        val current = active.remove(chatId)
        if (current == null) {
            telegram.sendMessage(chatId, "Активной генерации нет.")
            return
        }
        current.job.cancel()
        telegram.sendMessage(chatId, "Генерация остановлена.")
    }

    private suspend fun ask(chatId: Long, prompt: String) {
        val existing = active[chatId]
        if (existing != null && existing.job.isActive) {
            telegram.sendMessage(chatId, "Предыдущий запрос ещё считается. Дождитесь ответа или используйте /cancel.")
            return
        }

        val statusMessage = telegram.sendMessage(chatId, "⏳ Загружаю локальную модель…")
        val job = scope.launch {
            val answer = StringBuilder()
            var lastEditAt = 0L
            var lastSentText = "⏳ Загружаю локальную модель…"
            try {
                val stats = ollama.generate(prompt) { delta ->
                    answer.append(delta)
                    val now = System.currentTimeMillis()
                    if (now - lastEditAt >= 700 && answer.isNotEmpty()) {
                        lastEditAt = now
                        val candidate = "✍️ $answer".take(4096)
                        if (candidate != lastSentText) {
                            try {
                                telegram.editMessage(chatId, statusMessage, candidate)
                                lastSentText = candidate
                            } catch (failure: Exception) {
                                // If the user deleted the message or blocked the bot, stop local work too.
                                throw TelegramBotException("Telegram-сообщение больше недоступно.", failure)
                            }
                        }
                    }
                }
                if (answer.isEmpty()) throw LocalModelException("Локальная модель вернула пустой ответ.")
                val suffix = stats.outputTokens?.let { "\n\n[локально · $it токенов]" }.orEmpty()
                val finalText = answer.toString() + suffix
                val chunks = finalText.chunked(4096)
                val first = chunks.first()
                if (first != lastSentText) telegram.editMessage(chatId, statusMessage, first)
                chunks.drop(1).forEach { telegram.sendMessage(chatId, it) }
                generated.incrementAndGet()
            } catch (_: CancellationException) {
                try {
                    telegram.editMessage(chatId, statusMessage, "⏹ Генерация отменена.")
                } catch (_: Exception) {
                    // The user may have deleted or blocked the chat while cancelling.
                }
            } catch (failure: Exception) {
                val message = failure.message?.take(500) ?: "неизвестная ошибка"
                try {
                    telegram.editMessage(chatId, statusMessage, "⚠️ Локальная модель не смогла ответить: $message")
                } catch (_: Exception) {
                    // There is no useful delivery channel left for this error.
                }
            } finally {
                val current = active[chatId]
                if (current?.job == coroutineContext[Job]) active.remove(chatId, current)
            }
        }
        active[chatId] = ActiveGeneration(job, statusMessage)
    }

    fun summary(): String = "обработано ответов: ${generated.get()}"

    private fun helpText() = """
        Я отвечаю через локальную модель Ollama.

        Отправьте обычный текст — ответ появится по частям.
        /status — проверить состояние
        /cancel — остановить текущую генерацию
        /help — показать эту справку
    """.trimIndent()
}

private fun env(name: String, default: String? = null): String =
    System.getenv(name)?.trim()?.takeIf(String::isNotBlank)
        ?: default
        ?: error("Не задана переменная окружения $name.")

fun main() = runBlocking {
    val token = env("TELEGRAM_BOT_TOKEN")
    val model = env("OLLAMA_MODEL", "qwen2.5:3b")
    val ollamaUrl = env("OLLAMA_BASE_URL", "http://127.0.0.1:11434")
    val http = HttpClient(CIO) {
        install(HttpTimeout) {
            // Telegram long polling waits up to 25 seconds when there are no updates.
            requestTimeoutMillis = 40_000
            connectTimeoutMillis = 10_000
            socketTimeoutMillis = 40_000
        }
    }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val telegram = TelegramApiClient(token, http)
    val ollama = OllamaStreamingClient(model, ollamaUrl, http)
    val bot = Day27TelegramBot(telegram, ollama, scope)
    var offset: Long? = null
    println("День 27: Telegram-бот запущен. Модель=$model, Ollama=$ollamaUrl")
    println("Команды: /help, /status, /cancel. Остановка процесса: Ctrl+C.")
    try {
        while (scope.isActive) {
            try {
                val updates = telegram.getUpdates(offset, timeoutSeconds = 25)
                updates.forEach { update ->
                    offset = update.updateId + 1
                    scope.launch {
                        try {
                            bot.handle(update)
                        } catch (failure: Exception) {
                            println("Ошибка обработки update ${update.updateId}: ${failure.message}")
                        }
                    }
                }
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                println("Ошибка long polling: ${failure.message}. Повтор через 3 секунды.")
                delay(3_000)
            }
        }
    } finally {
        scope.coroutineContext[Job]?.cancelAndJoin()
        http.close()
        println("Telegram-бот остановлен. ${bot.summary()}")
    }
}
