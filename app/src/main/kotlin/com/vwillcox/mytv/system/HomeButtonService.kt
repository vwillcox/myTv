package com.vwillcox.mytv.system

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import androidx.core.content.ContextCompat
import com.vwillcox.mytv.MainActivity
import com.vwillcox.mytv.app

/**
 * Makes myTV the home screen on a TV that keeps its own behind the Home button whichever app is the default home.
 *
 * **Google TV** lets this service see the Home key, so it's taken first. A short press opens myTV; a long press opens
 * myTV's settings panel, standing in for the Google TV panel the same press would have opened.
 *
 * It takes the remote's app buttons too ([AppButtons]). Google TV opens their apps from a background service in its
 * own launcher, and once another app is the default home Android blocks those starts, so the buttons did nothing.
 * An accessibility service is allowed to start activities, so the apps are opened here instead.
 *
 * Google TV also puts the TV on this box's HDMI input when its buttons are pressed. Taking them loses that, so each
 * press here asks [InputSwitch] to do it, Home included.
 *
 * **Fire TV** handles the Home key inside the system, so no app or service ever sees it, and it always opens Amazon's
 * launcher. Nor can the launcher be switched off or another chosen in its place without root. What can be seen is
 * Amazon's home screen coming to the front, so myTV is put straight back in front of it. Amazon's screen shows for a
 * moment first. The same covers boot and waking from standby, when Fire OS brings its home screen up by itself.
 * Long-pressing Home still opens Fire TV's quick settings, which is left alone.
 *
 * On both, if anything else brings up the stock home screen (an app that "goes home" by starting it, say), the window
 * change is seen here and myTV is put in front of it, except while the owner has asked for the TV's own home screen
 * ([showStockHome]) and stays among its screens.
 */
class HomeButtonService : AccessibilityService() {
    private val platform by lazy { Platform.of(this) }
    private val main = Handler(Looper.getMainLooper())

    private var downAt = 0L
    /** App buttons pressed and taken from the system, until they're let go. */
    private val taken = mutableSetOf<Int>()

    /** The activity in front, as far as window changes tell. */
    private var front: ComponentName? = null
    /** When Back, and OK (or Enter), were last pressed. */
    private var backAt = 0L
    private var okAt = 0L
    private var redirectedAt = 0L
    /** Whether each window class seen is an activity, rather than a dialog, panel or the decor of a hand-off. */
    private val activities = HashMap<ComponentName, Boolean>()

    private var receiver: BroadcastReceiver? = null
    private val checkFront = Runnable { homeIfStockInFront() }
    /** A redirect held back to see whether the stock home screen was only passed through. */
    private val homeIfStill = Runnable {
        val f = front
        if (f != null && platform.isHome(f.packageName, f.className) && !showingStock) home(longPress = false)
    }

    override fun onServiceConnected() {
        // The system binds this service as the TV starts, so this covers boot as well as the service being switched on.
        main.postDelayed(checkFront, CONNECT_SETTLE_MS)
        // Waking from standby, Fire OS often shows its home screen in place of what was there, without a window change.
        // (Its "Home pressed" broadcasts would say more, but only Amazon's own apps may receive them.)
        receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                main.removeCallbacks(checkFront)
                main.postDelayed(checkFront, WAKE_SETTLE_MS)
            }
        }.also {
            // Only the system can send SCREEN_ON. Before Android 13, "not exported" means requiring a permission of the
            // sender, which there's no need for here.
            ContextCompat.registerReceiver(this, it, IntentFilter(Intent.ACTION_SCREEN_ON), ContextCompat.RECEIVER_EXPORTED)
        }
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        receiver?.let { runCatching { unregisterReceiver(it) } }
        receiver = null
        super.onDestroy()
    }


    override fun onKeyEvent(event: KeyEvent): Boolean {
        // Fire OS passes Back and OK through, though not Home. They tell the owner going home from something on its way
        // somewhere else (see onAccessibilityEvent).
        if (event.action == KeyEvent.ACTION_DOWN) when (event.keyCode) {
            KeyEvent.KEYCODE_BACK -> backAt = event.eventTime
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> okAt = event.eventTime
        }
        AppButtons[event.keyCode]?.let { return appButton(event, it) }
        if (event.keyCode != KeyEvent.KEYCODE_HOME || !app.store.value.overrideHome) return false
        when (event.action) {
            KeyEvent.ACTION_DOWN -> if (event.repeatCount == 0) { downAt = event.eventTime; switchInput() }
            KeyEvent.ACTION_UP -> if (!event.isCanceled) home(longPress = event.eventTime - downAt > LONG_PRESS_MS)
        }
        // Both halves are kept from the system, or it would see a press that never ends and open its own panel.
        return true
    }

    /**
     * A press is taken only if its app is installed; otherwise the button does what Google TV makes of it. The press
     * opens the app when it's let go. Both halves are kept from the system, as with Home, so Google TV doesn't try to
     * open its own app as well.
     */
    private fun appButton(event: KeyEvent, pkg: String): Boolean {
        val key = event.keyCode
        when (event.action) {
            KeyEvent.ACTION_DOWN -> if (event.repeatCount == 0 && launchable(pkg)) { taken += key; switchInput() }
            KeyEvent.ACTION_UP -> return taken.remove(key).also { if (it && !event.isCanceled) app.apps.launch(pkg) }
        }
        return key in taken
    }

    /** Started as the press goes down, since the switch takes a second or so. */
    private fun switchInput() {
        if (app.store.value.switchInput && !platform.isFire) app.inputSwitch.switchHere()
    }

    private fun launchable(pkg: String) =
        packageManager.run { getLeanbackLaunchIntentForPackage(pkg) ?: getLaunchIntentForPackage(pkg) } != null

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        val cls = event.className?.toString() ?: return
        val window = ComponentName(pkg, cls)
        if (!isActivity(window)) return
        val now = SystemClock.uptimeMillis()
        val before = front
        front = window
        // Leaving the TV's own screens for an app, myTV included, ends a visit the owner asked for.
        if (pkg !in platform.shell) showingStock = false

        if (!platform.isHome(pkg, cls) || !app.store.value.overrideHome || showingStock) return
        // Fire OS opens its settings through a step with no window that brings its home screen up first, and only then
        // the settings. Taken as a Home press, that would race the settings, and myTV could end up on top of them.
        // Home itself can't be seen, so it's told apart by what came before: settings are opened by choosing something
        // (OK), from an app or from one of the TV's own screens, while Home is pressed with nothing chosen just before.
        // Those that might be on the way to the settings get a moment to be followed by them, and are taken only if
        // they aren't. Backing out onto the home screen is always the owner going home.
        main.removeCallbacks(homeIfStill)
        val backedOut = now - backAt < KEY_WINDOW_MS
        when {
            !platform.isFire || backedOut -> home(longPress = false)
            // myTV has just opened the settings: wait for them, and come back only if they never arrive.
            now - settingsAsked < SETTINGS_ASKED_MS -> main.postDelayed(homeIfStill, SETTINGS_ASKED_MS)
            now - okAt < KEY_WINDOW_MS || (before != null && before.packageName in platform.shell) -> main.postDelayed(homeIfStill, SETTLE_MS)
            else -> home(longPress = false)
        }
    }

    /** After boot or waking: if the stock home screen is what's showing, myTV goes in front of it. */
    private fun homeIfStockInFront() {
        if (!app.store.value.overrideHome || showingStock) return
        val pkg = runCatching { rootInActiveWindow?.packageName?.toString() }.getOrNull() ?: return
        if (pkg != platform.home.packageName) return
        // Fire OS keeps its settings in the launcher's package, so the package alone could be those.
        val last = front
        if (last != null && last.packageName == pkg && !platform.isHome(last.packageName, last.className)) return
        home(longPress = false)
    }

    private fun isActivity(window: ComponentName): Boolean = activities.getOrPut(window) {
        runCatching { packageManager.getActivityInfo(window, 0) }.isSuccess
    }

    private fun home(longPress: Boolean) {
        // The stock home screen sends several window changes each time it comes up.
        val now = SystemClock.uptimeMillis()
        if (!longPress && now - redirectedAt < DEBOUNCE_MS) return
        redirectedAt = now
        startActivity(Intent(this, MainActivity::class.java).apply {
            action = if (longPress) MainActivity.ACTION_PANEL else Intent.ACTION_MAIN
            addCategory(Intent.CATEGORY_HOME)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        })
    }

    override fun onInterrupt() {}

    companion object {
        private const val LONG_PRESS_MS = 600L
        private const val DEBOUNCE_MS = 700L
        private const val SETTINGS_ASKED_MS = 1500L
        private const val SETTLE_MS = 400L
        private const val KEY_WINDOW_MS = 1500L
        private const val CONNECT_SETTLE_MS = 1000L
        private const val WAKE_SETTLE_MS = 1500L

        /**
         * Set while the owner is on the TV's own home screen by choice. Cleared when they leave its screens for an app,
         * so the next Home press comes back to myTV.
         */
        @Volatile private var showingStock = false

        /** When myTV last opened one of the TV's settings screens. */
        @Volatile private var settingsAsked = 0L

        /** Tells the service a settings screen is on its way, so the stock home screen it may pass through is let be. */
        fun expectSettings() {
            settingsAsked = SystemClock.uptimeMillis()
        }

        /** Opens the TV's own home screen without myTV jumping back in front of it. */
        fun showStockHome(context: Context): Boolean {
            val platform = Platform.of(context)
            showingStock = true
            return runCatching {
                context.startActivity(Intent(Intent.ACTION_MAIN).setComponent(platform.home).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.onFailure { showingStock = false }.isSuccess
        }

        /**
         * The Google TV Streamer remote's app buttons, by the key codes its key layout gives them, and the app each
         * opens. The Netflix button opens AllMedia, and the ★ button (which Google TV lets you set) opens Railcam.
         * A Fire TV remote's app buttons never reach the service, so these do nothing there.
         */
        val AppButtons = mapOf(
            KeyEvent.KEYCODE_BUTTON_3 to "com.google.android.youtube.tv", // YouTube
            KeyEvent.KEYCODE_BUTTON_4 to SystemControl.ALLMEDIA, // Netflix
            KeyEvent.KEYCODE_MACRO_1 to "com.vwillcox.railcam", // ★
        )
    }
}
