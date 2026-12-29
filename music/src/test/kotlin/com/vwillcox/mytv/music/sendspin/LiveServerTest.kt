package com.vwillcox.mytv.music.sendspin

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Pairs with a real Music Assistant and listens to it. Only runs when pointed at one meant for testing, as it adds a
 * player: MA_TEST_URL, MA_TEST_USER and MA_TEST_PASSWORD, with a track called "Tone 440" (a 440 Hz sine) in its library.
 */
class LiveServerTest {
    private val base = System.getenv("MA_TEST_URL").orEmpty()
    private val http = OkHttpClient.Builder().readTimeout(30, TimeUnit.SECONDS).build()
    private var token = ""

    private fun post(path: String, body: String): JsonElement {
        val request = Request.Builder().url(base + path).post(body.toRequestBody("application/json".toMediaType()))
        if (token.isNotEmpty()) request.header("Authorization", "Bearer $token")
        return http.newCall(request.build()).execute().use { check(it.isSuccessful) { "$path ${it.code}" }; Json.parseToJsonElement(it.body.string()) }
    }

    private fun command(name: String, args: JsonObjectBuilder.() -> Unit) =
        post("/api", buildJsonObject { put("command", name); putJsonObject("args", args) }.toString())

    private fun <T : Any> eventually(what: String, seconds: Int = 15, block: () -> T?): T {
        val end = System.nanoTime() + seconds * 1_000_000_000L
        while (System.nanoTime() < end) { block()?.let { return it }; Thread.sleep(100) }
        throw AssertionError("Never $what")
    }

    private class Speaker : SendspinClient.Events {
        @Volatile var identity = Identity()
        @Volatile var ready: Trust? = null
        @Volatile var closed: String? = null
        @Volatile var ended = false
        @Volatile var volume = 40
        val chunks: MutableList<Pair<Long, ByteArray>> = Collections.synchronizedList(ArrayList())
        override fun onReady(trust: Trust) { ready = trust }
        override fun onPaired(serverId: String, psk: String) { identity = identity.paired(serverId, psk) }
        override fun onUnpaired(serverId: String) { identity = identity.copy(servers = identity.servers - serverId) }
        override fun onStreamStart() { ended = false }
        override fun onAudio(serverUs: Long, data: ByteArray, offset: Int) { chunks += serverUs to data.copyOfRange(offset, data.size) }
        override fun onClear(fromServerUs: Long?) = chunks.clear()
        override fun onStreamEnd() { ended = true }
        override fun onVolume(volume: Int) { this.volume = volume }
        override fun onMute(muted: Boolean) {}
        override fun onOutputDelay(ms: Int) {}
        override fun settings() = SpeakerSettings(volume = volume)
        override fun onClosed(reason: String) { closed = reason }
    }

    private fun client(s: Speaker) = SendspinClient(
        http, base.replaceFirst("http", "ws") + "/sendspin", token, "JVM test", "Test TV", "Tests", "1", { s.identity }, s,
    ).also { it.connect() }

    @Test fun pairsThenPlaysInTime() {
        assumeTrue(base.isNotEmpty())
        token = post("/auth/login", buildJsonObject {
            putJsonObject("credentials") { put("username", System.getenv("MA_TEST_USER")); put("password", System.getenv("MA_TEST_PASSWORD")) }
        }.toString()).jsonObject["token"]!!.jsonPrimitive.content

        val speaker = Speaker()
        var client = client(speaker)
        eventually("connected (${speaker.closed})") { speaker.ready }
        val id = speaker.identity.clientId
        val player = eventually("listed") {
            (command("players/all") { put("return_unavailable", true); put("return_disabled", true) } as JsonArray)
                .map { it.jsonObject }.firstOrNull { id in it.toString() }
        }
        println("player: $player")
        val playerId = player["player_id"]!!.jsonPrimitive.content
        val step = command("config/players/setup") { put("player_id", playerId) }.jsonObject
        println("setup: $step")
        val done = command("config/flows/submit") {
            put("flow_id", step["flow_id"]!!.jsonPrimitive.content)
            putJsonObject("values") { put("pairing_token", speaker.identity.pairingToken) }
        }
        println("paired: $done")
        eventually("paired, ${speaker.closed}") { speaker.ready.takeIf { it == Trust.PAIRED } }
        assertEquals(1, speaker.identity.servers.size)

        // Connecting again goes straight in on the key agreed.
        client.close("restart")
        speaker.ready = null
        client = client(speaker)
        assertEquals(Trust.PAIRED, eventually("back") { speaker.ready })

        val track = (command("music/tracks/library_items") { put("search", "Tone 440") } as JsonArray).first().jsonObject
        eventually("available") { if (command("players/get") { put("player_id", playerId) }.jsonObject["available"]!!.jsonPrimitive.content == "true") true else null }
        command("player_queues/play_media") { put("queue_id", playerId); put("media", track["uri"]!!.jsonPrimitive.content) }
        eventually("heard, ${speaker.closed}") { speaker.chunks.size.takeIf { it > 100 } }

        val heard = synchronized(speaker.chunks) { speaker.chunks.toList() }
        heard.zipWithNext { (at, data), (next, _) ->
            assertTrue("gap of ${next - at}", abs(next - at - data.size / 4 * 1_000_000L / SendspinClient.RATE) <= 1000)
        }
        // Each is due from about now to a buffer's length ahead, by this machine's clock.
        val ahead = client.clock.toClient(heard.last().first) - System.nanoTime() / 1000
        println("last chunk due in ${ahead / 1000} ms, ${heard.size} chunks")
        assertTrue("$ahead", ahead in 0..15_000_000)
        val pcm = heard.flatMap { (_, d) -> (0 until d.size / 4).map { i -> (d[i * 4].toInt() and 0xFF or (d[i * 4 + 1].toInt() shl 8)) } }
        val from = pcm.indexOfFirst { it != 0 } + 4800
        val second = pcm.subList(from, from + SendspinClient.RATE)
        val cycles = second.zipWithNext().count { (a, b) -> a < 0 && b >= 0 }
        assertTrue("$cycles Hz", cycles in 438..442)

        command("players/cmd/volume_set") { put("player_id", playerId); put("volume_level", 25) }
        eventually("volume 25") { if (speaker.volume == 25) true else null }
        command("player_queues/stop") { put("queue_id", playerId) }
        eventually("stopped") { if (speaker.ended) true else null }
        client.close()
    }
}
