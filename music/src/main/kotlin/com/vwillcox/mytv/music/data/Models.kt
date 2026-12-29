package com.vwillcox.mytv.music.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/** Music Assistant adds fields often and leaves many null, so both are taken quietly. */
val Lenient = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    explicitNulls = false
    encodeDefaults = true
}

@Serializable
data class Picture(
    val type: String = "thumb",
    val path: String = "",
    @SerialName("remotely_accessible") val remote: Boolean = false,
    @SerialName("proxy_id") val proxyId: String? = null,
)

@Serializable
data class Details(val description: String? = null, val images: List<Picture>? = null)

/** Anything that can be shown on a card: an artist, album, track, playlist, station, podcast or folder. */
@Serializable
data class Item(
    @SerialName("item_id") val id: String = "",
    val provider: String = "",
    val name: String = "",
    val version: String = "",
    val uri: String = "",
    @SerialName("media_type") val type: String = "",
    @SerialName("is_playable") val playable: Boolean = true,
    val image: Picture? = null,
    val metadata: Details? = null,
    val artists: List<Item> = emptyList(),
    val album: Item? = null,
    val duration: Double? = null,
    val favorite: Boolean = false,
    val year: Int? = null,
    @SerialName("provider_mappings") val sources: List<Source> = emptyList(),
    val owner: String = "",
    @SerialName("translation_key") val translationKey: String? = null,
) {
    val art: Picture? get() = image ?: metadata?.images?.let { all -> all.firstOrNull { it.type == "thumb" } ?: all.firstOrNull() } ?: album?.art
    val by: String get() = artists.joinToString(", ") { it.name }

    /** The line under its name. */
    val sub: String get() = when (type) {
        "album" -> listOfNotNull(by.ifBlank { null }, year?.toString()).joinToString(" · ").ifBlank { "Album" }
        "track" -> by
        "playlist" -> owner.ifBlank { "Playlist" }
        "radio" -> metadata?.description?.takeIf { it.length < 60 } ?: "Radio"
        else -> type.replace('_', ' ').replaceFirstChar { it.uppercase() }
    }
}

/** Where Music Assistant gets something from, and what it's called there. */
@Serializable
data class Source(@SerialName("item_id") val id: String = "", @SerialName("provider_domain") val domain: String = "")

/** A song on a station's own list. It can't be played from there, only looked for elsewhere. */
@Serializable
data class StationSong(val title: String = "", val artist: String = "", val album: String = "", val duration: Double? = null, @SerialName("image_url") val imageUrl: String? = null)

/** What a station is about to play, soonest first, and what it has played, latest first. */
@Serializable
data class StationSongs(val next: List<StationSong> = emptyList(), val played: List<StationSong> = emptyList())

@Serializable
data class Folder(
    @SerialName("item_id") val id: String = "",
    val provider: String = "",
    val name: String = "",
    val subtitle: String? = null,
    @SerialName("enabled_by_default") val shown: Boolean = true,
)

@Serializable
data class Found(
    val artists: List<Item> = emptyList(),
    val albums: List<Item> = emptyList(),
    val tracks: List<Item> = emptyList(),
    val playlists: List<Item> = emptyList(),
    val radio: List<Item> = emptyList(),
    val podcasts: List<Item> = emptyList(),
    val audiobooks: List<Item> = emptyList(),
)

@Serializable
data class NowMedia(
    val uri: String = "",
    @SerialName("media_type") val type: String = "",
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    @SerialName("image_url") val imageUrl: String? = null,
    val duration: Double? = null,
    @SerialName("elapsed_time") val elapsed: Double? = null,
    @SerialName("elapsed_time_last_updated") val elapsedAt: Double? = null,
)

@Serializable
data class Player(
    @SerialName("player_id") val id: String,
    val name: String = "",
    val type: String = "player",
    val available: Boolean = false,
    val enabled: Boolean = true,
    @SerialName("hide_in_ui") val hidden: Boolean = false,
    @SerialName("playback_state") val state: String = "idle",
    @SerialName("volume_level") val volume: Int? = null,
    @SerialName("volume_muted") val muted: Boolean? = null,
    @SerialName("group_volume") val groupVolume: Int? = null,
    @SerialName("group_members") val members: List<String> = emptyList(),
    @SerialName("can_group_with") val canGroupWith: List<String> = emptyList(),
    @SerialName("synced_to") val syncedTo: String? = null,
    @SerialName("active_group") val activeGroup: String? = null,
    @SerialName("active_source") val source: String? = null,
    @SerialName("current_media") val media: NowMedia? = null,
    @SerialName("needs_setup") val needsSetup: Boolean = false,
    val protocols: List<Protocol> = emptyList(),
) {
    val playing get() = state == "playing"
    val grouped get() = members.any { it != id }
}

@Serializable
data class Protocol(@SerialName("protocol_id") val id: String = "")

@Serializable
data class QueueItem(
    @SerialName("queue_item_id") val id: String = "",
    val name: String = "",
    val duration: Double? = null,
    @SerialName("media_item") val media: Item? = null,
    val image: Picture? = null,
)

@Serializable
data class Queue(
    @SerialName("queue_id") val id: String,
    val items: Int = 0,
    @SerialName("shuffle_enabled") val shuffle: Boolean = false,
    @SerialName("repeat_mode") val repeat: String = "off",
    @SerialName("current_index") val index: Int? = null,
    val state: String = "idle",
    @SerialName("elapsed_time") val elapsed: Double = 0.0,
    @SerialName("elapsed_time_last_updated") val elapsedAt: Double = 0.0,
    @SerialName("current_item") val current: QueueItem? = null,
)

@Serializable
data class ServerInfo(
    @SerialName("server_id") val id: String = "",
    @SerialName("server_version") val version: String = "",
    @SerialName("schema_version") val schema: Int = 0,
    val name: String? = null,
)

@Serializable
internal data class Reply(
    @SerialName("message_id") val id: String? = null,
    val result: JsonElement? = null,
    val partial: Boolean = false,
    @SerialName("error_code") val error: Int? = null,
    val details: String? = null,
    val event: String? = null,
    @SerialName("object_id") val about: String? = null,
    val data: JsonElement? = null,
    @SerialName("server_id") val serverId: String? = null,
)
