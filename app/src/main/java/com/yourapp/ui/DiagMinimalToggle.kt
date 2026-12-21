package com.yourapp.yamahaarranger.ui

import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag

/**
 * DIAGNOSTICS_MINIMAL Stage 1: TEMPORARY Inspector button (Eksperimen group). Pure Compose (no Android types) so the desktop UI test
 * (tools/ui_preview DiagMinimalToggleTest) renders the same source.
 *  - disabled while the Style plays (the ViewModel also refuses, so a stale click cannot switch);
 *  - the label is ALWAYS read back from [status] (the real switch + native flag state), after every click and whenever [playing]
 *    or [refreshKey] changes; it is never flipped locally.
 */
object DiagMinimalToggleTags { const val BUTTON = "diagMinimalToggle" }

/**
 * CLEAN UI build switch (experiment/clean-ui). false = no diagnostic / test entry points on the main screen (LATENCY, RIGHT DIAG,
 * UTILITY engine log, the Inspector icon) and DIAG MINIMAL is switched ON at startup (MainViewModel init). Nothing is deleted:
 * set VISIBLE = true to get every diagnostic tool back exactly as before.
 */
object DiagUi {
    const val VISIBLE = false
    val HIDDEN_TOOLS = setOf("LATENCY", "RIGHT DIAG")
    const val HIDDEN_TAB = "UTILITY"
}

@Composable
fun DiagMinimalToggle(playing: Boolean, busy: Boolean, status: () -> String, toggle: () -> Boolean,
                      onResult: (accepted: Boolean, status: String) -> Unit = { _, _ -> }, refreshKey: Any? = null) {
    var label by remember(playing, refreshKey) { mutableStateOf(status()) }
    OutlinedButton(enabled = !busy && !playing, modifier = Modifier.testTag(DiagMinimalToggleTags.BUTTON), onClick = {
        val accepted = toggle()
        label = status()
        onResult(accepted, label)
    }) { Text("DIAG MINIMAL: $label") }
}
