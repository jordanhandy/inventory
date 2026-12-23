package com.inventory.app.ui.theme

import android.app.UiModeManager
import android.content.Context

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

    var mode: DisplayMode
        get() = DisplayMode.entries.find { it.name == prefs.getString("mode", null) } ?: DisplayMode.SYSTEM
        set(value) {
            prefs.edit().putString("mode", value.name).apply()
            system.setApplicationNightMode(value.nightMode)
        }
}
