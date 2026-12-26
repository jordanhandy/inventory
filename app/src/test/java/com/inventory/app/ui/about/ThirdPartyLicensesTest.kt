package com.inventory.app.ui.about

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ThirdPartyLicensesTest {
    private val assets = ApplicationProvider.getApplicationContext<Application>().assets

    /** Fails when somebody adds a dependency without its license. */
    @Test
    fun `every shipped dependency is listed`() {
        val aliases = Regex("""^\s*implementation\((?:platform\()?libs\.([\w.]+)\)""", RegexOption.MULTILINE)
            .findAll(File("build.gradle.kts").readText()).map { it.groupValues[1].replace('.', '-') }.toSet()
        val groups = Regex("""^([\w-]+) = \{ group = "([^"]+)"""", RegexOption.MULTILINE)
            .findAll(File("../gradle/libs.versions.toml").readText())
            .filter { it.groupValues[1] in aliases }.map { it.groupValues[2] }.toSet()
        assertTrue("Found only $groups", groups.size > 10)
        val listed = THIRD_PARTY.flatMap { it.groups }
        assertEquals(emptyList<String>(), groups.filterNot { group -> listed.any { group == it || group.startsWith("$it.") } })
    }

    @Test
    fun `every license opens a text or a web page`() {
        for (entry in THIRD_PARTY) {
            when (val terms = entry.terms) {
                is Terms.Text -> assertTrue(entry.name, readLicense(assets, terms.asset).size > 10)
                is Terms.Web -> assertTrue(entry.name, terms.url.startsWith("https://"))
            }
        }
    }

    @Test
    fun `notices inside the libraries are shipped with the app`() {
        val notices = bundledNotices(assets)
        for (library in listOf("litertlm-android", "litert-api", "genai-prompt")) {
            val notice = notices.singleOrNull { it.name.startsWith(library) }
            assertTrue("$library missing in ${notices.map { it.name }}", notice != null)
            assertTrue(library, readLicense(assets, (notice!!.terms as Terms.Text).asset).size > 100)
        }
    }

    @Test
    fun `the fonts are listed with their license`() {
        for (font in listOf("Bricolage Grotesque", "IBM Plex")) {
            val entry = THIRD_PARTY.singleOrNull { it.name == font }
            assertEquals(font, "SIL Open Font License 1.1", entry?.license)
            val text = readLicense(assets, (entry!!.terms as Terms.Text).asset)
            assertTrue(font, text.any { "SIL OPEN FONT LICENSE" in it })
        }
    }
}
