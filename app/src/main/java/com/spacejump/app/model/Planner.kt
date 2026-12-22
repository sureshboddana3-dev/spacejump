// Changed for the private build of SpaceJump (2026-12-22): no screenshot, no image in any
// request, one allowed host. See MODIFICATIONS.md.
package com.spacejump.app.model

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

class PlannerException(message: String) : Exception(message)

interface Planner {
    val name: String
    suspend fun plan(request: PlanRequest, onMove: suspend (Move) -> Unit)

    /** Opens the connection ahead of the first request, so that request doesn't wait for it. */
    suspend fun warm() {}

    /** Where the last request's time went, for the session log: waiting for the service, then the model's answer. */
    val lastTiming: String? get() = null
}

object Models {
    /**
     * The one brain. Google's Flash-Lite on AI Studio's free tier: the free tier with the most
     * requests a day, and the only model this build asks for.
     */
    const val BRAIN = "gemini-3.5-flash-lite"
}

/**
 * Where a planner's requests go. The private build has one provider: Google AI Studio. There is
 * no OpenRouter entry, and no header of any other service, because the host allowlist in [Net]
 * would refuse them anyway.
 */
enum class Provider(val label: String, val url: String, val warmUrl: String) {
    GEMINI(
        "Google AI Studio",
        "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
        "https://generativelanguage.googleapis.com/v1beta/openai/models",
    ),
}

/**
 * The request body for one step: the instructions, the goal and the screen as text. There is no
 * image branch at all, so no body this app builds can carry a picture.
 */
fun requestBody(modelId: String, request: PlanRequest): JSONObject {
    val content = JSONArray().put(JSONObject().put("type", "text").put("text", Brief.user(request)))
    return JSONObject()
        .put("model", modelId)
        .put("stream", true)
        .put("max_tokens", 400)
        .put("temperature", 0)
        .put(
            "messages", JSONArray()
                .put(JSONObject().put("role", "system").put("content", Brief.system(request)))
                .put(JSONObject().put("role", "user").put("content", content))
        )
        // As little thinking as the model allows: phone steps need speed, not long reasoning.
        .put("reasoning_effort", "minimal")
}

/** Asks one model, over one allowed host, for the next moves. */
class ModelPlanner(
    private val modelId: String = Models.BRAIN,
    apiKey: String,
    private val provider: Provider = Provider.GEMINI,
    /** Only for tests: send requests here instead of the provider's address. */
    private val urlOverride: String? = null,
    /** Only for tests: a client of its own, with the test server's host allowed. */
    private val client: OkHttpClient? = null,
) : Planner {
    private val apiKey = ApiKeys.clean(apiKey)
    override val name: String = modelId

    /** Google's own key header, used when its Bearer form of the key is turned down. */
    private var googleHeader = false

    @Volatile
    override var lastTiming: String? = null
        private set

    private class Retryable(message: String) : Exception(message)

    private val http: OkHttpClient by lazy { client ?: Net.client(connectSeconds = 10, readSeconds = 20) }

    override suspend fun plan(request: PlanRequest, onMove: suspend (Move) -> Unit) {
        var produced = false
        val counting: suspend (Move) -> Unit = { produced = true; onMove(it) }
        for (n in 1..3) {
            try {
                attempt(request, counting)
                return
            } catch (e: Retryable) {
                if (produced || n == 3) throw PlannerException(e.message ?: "$name failed")
                delay(400L * n)
            }
        }
    }

    private suspend fun attempt(request: PlanRequest, onMove: suspend (Move) -> Unit) {
        lastTiming = null
        val payload = requestBody(modelId, request).toString()

        val builder = Request.Builder()
            .url(urlOverride ?: provider.url)
            .header("Accept", "text/event-stream")
        if (googleHeader) builder.header("x-goog-api-key", apiKey) else builder.header("Authorization", "Bearer $apiKey")
        val sentAt = System.nanoTime()
        var answeredAt = 0L
        var firstAt = 0L
        val call = http.newCall(builder.post(payload.toRequestBody("application/json".toMediaType())).build())
        val cancelHook = currentCoroutineContext()[Job]?.invokeOnCompletion { call.cancel() }
        val stream = MoveStream()
        try {
            withContext(Dispatchers.IO) {
                call.execute().use { response ->
                    answeredAt = System.nanoTime()
                    if (!response.isSuccessful) {
                        val why = reason(response.body?.string())
                        val code = response.code
                        if (code == 429) {
                            // A free tier's per-minute or daily limit: waiting a second won't help.
                            val wait = response.header("Retry-After")?.toLongOrNull()
                            throw PlannerException(freeLimit(provider, name, wait))
                        }
                        if (provider == Provider.GEMINI && !googleHeader && code in listOf(400, 401, 403)) {
                            googleHeader = true
                            throw Retryable("$name: trying Google's own key header")
                        }
                        if (code == 401 || code == 403) throw PlannerException(keyProblem(provider, name, code, why))
                        if (code == 402) throw PlannerException("$name: ${provider.label} says this account can't pay for the request ($why)")
                        if (code == 408 || code >= 500) throw Retryable("$name: HTTP $code $why".trim())
                        throw PlannerException("$name: HTTP $code $why".trim())
                    }
                    val source = response.body?.source() ?: throw PlannerException("$name: empty response")
                    while (true) {
                        val line = source.readUtf8Line() ?: break
                        if (!line.startsWith("data:")) continue
                        val data = line.substring(5).trim()
                        if (data == "[DONE]") break
                        val event = try {
                            JSONObject(data)
                        } catch (e: Exception) {
                            null
                        } ?: continue
                        event.optJSONObject("error")?.let { throw PlannerException("$name: ${it.optString("message")}") }
                        val delta = event.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta") ?: continue
                        if (delta.isNull("content")) continue
                        if (firstAt == 0L) firstAt = System.nanoTime()
                        val moves = stream.push(delta.optString("content"))
                        if (moves.isNotEmpty()) withContext(Dispatchers.Main) { moves.forEach { onMove(it) } }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: PlannerException) {
            throw e
        } catch (e: Retryable) {
            throw e
        } catch (e: IOException) {
            throw Retryable("$name: ${e.message ?: "network error"}")
        } finally {
            cancelHook?.dispose()
            if (answeredAt > 0) {
                fun ms(from: Long, to: Long) = String.format(java.util.Locale.US, "%.1fs", (to - from) / 1e9)
                lastTiming = "$name: service answered in ${ms(sentAt, answeredAt)}" +
                    (if (firstAt > 0) ", first words ${ms(answeredAt, firstAt)} later" else "") +
                    ", sent ${payload.length / 1000} k characters"
            }
        }
    }

    override suspend fun warm() {
        try {
            withContext(Dispatchers.IO) {
                http.newCall(Request.Builder().url(provider.warmUrl).head().build()).execute().close()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Only a head start: the first real request connects anyway.
        }
    }

    private fun reason(body: String?): String {
        if (body.isNullOrBlank()) return ""
        return try {
            JSONObject(body).optJSONObject("error")?.optString("message") ?: body.take(120)
        } catch (e: Exception) {
            body.take(120)
        }
    }
}

/** The service turned the key down. Said plainly, with where to fix it. */
fun keyProblem(provider: Provider, model: String, code: Int, why: String): String =
    "$model: ${provider.label} didn't accept the key (HTTP $code${if (why.isNotEmpty()) ", $why" else ""}). " +
        "Paste the key again in SpaceJump Settings."

/** The free tier said no because its per-minute or daily allowance is used up. */
fun freeLimit(provider: Provider, model: String, retryAfterSeconds: Long?): String =
    "$model: the free ${provider.label} limit is used up for now" +
        (retryAfterSeconds?.let { " (try again in about $it s)" } ?: " (per minute or per day)")

/**
 * The main model, with a backup that steps in when the main one fails or is slow. The private
 * build has one model, so [backup] is null and this simply runs [main]; the class stays because
 * the session code and the tests use it.
 */
class BackedUpPlanner(
    private val main: Planner,
    private val backup: Planner?,
    private val note: (String) -> Unit = {},
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    /** Ask the backup too when the main model is slow. Off when there is only one model. */
    private val race: Boolean = true,
) : Planner {
    override val name: String get() = main.name

    override suspend fun warm() = main.warm()

    @Volatile private var served: Planner = main
    override val lastTiming: String? get() = served.lastTiming

    /** The main model's recent times to its first move, newest last. */
    private val firstMoveMs = ArrayDeque<Long>()
    private var restUntil = 0L

    private fun hedgeAfter(): Long {
        if (firstMoveMs.isEmpty()) return HEDGE_MAX_MS
        val usual = firstMoveMs.sorted()[firstMoveMs.size / 2]
        return (usual * 16 / 10).coerceIn(HEDGE_MIN_MS, HEDGE_MAX_MS)
    }

    override suspend fun plan(request: PlanRequest, onMove: suspend (Move) -> Unit) {
        val backup = backup
        if (backup == null) {
            served = main
            main.plan(request, onMove)
            return
        }
        val first = when {
            request.stuck -> backup.also { note("Stuck, so asking the stronger model ${backup.name}") }
            clock() < restUntil -> backup
            else -> main
        }
        val second = if (first === main) backup else main
        val winner = java.util.concurrent.atomic.AtomicReference<Planner?>(null)
        val started = clock()
        fun relay(p: Planner): suspend (Move) -> Unit = { move ->
            val won = winner.compareAndSet(null, p)
            if (won && p === main) {
                firstMoveMs.addLast(clock() - started)
                while (firstMoveMs.size > 8) firstMoveMs.removeFirst()
            }
            if (won) served = p
            if (winner.get() === p) onMove(move)
        }
        coroutineScope {
            val done = Channel<Pair<Planner, Exception?>>(2)
            val jobs = HashMap<Planner, Job>()
            fun start(p: Planner) {
                jobs[p] = launch {
                    val error = try {
                        p.plan(request, relay(p))
                        null
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        e
                    }
                    done.send(p to error)
                }
            }
            start(first)
            val hedge = launch {
                if (!race) return@launch
                delay(hedgeAfter())
                if (winner.get() == null && jobs[second] == null) {
                    note("${first.name} is slow, asking ${second.name} too")
                    start(second)
                }
            }
            try {
                while (true) {
                    val (p, error) = done.receive()
                    val won = winner.get()
                    if (error == null) {
                        if (won == null || won === p) {
                            served = p
                            return@coroutineScope
                        }
                        continue
                    }
                    if (won === p) throw error
                    if (p === main && isLimit(error)) {
                        restUntil = clock() + REST_MS
                        note("${main.name} hit its limit, so ${backup.name} goes first for a minute")
                    }
                    val other = if (p === first) second else first
                    when {
                        jobs[other] == null -> {
                            note("${p.name} failed (${error.message?.substringAfter(": ")?.take(80)}), asking ${other.name}")
                            start(other)
                        }
                        jobs[other]?.isActive == true -> Unit
                        else -> throw error
                    }
                }
            } finally {
                hedge.cancel()
                jobs.values.forEach { it.cancel() }
            }
        }
    }

    private fun isLimit(e: Exception): Boolean {
        val m = e.message.orEmpty()
        return "limit is used up" in m || "429" in m || "rate limit" in m.lowercase()
    }

    private companion object {
        const val HEDGE_MIN_MS = 1400L
        const val HEDGE_MAX_MS = 3500L
        const val REST_MS = 60_000L
    }
}
