package com.inventory.app.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeTest {
    private val schemes = mapOf("light" to CatalogicLightColors, "dark" to CatalogicDarkColors)

    private fun contrast(a: Color, b: Color): Double {
        val (dark, light) = listOf(a.luminance() + 0.05, b.luminance() + 0.05).sorted()
        return light / dark
    }

    private fun check(minimum: Double, pairs: (ColorScheme) -> Map<String, Pair<Color, Color>>) {
        for ((mode, scheme) in schemes) for ((name, pair) in pairs(scheme)) {
            val ratio = contrast(pair.first, pair.second)
            assertTrue("$mode $name is only $ratio:1", ratio >= minimum)
        }
    }

    @Test
    fun `text is readable on every surface it is used on`() = check(4.5) {
        mapOf(
            "onBackground on background" to (it.onBackground to it.background),
            "onSurface on background" to (it.onSurface to it.background),
            "onSurface on surfaceContainer" to (it.onSurface to it.surfaceContainer),
            "onSurface on surfaceVariant" to (it.onSurface to it.surfaceVariant),
            "onSurfaceVariant on background" to (it.onSurfaceVariant to it.background),
            "onSurfaceVariant on surfaceContainer" to (it.onSurfaceVariant to it.surfaceContainer),
            "onSurfaceVariant on surfaceVariant" to (it.onSurfaceVariant to it.surfaceVariant),
            "primary on background" to (it.primary to it.background),
            "primary on surfaceContainer" to (it.primary to it.surfaceContainer),
            "onPrimary on primary" to (it.onPrimary to it.primary),
            "onPrimaryContainer on primaryContainer" to (it.onPrimaryContainer to it.primaryContainer),
            "onSecondaryContainer on secondaryContainer" to (it.onSecondaryContainer to it.secondaryContainer),
            "onTertiaryContainer on tertiaryContainer" to (it.onTertiaryContainer to it.tertiaryContainer),
            "inverseOnSurface on inverseSurface" to (it.inverseOnSurface to it.inverseSurface),
            "error on background" to (it.error to it.background),
            "error on surfaceContainer" to (it.error to it.surfaceContainer),
            "onError on error" to (it.onError to it.error),
            "onErrorContainer on errorContainer" to (it.onErrorContainer to it.errorContainer),
        )
    }

    /** The camera screen is always dark and shows its errors over the picture. */
    @Test
    fun `camera errors are readable on black`() {
        val ratio = contrast(CatalogicDarkColors.error, Color.Black)
        assertTrue("only $ratio:1", ratio >= 4.5)
    }

    @Test
    fun `field borders are visible`() = check(3.0) {
        mapOf(
            "outline on background" to (it.outline to it.background),
            "outline on surfaceContainer" to (it.outline to it.surfaceContainer),
        )
    }

    @Test
    fun `colours come from the design`() {
        assertEquals(Color(0xFF1E45C8), CatalogicLightColors.primary)
        assertEquals(Color(0xFF0D1117), CatalogicDarkColors.background)
    }
}
