package com.vwillcox.mytv.music

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.tvprovider.media.tv.PreviewChannel
import androidx.tvprovider.media.tv.PreviewChannelHelper
import androidx.tvprovider.media.tv.PreviewProgram
import androidx.tvprovider.media.tv.TvContractCompat
import com.vwillcox.mytv.music.data.Item
import com.vwillcox.mytv.music.data.Link
import com.vwillcox.mytv.music.data.Music
import com.vwillcox.mytv.music.data.Server
import com.vwillcox.mytv.music.data.Store
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Music on the TV's home screen: rows published to Android TV's own preview channels, which myTV shows, and so does
 * any other home screen that reads them.
 */
class HomeRows(private val context: Context, private val store: Store, private val server: Server, private val music: Music, private val scope: CoroutineScope) {
    private val helper = PreviewChannelHelper(context)
    private val mutex = Mutex()

    @OptIn(FlowPreview::class)
    fun start() {
        scope.launch {
            // Whenever it connects, something's played, or the setting changes, once things have settled.
            merge(
                server.link.filter { it == Link.ON }.map { },
                server.events.filter { (event, _) -> event == "media_item_played" }.map { },
            ).onStart { emit(Unit) }
                .combine(store.settings.map { it.homeRows && it.signedIn }) { _, on -> on }
                .debounce(4000)
                .collect { on -> runCatching { if (on) publish() else clear() }.onFailure { Log.w(Server.LOG, "Home rows: $it") } }
        }
    }

    private suspend fun publish(): Unit = mutex.withLock {
        if (server.link.value != Link.ON) return
        val rows = linkedMapOf(
            "recently_played" to "Recently played",
            "favorite_playlists" to "Playlists",
            "favorite_radio" to "Radio",
            "random_albums" to "Albums to rediscover",
        )
        for ((key, name) in rows) {
            // A row that can't be read now is left as it was.
            val items = runCatching { music.items("recommendations", key) }.getOrNull() ?: continue
            withContext(Dispatchers.IO) { put(key, name, items.take(12)) }
        }
    }

    private fun put(key: String, name: String, items: List<Item>) {
        val mine = helper.allChannels.firstOrNull { it.internalProviderId == key }
        if (items.isEmpty()) { mine?.let { helper.deletePreviewChannel(it.id) }; return }
        val id = mine?.id ?: helper.publishChannel(
            PreviewChannel.Builder().setDisplayName("Music: $name").setInternalProviderId(key)
                .setAppLinkIntent(Intent(context, MainActivity::class.java)).setLogo(logo()).build(),
        ).also { TvContractCompat.requestChannelBrowsable(context, it) }
        // Emptied and filled again, because programs can't be asked for by channel. The rows are short.
        context.contentResolver.delete(TvContractCompat.buildPreviewProgramsUriForChannel(id), null, null)
        items.forEachIndexed { i, item ->
            val art = server.url(item.art)?.toUri()
            helper.publishPreviewProgram(
                PreviewProgram.Builder().setChannelId(id).setInternalProviderId("$key/${item.uri}").setWeight(items.size - i)
                    .setType(typeOf(item)).setTitle(item.name).setDescription(item.sub)
                    .setPosterArtUri(art ?: Uri.EMPTY).setPosterArtAspectRatio(TvContractCompat.PreviewPrograms.ASPECT_RATIO_1_1)
                    .setIntent(open(context, item)).build(),
            )
        }
    }

    private suspend fun clear() = mutex.withLock { withContext(Dispatchers.IO) { helper.allChannels.forEach { helper.deletePreviewChannel(it.id) } } }

    private fun logo(): Bitmap = Bitmap.createBitmap(160, 160, Bitmap.Config.ARGB_8888).also { bitmap ->
        val canvas = Canvas(bitmap)
        for (part in intArrayOf(R.drawable.ic_launcher_bg, R.drawable.ic_logo)) ContextCompat.getDrawable(context, part)?.run { setBounds(0, 0, 160, 160); draw(canvas) }
    }

    private fun typeOf(item: Item) = when (item.type) {
        "album" -> TvContractCompat.PreviewPrograms.TYPE_ALBUM
        "artist" -> TvContractCompat.PreviewPrograms.TYPE_ARTIST
        "radio" -> TvContractCompat.PreviewPrograms.TYPE_STATION
        "playlist" -> TvContractCompat.PreviewPrograms.TYPE_PLAYLIST
        else -> TvContractCompat.PreviewPrograms.TYPE_TRACK
    }

    companion object {
        /** Opens the app playing [item]. */
        fun open(context: Context, item: Item): Intent =
            Intent(Intent.ACTION_VIEW, Uri.Builder().scheme("mytvmusic").authority("play").appendQueryParameter("uri", item.uri).build()).setPackage(context.packageName)
    }
}
