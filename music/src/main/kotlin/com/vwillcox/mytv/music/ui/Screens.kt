package com.vwillcox.mytv.music.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vwillcox.mytv.music.data.Found
import com.vwillcox.mytv.music.data.Item
import com.vwillcox.mytv.music.data.Link
import com.vwillcox.mytv.music.data.Music
import com.vwillcox.mytv.music.data.Shelf
import com.vwillcox.mytv.music.data.friendly
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first

/** The space at the sides, wider on a TV. */
val Gutter @Composable get() = if (LocalNarrow.current) 20.dp else 48.dp

/** Something fetched for a screen: still coming, here, or why it isn't. Kept with the screen while others cover it. */
class Loaded<T> {
    var value by mutableStateOf<T?>(null)
    var problem by mutableStateOf<String?>(null)

    suspend fun load(music: Music, block: suspend () -> T) {
        music.server.link.first { it == Link.ON }
        try {
            value = block()
            problem = null
        } catch (e: Exception) {
            if (e is CancellationException && e !is TimeoutCancellationException) throw e
            problem = e.friendly()
        }
    }
}

@Composable
fun Centre(content: @Composable () -> Unit) = Column(Modifier.fillMaxSize().padding(horizontal = if (LocalNarrow.current) 32.dp else 160.dp), Arrangement.Center, Alignment.CenterHorizontally) { content() }

@Composable
fun Waiting(problem: String?) = Centre { if (problem != null) Words(problem, 16, color = Tone.dim, lines = 4) else CircularProgressIndicator(color = Tone.accent) }

@Composable
fun ShelfRow(ui: Ui, shelf: Shelf, index: Int) = Column {
    Words(shelf.name, 18, Modifier.padding(start = Gutter, bottom = 12.dp), weight = 500)
    LazyRow(Modifier.fillMaxWidth().focusRestorer().focusGroup(), contentPadding = PaddingValues(horizontal = Gutter, vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        itemsIndexed(shelf.items, key = { i, it -> "$i${it.uri}" }) { i, item ->
            MusicCard(item, ui.music.server.url(item.art), "$index/$i", first = index == 0 && i == 0, onHold = { ui.menu(item) }) { ui.open(item) }
        }
    }
}

@Composable
fun Shelves(ui: Ui, shelves: List<Shelf>, modifier: Modifier = Modifier) = LazyColumn(modifier.fillMaxSize(), rememberLazyListState(), PaddingValues(top = 8.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(26.dp)) {
    itemsIndexed(shelves, key = { i, it -> "$i${it.name}" }) { i, shelf -> ShelfRow(ui, shelf, i) }
}

@Composable
fun HomeScreen(ui: Ui) {
    val home = ui.home
    val link by ui.music.server.link.collectAsState()
    LaunchedEffect(link) { if (link == Link.ON) home.load(ui.music) { ui.music.home() } }
    // What was just played belongs at the front of its row.
    LaunchedEffect(Unit) { ui.music.server.events.filter { it.first == "media_item_played" }.collectLatest { delay(3000); home.load(ui.music) { ui.music.home() } } }
    val shelves = home.value
    when {
        shelves == null -> Waiting(home.problem ?: ui.music.server.problem.collectAsState().value)
        shelves.isEmpty() -> Centre {
            Words("Nothing played yet", 24)
            Spacer(Modifier.height(8.dp))
            Words("Choose something from your albums, playlists or radio stations above, and it'll show here.", 15, color = Tone.dim, lines = 3)
        }
        else -> Shelves(ui, shelves)
    }
}

/** Everything of one kind in the library, fetched a page at a time as it's scrolled. */
class Shelfful(val kind: String) {
    val items = Loaded<List<Item>>()
    var complete = false

    suspend fun more(music: Music) {
        if (complete) return
        val have = items.value.orEmpty()
        items.load(music) {
            val page = music.library(kind, have.size)
            complete = page.size < Music.PAGE
            (have + page).distinctBy { it.uri }
        }
    }
}

@Composable
fun LibraryScreen(ui: Ui, shelfful: Shelfful) {
    val grid = rememberLazyGridState()
    val items = shelfful.items.value
    val near by remember(shelfful) { derivedStateOf { (grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) > (shelfful.items.value?.size ?: 0) - 24 } }
    LaunchedEffect(shelfful, near, items?.size) { if (near) shelfful.more(ui.music) }
    when {
        items == null -> Waiting(shelfful.items.problem)
        items.isEmpty() -> Centre { Words("No ${if (shelfful.kind == "radios") "radio stations" else shelfful.kind} in your library", 20, color = Tone.dim) }
        else -> LazyVerticalGrid(
            if (LocalNarrow.current) GridCells.Adaptive(108.dp) else GridCells.Fixed(6), Modifier.fillMaxSize().focusRestorer().focusGroup(), grid, PaddingValues(Gutter, 12.dp, Gutter, 28.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp), horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            itemsIndexed(items, key = { _, it -> it.uri }) { i, item ->
                MusicCard(item, ui.music.server.url(item.art, 256), item.uri, first = i == 0, width = null, onHold = { ui.menu(item) }) { ui.open(item) }
            }
        }
    }
}

@Composable
fun SearchScreen(ui: Ui) {
    val found = ui.found
    LaunchedEffect(ui.query) {
        val text = ui.query.trim()
        if (text.length < 2) { found.value = null; found.problem = null; return@LaunchedEffect }
        delay(500)
        found.load(ui.music) { ui.music.search(text) }
    }
    Column(Modifier.fillMaxSize()) {
        Field(ui.query, { ui.query = it }, "Artists, albums, songs, stations", Modifier.padding(horizontal = Gutter).fillMaxWidth(), action = ImeAction.Search)
        Spacer(Modifier.height(16.dp))
        val shelves = found.value?.shelves()
        when {
            ui.query.trim().length < 2 -> {}
            shelves == null -> Waiting(found.problem)
            shelves.isEmpty() -> Centre { Words("Nothing found for “${ui.query.trim()}”", 20, color = Tone.dim) }
            else -> Shelves(ui, shelves)
        }
    }
}

private fun Found.shelves() = listOf(
    Shelf("Songs", tracks), Shelf("Artists", artists), Shelf("Albums", albums), Shelf("Playlists", playlists), Shelf("Radio", radio), Shelf("Podcasts", podcasts), Shelf("Audiobooks", audiobooks),
).filter { it.items.isNotEmpty() }

/** A box to type in with the TV's keyboard. Up and Down leave it, as a one-line box has nowhere for them to go. */
@Composable
fun Field(value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier, secret: Boolean = false, address: Boolean = false, action: ImeAction = ImeAction.Next, onDone: () -> Unit = {}) {
    val focus = LocalFocusManager.current
    OutlinedTextField(
        value, onChange,
        modifier.onPreviewKeyEvent { e ->
            val way = when (e.key) { Key.DirectionUp -> FocusDirection.Up; Key.DirectionDown -> FocusDirection.Down; else -> return@onPreviewKeyEvent false }
            if (e.type == KeyEventType.KeyDown) focus.moveFocus(way)
            true
        },
        placeholder = { Words(hint, 15, color = Tone.dim) }, singleLine = true, shape = RoundedCornerShape(14.dp),
        textStyle = TextStyle(fontFamily = LocalFace.current, fontSize = 16.sp),
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = when { secret -> KeyboardType.Password; address -> KeyboardType.Uri; else -> KeyboardType.Text }, autoCorrectEnabled = false, imeAction = action),
        keyboardActions = KeyboardActions(onNext = { focus.moveFocus(FocusDirection.Down) }, onDone = { onDone() }, onSearch = { focus.moveFocus(FocusDirection.Down) }),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = Color.White, unfocusedTextColor = Tone.text, cursorColor = Tone.accent, focusedBorderColor = Color.White, unfocusedBorderColor = Color(0xFF55585E),
            focusedContainerColor = Tone.surface, unfocusedContainerColor = Tone.surface,
        ),
    )
}

/** Two things next to each other, or one over the other where it's narrow. The second takes [content]'s modifier. */
@Composable
fun SideBySide(modifier: Modifier, gap: Dp = 32.dp, content: @Composable (Modifier) -> Unit) {
    if (LocalNarrow.current) Column(modifier, Arrangement.spacedBy(20.dp)) { content(Modifier.fillMaxWidth()) }
    else Row(modifier, Arrangement.spacedBy(gap), Alignment.CenterVertically) { content(Modifier.weight(1f)) }
}

/** An album, playlist, artist or podcast: what it is, and what's in it. */
class Contents(val item: Item) {
    val full = Loaded<Item>()
    val tracks = Loaded<List<Item>>()
    val albums = Loaded<List<Item>>()
}

@Composable
fun DetailScreen(ui: Ui, contents: Contents) {
    val music = ui.music
    val item = contents.full.value ?: contents.item
    LaunchedEffect(contents) { if (contents.full.value == null) contents.full.load(music) { music.full(contents.item) } }
    LaunchedEffect(contents) { if (contents.tracks.value == null) contents.tracks.load(music) { music.tracksOf(contents.item) } }
    LaunchedEffect(contents) { if (contents.item.type == "artist" && contents.albums.value == null) contents.albums.load(music) { music.albumsOf(contents.item) } }
    var liked by remember(contents, item.favorite) { mutableStateOf(item.favorite) }
    val tracks = contents.tracks.value
    val albums = contents.albums.value.orEmpty()

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 36.dp, bottom = 28.dp)) {
        item("head") {
            SideBySide(Modifier.padding(start = Gutter, end = Gutter, bottom = 24.dp)) { rest ->
                Cover(music.server.url(item.art), item.type, Modifier.size(190.dp), if (item.type == "artist") CircleShape else RoundedCornerShape(14.dp))
                Column(rest) {
                    Words(item.name, 34, lines = 2)
                    Spacer(Modifier.height(4.dp))
                    val count = tracks?.size?.takeIf { it > 0 && item.type != "artist" }?.let { n -> if (item.type == "podcast") "$n episodes" else if (n == 1) "1 song" else "$n songs" }
                    Words(listOfNotNull(item.sub.takeIf { item.type != "artist" }?.ifBlank { null }, count).joinToString(" · "), 15, color = Tone.dim)
                    item.metadata?.description?.takeIf { it.isNotBlank() }?.let { Spacer(Modifier.height(8.dp)); Words(it, 13, Modifier.widthIn(max = 560.dp), color = Tone.dim, lines = 3) }
                    Spacer(Modifier.height(18.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Pill("Play", Icons.Rounded.PlayArrow, "play", first = true) { music.play(item); ui.showNow() }
                        if (item.type != "podcast") {
                            Pill("Shuffle", Icons.Rounded.Shuffle, "shuffle") { music.play(item, shuffle = true); ui.showNow() }
                            Pill("Start radio", Icons.Rounded.Sensors, "radio") { music.play(item, radio = true); ui.showNow() }
                        }
                        Pill(null, if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder, "like", on = liked, describe = if (liked) "Remove from favourites" else "Add to favourites") {
                            liked = !liked
                            music.favourite(item, liked)
                        }
                    }
                }
            }
        }
        if (albums.isNotEmpty()) item("albums") { Box(Modifier.padding(bottom = 26.dp)) { ShelfRow(ui, Shelf("Albums", albums), 1) } }
        if (tracks == null) item("wait") { Box(Modifier.fillMaxWidth().height(140.dp)) { Waiting(contents.tracks.problem) } }
        else {
            if (item.type == "artist" && tracks.isNotEmpty()) item("songs") { Words("Songs", 18, Modifier.padding(start = Gutter, bottom = 8.dp), weight = 500) }
            itemsIndexed(tracks, key = { i, it -> "$i${it.uri}" }) { i, track ->
                Row(Modifier.padding(horizontal = Gutter - 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (item.type == "album") Words("${i + 1}", 13, Modifier.width(30.dp).padding(start = 12.dp), color = Tone.dim)
                    Box(Modifier.weight(1f)) {
                        Line(
                            track.name, track.by.takeIf { item.type != "album" || it != item.by }, "track$i", trailing = track.duration?.takeIf { it > 0 }?.let(::clock),
                            art = if (item.type == "album") null else music.server.url(track.art, 80) to track.type, onHold = { ui.menu(track) },
                        ) {
                            // The rest of the album follows on; an artist's songs and a podcast's episodes stand alone.
                            if (item.type == "album" || item.type == "playlist") music.play(item, from = track) else music.play(track)
                            ui.showNow()
                        }
                    }
                }
            }
        }
    }
}
