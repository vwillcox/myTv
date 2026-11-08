package com.vwillcox.mytv.system

import android.content.ComponentName
import android.content.Context
import android.os.Build

/**
 * The TV myTV runs on, and its own home screen, which myTV stands in front of. Each one keeps its home screen behind
 * the Home button in its own way, so [HomeButtonService] needs to know which it is.
 */
enum class Platform(
    val label: String,
    /** The stock home screen's activity: the window that, coming to the front, means Home was pressed. */
    val home: ComponentName,
    /**
     * The TV's own screens around its home screen: settings, quick settings, its menus. Moving among these is still
     * "on the TV's own home screen", so a trip there that the owner asked for isn't cut short.
     */
    val shell: Set<String>,
    /** Where apps come from. */
    val store: String,
) {
    GOOGLE_TV(
        label = "Google TV",
        home = ComponentName("com.google.android.apps.tv.launcherx", "com.google.android.apps.tv.launcherx.home.HomeActivity"),
        shell = setOf("com.google.android.apps.tv.launcherx", "com.android.tv.settings", "com.google.android.tv.settings"),
        store = "com.android.vending",
    ),

    /**
     * Fire OS. The Home key is handled inside the system (FireTVKeyPolicyManager) before any app or accessibility
     * service sees it, and always opens Amazon's launcher, whichever app is the default home. Its settings live in the
     * launcher's own package (`.ui.MainSettingsActivity`) and in the two settings packages, and opening them passes
     * through the launcher's home screen for a moment.
     */
    FIRE_TV(
        label = "Fire TV",
        home = ComponentName("com.amazon.tv.launcher", "com.amazon.tv.launcher.ui.HomeActivity_vNext"),
        shell = setOf("com.amazon.tv.launcher", "com.amazon.tv.settings.v2", "com.amazon.tv.quicksettings.ui"),
        store = "com.amazon.venezia",
    ),
    ;

    val isFire get() = this == FIRE_TV

    /** Whether a window is the stock home screen. Google TV's activity has moved package path before, so it's matched by name. */
    fun isHome(pkg: String?, cls: String?): Boolean {
        if (pkg != home.packageName || cls == null) return false
        return if (isFire) cls == home.className else cls.endsWith(".HomeActivity")
    }

    companion object {
        /** Amazon's documented test for a Fire TV, with the maker as a fallback for builds that leave the feature out. */
        fun of(context: Context): Platform =
            if (context.packageManager.hasSystemFeature("amazon.hardware.fire_tv") || Build.MANUFACTURER.equals("Amazon", true)) FIRE_TV
            else GOOGLE_TV
    }
}
