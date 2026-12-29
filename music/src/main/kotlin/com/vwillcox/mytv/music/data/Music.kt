package com.vwillcox.mytv.music.data

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

data class Shelf(val name: String, val items: List<Item>)

/** What's playing on the chosen player, put together from its player and its queue. */
data class Now(val player: Player, val queue: Queue?) {
    private val item get() = queue?.current?.media
    val title get() = player.media?.title?.ifBlank { null } ?: queue?.current?.name.orEmpty()
    val artist get() = player.media?.artist?.ifBlank { null } ?: item?.by.orEmpty()
    val album get() = player.media?.album?.ifBlank { null } ?: item?.album?.name.orEmpty()
    val playing get() = player.playing
    val any get() = title.isNotBlank() && player.state != "idle"
    /** A station has no end to be part-way to. */
    val duration get() = if (item?.type == "radio") 0.0 else player.media?.duration ?: queue?.current?.duration ?: 0.0
    val favourite get() = item?.favorite == true
    val media get() = item

    /** Where it has got to, in seconds, worked on from the last time Music Assistant said. */
    fun elapsed(nowMs: Long = System.currentTimeMillis()): Double {
        val (at, since) = if (queue != null) queue.elapsed to queue.elapsedAt else (player.media?.elapsed ?: 0.0) to (player.media?.elapsedAt ?: 0.0)
        val on = if (playing && since > 0) (nowMs / 1000.0 - since).coerceAtLeast(0.0) else 0.0
        return (at + on).let { if (duration > 0) it.coerceAtMost(duration) else it }
    }
}

enum class Play(val option: String) { NOW("replace"), NEXT("next"), LAST("add") }

/** What the screens ask of Music Assistant, in their terms. */
class Music(val server: Server, private val store: Store, private val scope: CoroutineScope) {
    /** Something that went wrong, for the screen to say once. */
    val notice = MutableStateFlow<String?>(null)

    /** The players there are to choose from. */
    val players: StateFlow<List<Player>> = server.players.combine(store.settings) { all, s ->
        all.values.filter { it.enabled && it.available && !it.hidden && it.type in Playable }
            .sortedWith(compareByDescending<Player> { it.id == s.ownPlayer }.thenByDescending { it.playing }.thenBy { it.name.lowercase() })
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** The player in charge of the chosen one: itself, or whichever it's playing along with. */
    val now: StateFlow<Now?> = combine(server.players, server.queues, store.settings) { all, queues, s -> nowOf(all, queues, s.player.ifBlank { s.ownPlayer }) }
        .stateIn(scope, SharingStarted.Eagerly, null)

    /** What this TV's own speaker is playing. */
    val own: StateFlow<Now?> = combine(server.players, server.queues, store.settings) { all, queues, s -> nowOf(all, queues, s.ownPlayer) }
        .stateIn(scope, SharingStarted.Eagerly, null)

    private fun nowOf(all: Map<String, Player>, queues: Map<String, Queue>, id: String): Now? {
        val chosen = all[id] ?: return null
        val leader = all[chosen.syncedTo ?: chosen.activeGroup] ?: chosen
        return Now(leader, queues[leader.source] ?: queues[leader.id])
    }

    fun run(block: suspend () -> Unit) = scope.launch {
        try { block() } catch (e: kotlinx.coroutines.TimeoutCancellationException) { notice.value = e.friendly() } catch (e: java.io.IOException) {
            Log.w(Server.LOG, "Asked and refused: $e")
            notice.value = e.friendly()
        }
    }

    fun choose(player: Player) = store.update { it.copy(player = player.id) }

    private fun target(): String = now.value?.let { it.queue?.id ?: it.player.id } ?: throw java.io.IOException("Choose a player first")

    fun play(item: Item, how: Play = Play.NOW, shuffle: Boolean = false, from: Item? = null, radio: Boolean = false) = play(item.uri, how, shuffle, from?.uri, radio)

    fun play(uri: String, how: Play = Play.NOW, shuffle: Boolean = false, from: String? = null, radio: Boolean = false) = run {
        server.ready()
        val id = target()
        server.call("player_queues/play_media") {
            put("queue_id", id); put("media", uri); put("option", how.option)
            if (radio) put("radio_mode", true)
            if (how == Play.NOW && !radio) put("shuffle", shuffle)
            if (from != null) put("start_item", from)
        }
    }

    private fun onQueue(command: String, more: JsonObjectBuilder.() -> Unit = {}) = run { val id = target(); server.call("player_queues/$command") { put("queue_id", id); more() } }

    fun playPause() = now.value?.let { n ->
        // Something other than Music Assistant's own queue (a phone casting to it) is worked through the player.
        if (n.queue == null) run { server.call("players/cmd/play_pause") { put("player_id", n.player.id) } } else onQueue("play_pause")
    }
    /** For one player by name, whichever is chosen: play, pause, stop, next or previous. */
    fun command(playerId: String, command: String) { run { server.call("players/cmd/$command") { put("player_id", playerId) } } }
    fun pause(playerId: String) = command(playerId, "pause")
    fun next() = onQueue("next")
    fun previous() = onQueue("previous")
    fun seek(seconds: Double) = onQueue("seek") { put("position", seconds.toInt().coerceAtLeast(0)) }
    fun shuffle(on: Boolean) = onQueue("shuffle") { put("shuffle_enabled", on) }
    fun repeat(mode: String) = onQueue("repeat") { put("repeat_mode", mode) }
    fun jump(item: QueueItem) = onQueue("play_index") { put("index", item.id) }
    fun remove(item: QueueItem) = onQueue("delete_item") { put("item_id_or_index", item.id) }

    fun volume(up: Boolean) = now.value?.player?.let { p ->
        run { server.call("players/cmd/${if (p.grouped) "group_volume" else "volume"}_${if (up) "up" else "down"}") { put("player_id", p.id) } }
    }

    /** Adds [player] to what's playing, or takes it out. */
    fun together(player: Player, on: Boolean) = now.value?.player?.let { leader ->
        run {
            server.call("players/cmd/set_members") {
                put("target_player", leader.id)
                putJsonArray(if (on) "player_ids_to_add" else "player_ids_to_remove") { add(JsonPrimitive(player.id)) }
            }
        }
    }

    fun favourite(item: Item, on: Boolean) = run { server.call("music/favorites/set_item") { put("item", item.uri); put("favorite", on) } }

    suspend fun queueItems(queue: Queue): List<QueueItem> = server.ask("player_queues/items") {
        put("queue_id", queue.id); put("limit", 60); put("offset", (queue.index ?: 0).coerceAtLeast(0))
    }

    /** The 24seven.FM station [now] is playing, by the name its source has for it. */
    fun station(now: Now?): String? = now?.media?.takeIf { it.type == "radio" }?.sources?.firstOrNull { it.domain == "twentyfourseven_fm" }?.id

    suspend fun stationSongs(station: String): StationSongs = server.ask("twentyfourseven_fm/songs") { put("station", station) }

    /** Music Assistant's own rows for its home page, those it shows by default and that have something in them. */
    suspend fun home(): List<Shelf> = coroutineScope {
        server.ask<List<Folder>>("music/recommendations").filter { it.shown }.map { f ->
            async {
                runCatching { Shelf(f.name, items(f.provider, f.id)) }.onFailure { if (it is kotlinx.coroutines.CancellationException && it !is kotlinx.coroutines.TimeoutCancellationException) throw it }.getOrNull()
            }
        }.awaitAll().filterNotNull().filter { it.items.isNotEmpty() }
    }

    suspend fun items(provider: String, folder: String): List<Item> =
        server.ask<List<Item>>("music/recommendations/items") { put("provider", provider); put("item_id", folder) }.filter { it.uri.isNotBlank() }.distinctBy { it.uri }

    suspend fun library(kind: String, offset: Int): List<Item> = server.ask("music/$kind/library_items") {
        put("limit", PAGE); put("offset", offset); put("order_by", if (kind == "playlists") "last_played_desc" else "sort_name")
    }

    suspend fun full(item: Item): Item = server.ask("music/item_by_uri") { put("uri", item.uri) }

    suspend fun albumsOf(artist: Item): List<Item> = inside("music/artists/artist_albums", artist)
    suspend fun tracksOf(item: Item): List<Item> = when (item.type) {
        "album" -> inside("music/albums/album_tracks", item)
        "playlist" -> inside("music/playlists/playlist_tracks", item) { put("limit", 300) }
        "artist" -> inside("music/artists/artist_tracks", item) { put("limit", 50) }
        "podcast" -> inside("music/podcasts/podcast_episodes", item)
        else -> emptyList()
    }

    private suspend fun inside(command: String, item: Item, more: JsonObjectBuilder.() -> Unit = {}): List<Item> =
        server.ask(command) { put("item_id", item.id); put("provider_instance_id_or_domain", item.provider); more() }

    suspend fun search(text: String): Found = server.ask("music/search") { put("search_query", text); put("limit", 20) }

    companion object {
        const val PAGE = 100
        private val Playable = setOf("player", "group", "stereo_pair", "multi_channel")
    }
}
