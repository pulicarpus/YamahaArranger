package com.yourapp.yamahaarranger.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp

/** One keyboard part tab of the LIVE voice list: channel 0..3, short name, the voice it plays now. */
data class LivePickerPart(val channel: Int, val tag: String, val voiceName: String)

/** The list is on screen only on the LIVE page, after a LIVE button opened it, until a pick or CLOSE puts the browser back to "HOME". */
fun livePickerVisible(opened: Boolean, onLivePage: Boolean, browserPage: String): Boolean = opened && onLivePage && browserPage != "HOME"

/**
 * STYLE / VOICE list on the LIVE page. It draws the same browser as the HOME page (same [BrowserUi]: folders, remembered position,
 * load / apply actions); only the text is larger, HOME reads CLOSE, and VOICE has a row to choose the part.
 */
@Composable
fun LivePickerPanel(kind: BrowserKind, title: String, ui: BrowserUi, extras: VoiceHeaderExtras?, parts: List<LivePickerPart>, selectedPart: Int,
    onPart: (Int) -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier.fillMaxSize()) {
    val density = LocalDensity.current
    Column(modifier.background(Color(0xFF101419)).padding(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (kind == BrowserKind.VOICE) Row(Modifier.fillMaxWidth().height(48.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            parts.forEach { part ->
                HardwareLedButton(part.tag, part.voiceName, if (part.channel == selectedPart) LiveColors.Blue else LedTone.Off, LiveColors.Label, true,
                    Modifier.weight(1f).fillMaxHeight(), active = part.channel == selectedPart, fontSp = 13, lamp = false) { onPart(part.channel) }
            }
        }
        CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale * 1.3f)) {
            Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                BrowserLcdPage(kind, title, ui, false, onClose, extras, Modifier.weight(.78f).fillMaxHeight(), homeLabel = "CLOSE")
                BrowserSidePanel(kind, ui, false, Modifier.weight(.22f).fillMaxHeight())
            }
        }
    }
}
