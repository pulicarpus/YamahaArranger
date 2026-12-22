import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.yourapp.yamahaarranger.browser.BrowserFolder
import com.yourapp.yamahaarranger.browser.BrowserItem
import com.yourapp.yamahaarranger.ui.BrowserKind
import com.yourapp.yamahaarranger.ui.BrowserUi
import com.yourapp.yamahaarranger.ui.HardwareLedButton
import com.yourapp.yamahaarranger.ui.LedTone
import com.yourapp.yamahaarranger.ui.LiveColors
import com.yourapp.yamahaarranger.ui.LivePickerPanel
import com.yourapp.yamahaarranger.ui.LivePickerPart
import com.yourapp.yamahaarranger.ui.VoiceHeaderExtras
import com.yourapp.yamahaarranger.ui.livePickerVisible
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The real LIVE Style / Voice list (app/src/main/java/com/yourapp/ui/LivePicker.kt). Host evidence of the UI contract; not a device test. */
@OptIn(ExperimentalTestApi::class)
class LivePickerTest {
    private val calls = ArrayList<String>()
    private val styles = listOf(BrowserFolder("pop", "Pop & Rock", List(40) { BrowserItem("pop/$it", "FunkPopRock ${it + 1}") }), BrowserFolder("ballad", "Ballad", List(5) { BrowserItem("ballad/$it", "Ballad ${it + 1}") }))
    private val voices = listOf(BrowserFolder("PIANO", "PIANO", List(20) { BrowserItem("p$it", "Grand Piano ${it + 1}", "0/$it") }), BrowserFolder("STRINGS", "STRINGS", List(9) { BrowserItem("s$it", "Strings ${it + 1}", "0/$it") }))
    private val parts = listOf(LivePickerPart(0, "RIGHT 1", "Grand Piano 1"), LivePickerPart(1, "RIGHT 2", "Strings 3"), LivePickerPart(2, "RIGHT 3", "Oboe"), LivePickerPart(3, "LEFT", "Warm Pad"))

    private fun ui(kind: BrowserKind) = (if (kind == BrowserKind.STYLE) styles else voices).let { folders ->
        BrowserUi(folders, folders[0].key, folders[0].items[1].key, if (kind == BrowserKind.VOICE) "p0" else null, 0, true, true, null, "${folders[0].items.size}",
            if (kind == BrowserKind.STYLE) "LOAD" else "APPLY", true, { calls += "page $it" }, { calls += "cell $it" }, { calls += "folder $it" }, { calls += "prev" }, { calls += "next" }, { calls += "action" })
    }
    @Composable private fun Panel(kind: BrowserKind) = LivePickerPanel(kind, "Pop & Rock", ui(kind), if (kind == BrowserKind.VOICE) VoiceHeaderExtras(false) { calls += "search" } else null,
        if (kind == BrowserKind.VOICE) parts else emptyList(), 0, { calls += "part $it" }, { calls += "close" })

    // middle area of the LIVE page: the smallest supported screen (960 x 600 dp) and a Redmi Pad class screen
    private val sizes = listOf(940 to 340, 1180 to 480)

    @Test fun styleListPicksLoadsAndCloses() = sizes.forEach { (w, h) ->
        calls.clear()
        runDesktopComposeUiTest(width = w, height = h) {
            setContent { Box(Modifier.size(w.dp, h.dp)) { Panel(BrowserKind.STYLE) } }
            onNodeWithText("FunkPopRock 3").assertIsDisplayed().performClick()
            onNodeWithText("FunkPopRock 16").assertIsDisplayed()
            onNodeWithText("Ballad").performClick(); onNodeWithText("P2").performClick(); onNodeWithText("CLOSE").performClick(); onNodeWithText("LOAD").performClick()
            assertEquals("no HOME label on the LIVE page", 0, onAllNodes(hasText("HOME")).fetchSemanticsNodes().size)
            assertEquals("no part row for STYLE", 0, onAllNodes(hasText("RIGHT 1")).fetchSemanticsNodes().size)
        }
        assertEquals(listOf("cell pop/2", "folder ballad", "page 1", "close", "action"), calls)
    }

    @Test fun voiceListHasOneTabPerPart() = sizes.forEach { (w, h) ->
        calls.clear()
        runDesktopComposeUiTest(width = w, height = h) {
            setContent { Box(Modifier.size(w.dp, h.dp)) { Panel(BrowserKind.VOICE) } }
            parts.forEach { onNodeWithContentDescription("${it.tag} ${it.voiceName}").assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick() }
            onNode(hasText("Grand Piano 5") and hasClickAction()).performClick(); onNodeWithText("SEARCH").performClick()
        }
        assertEquals(listOf("part 0", "part 1", "part 2", "part 3", "cell p4", "search"), calls)
    }

    @Test fun visibleOnlyOnLiveUntilAPickOrClose() {
        assertTrue(livePickerVisible(true, true, "STYLE")); assertTrue(livePickerVisible(true, true, "VOICE"))
        assertFalse("pick / CLOSE", livePickerVisible(true, true, "HOME")); assertFalse("left LIVE", livePickerVisible(true, false, "STYLE"))
        assertFalse("a browser left open on HOME does not cover LIVE", livePickerVisible(false, true, "STYLE"))
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test fun png() {
        val dir = File(System.getProperty("live.png.dir")).apply { mkdirs() }
        for ((w, h) in sizes) for (kind in BrowserKind.entries) {
            val scene = ImageComposeScene(w * 2, (h + 52) * 2, Density(2f)) {
                Column(Modifier.background(Color(0xFF0C0D0F))) {
                    Box(Modifier.size(w.dp, h.dp)) { Panel(kind) }
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for ((i, l) in listOf("STYLE", "VOICE", "TAP SLOT TO SAVE", "SAVE OPTIONS", "FREEZE", "EXT VOICE").withIndex())
                            HardwareLedButton(l, null, if (l == kind.name) LiveColors.Blue else LedTone.Off, Color.White, true, Modifier.weight(if (i < 2) .7f else 1f).height(40.dp), fontSp = 15) {}
                    }
                }
            }
            scene.render(0); val img = scene.render(500_000_000); File(dir, "live-${kind.name.lowercase()}-${w}x$h.png").writeBytes(img.encodeToData(EncodedImageFormat.PNG)!!.bytes); scene.close()
        }
    }
}
