package com.vwillcox.mytv.music.ui

import android.content.res.AssetManager
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Podcasts
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.vwillcox.mytv.music.data.Item

/** myTV's dark colours, with the app's own violet for what's on. */
object Tone {
    val bg = Color(0xFF111215)
    val surface = Color(0xFF1F2024)
    val raised = Color(0xFF2C2D32)
    val text = Color(0xFFE8EAED)
    val dim = Color(0xFFB4B8BE)
    val accent = Color(0xFFD9BBFF)
    val onLight = Color(0xFF17181B)
}

/** Google Sans Flex, as myTV is set in, from the font file the two share. */
fun sans(assets: AssetManager) = FontFamily(
    listOf(400, 500, 700).map { w ->
        Font("google_sans_flex.ttf", assets, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w), FontVariation.Setting("ROND", 0f)))
    },
)

val LocalFace = staticCompositionLocalOf<FontFamily> { FontFamily.Default }

@Composable
fun Words(text: String, size: Int = 14, modifier: Modifier = Modifier, color: Color = Tone.text, weight: Int = 400, lines: Int = 1) = Text(
    text, modifier, color = color, maxLines = lines, overflow = TextOverflow.Ellipsis,
    style = TextStyle(fontFamily = LocalFace.current, fontSize = size.sp, lineHeight = (size * 1.3f).sp, fontWeight = FontWeight(weight)),
)

/** Everything on a screen that can have focus, by name, and which did last. [KeepFocus] sees that one always does. */
class FocusMemory {
    var last: String? = null
    var visit by mutableIntStateOf(0)
        private set
    /** Focus is to be put afresh, even if something has it. */
    var wanted = true
    /** Focus is on a stand-in, until what should have it arrives or a button is pressed. */
    var standIn = false
    private val spots = LinkedHashMap<String, FocusRequester>()
    private val firsts = LinkedHashSet<String>()

    private var kept: String? = null

    /** Remembers what has focus now, as a panel opening over it sends focus wandering before it's covered. */
    fun keep() { kept = last }

    fun arrive() { kept?.let { last = it }; kept = null; wanted = true; visit++ }

    fun add(name: String, spot: FocusRequester, first: Boolean) { spots[name] = spot; if (first) firsts += name }
    fun remove(name: String, spot: FocusRequester) { if (spots.remove(name, spot)) firsts -= name }

    private fun give(name: String?) = spots[name]?.let { runCatching { it.requestFocus(FocusDirection.Enter) }.getOrDefault(false) } == true && true.also { last = name }
    fun toLast() = give(last)
    fun toFirst() = firsts.toList().any(::give)
    fun toAny() = spots.keys.toList().any(::give)
}

/**
 * Keeps focus on something in [content] whenever the remote is what's being used: where it was before, failing that the
 * screen's first choice, failing that anything at all. It covers opening, coming back, and what had focus going away.
 */
@Composable
fun KeepFocus(memory: FocusMemory, active: Boolean = true, content: @Composable () -> Unit) {
    var has by remember(memory) { mutableStateOf(false) }
    val remote = LocalInputModeManager.current.inputMode == InputMode.Keyboard
    LaunchedEffect(memory, memory.visit, has, active, remote) {
        if (!active || !remote || has && !memory.wanted && !memory.standIn) return@LaunchedEffect
        if (!has || memory.wanted) {
            var frames = 0
            while (true) {
                // A frame first, for what's new to be laid out and what's old to be gone.
                withFrameNanos { }
                val done = if (memory.last != null && frames < 20) memory.toLast() else if (memory.toFirst()) true else memory.toAny().also { memory.standIn = it }
                if (done) { memory.wanted = false; break }
                frames++
            }
        }
        while (memory.standIn) { withFrameNanos { }; if (memory.standIn && memory.toFirst()) memory.standIn = false }
    }
    CompositionLocalProvider(LocalFocusMemory provides memory) {
        Box(Modifier.fillMaxSize().onFocusChanged { has = it.hasFocus }.onPreviewKeyEvent { memory.standIn = false; false }) { content() }
    }
}

val LocalFocusMemory = staticCompositionLocalOf { FocusMemory() }

private class Press { var down = false; var held = false }

/**
 * Focusable, and chosen with OK or a tap. Holding OK, or the remote's Menu button, calls [onHold]. A press only counts if it
 * began here, so the OK that closes a panel doesn't also choose what gets focus next.
 */
fun Modifier.choosable(name: String, first: Boolean = false, onFocus: (Boolean) -> Unit = {}, onHold: (() -> Unit)? = null, onChoose: () -> Unit): Modifier = composed {
    val memory = LocalFocusMemory.current
    val me = remember { FocusRequester() }
    val press = remember { Press() }
    val chosen by rememberUpdatedState(onChoose)
    val held by rememberUpdatedState(onHold)
    DisposableEffect(memory, name, first) {
        memory.add(name, me, first)
        onDispose { memory.remove(name, me) }
    }
    focusRequester(me)
        .onFocusChanged { if (it.isFocused && !memory.wanted) memory.last = name; onFocus(it.isFocused) }
        .onKeyEvent { e ->
            when {
                e.key == Key.Menu && onHold != null -> { if (e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0) onHold(); true }
                !e.isOk() -> false
                e.type == KeyEventType.KeyDown -> {
                    if (e.nativeKeyEvent.repeatCount == 0) { press.down = true; press.held = false } else if (press.down && !press.held && onHold != null) { press.held = true; onHold() }
                    true
                }
                e.type == KeyEventType.KeyUp -> { if (press.down && !press.held) onChoose(); press.down = false; true }
                else -> false
            }
        }
        .semantics { role = Role.Button; onClick { onChoose(); true } }
        .pointerInput(Unit) { detectTapGestures(onLongPress = if (held == null) null else { _ -> held?.invoke() }, onTap = { chosen() }) }
        .focusable()
}

fun KeyEvent.isOk() = key == Key.DirectionCenter || key == Key.Enter || key == Key.NumPadEnter || key == Key.ButtonA

fun iconOf(type: String): ImageVector = when (type) {
    "artist" -> Icons.Rounded.Person
    "album" -> Icons.Rounded.Album
    "playlist" -> Icons.AutoMirrored.Rounded.QueueMusic
    "radio" -> Icons.Rounded.Radio
    "podcast", "podcast_episode" -> Icons.Rounded.Podcasts
    else -> Icons.Rounded.MusicNote
}

/** A cover, over the mark of its kind for when there's none or it's still to come. */
@Composable
fun Cover(url: String?, type: String, modifier: Modifier, shape: Shape = RoundedCornerShape(10.dp)) = Box(modifier.clip(shape).background(Tone.surface), Alignment.Center) {
    Icon(iconOf(type), null, Modifier.fillMaxSize(0.38f), tint = Color(0xFF55585E))
    // A station's logo is any shape, and is shown whole.
    if (url != null) AsyncImage(url, null, Modifier.fillMaxSize(), contentScale = if (type == "radio") ContentScale.Fit else ContentScale.Crop)
}

/** A screen too narrow for things side by side: a phone, or a folding one shut. */
val LocalNarrow = staticCompositionLocalOf { false }

val CardWidth = 132.dp

@Composable
fun MusicCard(item: Item, url: String?, name: String, first: Boolean = false, width: Dp? = CardWidth, onHold: () -> Unit, onChoose: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) 1.1f else 1f, label = "card")
    val shape: Shape = if (item.type == "artist") CircleShape else RoundedCornerShape(10.dp)
    Column((if (width != null) Modifier.width(width) else Modifier.fillMaxWidth()).semantics(mergeDescendants = true) {}.choosable(name, first, { focused = it }, onHold, onChoose)) {
        Cover(url, item.type, Modifier.fillMaxWidth().aspectRatio(1f).scale(scale).then(if (focused) Modifier.border(4.dp, Color.White, shape) else Modifier), shape)
        Spacer(Modifier.height(10.dp))
        // The name turns to dark on white, so it's plain from across the room which one it is.
        Words(item.name, 13, Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(if (focused) Color.White else Color.Transparent).padding(horizontal = 5.dp, vertical = 1.dp), color = if (focused) Tone.onLight else Tone.text, weight = 500)
        Words(item.sub, 12, Modifier.fillMaxWidth().padding(horizontal = 5.dp), color = Tone.dim)
    }
}

/** A round-ended button: white with focus, and tinted when it stands for something that's on. */
@Composable
fun Pill(label: String?, icon: ImageVector?, name: String, first: Boolean = false, on: Boolean = false, big: Boolean = false, describe: String = label.orEmpty(), onFocus: (Boolean) -> Unit = {}, onChoose: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val ink = when { focused -> Tone.onLight; on -> Tone.accent; else -> Tone.text }
    Row(
        Modifier.semantics(mergeDescendants = true) { contentDescription = describe }
            .choosable(name, first, { focused = it; onFocus(it) }, onChoose = onChoose)
            .clip(CircleShape).background(if (focused) Color.White else if (label == null) Color(0x24FFFFFF) else Tone.raised.copy(alpha = 0.8f))
            .height(if (big) 56.dp else 38.dp).padding(horizontal = if (label == null) (if (big) 16.dp else 9.dp) else 16.dp),
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(if (big) 24.dp else 20.dp), tint = ink)
        if (label != null) Words(label, 14, color = ink, weight = 500)
    }
}

/** A line in a list: a track, a player, a setting. */
@Composable
fun Line(
    title: String, sub: String?, name: String, first: Boolean = false, on: Boolean = false, icon: ImageVector? = null, art: Pair<String?, String>? = null,
    trailing: String? = null, onHold: (() -> Unit)? = null, onChoose: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val ink = when { focused -> Tone.onLight; on -> Tone.accent; else -> Tone.text }
    Row(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.choosable(name, first, { focused = it }, onHold, onChoose)
            .clip(RoundedCornerShape(12.dp)).background(if (focused) Color.White else Color.Transparent).padding(horizontal = 12.dp, vertical = 7.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        if (art != null) Cover(art.first, art.second, Modifier.size(38.dp), RoundedCornerShape(6.dp))
        if (icon != null) Icon(icon, null, Modifier.size(22.dp), tint = ink)
        Column(Modifier.weight(1f)) {
            Words(title, 14, color = ink, weight = 500)
            if (!sub.isNullOrBlank()) Words(sub, 12, color = if (focused) Color(0xFF55585E) else Tone.dim, lines = if (art == null) 3 else 1)
        }
        if (trailing != null) Words(trailing, 12, color = if (focused) Color(0xFF55585E) else Tone.dim)
    }
}

fun clock(seconds: Double): String {
    val s = seconds.toLong().coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}
