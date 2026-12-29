package com.vwillcox.mytv.music

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.util.Log
import com.vwillcox.mytv.music.data.Link
import com.vwillcox.mytv.music.data.Music
import com.vwillcox.mytv.music.data.Player
import com.vwillcox.mytv.music.data.Server
import com.vwillcox.mytv.music.data.ServerException
import com.vwillcox.mytv.music.data.Store
import com.vwillcox.mytv.music.data.friendly
import com.vwillcox.mytv.music.sendspin.SendspinClient
import com.vwillcox.mytv.music.sendspin.SpeakerSettings
import com.vwillcox.mytv.music.sendspin.Trust
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import java.io.IOException

enum class SpeakerState { OFF, CONNECTING, SETTING_UP, READY, PLAYING, NEEDS_ADMIN, FAILED }

data class SpeakerStatus(val state: SpeakerState = SpeakerState.OFF, val detail: String? = null)

/** This device as one of Music Assistant's speakers: keeps it connected, sets it up there the first time, and plays. */
class Speaker(
    private val context: Context,
    private val http: OkHttpClient,
    private val store: Store,
    private val server: Server,
    private val music: Music,
    private val scope: CoroutineScope,
) {
    private val _status = MutableStateFlow(SpeakerStatus())
    val status: StateFlow<SpeakerStatus> = _status
    private var job: Job? = null

    @Synchronized fun start() {
        if (job?.isActive != true) job = scope.launch(Dispatchers.IO) { keepConnected() }
    }

    @Synchronized fun stop() {
        job?.cancel()
        job = null
        _status.value = SpeakerStatus()
    }

    private suspend fun keepConnected() {
        var wait = 2000L
        while (true) {
            _status.value = SpeakerStatus(SpeakerState.CONNECTING, _status.value.detail)
            // The API connection knows whether the sign-in still holds and that this is the right server.
            server.link.first { it == Link.ON }
            val session = Session()
            try {
                session.run()
                wait = 2000L
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(Server.LOG, "Speaker: $e")
                _status.value = SpeakerStatus(if (_status.value.state == SpeakerState.NEEDS_ADMIN) SpeakerState.NEEDS_ADMIN else SpeakerState.FAILED, _status.value.detail ?: e.friendly())
            } finally {
                session.end()
            }
            delay(wait)
            wait = (wait * 2).coerceAtMost(30_000)
        }
    }

    /** One connection, from opening to closing. */
    private inner class Session : SendspinClient.Events {
        private val signals = Channel<Any>(Channel.UNLIMITED)
        private var output: SyncedOutput? = null
        private val focus = Focus { output?.duck = it }
        private val client: SendspinClient

        init {
            val s = store.value
            client = SendspinClient(
                http, s.url.trimEnd('/').replaceFirst("http", "ws") + "/sendspin", s.token, deviceName(context),
                Build.MODEL, Build.MANUFACTURER, BuildConfig.VERSION_NAME, { store.value.identity }, this,
            )
        }

        suspend fun run() {
            client.connect()
            for (signal in signals) when (signal) {
                Trust.NONE -> { _status.value = SpeakerStatus(SpeakerState.SETTING_UP); setUp() }
                Trust.PAIRING -> _status.value = SpeakerStatus(SpeakerState.SETTING_UP)
                Trust.PAIRED -> { findPlayer(); if (output == null) _status.value = SpeakerStatus(SpeakerState.READY) }
                is String -> throw IOException(signal)
            }
        }

        fun end() {
            client.close()
            silence()
        }

        /**
         * Pairs this TV with Music Assistant, by way of the same steps its settings page would take, with the secret
         * an admin would otherwise have to copy out by hand. It takes a sign-in that may change players.
         */
        private suspend fun setUp() {
            val player = eventually { own() } ?: throw IOException("Music Assistant didn't list this TV")
            try {
                val step = server.call("config/players/setup") { put("player_id", player.id) }.jsonObject
                val flow = step["flow_id"]?.jsonPrimitive?.contentOrNull ?: throw IOException("Music Assistant can't set this TV up")
                server.call("config/flows/submit") {
                    put("flow_id", flow)
                    putJsonObject("values") { put("pairing_token", store.value.identity.pairingToken) }
                }
            } catch (e: ServerException) {
                Log.w(Server.LOG, "Setting up: ${e.code} ${e.message}")
                _status.value = SpeakerStatus(SpeakerState.NEEDS_ADMIN, "Music Assistant said: ${e.message}")
            }
        }

        private fun own(): Player? {
            val id = store.value.identity.clientId
            return server.players.value.values.firstOrNull { p -> p.id == id || p.protocols.any { it.id == id } }
        }

        private suspend fun findPlayer() { eventually { own() }?.let { p -> store.update { it.copy(ownPlayer = p.id) } } }

        private suspend fun <T : Any> eventually(block: () -> T?): T? {
            repeat(50) { block()?.let { return it }; delay(200) }
            return null
        }

        override fun onReady(trust: Trust) { signals.trySend(trust) }
        override fun onPaired(serverId: String, psk: String) = store.update { it.copy(identity = it.identity.paired(serverId, psk)) }
        override fun onUnpaired(serverId: String) = store.update { it.copy(identity = it.identity.copy(servers = it.identity.servers - serverId), ownPlayer = "") }
        override fun onClosed(reason: String) { signals.trySend(reason) }

        @Synchronized override fun onStreamStart() {
            focus.take()
            val s = store.value
            output = SyncedOutput(client.clock::toClient, s.volume, s.muted) { store.value.outputDelayMs }.apply { duck = focus.level }
            _status.value = SpeakerStatus(SpeakerState.PLAYING)
        }
        override fun onAudio(serverUs: Long, data: ByteArray, offset: Int) { output?.add(serverUs, data, offset) }
        override fun onClear(fromServerUs: Long?) { output?.clear(fromServerUs) }
        override fun onStreamEnd() { silence(); _status.value = SpeakerStatus(SpeakerState.READY) }

        @Synchronized private fun silence() {
            output?.stop()
            output = null
            focus.drop()
        }

        override fun onVolume(volume: Int) { store.update { it.copy(volume = volume) }; applyVolume() }
        override fun onMute(muted: Boolean) { store.update { it.copy(muted = muted) }; applyVolume() }
        override fun onOutputDelay(ms: Int) = store.update { it.copy(outputDelayMs = ms) }
        override fun settings() = store.value.run { SpeakerSettings(volume, muted, outputDelayMs) }
        private fun applyVolume() = store.value.run { output?.volume(volume, muted) }
    }

    /** The TV's one place to be heard, given up when a film starts and the music paused with it. */
    private inner class Focus(private val onLevel: (Float) -> Unit) {
        private val audio = context.getSystemService(AudioManager::class.java)
        @Volatile var level = 1f
            private set

        private val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener { change ->
                set(when (change) {
                    AudioManager.AUDIOFOCUS_GAIN -> 1f
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> 0.25f
                    else -> 0f
                })
                // Playing in a group, only this TV goes quiet: the kitchen needn't stop because a film started.
                if (change == AudioManager.AUDIOFOCUS_LOSS) music.own.value?.let { if (!it.player.grouped) music.pause(it.player.id) }
            }.build()

        private fun set(to: Float) { level = to; onLevel(to) }
        fun take() { set(if (audio.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_FAILED) 0f else 1f) }
        fun drop() { audio.abandonAudioFocusRequest(request) }
    }

    companion object {
        fun deviceName(context: Context): String =
            android.provider.Settings.Global.getString(context.contentResolver, android.provider.Settings.Global.DEVICE_NAME)?.ifBlank { null } ?: Build.MODEL
    }
}
