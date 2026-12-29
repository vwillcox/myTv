package com.vwillcox.mytv.music

import android.app.Application
import android.content.pm.PackageManager
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import com.vwillcox.mytv.music.data.Music
import com.vwillcox.mytv.music.data.Now
import com.vwillcox.mytv.music.data.Server
import com.vwillcox.mytv.music.data.Settings
import com.vwillcox.mytv.music.data.Store
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class MusicApp : Application(), SingletonImageLoader.Factory {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    // Pings notice a server that has gone without a word.
    private val http = OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).pingInterval(20, TimeUnit.SECONDS).build()

    val isTv by lazy { packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK) }
    fun speaks(s: Settings) = s.signedIn && (s.speaker ?: isTv)

    lateinit var store: Store private set
    lateinit var server: Server private set
    lateinit var music: Music private set
    lateinit var speaker: Speaker private set

    override fun onCreate() {
        super.onCreate()
        store = Store(this)
        server = Server(http, store, scope)
        music = Music(server, store, scope)
        speaker = Speaker(this, http, store, server, music, scope)
        if (isTv) HomeRows(this, store, server, music, scope).start()
    }

    suspend fun signIn(address: String, user: String, password: String) {
        val done = server.signIn(address, user, password, "myTV Music on ${Speaker.deviceName(this)}")
        store.update {
            it.copy(url = done.url, serverId = done.server.id, serverName = done.server.name ?: "Music Assistant", token = done.token, player = "", ownPlayer = "")
        }
        server.restart()
    }

    fun signOut() {
        SpeakerService.apply(this, false)
        store.update { it.copy(token = "", player = "", ownPlayer = "") }
        server.restart()
    }

    /** The cover of what's playing: Music Assistant's own picture of it, or the address a station gave. */
    fun art(now: Now, size: Int): String? = now.player.media?.imageUrl?.takeIf { it.startsWith("http") && now.media?.type == "radio" }
        ?: server.url(now.queue?.current?.image ?: now.media?.art, size) ?: now.player.media?.imageUrl?.takeIf { it.startsWith("http") }

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context).components { add(OkHttpNetworkFetcherFactory(callFactory = { http })) }.crossfade(true).build()
}
