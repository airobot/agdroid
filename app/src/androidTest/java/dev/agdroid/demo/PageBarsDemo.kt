package dev.agdroid.demo

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.activity.compose.setContent
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.agdroid.core.PageSource
import dev.agdroid.core.PresentationPage
import dev.agdroid.ssh.PageServeClient
import dev.agdroid.ui.PageWeb
import dev.agdroid.ui.TerminalChrome
import dev.agdroid.ssh.PaneController
import org.junit.Test
import org.junit.runner.RunWith

/** Ручная проверка на эмуляторе: страница поверх терминала, панели уходят при прокрутке. Не тест, в гейт не входит. */
@RunWith(AndroidJUnit4::class)
class PageBarsDemo {

    @Test fun hold() {
        val args = InstrumentationRegistry.getArguments()
        val image = args.getString("image") == "1"
        val html = "<!doctype html><html><head><meta name='viewport' content='width=device-width, initial-scale=1'></head><body style='font:16px sans-serif;padding:12px'><h1>Top</h1>" +
            (1..60).joinToString("") { "<h2>Section $it</h2><p>Line $it of the demo page.</p>" } + "<h2>END</h2></body></html>"
        val png = InstrumentationRegistry.getInstrumentation().context.assets.open("demo.png").readBytes().takeIf { image }
        val page = PresentationPage("P", "T", "demo", if (image) PageSource.Image("/demo.png", null, null) else PageSource.File("/demo.html", null))
        var hidden by mutableStateOf(false)
        var shown by mutableStateOf(args.getString("late") == null)
        val scenario = androidx.test.core.app.ActivityScenario.launch(androidx.activity.ComponentActivity::class.java)
        scenario.onActivity { a -> a.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                TerminalChrome("demo", PaneController.Phase.Live, false, onTakeBack = {}, onKey = {}, onCtrl = {}, onBack = {},
                    covered = shown, expandOverlay = shown && hidden, overlay = {
                        if (shown && args.getString("inside") != "1") Column(Modifier.fillMaxSize()) {
                            if (!hidden) Box(Modifier.fillMaxWidth().height(48.dp).background(Color(0xFF2B2930))) { Text("page bar") }
                            PageWeb(page, { p -> if (p.endsWith(".png")) PageServeClient.Response("image/png", png!!) else PageServeClient.Response("text/html", html.toByteArray()) },
                                Modifier.weight(1f), showNavigation = false, onBars = { hidden = it })
                        }
                    }) { Box(it.background(Color(0xFF103010))) { Text("TERMINAL TERMINAL TERMINAL", color = Color.Green)
                        if (args.getString("inside") == "1" && shown) PageWeb(page, { p -> PageServeClient.Response("image/png", png!!) }, Modifier.fillMaxSize(), showNavigation = false) } }
            }
        } }
        if (!shown) { Thread.sleep(5000); scenario.onActivity { shown = true } }
        Thread.sleep((args.getString("ms") ?: "60000").toLong())
    }
}
