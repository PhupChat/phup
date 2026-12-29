package br.com.kobbo.phup

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import br.com.kobbo.phup.data.LocalStore
import br.com.kobbo.phup.ui.AboutScreen
import br.com.kobbo.phup.ui.LicenseScreen
import br.com.kobbo.phup.ui.LicensesScreen
import br.com.kobbo.phup.ui.PhupTheme
import br.com.kobbo.phup.ui.ThemeSettings
import br.com.kobbo.phup.ui.loadOpenSources
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AboutTest {
    @get:Rule
    val screen = createAndroidComposeRule<ComponentActivity>()

    private fun photo(name: String) {
        screen.waitForIdle()
        Thread.sleep(700)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val shot = instrumentation.uiAutomation.takeScreenshot()
        File(instrumentation.targetContext.getExternalFilesDir(null), "$name.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun waitFor(text: String) =
        screen.waitUntil(10_000) { screen.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun mostraAVersaoEAsLicencas() {
        val store = object : LocalStore {
            override fun get(key: String): String? = null
            override fun put(key: String, value: String) = Unit
        }
        var licenses by mutableStateOf(false)
        var chosen by mutableStateOf<Int?>(null)
        screen.setContent {
            PhupTheme(ThemeSettings(store)) {
                val index = chosen
                when {
                    index != null -> LicenseScreen(index) {}
                    licenses -> LicensesScreen({}) { chosen = it }
                    else -> AboutScreen({}) { licenses = true }
                }
            }
        }
        screen.onNodeWithText(BuildConfig.VERSION_NAME).assertExists()
        screen.onNodeWithText(BuildConfig.VERSION_CODE.toString()).assertExists()
        photo("sobre")
        screen.onNodeWithText("Códigos abertos").performScrollTo().performClick()
        waitFor("Abseil")
        photo("codigos-abertos")
        // A maior de todas, com dezenas de páginas.
        screen.onNode(hasScrollAction()).performScrollToNode(hasText("MapLibre Native"))
        screen.onNodeWithText("MapLibre Native").performClick()
        waitFor("BSD 2-Clause License")
        photo("licenca")
    }

    @Test
    fun cadaCelularMostraSoOQueTem() {
        val (android, iphone) = runBlocking { loadOpenSources(iphone = false) to loadOpenSources(iphone = true) }
        for (sources in listOf(android, iphone)) {
            assertTrue(sources.projects.all { sources.texts[it.text].isNotBlank() && it.site.startsWith("https://") })
            assertTrue(sources.projects.any { it.name == "openmls" })
        }
        assertTrue(android.projects.any { it.name == "OkHttp" })
        assertFalse(iphone.projects.any { it.name == "OkHttp" })
        assertTrue(iphone.projects.any { it.name == "Skia" })
        assertFalse(android.projects.any { it.name == "Skia" })
    }
}
