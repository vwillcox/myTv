package com.vwillcox.mytv.music.data

import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

class ServerException(val code: Int, message: String) : IOException(message)

fun Throwable.friendly(): String = when (this) {
    is ServerException -> message.orEmpty()
    is UnknownHostException -> "That address can't be found"
    is ConnectException -> "Nothing answered at that address"
    is SocketTimeoutException, is kotlinx.coroutines.TimeoutCancellationException -> "Music Assistant took too long to answer"
    else -> message ?: javaClass.simpleName
}

enum class Link { OFF, CONNECTING, ON, SIGNED_OUT }

/** How a sign-in went: a token for this TV alone, and the server that gave it. */
data class SignIn(val url: String, val server: ServerInfo, val token: String)

/**
 * The connection to Music Assistant: its WebSocket API, with every player and queue kept up to date from the events it
 * sends. It connects while anything [hold]s it, and again by itself when the connection drops.
 */
class Server(private val http: OkHttpClient, private val store: Store, private val scope: CoroutineScope) {
    private val _link = MutableStateFlow(Link.OFF)
    val link: StateFlow<Link> = _link
    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem
    private val _players = MutableStateFlow<Map<String, Player>>(emptyMap())
    val players: StateFlow<Map<String, Player>> = _players
    private val _queues = MutableStateFlow<Map<String, Queue>>(emptyMap())
    val queues: StateFlow<Map<String, Queue>> = _queues
    private val _events = MutableSharedFlow<Pair<String, String?>>(extraBufferCapacity = 64)
    /** Every event's name and what it's about. */
    val events: SharedFlow<Pair<String, String?>> = _events

    private class Call(val done: CompletableDeferred<JsonElement>) { val parts = ArrayList<JsonElement>() }

    private val holders = HashSet<String>()
    private var running: Job? = null
    @Volatile private var socket: WebSocket? = null
    private val calls = ConcurrentHashMap<String, Call>()
    private val ids = AtomicLong()

    @Synchronized fun hold(who: String) {
        holders += who
        if (running?.isActive != true) running = scope.launch(Dispatchers.IO) { keepConnected() }
    }

    @Synchronized fun release(who: String) {
        holders -= who
        if (holders.isEmpty()) stop()
    }

    /** Connects afresh, with whatever sign-in is kept now. */
    @Synchronized fun restart() {
        stop()
        _players.value = emptyMap()
        _queues.value = emptyMap()
        if (holders.isNotEmpty()) running = scope.launch(Dispatchers.IO) { keepConnected() }
    }

    private fun stop() {
        running?.cancel()
        running = null
        socket?.cancel()
        socket = null
        _link.value = Link.OFF
    }

    private suspend fun keepConnected() {
        var wait = 1000L
        while (scope.isActive) {
            val s = store.value
            if (s.url.isBlank() || s.token.isBlank()) { _link.value = Link.SIGNED_OUT; return }
            _link.value = Link.CONNECTING
            val closed = CompletableDeferred<Throwable?>()
            try {
                open(s, closed)
                wait = 1000L
                _problem.value = null
                _link.value = Link.ON
                closed.await()?.let { throw it }
            } catch (e: ServerException) {
                Log.w(LOG, "Refused: ${e.message}")
                _problem.value = e.friendly()
                // Wrong server or an ended sign-in won't mend by trying again.
                if (e.code == NOT_SIGNED_IN) { _link.value = Link.SIGNED_OUT; return }
            } catch (e: IOException) {
                Log.w(LOG, "Connection: $e")
                _problem.value = e.friendly()
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                _problem.value = e.friendly()
            } finally {
                socket?.cancel()
                socket = null
                calls.values.forEach { it.done.completeExceptionally(IOException("The connection closed")) }
                calls.clear()
            }
            _link.value = Link.CONNECTING
            delay(wait)
            wait = (wait * 2).coerceAtMost(30_000)
        }
    }

    private suspend fun open(s: Settings, closed: CompletableDeferred<Throwable?>) {
        val hello = CompletableDeferred<Reply>()
        closed.invokeOnCompletion { hello.completeExceptionally(it ?: IOException("The connection closed")) }
        socket = http.newWebSocket(Request.Builder().url(s.url.trimEnd('/').replaceFirst("http", "ws") + "/ws").build(), object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                val reply = runCatching { Lenient.decodeFromString<Reply>(text) }.getOrElse { Log.w(LOG, "Unreadable message: $it"); return }
                when {
                    reply.event != null -> onEvent(reply.event, reply.about, reply.data)
                    reply.id != null -> onReply(reply)
                    reply.serverId != null -> hello.complete(reply)
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { closed.complete(t as? IOException ?: IOException(t)) }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null); closed.complete(IOException("Music Assistant closed the connection")) }
        })
        withTimeout(15_000) {
            // The sign-in is only sent to the server that gave it, whatever answers at its address today.
            if (hello.await().serverId != s.serverId) throw ServerException(NOT_SIGNED_IN, "A different Music Assistant is at this address. Sign in to it to use it.")
            try {
                call("auth") { put("token", s.token) }
            } catch (e: ServerException) {
                throw ServerException(NOT_SIGNED_IN, "Music Assistant ended this TV's sign-in. Sign in again.")
            }
            _players.value = ask<List<Player>>("players/all").associateBy { it.id }
            _queues.value = ask<List<Queue>>("player_queues/all").associateBy { it.id }
        }
    }

    private fun onReply(reply: Reply) {
        val call = calls[reply.id] ?: return
        if (reply.error != null) {
            calls.remove(reply.id)
            call.done.completeExceptionally(ServerException(reply.error, reply.details ?: "Error ${reply.error}"))
            return
        }
        // A long list comes in parts, the last not marked as one.
        if (reply.partial || call.parts.isNotEmpty()) (reply.result as? JsonArray)?.let { call.parts.addAll(it) }
        if (reply.partial) return
        calls.remove(reply.id)
        call.done.complete(if (call.parts.isNotEmpty()) JsonArray(call.parts) else reply.result ?: JsonNull)
    }

    private fun onEvent(event: String, about: String?, data: JsonElement?) {
        runCatching {
            when (event) {
                "player_added", "player_updated" -> data?.let { Lenient.decodeFromJsonElement<Player>(it) }?.let { p -> _players.update { it + (p.id to p) } }
                "player_removed" -> about?.let { id -> _players.update { it - id } }
                "queue_added", "queue_updated" -> data?.let { Lenient.decodeFromJsonElement<Queue>(it) }?.let { q -> _queues.update { it + (q.id to q) } }
                "queue_time_updated" -> (data as? JsonPrimitive)?.doubleOrNull?.let { at ->
                    val now = System.currentTimeMillis() / 1000.0
                    _queues.update { all -> all[about]?.let { all + (it.id to it.copy(elapsed = at, elapsedAt = now)) } ?: all }
                }
            }
        }.onFailure { Log.w(LOG, "$event: $it") }
        _events.tryEmit(event to about)
    }

    suspend fun call(command: String, args: JsonObjectBuilder.() -> Unit = {}): JsonElement {
        val id = ids.incrementAndGet().toString()
        val call = Call(CompletableDeferred())
        calls[id] = call
        val text = buildJsonObject { put("message_id", id); put("command", command); putJsonObject("args", args) }.toString()
        try {
            if (socket?.send(text) != true) throw IOException("Not connected to Music Assistant")
            return withTimeout(30_000) { call.done.await() }
        } finally {
            calls.remove(id)
        }
    }

    suspend inline fun <reified T> ask(command: String, noinline args: JsonObjectBuilder.() -> Unit = {}): T {
        val result = call(command, args)
        return withContext(Dispatchers.Default) { Lenient.decodeFromJsonElement<T>(result) }
    }

    /** Waits up to [ms] for the connection, for something asked for as the app starts. */
    suspend fun ready(ms: Long = 15_000) { withTimeout(ms) { link.first { it == Link.ON } } }

    /** Where a picture can be fetched, at one of the sizes Music Assistant makes. No sign-in is needed for these. */
    fun url(picture: Picture?, size: Int = 512): String? = when {
        picture == null -> null
        picture.proxyId != null -> "${store.value.url.trimEnd('/')}/imageproxy/${picture.proxyId}?size=$size&fmt=jpeg"
        picture.remote && picture.path.startsWith("http") -> picture.path
        else -> null
    }

    suspend fun info(url: String): ServerInfo = withContext(Dispatchers.IO) {
        val info = Lenient.decodeFromString<ServerInfo>(fetch(Request.Builder().url("$url/info").build()))
        if (info.id.isBlank()) throw IOException("That isn't Music Assistant")
        if (info.schema < MIN_SCHEMA) throw IOException("Music Assistant ${info.version} is too old for this app. Update it to 2.7 or later.")
        info
    }

    /** Signs in, and swaps the short-lived sign-in for one made for this TV, which lasts until it's revoked. */
    suspend fun signIn(address: String, user: String, password: String, device: String): SignIn = withContext(Dispatchers.IO) {
        val url = normalise(address)
        val server = info(url)
        val reply = Lenient.parseToJsonElement(post("$url/auth/login", null, buildJsonObject {
            putJsonObject("credentials") { put("username", user); put("password", password) }
        })).jsonObject
        val session = reply["token"]?.jsonPrimitive?.contentOrNull
        if (reply["success"]?.jsonPrimitive?.booleanOrNull != true || session == null) {
            throw ServerException(NOT_SIGNED_IN, reply["error"]?.jsonPrimitive?.contentOrNull ?: "Wrong name or password")
        }
        val own = runCatching {
            Lenient.parseToJsonElement(post("$url/api", session, buildJsonObject {
                put("command", "auth/token/create"); putJsonObject("args") { put("name", device) }
            })).jsonPrimitive.content
        }.getOrNull()
        SignIn(url, server, own ?: session)
    }

    private fun post(url: String, token: String?, body: JsonObject): String =
        fetch(Request.Builder().url(url).post(body.toString().toRequestBody("application/json".toMediaType())).apply { if (token != null) header("Authorization", "Bearer $token") }.build())

    private fun fetch(request: Request): String = http.newCall(request).execute().use { res ->
        val body = res.body.string()
        if (res.code == 401 || res.code == 403) throw ServerException(NOT_SIGNED_IN, "Wrong name or password")
        if (!res.isSuccessful) throw ServerException(res.code, "Music Assistant answered ${res.code}")
        body
    }

    companion object {
        const val LOG = "myTvMusic"
        const val NOT_SIGNED_IN = 401
        /** The first with signing in, in Music Assistant 2.7. */
        private const val MIN_SCHEMA = 28

        /** An address as typed, "192.168.1.5" or "music.local:8095", as a full one. */
        fun normalise(typed: String): String {
            val text = typed.trim().trimEnd('/')
            val full = if ("://" in text) text else "http://$text"
            val url = full.toHttpUrlOrNull() ?: throw IOException("That isn't an address")
            val port = if (url.scheme == "http" && Regex(":\\d+$").find(full) == null) 8095 else url.port
            return url.newBuilder().port(port).build().toString().trimEnd('/')
        }
    }
}
