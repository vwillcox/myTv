package com.vwillcox.mytv.music.sendspin

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** What the speaker tells the server about itself. */
data class SpeakerSettings(val volume: Int = 100, val muted: Boolean = false, val outputDelayMs: Int = 0)

enum class Trust {
    /** Not paired: the server has to approve or pair this TV before it plays anything here. */
    NONE,
    /** Mid-pairing, on the secret in the pairing token. */
    PAIRING,
    /** Both sides hold a key of their own for each other. */
    PAIRED,
}

/**
 * One connection to Music Assistant as a Sendspin speaker (https://github.com/Sendspin/spec, player@v1), through the
 * `/sendspin` door on Music Assistant's own port, which takes the same sign-in as its API. Plays 48 kHz 16-bit stereo
 * PCM, which the server converts everything to.
 *
 * It knows nothing of Android: [clockUs] is the clock audio is timed by, and [events] is where the sound goes. All
 * messages arrive on OkHttp's one reader thread for the socket, in order.
 */
class SendspinClient(
    private val http: OkHttpClient,
    private val url: String,
    private val token: String,
    private val name: String,
    private val model: String,
    private val maker: String,
    private val version: String,
    private val identity: () -> Identity,
    private val events: Events,
    private val clockUs: () -> Long = { System.nanoTime() / 1000 },
) {
    interface Events {
        fun onReady(trust: Trust)
        /** Keep [psk] for [serverId] for good; it's how this server and TV know each other from now on. */
        fun onPaired(serverId: String, psk: String)
        fun onUnpaired(serverId: String)
        fun onStreamStart()
        /** Interleaved 16-bit little-endian stereo in [data] from [offset], to be heard at [serverUs] by the server's clock. */
        fun onAudio(serverUs: Long, data: ByteArray, offset: Int)
        /** Forget what's queued, or only what's at or after [fromServerUs]. */
        fun onClear(fromServerUs: Long?)
        fun onStreamEnd()
        fun onVolume(volume: Int)
        fun onMute(muted: Boolean)
        fun onOutputDelay(ms: Int)
        fun settings(): SpeakerSettings
        fun onClosed(reason: String)
    }

    val clock = TimeFilter()

    private val lock = Any()
    private var socket: WebSocket? = null
    private var timer: ScheduledExecutorService? = null
    private var keys: NoiseKeys? = null
    private var pending: NoiseKeys? = null
    private var clientInit = ""
    private var serverInit: String? = null
    private var serverId = ""
    private var authed = false
    private var closed = false
    private var psk = Identity.SentinelPsk
    @Volatile private var trust = Trust.NONE
    private var roles = emptySet<String>()
    private var activities = emptySet<String>()
    private var activated = false
    private var stateSent = false
    private var streaming = false
    private var pairings = 0
    private var offeredPsk: String? = null

    private var fragment: ByteArrayOutputStream? = null
    private var fragmentType = 0

    // A burst of clock messages, one at a time; the quickest answer is the one believed.
    private var burstLeft = 0
    private var burstSentAt = 0L
    private var best: Triple<Long, Long, Long>? = null

    fun connect() {
        // Never compressed: the payloads are ciphertext.
        socket = http.newWebSocket(Request.Builder().url(url).build(), Listener())
        timer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "sendspin-clock").apply { isDaemon = true } }
    }

    fun close(reason: String = "shutdown") {
        if (synchronized(lock) { closed }) return
        runCatching { if (activated) send("client/goodbye") { put("reason", reason) } }
        finish("Closed", tell = false)
    }

    /** Tells the server the volume, mute or delay changed here. */
    fun reportState() {
        if (stateSent) sendState()
    }

    private fun finish(reason: String, tell: Boolean = true) {
        synchronized(lock) { if (closed) return; closed = true }
        timer?.shutdownNow()
        socket?.close(1000, null)
        socket?.cancel()
        if (streaming) { streaming = false; events.onStreamEnd() }
        if (tell) events.onClosed(reason)
    }

    private inner class Listener : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            webSocket.send(buildJsonObject { put("type", "auth"); put("token", token) }.toString())
        }

        override fun onMessage(webSocket: WebSocket, text: String) = guarded { onText(webSocket, text) }
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) = guarded { onBinary(bytes.toByteArray(), clockUs()) }
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = finish(reason.ifBlank { "The server closed the connection" })
        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = finish(reason.ifBlank { "The server closed the connection" })
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = finish(t.message ?: t.javaClass.simpleName)

        /** Anything malformed or that doesn't decrypt ends the connection, as the protocol asks. */
        private fun guarded(block: () -> Unit) {
            if (synchronized(lock) { closed }) return
            try { block() } catch (e: Exception) { finish("Protocol: ${e.message ?: e.javaClass.simpleName}") }
        }
    }

    // --- Handshake -------------------------------------------------------------------------------------------------

    private fun onText(ws: WebSocket, text: String) {
        check(keys == null) { "Plain text after encryption began" }
        val message = Json.parseToJsonElement(text).jsonObject
        val payload = message["payload"] as? JsonObject
        when (message.str("type")) {
            "auth_ok" -> {
                check(!authed) { "Signed in twice" }
                authed = true
                clientInit = buildJsonObject {
                    put("type", "client/init")
                    putJsonObject("payload") {
                        put("client_id", identity().clientId); put("version", 1); put("suite", NoiseResponder.SUITE)
                    }
                }.toString()
                ws.send(clientInit)
            }
            "server/init" -> {
                check(authed && serverInit == null && payload != null) { "Unexpected server/init" }
                check(payload["version"]?.jsonPrimitive?.intOrNull == 1) { "Unsupported version" }
                serverInit = text
                serverId = payload.str("server_id").orEmpty()
            }
            "noise/handshake" -> {
                val init = checkNotNull(serverInit) { "Handshake before server/init" }
                val (reply, next) = answer(payload?.str("data").orEmpty(), (clientInit + init).toByteArray(), first = true)
                ws.send(buildJsonObject { put("type", "noise/handshake"); putJsonObject("payload") { put("data", reply) } }.toString())
                keys = next
            }
            "server/error" -> error("The server refused: ${payload?.str("reason")}")
        }
    }

    /** Answers the server's opening message, choosing the key it names, and says how far the server is trusted by it. */
    private fun answer(data: String, prologue: ByteArray, first: Boolean): Pair<String, NoiseKeys> {
        val me = identity()
        val noise = NoiseResponder(Crypto.unb64(me.privateKey), Crypto.unb64(serverId), prologue)
        val offer = Json.parseToJsonElement(noise.readFirst(Crypto.unb64(data)).decodeToString()).jsonObject
        val id = offer.str("psk_id")
        val chosen: Pair<ByteArray, Trust>? = when (offer.str("psk_category")) {
            "lt" -> {
                val match = me.servers.entries.firstOrNull { Identity.pskId(Crypto.unb64(it.value)) == id }
                check(match == null || match.key == serverId) { "A key that belongs to another server" }
                match?.let { Crypto.unb64(it.value) to Trust.PAIRED }
            }
            "pr" -> Crypto.unb64(me.pairingPsk).takeIf { Identity.pskId(it) == id }?.let { it to Trust.PAIRING }
            "sn" -> (Identity.SentinelPsk to Trust.NONE).takeIf { Identity.pskId(Identity.SentinelPsk) == id }
            else -> error("Unknown key category")
        }
        // A key this TV has lost: go on unpaired, which tells the server to offer pairing again.
        check(chosen != null || first) { "Unknown key" }
        val (key, level) = chosen ?: (Identity.SentinelPsk to Trust.NONE)
        psk = key
        trust = level
        pairings = 0
        val (message, next) = noise.writeSecond("{}".toByteArray(), key)
        return Crypto.b64(message) to next
    }

    // --- Messages -------------------------------------------------------------------------------------------------

    private fun send(type: String, payload: JsonObjectBuilder.() -> Unit = {}) {
        val body = buildJsonObject { put("type", type); putJsonObject("payload", payload) }.toString().toByteArray()
        // Encrypting and sending as one step: messages must go out in the order they were numbered.
        synchronized(lock) {
            val k = keys ?: return
            // Every message this client sends is far below Noise's 65535, so none needs splitting.
            socket?.send(k.send.encrypt(byteArrayOf(0) + body).toByteString())
            pending?.let { keys = it; pending = null }
        }
    }

    private fun onBinary(sealed: ByteArray, arrival: Long) {
        val k = checkNotNull(keys) { "Encrypted message before the handshake" }
        val plain = k.receive.decrypt(sealed)
        check(plain.isNotEmpty()) { "Empty message" }
        val type = plain[0].toInt() and 0xFF
        if (type != 1) {
            check(fragment == null) { "A message inside another's fragments" }
            dispatch(type, plain, 1, arrival)
            return
        }
        check(plain.size >= 2) { "Short fragment" }
        val flags = plain[1].toInt() and 0xFF
        check(flags and 0xFC == 0) { "Unknown fragment flags" }
        val from: Int
        if (flags and 2 != 0) {
            check(fragment == null && plain.size >= 3) { "Bad first fragment" }
            fragmentType = plain[2].toInt() and 0xFF
            check(fragmentType != 1) { "A fragment of fragments" }
            // With room for the type byte, so whole and rebuilt messages look alike.
            fragment = ByteArrayOutputStream().apply { write(fragmentType) }
            from = 3
        } else from = 2
        val buffer = checkNotNull(fragment) { "A fragment of nothing" }
        buffer.write(plain, from, plain.size - from)
        check(buffer.size() <= MAX_MESSAGE) { "Message too long" }
        if (flags and 1 != 0) {
            fragment = null
            dispatch(fragmentType, buffer.toByteArray(), 1, arrival)
        }
    }

    private fun dispatch(type: Int, data: ByteArray, from: Int, arrival: Long) {
        when (type) {
            0 -> {
                val message = Json.parseToJsonElement(data.decodeToString(from, data.size)).jsonObject
                onMessage(message.str("type") ?: error("No type"), message["payload"]?.jsonObject ?: error("No payload"), arrival)
            }
            AUDIO -> {
                check(data.size >= 13) { "Short audio" }
                if (streaming && PLAYER in roles) events.onAudio(ByteBuffer.wrap(data, 1, 8).long, data, 13)
            }
        }
    }

    private fun onMessage(type: String, p: JsonObject, arrival: Long) {
        when (type) {
            "server/hello" -> sayHello()
            "noise/handshake" -> {
                val (reply, next) = answer(p.str("data").orEmpty(), keys!!.hash, first = false)
                synchronized(lock) { pending = next }
                // The reply is the last thing under the old keys; sending it brings the new ones in.
                send("noise/handshake") { put("data", reply) }
            }
            "server/activate" -> onActivate(p)
            "server/time" -> onTime(p, arrival)
            "stream/start" -> (p["player"] as? JsonObject)?.let { f ->
                if (PLAYER !in roles || "playback" !in activities) return
                check(f.str("codec") == "pcm" && f.int("sample_rate") == RATE && f.int("channels") == 2 && f.int("bit_depth") == 16) { "A format never offered" }
                if (!streaming) { streaming = true; events.onStreamStart() }
            }
            "stream/clear" -> if (streaming && p.targets("player")) events.onClear(p["from_timestamp"]?.jsonPrimitive?.longOrNull)
            "stream/end" -> if (streaming && p.targets("player")) { streaming = false; events.onStreamEnd() }
            "server/command" -> (p["player"] as? JsonObject)?.let { c ->
                when (c.str("command")) {
                    "volume" -> c.int("volume")?.let { events.onVolume(it.coerceIn(0, 100)) }
                    "mute" -> c["mute"]?.jsonPrimitive?.booleanOrNull?.let { events.onMute(it) }
                    "set_output_delay" -> if (trust == Trust.PAIRED) c.int("output_delay_ms")?.let { events.onOutputDelay(it.coerceIn(0, 5000)) }
                }
                sendState()
            }
            "server/pair-finalize" -> offeredPsk?.let { offeredPsk = null; events.onPaired(serverId, it) }
            "pair/abort" -> offeredPsk = null
            "server/unpair" -> if (trust == Trust.PAIRED) {
                events.onUnpaired(serverId)
                send("client/goodbye") { put("reason", "unpaired") }
                finish("Unpaired by the server")
            }
        }
    }

    private fun sayHello() = send("client/hello") {
        put("name", name.utf8(64))
        putJsonObject("device_info") {
            put("product_name", model.utf8(64)); put("manufacturer", maker.utf8(64)); put("software_version", version.utf8(64))
        }
        putJsonArray("supported_roles") { add(JsonPrimitive(PLAYER)) }
        putJsonObject("player@v1_support") {
            // One format, so the output never has to change rate between tracks, which would leave a gap.
            putJsonArray("supported_formats") {
                add(buildJsonObject { put("codec", "pcm"); put("channels", 2); put("sample_rate", RATE); put("bit_depth", 16) })
            }
            put("buffer_capacity", BUFFER_BYTES)
        }
        putJsonObject("supported_pair_methods") { putJsonObject("pairing_psk") { putJsonArray("locations") { add(JsonPrimitive("device")) } } }
        // Nobody on the network plays here until the TV's owner has set it up.
        putJsonObject("unpaired_access") { put("enabled", false) }
    }

    private fun onActivate(p: JsonObject) {
        val now = p.strings("activities") ?: emptySet()
        val asked = p.strings("active_roles")
        val pairing = p["pairing"] as? JsonObject
        if ("pairing" in now) pairings++
        val mayPlay = trust == Trust.PAIRED
        if (!mayPlay && ("playback" in now || !asked.isNullOrEmpty())) {
            send("client/goodbye") { put("reason", "pairing_required") }
            finish("This TV has to be paired first")
            return
        }
        check(asked == null || PLAYER in asked || asked.isEmpty()) { "A role never offered" }
        // A new activation ends any pairing under way that didn't finish.
        offeredPsk = null
        if ("pairing" in now) {
            if (trust != Trust.PAIRING || pairing?.str("method") != "pairing_psk") {
                send("pair/abort") { put("pairing_index", pairings); put("reason", "method_not_supported") }
                return
            }
            val fresh = Crypto.b64(Crypto.randomBytes(32))
            offeredPsk = fresh
            send("client/pair-init") { put("pairing_index", pairings) }
            send("client/pair-finalize") { put("long_term_psk", fresh) }
        }
        val before = roles
        activities = now
        roles = if (mayPlay) asked ?: roles else emptySet()
        if (streaming && (PLAYER !in roles || "playback" !in activities)) { streaming = false; events.onStreamEnd() }
        val firstTime = !activated
        activated = true
        if (firstTime) startClock()
        if (PLAYER in roles && PLAYER !in before) stateSent = false
        maybeSendState()
        events.onReady(trust)
    }

    private fun maybeSendState() {
        if (!stateSent && PLAYER in roles && clock.count > 0) { stateSent = true; sendState() }
    }

    private fun sendState() {
        val s = events.settings()
        send("client/state") {
            put("available", true)
            putJsonObject("player") {
                put("volume", s.volume); put("muted", s.muted); put("output_delay_ms", s.outputDelayMs)
                put("required_lead_time_ms", LEAD_MS); put("min_buffer_ms", MIN_BUFFER_MS)
                putJsonArray("supported_commands") { for (c in listOf("volume", "mute", "set_output_delay")) add(JsonPrimitive(c)) }
            }
        }
    }

    // --- Clock ----------------------------------------------------------------------------------------------------

    private fun startClock() {
        // Close together at first, while the estimate settles, then well inside the ten seconds allowed.
        val t = timer ?: return
        runCatching {
            for (ms in longArrayOf(0, 600, 1200, 2000, 3000)) t.schedule(::startBurst, ms, TimeUnit.MILLISECONDS)
            t.scheduleWithFixedDelay(::startBurst, 5000, 5000, TimeUnit.MILLISECONDS)
        }
    }

    private fun startBurst() {
        synchronized(lock) {
            // One still waiting for answers after this long has failed; its measurements aren't used.
            if (burstLeft > 0 && clockUs() - burstSentAt < 2_000_000) return
            burstLeft = BURST; best = null
        }
        askTime()
    }

    private fun askTime() {
        val now = clockUs()
        synchronized(lock) { burstSentAt = now }
        send("client/time") { put("client_transmitted", now) }
    }

    private fun onTime(p: JsonObject, t4: Long) {
        val t1 = p.long("client_transmitted")
        val t2 = p.long("server_received")
        val t3 = p.long("server_transmitted")
        val done = synchronized(lock) {
            if (burstLeft == 0 || t1 != burstSentAt) return
            val error = ((t4 - t1) - (t3 - t2)) / 2
            if (error > 0 && error < (best?.second ?: Long.MAX_VALUE)) best = Triple(((t2 - t1) + (t3 - t4)) / 2, error, t4)
            --burstLeft == 0
        }
        if (!done) { askTime(); return }
        best?.let { (offset, error, at) -> clock.update(offset, error, at) }
        maybeSendState()
    }

    companion object {
        const val RATE = 48_000
        const val PLAYER = "player@v1"
        /** About ten seconds of sound. */
        const val BUFFER_BYTES = 2_000_000
        /** Enough for the TV's output to start and settle before the first sound. */
        const val LEAD_MS = 900
        const val MIN_BUFFER_MS = 300
        private const val AUDIO = 4
        private const val BURST = 8
        private const val MAX_MESSAGE = 4_000_000

        private fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
        private fun JsonObject.int(key: String) = (this[key] as? JsonPrimitive)?.intOrNull
        private fun JsonObject.long(key: String) = (this[key] as? JsonPrimitive)?.longOrNull ?: error("No $key")
        private fun JsonObject.strings(key: String) = (this[key] as? JsonArray)?.jsonArray?.map { it.jsonPrimitive.content }?.toSet()
        private fun JsonObject.targets(role: String) = strings("roles")?.let { role in it } ?: true

        /** Cut to at most [max] bytes of UTF-8 without splitting a character. */
        fun String.utf8(max: Int): String {
            var s = this
            while (s.toByteArray().size > max) s = s.dropLast(if (s.length > 1 && s.last().isLowSurrogate()) 2 else 1)
            return s
        }
    }
}
