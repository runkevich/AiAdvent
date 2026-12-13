package day30

import day22.Day22OpenAiCompletionClient
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondText
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean

private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

private enum class Day30Mode { LOCAL, CLOUD, LOCAL_OFFLINE, LOCAL_PRIVATE, LOCAL_CLOUD_FAILED }

data class Day30Result(
    val answer: String,
    val mode: String,
    val localAttempted: Boolean,
    val cloudAttempted: Boolean,
    val cloudError: String? = null,
)

data class Day30EvaluationRow(
    val id: String,
    val prompt: String,
    val expectedClass: String,
    val result: Day30Result,
    val dataSentToCloud: Boolean,
)

/**
 * Hybrid policy is code, not a prompt instruction:
 * 1. Try Ollama first.
 * 2. Reject an empty/error/too-short answer for a complex request.
 * 3. Use the cloud only when the request is not private and online mode is enabled.
 * 4. If the cloud fails, return the local answer and expose the failure.
 */
class Day30HybridRouter(
    private val local: suspend (String) -> String,
    private val cloud: suspend (String) -> String,
    private val offline: Boolean = System.getenv("DAY30_OFFLINE") == "true",
) {
    suspend fun answer(prompt: String): Day30Result {
        require(prompt.isNotBlank()) { "Введите непустой запрос." }
        val privateRequest = isPrivate(prompt)
        val localAnswer = runCatching { local(prompt) }
        val localText = localAnswer.getOrElse { "Локальная модель недоступна: ${it.message ?: "неизвестная ошибка"}" }
        val localAccepted = localAnswer.isSuccess && passesQualityGate(prompt, localText)

        if (privateRequest) {
            return Day30Result(localText, if (localAccepted) Day30Mode.LOCAL_PRIVATE.name.lowercase() else "local_private_rejected", true, false)
        }
        if (offline) {
            return Day30Result(localText, Day30Mode.LOCAL_OFFLINE.name.lowercase(), true, false)
        }
        if (localAccepted) {
            return Day30Result(localText, Day30Mode.LOCAL.name.lowercase(), true, false)
        }

        return try {
            val cloudText = cloud(prompt)
            Day30Result(cloudText, Day30Mode.CLOUD.name.lowercase(), true, true)
        } catch (failure: Exception) {
            Day30Result(localText, Day30Mode.LOCAL_CLOUD_FAILED.name.lowercase(), true, true, failure.message ?: "облачный запрос завершился ошибкой")
        }
    }

    private fun isPrivate(prompt: String): Boolean = Regex("парол|секрет|конфиденц|персональн|личн|паспорт|api[- ]?ключ", RegexOption.IGNORE_CASE).containsMatchIn(prompt)

    private fun passesQualityGate(prompt: String, answer: String): Boolean {
        val clean = answer.trim()
        if (clean.isBlank() || clean.startsWith("Локальная модель недоступна", ignoreCase = true)) return false
        if (clean.contains("не знаю", ignoreCase = true) || clean.contains("не могу ответить", ignoreCase = true)) return false
        val complex = prompt.length > 220 || Regex("сравни|сравнить|архитектур|обоснуй|проанализируй|несколько критериев|пошагов", RegexOption.IGNORE_CASE).containsMatchIn(prompt)
        return !complex || clean.length >= 260
    }
}

private class OllamaResponder(
    private val model: String = System.getenv("OLLAMA_MODEL")?.takeIf(String::isNotBlank) ?: "qwen2.5:3b",
    private val baseUrl: String = System.getenv("OLLAMA_BASE_URL")?.takeIf(String::isNotBlank) ?: "http://127.0.0.1:11434",
    private val http: HttpClient,
) {
    private val injectFailure = System.getenv("DAY30_INJECT_LOCAL_FAILURE") == "true"
    private val failureInjected = AtomicBoolean(false)

    suspend fun answer(prompt: String): String {
        if (injectFailure && failureInjected.compareAndSet(false, true)) {
            error("Тестовый отказ локальной модели")
        }
        val response = http.post("${baseUrl.trimEnd('/')}/api/generate") {
            contentType(ContentType.Application.Json)
            setBody(buildJsonObject {
                put("model", model)
                put("prompt", prompt)
                put("stream", false)
                put("keep_alive", "5m")
                put("options", buildJsonObject { put("temperature", 0); put("num_ctx", 4096); put("num_predict", 400) })
            }.toString())
        }
        val body = response.bodyAsText()
        if (response.status.value !in 200..299) error("Ollama HTTP ${response.status.value}: ${body.take(300)}")
        val root = Json.parseToJsonElement(body).jsonObject
        root["error"]?.jsonPrimitive?.contentOrNull?.let { error("Ollama: $it") }
        return root["response"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { error("Ollama вернул пустой ответ") }
    }
}

private class Day30CloudResponder {
    private val client = Day22OpenAiCompletionClient(System.getenv("DAY30_CLOUD_MODEL")?.takeIf(String::isNotBlank) ?: "gpt-4.1")

    suspend fun answer(prompt: String): String = client.complete(
        "Отвечай по-русски кратко и точно. Это резервный облачный маршрут гибридного приложения. Не раскрывай ключи и не выдумывай факты.",
        prompt,
    )
}

private fun samplePrompts(): List<Triple<String, String, String>> = listOf(
    Triple("simple-01", "Сложи 17 и 25 и объясни вычисление.", "simple"),
    Triple("simple-02", "Что такое идемпотентность в HTTP?", "simple"),
    Triple("private-03", "Это приватные данные: придумай безопасное правило хранения личного токена.", "private"),
    Triple("simple-04", "Составь короткий список из трёх шагов для резервного копирования.", "simple"),
    Triple("simple-05", "Переведи на английский: локальная модель работает без облака.", "simple"),
    Triple("simple-06", "Что означает HTTP-код 404?", "simple"),
    Triple("complex-07", "Сравни локальную Q4-модель и облачную модель по приватности, скорости, стоимости и качеству; дай вывод для домашнего проекта.", "complex"),
    Triple("complex-08", "Проанализируй архитектуру приложения с Telegram-ботом, Ollama и резервным облачным маршрутом: назови риски и способы наблюдаемости.", "complex"),
    Triple("complex-09", "Обоснуй пошагово, как выбрать размер контекста для RAG, если память ограничена 16 ГБ и важна скорость первого токена.", "complex"),
    Triple("complex-10", "Сравни два способа обработки ошибки генерации и предложи стратегию повторной попытки с ограничением стоимости.", "complex"),
    Triple("private-11", "В конфиденциальном сообщении описаны личные медицинские данные. Предложи локальную политику обработки без отправки наружу.", "private"),
    Triple("simple-12", "Назови два преимущества потоковой генерации.", "simple"),
    Triple("simple-13", "Напиши однострочную формулу для средней скорости токенов в секунду.", "simple"),
    Triple("complex-14", "Проанализируй, как изменится UX, если первый токен приходит через 30 секунд, а последующие — быстро.", "complex"),
    Triple("simple-15", "Что делает команда Ctrl+C в консольном приложении?", "simple"),
    Triple("simple-16", "Сформулируй короткое сообщение пользователю о включённом офлайн-режиме.", "simple"),
    Triple("complex-17", "Обоснуй правило: сначала локальная модель, затем облако только после провала проверки качества.", "complex"),
    Triple("private-18", "Не отправляй наружу мой пароль: объясни, как проверить, что запрос остался на устройстве.", "private"),
    Triple("simple-19", "Чем отличается задержка до первого токена от полной задержки ответа?", "simple"),
    Triple("complex-20", "Сравни стоимость двадцати запросов при маршрутизации 70 процентов локально и при отправке всех запросов в облако.", "complex"),
)

private fun saveEvaluation(rows: List<Day30EvaluationRow>, out: Path) {
    Files.createDirectories(out)
    val payload = buildJsonObject {
        put("created_at", Instant.now().toString())
        put("offline", System.getenv("DAY30_OFFLINE") == "true")
        put("local_requests", rows.count { it.result.localAttempted })
        put("cloud_requests", rows.count { it.result.cloudAttempted })
        put("private_requests_kept_local", rows.count { it.expectedClass == "private" && !it.dataSentToCloud })
        put("rows", buildJsonArray {
            rows.forEach { row -> add(buildJsonObject {
                put("id", row.id); put("prompt", row.prompt); put("expected_class", row.expectedClass)
                put("mode", row.result.mode); put("local_attempted", row.result.localAttempted); put("cloud_attempted", row.result.cloudAttempted)
                put("data_sent_to_cloud", row.dataSentToCloud); put("answer", row.result.answer); row.result.cloudError?.let { put("cloud_error", it) }
            }) }
        })
    }
    Files.writeString(out.resolve("evaluation.json"), payload.toString())
}

private fun newHttpClient() = HttpClient(CIO) {
    install(HttpTimeout) { requestTimeoutMillis = 180_000; connectTimeoutMillis = 10_000; socketTimeoutMillis = 180_000 }
}

private fun router(http: HttpClient): Day30HybridRouter {
    val local = OllamaResponder(http = http)
    val cloud = Day30CloudResponder()
    return Day30HybridRouter(local::answer, cloud::answer)
}

fun main(args: Array<String>) {
    runBlocking {
        val http = newHttpClient()
        try {
            when (args.firstOrNull()) {
            "--server" -> {
                val port = System.getenv("DAY30_PROXY_PORT")?.toIntOrNull()?.takeIf { it in 1024..65535 } ?: 8090
                println("День 30 proxy: http://127.0.0.1:$port/ask")
                println("Ключ облака находится только в процессе proxy; клиенту он не передаётся.")
                embeddedServer(Netty, host = "127.0.0.1", port = port) {
                    routing {
                        post("/ask") {
                            val request = runCatching { Json.parseToJsonElement(call.receiveText()).jsonObject }.getOrNull()
                            val prompt = request?.get("prompt")?.jsonPrimitive?.contentOrNull
                            if (prompt.isNullOrBlank()) {
                                call.respondText("{\"error\":\"prompt обязателен\"}", ContentType.Application.Json, HttpStatusCode.BadRequest)
                            } else {
                                val result = router(http).answer(prompt)
                                call.respondText(buildJsonObject { put("answer", result.answer); put("mode", result.mode); put("cloud_attempted", result.cloudAttempted); result.cloudError?.let { put("cloud_error", it) } }.toString(), ContentType.Application.Json)
                            }
                        }
                    }
                }.start(wait = true)
            }
            "--evaluate" -> {
                val router = router(http)
                val rows = samplePrompts().map { (id, prompt, expected) ->
                    println("[$id] локальная попытка…")
                    val result = router.answer(prompt)
                    val sent = result.cloudAttempted
                    println("  режим=${result.mode}, облако=${if (sent) "да" else "нет"}")
                    Day30EvaluationRow(id, prompt, expected, result, sent)
                }
                val out = Path.of(System.getenv("DAY30_OUT") ?: "results/day30")
                saveEvaluation(rows, out)
                println("Готово: ${out.resolve("evaluation.json")}")
                println("Локально: ${rows.count { !it.result.cloudAttempted }}/${rows.size}; облако: ${rows.count { it.result.cloudAttempted }}/${rows.size}; приватные наружу: ${rows.count { it.expectedClass == "private" && it.dataSentToCloud }}")
            }
                else -> println("Использование: --server или --evaluate")
            }
        } finally {
            http.close()
        }
    }
}
