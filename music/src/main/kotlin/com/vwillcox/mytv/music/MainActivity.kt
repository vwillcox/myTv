package com.vwillcox.mytv.music

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.vwillcox.mytv.music.ui.MusicUi
import com.vwillcox.mytv.music.ui.Ui
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val app get() = application as MusicApp
    private lateinit var ui: Ui

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        ui = Ui(app)
        setContent { MusicUi(ui, onLeave = { moveTaskToBack(true) }) }
        // Only a fresh start plays what it was opened with, not the activity being rebuilt.
        if (savedInstanceState == null) play(intent)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                app.store.settings.map { app.speaks(it) }.distinctUntilChanged().collect { SpeakerService.apply(this@MainActivity, it) }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        play(intent)
    }

    /** A card from the home screen's rows. */
    private fun play(intent: Intent) {
        val data = intent.data?.takeIf { it.scheme == "mytvmusic" && it.host == "play" } ?: return
        val uri = data.getQueryParameter("uri")?.takeIf { "://" in it } ?: return
        if (!app.store.value.signedIn) return
        app.music.play(uri)
        ui.showNow()
    }

    override fun onStart() {
        super.onStart()
        app.server.hold(TAG)
    }

    override fun onStop() {
        app.server.release(TAG)
        super.onStop()
    }

    /** The remote's own buttons work the chosen player, wherever in the app focus is. */
    override fun onKeyDown(code: Int, event: KeyEvent): Boolean {
        val music = app.music
        when (code) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> music.playPause()
            KeyEvent.KEYCODE_MEDIA_PLAY -> if (music.now.value?.playing != true) music.playPause()
            KeyEvent.KEYCODE_MEDIA_PAUSE -> if (music.now.value?.playing == true) music.playPause()
            KeyEvent.KEYCODE_MEDIA_NEXT -> music.next()
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> music.previous()
            else -> return super.onKeyDown(code, event)
        }
        return true
    }

    private companion object { const val TAG = "screen" }
}
