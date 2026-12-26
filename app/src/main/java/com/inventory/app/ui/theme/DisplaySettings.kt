package com.inventory.app.ui.theme

import android.app.UiModeManager
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

enum class DisplayMode(val label: String, internal val nightMode: Int) {
    SYSTEM("System", UiModeManager.MODE_NIGHT_AUTO),
    LIGHT("Light", UiModeManager.MODE_NIGHT_NO),
    DARK("Dark", UiModeManager.MODE_NIGHT_YES),
}

/**
 * Android applies and remembers the night mode itself, and recreates the activities when it changes.
 * It has no way to read the app's choice back, so a copy is kept to show it.
 */
class DisplaySettings(context: Context) {
    private val prefs = context.getSharedPreferences("display", Context.MODE_PRIVATE)
    private val system = context.getSystemService(UiModeManager::class.java)

    private var chosenMode by mutableStateOf(DisplayMode.entries.find { it.name == prefs.getString("mode", null) } ?: DisplayMode.SYSTEM)

    var mode: DisplayMode
        get() = chosenMode
        set(value) {
            prefs.edit().putString("mode", value.name).apply()
            chosenMode = value
            system.setApplicationNightMode(value.nightMode)
        }

    private var wallpaper by mutableStateOf(prefs.getBoolean("wallpaper_colors", false))

    /** Material You colours in place of the app's own. The theme reads this, so a change shows at once. */
    var wallpaperColors: Boolean
        get() = wallpaper
        set(value) {
            prefs.edit().putBoolean("wallpaper_colors", value).apply()
            wallpaper = value
        }
}
