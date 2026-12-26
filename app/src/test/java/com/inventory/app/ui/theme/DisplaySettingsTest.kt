package com.inventory.app.ui.theme

import android.app.Application
import android.app.UiModeManager
import androidx.compose.runtime.snapshots.Snapshot
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class DisplaySettingsTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val system = shadowOf(context.getSystemService(UiModeManager::class.java))

    @Test
    fun `follows the system until the user chooses`() = assertEquals(DisplayMode.SYSTEM, DisplaySettings(context).mode)

    @Test
    fun `a choice reaches Android and survives a restart`() {
        DisplaySettings(context).mode = DisplayMode.DARK
        assertEquals(UiModeManager.MODE_NIGHT_YES, system.applicationNightMode)
        assertEquals(DisplayMode.DARK, DisplaySettings(context).mode)

        DisplaySettings(context).mode = DisplayMode.LIGHT
        assertEquals(UiModeManager.MODE_NIGHT_NO, system.applicationNightMode)

        DisplaySettings(context).mode = DisplayMode.SYSTEM
        assertEquals(UiModeManager.MODE_NIGHT_AUTO, system.applicationNightMode)
        assertEquals(DisplayMode.SYSTEM, DisplaySettings(context).mode)
    }

    @Test
    fun `wallpaper colours are off until chosen and the choice survives a restart`() {
        assertFalse(DisplaySettings(context).wallpaperColors)
        DisplaySettings(context).wallpaperColors = true
        assertTrue(DisplaySettings(context).wallpaperColors)
        DisplaySettings(context).wallpaperColors = false
        assertFalse(DisplaySettings(context).wallpaperColors)
    }

    @Test
    fun `screens that show the display mode are told when it changes`() {
        val settings = DisplaySettings(context)
        val read = mutableSetOf<Any>()
        val changed = mutableSetOf<Any>()
        Snapshot.observe(readObserver = { read += it }) { settings.mode }
        Snapshot.observe(writeObserver = { changed += it }) { settings.mode = DisplayMode.LIGHT }
        assertTrue(read.intersect(changed).isNotEmpty())
        assertEquals(DisplayMode.LIGHT, settings.mode)
    }
}
