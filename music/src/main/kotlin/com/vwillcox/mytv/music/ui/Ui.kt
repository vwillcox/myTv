package com.vwillcox.mytv.music.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.vwillcox.mytv.music.MusicApp
import com.vwillcox.mytv.music.PhoneSignIn
import com.vwillcox.mytv.music.SpeakerState
import com.vwillcox.mytv.music.data.Found
import com.vwillcox.mytv.music.data.FoundServer
import com.vwillcox.mytv.music.data.Item
import com.vwillcox.mytv.music.data.Link
import com.vwillcox.mytv.music.data.Now
import com.vwillcox.mytv.music.data.Play
import com.vwillcox.mytv.music.data.QueueItem
import com.vwillcox.mytv.music.data.Shelf
import com.vwillcox.mytv.music.data.StationSong
import com.vwillcox.mytv.music.data.findServers
import com.vwillcox.mytv.music.data.friendly
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

enum class Tab(val label: String, val kind: String?) {
    HOME("Home", null), ALBUMS("Albums", "albums"), ARTISTS("Artists", "artists"), PLAYLISTS("Playlists", "playlists"), RADIO("Radio", "radios"), SEARCH("Search", null),
}

sealed class Screen {
    /** Where focus was on it, for when it's come back to. */
    val focus = FocusMemory()

    class Main : Screen()
    class Detail(item: Item) : Screen() { val contents = Contents(item) }
    class Playing : Screen()
}

sealed interface Panel {
    data object Players : Panel
    data object Settings : Panel
    data class ItemMenu(val item: Item) : Panel
    data class QueueMenu(val item: QueueItem) : Panel
}

/** Where the app is, and the ways to move about it. */
@Stable
class Ui(val app: MusicApp) {
    val music = app.music
    val stack = mutableStateListOf<Screen>(Screen.Main())
    var tab by mutableStateOf(Tab.HOME)
    var panel by mutableStateOf<Panel?>(null)
        private set

    private fun show(over: Panel) { if (panel == null) stack.last().focus.keep(); panel = over }
    val home = Loaded<List<Shelf>>()
    val shelves = Tab.entries.filter { it.kind != null }.associateWith { Shelfful(it.kind!!) }
    var query by mutableStateOf("")
    val found = Loaded<Found>()

    private fun push(screen: Screen) { panel = null; stack += screen; screen.focus.arrive() }

    fun back(): Boolean {
        when {
            panel != null -> { panel = null; stack.last().focus.arrive() }
            stack.size > 1 -> { stack.removeAt(stack.lastIndex); stack.last().focus.arrive() }
            tab != Tab.HOME -> { tab = Tab.HOME; stack.last().focus.run { last = null; arrive() } }
            else -> return false
        }
        return true
    }

    /** Songs and stations play; anything with things inside it opens. */
    fun open(item: Item) = when (item.type) {
        "artist", "album", "playlist", "podcast" -> push(Screen.Detail(item))
        else -> { music.play(item); showNow() }
    }

    /** Looks for a station's song in everything Music Assistant has. */
    fun find(song: StationSong) {
        query = "${song.artist.ifBlank { song.album }} ${song.title}".trim()
        tab = Tab.SEARCH
        panel = null
        while (stack.size > 1) stack.removeAt(stack.lastIndex)
        stack.last().focus.run { last = "tab${Tab.SEARCH.name}"; arrive() }
    }

    fun openInside(item: Item) = push(Screen.Detail(item))
    fun showNow() { if (stack.last() !is Screen.Playing) push(Screen.Playing()) else if (panel != null) back() }
    fun choosePlayer() = show(Panel.Players)
    fun settings() = show(Panel.Settings)
    fun menu(item: Item) = show(Panel.ItemMenu(item))
    fun queueMenu(item: QueueItem) = show(Panel.QueueMenu(item))
    fun art(now: Now, size: Int) = app.art(now, size)
}

@Composable
fun MusicUi(ui: Ui, onLeave: () -> Unit) {
    val face = remember { sans(ui.app.assets) }
    val link by ui.music.server.link.collectAsState()
    val settings by ui.app.store.settings.collectAsState()
    CompositionLocalProvider(LocalFace provides face) {
        BoxWithConstraints(Modifier.fillMaxSize().background(Tone.bg).systemBarsPadding().imePadding()) {
            CompositionLocalProvider(LocalNarrow provides (maxWidth < 700.dp)) { if (!settings.signedIn || link == Link.SIGNED_OUT) SignInScreen(ui) else Signed(ui, onLeave) }
        }
    }
}

@Composable
private fun Signed(ui: Ui, onLeave: () -> Unit) {
    val holder = rememberSaveableStateHolder()
    val screen = ui.stack.last()
    val now = ui.music.now.collectAsState().value
    val main = screen is Screen.Main
    BackHandler { if (!ui.back()) onLeave() }

    KeepFocus(screen.focus, active = ui.panel == null) {
        // Nothing under an open panel can take focus. Only ever said as no: a yes here would also reach the groups the
        // tabs and rows are in, and focus would land on one of those, where it can't be seen.
        Box(Modifier.fillMaxSize().focusProperties { if (ui.panel != null) canFocus = false }) {
            // Room for the bar along the bottom, so it covers nothing.
            val bar = now?.any == true && screen !is Screen.Playing
            Box(Modifier.fillMaxSize().padding(bottom = if (bar) 84.dp else 0.dp)) { holder.SaveableStateProvider(System.identityHashCode(screen)) {
                when (screen) {
                    is Screen.Main -> Column {
                        TopBar(ui, now)
                        Box(Modifier.weight(1f)) {
                            holder.SaveableStateProvider(ui.tab) {
                                when (ui.tab) {
                                    Tab.HOME -> HomeScreen(ui)
                                    Tab.SEARCH -> SearchScreen(ui)
                                    else -> LibraryScreen(ui, ui.shelves.getValue(ui.tab))
                                }
                            }
                        }
                    }
                    is Screen.Detail -> DetailScreen(ui, screen.contents)
                    is Screen.Playing -> NowScreen(ui)
                }
            } }
            val side = if (LocalNarrow.current) 12.dp else 28.dp
            if (bar) NowBar(ui, now!!, Modifier.align(Alignment.BottomEnd).padding(start = side, end = side, bottom = 18.dp))
        }
    }
    ui.panel?.let { panel ->
        KeepFocus(remember(panel) { FocusMemory() }) { PanelOf(ui, panel) }
    }
    Notice(ui, main)
}

@Composable
private fun TopBar(ui: Ui, now: Now?) {
    val narrow = LocalNarrow.current
    val tabs = @Composable { modifier: Modifier ->
        Row(modifier.focusGroup(), Arrangement.spacedBy(4.dp)) { for (tab in Tab.entries) if (tab != Tab.SEARCH || !narrow) Tabs(tab, ui.tab == tab) { ui.tab = tab } }
    }
    val rest = @Composable { modifier: Modifier ->
        Row(modifier, Arrangement.spacedBy(10.dp)) {
            Pill(now?.player?.name ?: "Choose a player", Icons.Rounded.Speaker, "players") { ui.choosePlayer() }
            if (narrow) Pill(null, Icons.Rounded.Search, "tab${Tab.SEARCH.name}", on = ui.tab == Tab.SEARCH, describe = "Search") { ui.tab = Tab.SEARCH }
            Pill(null, Icons.Rounded.Settings, "settings", describe = "Settings") { ui.settings() }
        }
    }
    if (LocalNarrow.current) Column(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 12.dp), Arrangement.spacedBy(10.dp)) {
        rest(Modifier.align(Alignment.End).padding(horizontal = 12.dp))
        tabs(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp))
    } else Row(Modifier.fillMaxWidth().padding(start = Gutter - 16.dp, end = 28.dp, top = 24.dp, bottom = 16.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        tabs(Modifier)
        rest(Modifier)
    }
}

@Composable
private fun Tabs(tab: Tab, on: Boolean, onChoose: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Row(
        Modifier.choosable("tab${tab.name}", onFocus = { focused = it }, onChoose = onChoose).clip(RoundedCornerShape(50))
            .background(if (focused) Color.White else if (on) Tone.raised else Color.Transparent).height(38.dp).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (tab == Tab.SEARCH) androidx.compose.material3.Icon(Icons.Rounded.Search, "Search", Modifier.size(20.dp), tint = if (focused) Tone.onLight else Tone.text)
        else Words(tab.label, 15, color = if (focused) Tone.onLight else if (on) Tone.text else Tone.dim, weight = 500)
    }
}

/** Something that didn't work, said for a few seconds. */
@Composable
private fun Notice(ui: Ui, atMain: Boolean) {
    val notice by ui.music.notice.collectAsState()
    val link by ui.music.server.link.collectAsState()
    val problem by ui.music.server.problem.collectAsState()
    LaunchedEffect(notice) { if (notice != null) { delay(5000); ui.music.notice.value = null } }
    // A lost connection stays up until it's back, though the home screen says so itself while it's empty.
    val text = notice ?: problem?.takeIf { link == Link.CONNECTING && (!atMain || ui.home.value != null) }?.let { "$it. Trying again…" } ?: return
    Box(Modifier.fillMaxSize().padding(bottom = 26.dp, start = Gutter), Alignment.BottomStart) {
        Words(text, 14, Modifier.clip(RoundedCornerShape(12.dp)).background(Color(0xFF5B2A2E)).padding(16.dp, 10.dp).width(360.dp), lines = 3)
    }
}

@Composable
private fun PanelOf(ui: Ui, panel: Panel) = Box(Modifier.fillMaxSize().background(Color(0x99000000)).pointerInput(Unit) { detectTapGestures { ui.back() } }, Alignment.CenterEnd) {
    // Taps on the panel itself stay in it.
    Column(Modifier.pointerInput(Unit) { detectTapGestures { } }.widthIn(max = 360.dp).fillMaxWidth(0.88f).fillMaxHeight().background(Tone.surface).padding(20.dp, 28.dp, 20.dp, 0.dp).focusProperties { onExit = { cancelFocusChange() } }.focusGroup()) {
        when (panel) {
            Panel.Players -> PlayersPanel(ui)
            Panel.Settings -> SettingsPanel(ui)
            is Panel.ItemMenu -> ItemMenu(ui, panel.item)
            is Panel.QueueMenu -> {
                Heading(panel.item.media?.name ?: panel.item.name, panel.item.media?.by)
                Line("Play it now", null, "play", first = true, icon = Icons.Rounded.PlayArrow) { ui.music.jump(panel.item); ui.back() }
                Line("Take it out of the queue", null, "remove", icon = Icons.Rounded.Delete) { ui.music.remove(panel.item); ui.back() }
            }
        }
    }
}

@Composable
private fun Heading(title: String, sub: String?) = Column(Modifier.padding(start = 12.dp, bottom = 14.dp)) {
    Words(title, 22, lines = 2)
    if (!sub.isNullOrBlank()) Words(sub, 13, color = Tone.dim, lines = 3)
}

@Composable
private fun ItemMenu(ui: Ui, item: Item) {
    val music = ui.music
    fun act(block: () -> Unit) { block(); ui.back() }
    Heading(item.name, item.sub)
    Line("Play now", null, "now", first = true, icon = Icons.Rounded.PlayArrow) { act { music.play(item) } }
    Line("Play next", null, "next", icon = Icons.AutoMirrored.Rounded.PlaylistPlay) { act { music.play(item, Play.NEXT) } }
    Line("Add to the queue", null, "last", icon = Icons.AutoMirrored.Rounded.PlaylistAdd) { act { music.play(item, Play.LAST) } }
    if (item.type in setOf("track", "album", "artist", "playlist")) Line("Start radio", "More like this, without end", "radio", icon = Icons.Rounded.Sensors) { act { music.play(item, radio = true) } }
    Line(if (item.favorite) "Remove from favourites" else "Add to favourites", null, "like", icon = Icons.Rounded.Favorite) { act { music.favourite(item, !item.favorite) } }
    if (item.type == "track") {
        item.album?.takeIf { it.uri.isNotBlank() }?.let { album -> Line("Go to the album", album.name, "album", icon = Icons.Rounded.Album) { ui.openInside(album.copy(type = "album")) } }
        item.artists.firstOrNull { it.uri.isNotBlank() }?.let { artist -> Line("Go to the artist", artist.name, "artist", icon = Icons.Rounded.Person) { ui.openInside(artist.copy(type = "artist")) } }
    }
}

@Composable
private fun PlayersPanel(ui: Ui) {
    val music = ui.music
    val players by music.players.collectAsState()
    val now = music.now.collectAsState().value
    val settings by ui.app.store.settings.collectAsState()
    val chosen = settings.player.ifBlank { settings.ownPlayer }
    Heading("Play on", if (players.isEmpty()) "Music Assistant has no players ready." else null)
    val alongside = now?.player?.let { p -> players.filter { it.id != p.id && (it.id in p.canGroupWith || it.id in p.members) } }.orEmpty()
    LazyColumn(contentPadding = PaddingValues(bottom = 28.dp)) {
        items(players.size, key = { "on" + players[it].id }) { i ->
            val p = players[i]
            val sub = when {
                p.playing && p.media?.title != null -> "Playing ${p.media.title}"
                p.syncedTo != null -> "Playing along with ${players.firstOrNull { it.id == p.syncedTo }?.name ?: "another player"}"
                p.id == settings.ownPlayer -> if (ui.app.isTv) "This TV" else "This phone"
                else -> null
            }
            Line(p.name, sub, "on" + p.id, first = p.id == chosen || i == 0 && players.none { it.id == chosen }, on = p.id == chosen, icon = if (p.id == settings.ownPlayer) Icons.Rounded.Tv else Icons.Rounded.Speaker) { music.choose(p); ui.back() }
        }
        if (alongside.isNotEmpty()) {
            item("together") { Words("Play together with ${now?.player?.name}", 14, Modifier.padding(start = 12.dp, top = 18.dp, bottom = 6.dp), color = Tone.dim, weight = 500) }
            items(alongside.size, key = { "with" + alongside[it].id }) { i ->
                val p = alongside[i]
                val joined = p.id in now!!.player.members
                Line(p.name, null, "with" + p.id, on = joined, icon = if (joined) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked) { music.together(p, !joined) }
            }
        }
    }
}

@Composable
private fun SettingsPanel(ui: Ui) {
    val settings by ui.app.store.settings.collectAsState()
    val status by ui.app.speaker.status.collectAsState()
    fun mark(on: Boolean): ImageVector = if (on) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked
    Heading("Settings", null)
    val on = ui.app.speaks(settings)
    val here = if (ui.app.isTv) "TV" else "phone"
    val speaker = if (!on) "Music Assistant can't play here" else when (status.state) {
        SpeakerState.OFF, SpeakerState.CONNECTING -> status.detail ?: "Connecting…"
        SpeakerState.SETTING_UP -> "Setting up…"
        SpeakerState.READY -> "Ready. It shows in Music Assistant as “${settings.ownPlayerName(ui)}”."
        SpeakerState.PLAYING -> "Playing"
        SpeakerState.NEEDS_ADMIN -> "An admin has to finish this: sign in as one here, or scan the code below into Music Assistant's setup page for this player."
        SpeakerState.FAILED -> "${status.detail}. Trying again…"
    }
    Line("Use this $here as a speaker", speaker, "speaker", first = true, on = on, icon = mark(on)) {
        ui.app.store.update { it.copy(speaker = !on) }
    }
    if (ui.app.isTv) Line("Rows on the home screen", "Recently played, playlists, radio and albums", "rows", on = settings.homeRows, icon = mark(settings.homeRows)) {
        ui.app.store.update { it.copy(homeRows = !it.homeRows) }
    }
    Line("Sign out", "${settings.serverName}, ${settings.url.substringAfter("://")}", "out", icon = Icons.AutoMirrored.Rounded.Logout) { ui.back(); ui.app.signOut() }
    if (on && status.state == SpeakerState.NEEDS_ADMIN) Qr(settings.identity.pairingToken, Modifier.padding(12.dp).size(190.dp))
}

private fun com.vwillcox.mytv.music.data.Settings.ownPlayerName(ui: Ui) = ui.music.server.players.value[ownPlayer]?.name ?: "this device"

@Composable
private fun Qr(text: String, modifier: Modifier) =
    Image(remember(text) { PhoneSignIn.qr(text).asImageBitmap() }, "A code to scan", modifier.clip(RoundedCornerShape(12.dp)))

@Composable
private fun SignInScreen(ui: Ui) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var servers by remember { mutableStateOf<List<FoundServer>>(emptyList()) }
    var address by remember { mutableStateOf(ui.app.store.value.url) }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf(ui.music.server.problem.value) }
    var phone by remember { mutableStateOf<String?>(null) }
    val memory = remember { FocusMemory() }

    LaunchedEffect(Unit) { findServers(context).collect { servers = it; if (address.isBlank()) address = it.firstOrNull()?.url.orEmpty() } }
    DisposableEffect(Unit) {
        val page = if (ui.app.isTv) PhoneSignIn.start(ui.app) { address } else null
        phone = page?.address
        onDispose { page?.stop() }
    }
    fun go() {
        if (busy) return
        busy = true; problem = null
        scope.launch {
            try { ui.app.signIn(address, user.trim(), password) } catch (e: java.io.IOException) { problem = e.friendly() } finally { busy = false }
        }
    }

    KeepFocus(memory) {
        val narrow = LocalNarrow.current
        SideBySide(Modifier.fillMaxSize().then(if (narrow) Modifier.verticalScroll(rememberScrollState()) else Modifier).padding(horizontal = if (narrow) 24.dp else 72.dp, vertical = 36.dp), 64.dp) { rest ->
            Column(rest, Arrangement.spacedBy(10.dp)) {
                Words("Sign in to Music Assistant", 30, lines = 2)
                Words(
                    if (servers.isEmpty()) "Looking for it on your network…" else "Found ${servers.joinToString { it.name }}", 14, color = Tone.dim,
                )
                if (servers.size > 1) Row(Modifier, Arrangement.spacedBy(8.dp)) { for (s in servers.take(3)) Pill(s.name, Icons.Rounded.Home, s.url, on = address == s.url) { address = s.url } }
                Field(address, { address = it }, "Address, like 192.168.1.10", Modifier.fillMaxWidth(), address = true)
                Field(user, { user = it }, "User name", Modifier.fillMaxWidth())
                Field(password, { password = it }, "Password", Modifier.fillMaxWidth(), secret = true, action = ImeAction.Done, onDone = ::go)
                Spacer(Modifier.height(2.dp))
                Row(Modifier, Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
                    Pill(if (busy) "Signing in…" else "Sign in", null, "go", first = true) { go() }
                    problem?.let { Words(it, 14, color = Color(0xFFFFB4AB), lines = 2) }
                }
            }
            // A phone has its own keyboard.
            if (ui.app.isTv) phone?.let { url ->
                Column(Modifier.width(220.dp), Arrangement.spacedBy(12.dp)) {
                    Qr(url, Modifier.size(220.dp))
                    Words("Or scan this to sign in from your phone", 14, color = Tone.dim, lines = 2)
                }
            }
        }
    }
}
