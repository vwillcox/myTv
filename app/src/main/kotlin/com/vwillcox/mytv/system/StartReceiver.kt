package com.vwillcox.mytv.system

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Wakes myTV after the TV starts and after myTV is updated. There's nothing to do here: starting the app is the point,
 * since [com.vwillcox.mytv.App] switches the Home button service back on if a stop or an update switched it off.
 * Without that, a Fire TV would come up on Amazon's home screen until myTV was next opened by hand.
 */
class StartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = Unit
}
