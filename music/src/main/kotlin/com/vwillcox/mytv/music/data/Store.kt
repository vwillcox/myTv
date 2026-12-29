package com.vwillcox.mytv.music.data

import android.content.Context
import com.vwillcox.mytv.music.sendspin.Identity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

@Serializable
data class Settings(
    val url: String = "",
    val serverId: String = "",
    val serverName: String = "",
    val token: String = "",
    /** The player music chosen on the TV goes to, or blank for this TV itself. */
    val player: String = "",
    /** This device is a speaker Music Assistant can play on. Null until chosen: a TV is one, a phone isn't. */
    val speaker: Boolean? = null,
    /** Music Assistant's name for this TV's speaker, once it has one. */
    val ownPlayer: String = "",
    val identity: Identity = Identity(),
    val volume: Int = 100,
    val muted: Boolean = false,
    val outputDelayMs: Int = 0,
    /** Rows on the TV's home screen. */
    val homeRows: Boolean = true,
) {
    val signedIn get() = url.isNotBlank() && token.isNotBlank()
}

/** The app's settings, sign-in included, in its private storage. Backups are off, so they never leave the TV. */
class Store(context: Context) {
    private val prefs = context.getSharedPreferences("music", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(
        prefs.getString(KEY, null)?.let { runCatching { Lenient.decodeFromString<Settings>(it) }.getOrNull() } ?: Settings(),
    )

    val settings: StateFlow<Settings> get() = state
    val value: Settings get() = state.value

    // Kept at once, because a new identity is only any use if it's the same one next time.
    init { save() }

    @Synchronized fun update(block: (Settings) -> Settings) {
        val next = block(state.value)
        if (next == state.value) return
        state.value = next
        save()
    }

    private fun save() = prefs.edit().putString(KEY, Lenient.encodeToString(Settings.serializer(), state.value)).apply()

    private companion object { const val KEY = "settings" }
}
