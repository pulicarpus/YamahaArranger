import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runDesktopComposeUiTest
import com.yourapp.yamahaarranger.ui.DiagMinimalToggle
import com.yourapp.yamahaarranger.ui.DiagMinimalToggleTags
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * DIAGNOSTICS_MINIMAL Stage 1 temporary Inspector button (same source as the app). The fake "engine" stands in for
 * MainViewModel.toggleDiagMinimal()/diagMinimalLabel(): it refuses while playing and owns the real state; the button must only show
 * that state, be disabled while playing, and re-read the state when playback stops or the screen refreshes.
 */
@OptIn(ExperimentalTestApi::class)
class DiagMinimalToggleTest {
    private class FakeEngine { var on = false; var playing = false; var native = false; var calls = 0
        fun toggle(): Boolean { calls++; if (playing) return false; on = !on; native = on; return true }
        fun status(): String = if (!on) (if (native) "OFF (NATIVE ON!)" else "OFF") else if (native) "ON" else "ON (INCONSISTENT)" }

    @Test fun showsRealStateAndLocksWhilePlaying() = runDesktopComposeUiTest {
        val e = FakeEngine(); var playing by mutableStateOf(false); var refresh by mutableStateOf(0)
        val results = mutableListOf<Pair<Boolean, String>>()
        setContent { DiagMinimalToggle(playing = playing, busy = false, status = e::status, toggle = e::toggle, onResult = { ok, s -> results += ok to s }, refreshKey = refresh) }
        val b = onNodeWithTag(DiagMinimalToggleTags.BUTTON, useUnmergedTree = true)
        val text = onNodeWithTag(DiagMinimalToggleTags.BUTTON)
        text.assertIsEnabled(); text.assertTextEquals("DIAG MINIMAL: OFF")
        b.performClick(); waitForIdle()
        text.assertTextEquals("DIAG MINIMAL: ON"); assertEquals(listOf(true to "ON"), results)
        // Playing: disabled, a click does not reach the engine.
        playing = true; e.playing = true; waitForIdle()
        text.assertIsNotEnabled(); b.performClick(); waitForIdle()
        assertEquals("disabled button never calls toggle", 1, e.calls); text.assertTextEquals("DIAG MINIMAL: ON")
        // State changed behind the UI (e.g. native flag lost): shown after the next refresh, never the stale local value.
        playing = false; e.playing = false; e.native = false; waitForIdle()
        text.assertIsEnabled(); text.assertTextEquals("DIAG MINIMAL: ON (INCONSISTENT)")
        b.performClick(); waitForIdle()
        text.assertTextEquals("DIAG MINIMAL: OFF"); assertEquals(true to "OFF", results.last())
        // A refused switch (engine reports playing even though the UI did not know yet): the label stays the real state.
        e.playing = true; refresh++; waitForIdle(); b.performClick(); waitForIdle()
        text.assertTextEquals("DIAG MINIMAL: OFF"); assertEquals(false to "OFF", results.last())
    }

    @Test fun busyExportAlsoLocks() = runDesktopComposeUiTest {
        val e = FakeEngine()
        setContent { DiagMinimalToggle(playing = false, busy = true, status = e::status, toggle = e::toggle) }
        onNodeWithTag(DiagMinimalToggleTags.BUTTON).assertIsNotEnabled()
        onNodeWithTag(DiagMinimalToggleTags.BUTTON, useUnmergedTree = true).performClick(); waitForIdle()
        assertEquals(0, e.calls)
    }
}
