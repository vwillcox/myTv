package com.vwillcox.mytv.music.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.vwillcox.mytv.music.data.Now
import com.vwillcox.mytv.music.data.QueueItem
import com.vwillcox.mytv.music.data.StationSong
import com.vwillcox.mytv.music.data.StationSongs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay

/** How far the song has got, ticking by itself between the times Music Assistant says. */
@Composable
private fun elapsedOf(now: Now): Double {
    var at by remember { mutableDoubleStateOf(now.elapsed()) }
    LaunchedEffect(now) { while (true) { at = now.elapsed(); if (!now.playing) break; delay(500) } }
    return at
}

@Composable
fun NowScreen(ui: Ui) {
    val music = ui.music
    val now = music.now.collectAsState().value
    if (now == null || !now.any) {
        Centre {
            Words(if (now == null) "No player chosen" else "Nothing playing on ${now.player.name}", 24)
            Spacer(Modifier.height(18.dp))
            Pill("Choose a player", Icons.Rounded.Speaker, "choose", first = true) { ui.choosePlayer() }
        }
        return
    }
    // The smallest picture stretched over the screen: a blur that costs nothing, on any Android.
    AsyncImage(ui.art(now, 80), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alpha = 0.55f)
    Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(Color(0x99111215), Color(0xE6111215)))))

    var upNext by remember { mutableStateOf<List<QueueItem>>(emptyList()) }
    val queue = now.queue
    LaunchedEffect(queue?.id, queue?.index, queue?.items, queue?.shuffle, queue?.current?.id) {
        upNext = if (queue == null) emptyList() else runCatching { music.queueItems(queue).drop(1) }.getOrDefault(upNext)
    }

    val details = @Composable { modifier: Modifier ->
        Column(modifier) {
            Words(now.title, 32, lines = 2, weight = 500)
            Spacer(Modifier.height(6.dp))
            Words(now.artist, 18, color = Tone.text)
            Words(now.album, 15, color = Tone.dim)
            Spacer(Modifier.height(20.dp))
            Progress(now, music::seek)
            Spacer(Modifier.height(16.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(10.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                Pill(null, Icons.Rounded.SkipPrevious, "previous", describe = "Previous") { music.previous() }
                Pill(null, if (now.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "play", first = true, big = true, describe = if (now.playing) "Pause" else "Play") { music.playPause() }
                Pill(null, Icons.Rounded.SkipNext, "next", describe = "Next") { music.next() }
                Spacer(Modifier.width(2.dp))
                Pill(null, Icons.AutoMirrored.Rounded.VolumeDown, "quieter", describe = "Quieter") { music.volume(false) }
                Words("${(if (now.player.grouped) now.player.groupVolume else now.player.volume) ?: "–"}", 14, color = Tone.dim)
                Pill(null, Icons.AutoMirrored.Rounded.VolumeUp, "louder", describe = "Louder") { music.volume(true) }
            }
            Spacer(Modifier.height(14.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(10.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                if (queue != null) {
                    Pill(null, Icons.Rounded.Shuffle, "shuffle", on = queue.shuffle, describe = if (queue.shuffle) "Shuffle is on" else "Shuffle is off") { music.shuffle(!queue.shuffle) }
                    Pill(null, if (queue.repeat == "one") Icons.Rounded.RepeatOne else Icons.Rounded.Repeat, "repeat", on = queue.repeat != "off", describe = "Repeat: ${queue.repeat}") {
                        music.repeat(when (queue.repeat) { "off" -> "all"; "all" -> "one"; else -> "off" })
                    }
                }
                now.media?.let { m ->
                    var liked by remember(m.uri, m.favorite) { mutableStateOf(m.favorite) }
                    Pill(null, if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, "like", on = liked, describe = if (liked) "Remove from favourites" else "Add to favourites") {
                        liked = !liked
                        music.favourite(m, liked)
                    }
                }
                Pill(now.player.name + if (now.player.grouped) " + ${now.player.members.count { it != now.player.id }}" else "", Icons.Rounded.Speaker, "player") { ui.choosePlayer() }
            }
        }
    }
    val station = music.station(now)
    var songs by remember(station) { mutableStateOf<StationSongs?>(null) }
    LaunchedEffect(station, now.title) {
        // The station's lists move on with the song, a moment after it, and are asked for again now and then in case not.
        while (station != null) {
            runCatching { music.stationSongs(station) }.onSuccess { songs = it }.onFailure { if (it is CancellationException && it !is TimeoutCancellationException) throw it }
            delay(30_000)
        }
    }
    fun LazyListScope.list(heading: String, of: List<StationSong>) {
        if (of.isEmpty()) return
        item(heading) { Words(heading, 16, Modifier.padding(start = 12.dp, top = 18.dp, bottom = 8.dp), color = Tone.dim, weight = 500) }
        itemsIndexed(of, key = { i, _ -> "$heading$i" }) { i, song ->
            Line(song.title, song.artist.ifBlank { song.album }, "$heading$i", art = song.imageUrl to "track", trailing = song.duration?.let(::clock)) { ui.find(song) }
        }
    }
    fun LazyListScope.next() = if (station != null) {
        // The sound is a little behind the station's lists, so the song being heard can be on either.
        list("Coming up", songs?.next.orEmpty().filter { it.title != now.title })
        list("Just played", songs?.played.orEmpty().filterIndexed { i, it -> i > 0 || it.title != now.title })
    } else itemsIndexed(upNext, key = { _, it -> it.id }) { _, it ->
        // A queue's names come as "Artist - Song", so the song's own is used when there is one.
        Line(it.media?.name ?: it.name, it.media?.by, "queue${it.id}", art = music.server.url(it.image ?: it.media?.art, 80) to (it.media?.type ?: "track"), onHold = { ui.queueMenu(it) }) { music.jump(it) }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) { if (maxWidth < 900.dp) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = Gutter, vertical = 28.dp)) {
            item("cover") { Box(Modifier.fillMaxWidth().padding(bottom = 24.dp), Alignment.Center) { Cover(ui.art(now, 1024), now.media?.type ?: "track", Modifier.widthIn(max = 420.dp).fillMaxWidth().aspectRatio(1f), RoundedCornerShape(18.dp)) } }
            item("details") { details(Modifier.fillMaxWidth()) }
            if (upNext.isNotEmpty() && station == null) item("heading") { Words("Up next", 16, Modifier.padding(start = 12.dp, top = 28.dp, bottom = 8.dp), color = Tone.dim, weight = 500) }
            next()
        }
    } else Row(Modifier.fillMaxSize().padding(start = Gutter, end = 28.dp), Arrangement.spacedBy(30.dp), Alignment.CenterVertically) {
        Cover(ui.art(now, 1024), now.media?.type ?: "track", Modifier.size(260.dp), RoundedCornerShape(18.dp))
        details(Modifier.weight(1f))
        if (upNext.isNotEmpty() || songs != null) Column(Modifier.width(264.dp).fillMaxHeight().padding(top = 36.dp)) {
            if (station == null) Words("Up next", 16, Modifier.padding(start = 12.dp, bottom = 8.dp), color = Tone.dim, weight = 500)
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 36.dp)) { next() }
        }
    } }
}

/** The song's progress. With focus, Left and Right move through it, and it's sent once they're let go. */
@Composable
private fun Progress(now: Now, onSeek: (Double) -> Unit) {
    val length = now.duration
    if (length <= 0) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(if (now.playing) Color(0xFFFF6B6B) else Tone.dim))
            Words("Live", 13, Modifier.padding(start = 8.dp), color = Tone.dim, weight = 500)
        }
        return
    }
    var focused by remember { mutableStateOf(false) }
    var target by remember(now.title) { mutableStateOf<Double?>(null) }
    val at = target ?: elapsedOf(now)
    LaunchedEffect(target) { target?.let { delay(600); onSeek(it); delay(1500); target = null } }
    Column(
        Modifier.fillMaxWidth().semantics { contentDescription = "${clock(at)} of ${clock(length)}" }
            .onPreviewKeyEvent { e ->
                val step = when (e.key) { Key.DirectionLeft -> -10.0; Key.DirectionRight -> 10.0; else -> return@onPreviewKeyEvent false }
                if (e.type == KeyEventType.KeyDown) target = (at + step).coerceIn(0.0, length)
                true
            }
            .pointerInput(length) { detectTapGestures { target = (it.x / size.width * length).coerceIn(0.0, length) } }
            .choosable("progress", onFocus = { focused = it }) {},
    ) {
        Box(Modifier.fillMaxWidth().height(if (focused) 14.dp else 5.dp).clip(CircleShape).background(Color(0x40FFFFFF))) {
            Box(Modifier.fillMaxWidth((at / length).toFloat().coerceIn(0f, 1f)).fillMaxHeight().background(if (focused) Color.White else Tone.accent))
        }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), Arrangement.SpaceBetween) {
            Words(clock(at), 12, color = Tone.dim)
            Words(clock(length), 12, color = Tone.dim)
        }
    }
}

/** What's playing, along the bottom of the other screens. */
@Composable
fun NowBar(ui: Ui, now: Now, modifier: Modifier) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(18.dp)
    Row(
        modifier.semantics(mergeDescendants = true) {}.choosable("now", onFocus = { focused = it }) { ui.showNow() }
            .clip(shape).background(if (focused) Color.White else Color(0xF22A2B30))
            .widthIn(max = 400.dp).fillMaxWidth().padding(8.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        Cover(ui.art(now, 160), now.media?.type ?: "track", Modifier.size(44.dp), RoundedCornerShape(10.dp))
        Column(Modifier.weight(1f)) {
            Words(now.title, 14, color = if (focused) Tone.onLight else Tone.text, weight = 500)
            Words(listOf(now.artist, now.player.name).filter { it.isNotBlank() }.joinToString(" · "), 12, color = if (focused) Color(0xFF55585E) else Tone.dim)
        }
        androidx.compose.material3.Icon(if (now.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null, Modifier.padding(end = 8.dp).size(22.dp), tint = if (focused) Tone.onLight else if (now.playing) Tone.accent else Tone.dim)
    }
}
