package com.yourapp.yamahaarranger.ui

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import android.media.MediaPlayer
import java.io.File
import androidx.compose.runtime.DisposableEffect

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Divider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val InspectorBg = Color(0xFF101114)
private val InspectorPanel = Color(0xFF1B1D21)
private val InspectorText = Color(0xFFE7EAF0)
private val InspectorDim = Color(0xFF9CA3AF)
private val InspectorGood = Color(0xFF58C77A)
private val InspectorWarn = Color(0xFFFFB347)
private val InspectorBad = Color(0xFFFF6B6B)

@Composable
fun Sf2StyleInspectorDialog(
    onDismiss: () -> Unit,
    viewModel: MainViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsState()
    var shadowDialog by remember { mutableStateOf(false) }
    if (shadowDialog) DrumShadowDialog(viewModel) { shadowDialog = false }
    var managedAudition by remember { mutableStateOf(false) }
    if (managedAudition) ManagedSf2AuditionDialog(viewModel) { managedAudition = false }
    var tab by remember { mutableStateOf(0) }
    var r23Resolved by remember { mutableStateOf(viewModel.drumABResolved()) }
    var r22Report by remember { mutableStateOf("") }
    var r22Enabled by remember { mutableStateOf(com.yourapp.yamahaarranger.arranger.DrumKitShadowRuntime.enabled) }
    var query by remember { mutableStateOf("") }
    val exportScope = rememberCoroutineScope()
    var exportBusy by remember { mutableStateOf(false) }
    var comparisonKits by remember { mutableStateOf("") }
    var auditionBank by remember { mutableStateOf("128") }
    var auditionPc by remember { mutableStateOf("1") }
    var auditionKey by remember { mutableStateOf("31") }
    var auditionVelocity by remember { mutableStateOf("110") }
    val auditionPlayer = remember { arrayOfNulls<MediaPlayer>(1) }
    val auditionFile = remember { arrayOfNulls<File>(1) }
    DisposableEffect(Unit) {
        onDispose { auditionPlayer[0]?.release(); auditionFile[0]?.delete() }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        Surface(color = InspectorBg, modifier = Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().padding(10.dp)) {
                Row(
                    Modifier.fillMaxWidth().height(44.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("SF2 / STYLE INSPECTOR", color = InspectorText, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        Text("Diagnostic view • no changes to arranger playback", color = InspectorDim, fontSize = 9.sp)
                    }
                    val context = LocalContext.current
                    if ((context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) OutlinedButton(enabled = !exportBusy && !state.isPlaying, onClick = {
                        val id = viewModel.markPcmSession()
                        Toast.makeText(context, if(id>0) "PCM SESSION $id marked" else "PCM SESSION unavailable", Toast.LENGTH_LONG).show()
                    }) { Text("MARK PCM SESSION") }
                    OutlinedButton(enabled = !exportBusy, onClick = {
                        exportBusy = true
                        exportScope.launch {
                            try {
                                val kitAudit = viewModel.drumKitAuditReport()
                                val voiceText = viewModel.styleVoiceReportText()
                                val latencyText = viewModel.latencyReport()
                                val fileName = withContext(Dispatchers.IO) {
                                    saveInspectorReport(context, state, kitAudit, voiceText, latencyText)
                                }
                                Toast.makeText(
                                    context,
                                    if (fileName != null) "Inspector disimpan: Downloads/YamahaArranger/$fileName"
                                    else "Gagal menyimpan inspector",
                                    Toast.LENGTH_LONG
                                ).show()
                            } finally { exportBusy = false }
                        }
                    }) { Text(if (exportBusy) "EXPORTING…" else "SAVE REPORT") }
                    Spacer(Modifier.width(6.dp))
                    OutlinedButton(onClick = onDismiss) { Text("CLOSE") }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(enabled = !exportBusy, onClick = viewModel::armChordDiagnostic) { Text("CAPTURE CHORD (60s)") }
                    OutlinedButton(enabled = !exportBusy, onClick = viewModel::latencyResetAll) { Text("RESET LATENCY") }
                    OutlinedButton(enabled = !exportBusy, onClick = viewModel::stopChordDiagnostic) { Text("END CAPTURE") }
                }
                // P-A EXPERIMENT (diagnostic A/B): switch only while the Style is stopped; the active mode is printed in SAVE REPORT (PA_MODE line).
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val ctx = LocalContext.current
                    var paLabel by remember { mutableStateOf(viewModel.paDiagnosticModeLabel()) }
                    OutlinedButton(enabled = !exportBusy && !state.isPlaying, onClick = {
                        val ok = viewModel.togglePaDiagnosticMode(); paLabel = viewModel.paDiagnosticModeLabel()
                        Toast.makeText(ctx, if (ok) "P-A Audio Diagnostic Mode: $paLabel" else "STOP the Style first", Toast.LENGTH_SHORT).show()
                    }) { Text("P-A AUDIO DIAG: $paLabel") }
                    // P-B0.1 targeted probes (PB01_* lines in SAVE REPORT)
                    var pbLabel by remember { mutableStateOf(viewModel.pbProbesLabel()) }
                    OutlinedButton(enabled = !exportBusy && !state.isPlaying, onClick = {
                        val ok = viewModel.togglePbProbes(); pbLabel = viewModel.pbProbesLabel()
                        Toast.makeText(ctx, if (ok) "P-B0.1 probes: $pbLabel" else "STOP the Style first", Toast.LENGTH_SHORT).show()
                    }) { Text("P-B0.1 PROBES: $pbLabel") }
                    // P-B1a experiment (PB1A line in SAVE REPORT)
                    var pb1aLabel by remember { mutableStateOf(viewModel.pb1aLabel()) }
                    OutlinedButton(enabled = !exportBusy && !state.isPlaying, onClick = {
                        val ok = viewModel.togglePb1a(); pb1aLabel = viewModel.pb1aLabel()
                        Toast.makeText(ctx, if (ok) "P-B1a drum bind cache: $pb1aLabel" else "STOP the Style first", Toast.LENGTH_SHORT).show()
                    }) { Text("P-B1a DRUM BIND CACHE: $pb1aLabel") }
                    // P-B0.2 scheduler lateness split (PB02_* lines in SAVE REPORT)
                    var pb02Label by remember { mutableStateOf(viewModel.pb02Label()) }
                    OutlinedButton(enabled = !exportBusy && !state.isPlaying, onClick = {
                        val ok = viewModel.togglePb02(); pb02Label = viewModel.pb02Label()
                        Toast.makeText(ctx, if (ok) "P-B0.2 sched split: $pb02Label" else "STOP the Style first", Toast.LENGTH_SHORT).show()
                    }) { Text("P-B0.2 SCHED SPLIT: $pb02Label") }
                    // DIAGNOSTICS_MINIMAL Stage 1 (TEMPORARY experiment button): locked while playing; label = real state (DIAG_MINIMAL line in SAVE REPORT)
                    DiagMinimalToggle(playing = state.isPlaying, busy = exportBusy, status = viewModel::diagMinimalLabel, toggle = viewModel::toggleDiagMinimal,
                        onResult = { ok, label ->
                            paLabel = viewModel.paDiagnosticModeLabel(); pbLabel = viewModel.pbProbesLabel(); r22Enabled = viewModel.r22ShadowEnabled()
                            Toast.makeText(ctx, if (ok) "DIAG MINIMAL: $label" else "STOP the Style first", Toast.LENGTH_SHORT).show()
                        })
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(enabled = !state.isPlaying, onClick = { r22Enabled=!r22Enabled;viewModel.setR22ShadowEnabled(r22Enabled) }) { Text("R2-2 SHADOW ${if(r22Enabled) "ON" else "OFF"}") }
                    OutlinedButton(onClick = { r22Report=viewModel.r22ShadowReport() }) { Text("DRUM KIT SHADOW") }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val context = LocalContext.current
                    for(resolved in listOf(false,true)) OutlinedButton(enabled = !state.isPlaying && !exportBusy, onClick = {
                        if(viewModel.setDrumABMode(resolved))r23Resolved=resolved
                        else Toast.makeText(context,"STOP; wait for playback jobs to finish, then retry",Toast.LENGTH_LONG).show()
                    }) { Text((if(r23Resolved==resolved)"✓ " else "")+(if(resolved)"RESOLVED" else "LEGACY")) }
                }
                if(r22Report.isNotEmpty()) Text(r22Report.take(6000), color=InspectorDim, fontSize=9.sp, modifier=Modifier.heightIn(max=140.dp).verticalScroll(rememberScrollState()))
                Text("Play C → F → G → C, END CAPTURE, STOP, then SAVE CHORD (max 48 KiB).", color = InspectorDim, fontSize = 10.sp)

                val chordContext = LocalContext.current
                OutlinedButton(enabled = !exportBusy, onClick = {
                    exportBusy = true
                    exportScope.launch {
                        try {
                            val report = viewModel.compactChordReport()
                            val fileName = withContext(Dispatchers.IO) { saveChordReport(chordContext, report) }
                            Toast.makeText(chordContext, if(fileName != null)
                                "CHORD ${(report.toByteArray(Charsets.UTF_8).size + 1023) / 1024} KiB: Downloads/YamahaArranger/$fileName"
                                else "Gagal menyimpan CHORD", Toast.LENGTH_LONG).show()
                        } finally { exportBusy = false }
                    }
                }) { Text("SAVE CHORD (SMALL)") }

                OutlinedButton(enabled = !exportBusy && !state.isPlaying, onClick = {
                    exportBusy = true
                    exportScope.launch {
                        try {
                            val report = viewModel.compactPartPresenceReport()
                            val fileName = withContext(Dispatchers.IO) {
                                saveChordReport(chordContext, report, "YamahaArranger_PartPresence")
                            }
                            Toast.makeText(chordContext, if (fileName != null)
                                "PARTS: Downloads/YamahaArranger/$fileName" else "Gagal menyimpan PARTS", Toast.LENGTH_LONG).show()
                        } finally { exportBusy = false }
                    }
                }) { Text("SAVE PARTS (SMALL)") }

                Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(comparisonKits, { comparisonKits = it }, enabled = !exportBusy,
                    label = { Text("Compare 1–4 kits: bank:PC,bank:PC (blank = all kits)") },
                    modifier = Modifier.weight(1f), singleLine = true)
                OutlinedButton(enabled = !exportBusy && !state.isPlaying, onClick = {
                    exportBusy = true
                    exportScope.launch {
                        try {
                            val report = viewModel.compactDrumCompatibilityReport(comparisonKits)
                            val fileName = withContext(Dispatchers.IO) {
                                saveChordReport(chordContext, report, "YamahaArranger_DrumCompatibility")
                            }
                            Toast.makeText(chordContext, if (fileName != null)
                                "DRUM ${(report.toByteArray(Charsets.UTF_8).size + 1023) / 1024} KiB: Downloads/YamahaArranger/$fileName"
                                else "Gagal menyimpan DRUM", Toast.LENGTH_LONG).show()
                        } finally { exportBusy = false }
                    }
                }) { Text("SAVE DRUM (SMALL)") }
                }
                Text("STOP first. Source demand / active preset / eligible zones; musical identity unknown. Max 48 KiB.",
                    color = InspectorDim, fontSize = 10.sp)

                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (full in listOf(false, true)) {
                        OutlinedButton(enabled = !exportBusy && !state.isPlaying && !state.sf2ScanInProgress, onClick = {
                            exportBusy = true
                            exportScope.launch {
                                try {
                                    val saved = saveSf2Metadata(chordContext, viewModel, full)
                                    Toast.makeText(chordContext,
                                        if (saved != null) "SF2 metadata: Downloads/YamahaArranger/$saved"
                                        else "SF2 metadata export failed", Toast.LENGTH_LONG).show()
                                } catch (error: Exception) {
                                    Toast.makeText(chordContext, "SF2 metadata: ${error.message}", Toast.LENGTH_LONG).show()
                                } finally { exportBusy = false }
                            }
                        }) { Text(if (full) "FULL METADATA (ZIP)" else "EXPORT SF2 METADATA") }
                    }
                }
                Text("STOP first. All managed SF2 files; compact semantic index max 48 KiB. Full ZIP optional. Reading large fonts may take time.",
                    color = InspectorDim, fontSize = 10.sp)

                OutlinedButton(enabled = !exportBusy && !state.isPlaying, onClick = { shadowDialog = true }) {
                    Text("SHADOW DRUM RESOLVER")
                }
                OutlinedButton(enabled = !exportBusy && !state.isPlaying, onClick = { managedAudition = true }) {
                    Text("MANAGED SF2 AUDITION (WAV + SIDECAR)")
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(enabled = !exportBusy, onClick = viewModel::diagnosticSoloStrings2) { Text("SOLO STRINGS2") }
                    Text("Unmutes ch14, mutes ch8–13/15. Play a full MainD section; restore mix with existing mute controls.",
                        color = InspectorDim, fontSize = 10.sp)
                }

                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(auditionBank, { auditionBank = it }, label = { Text("Bank") }, modifier = Modifier.width(82.dp), singleLine = true)
                    OutlinedTextField(auditionPc, { auditionPc = it }, label = { Text("Kit PC") }, modifier = Modifier.width(82.dp), singleLine = true)
                    OutlinedTextField(auditionKey, { auditionKey = it }, label = { Text("Key") }, modifier = Modifier.width(82.dp), singleLine = true)
                    OutlinedTextField(auditionVelocity, { auditionVelocity = it }, label = { Text("Velocity") }, modifier = Modifier.width(90.dp), singleLine = true)
                    val context = LocalContext.current
                    OutlinedButton(enabled = !exportBusy && !state.isPlaying, onClick = {
                        val bank = auditionBank.toIntOrNull()
                        val pc = auditionPc.toIntOrNull()
                        val key = auditionKey.toIntOrNull()
                        val velocity = auditionVelocity.toIntOrNull()
                        if (bank != null && pc != null && key != null && velocity != null) {
                            auditionPlayer[0]?.release(); auditionPlayer[0] = null
                            auditionFile[0]?.delete(); auditionFile[0] = null
                            exportBusy = true
                            exportScope.launch {
                                try {
                                    val wav = viewModel.diagnosticDrumWav(bank, pc, key, velocity)
                                    if (wav.isEmpty()) Toast.makeText(context, "Audition unavailable: STOP, load style/fonts, use an actual event and a kit with a valid zone", Toast.LENGTH_LONG).show()
                                    else {
                                        val file = withContext(Dispatchers.IO) {
                                            File.createTempFile("drum-audition-", ".wav", context.cacheDir).also { it.writeBytes(wav) }
                                        }
                                        auditionFile[0] = file
                                        val player = MediaPlayer()
                                        auditionPlayer[0] = player
                                        player.setDataSource(file.absolutePath)
                                        player.setOnCompletionListener { it.release(); auditionPlayer[0] = null; file.delete(); auditionFile[0] = null }
                                        player.prepare(); player.start()
                                    }
                                } catch (error: Exception) {
                                    auditionPlayer[0]?.release(); auditionPlayer[0] = null
                                    auditionFile[0]?.delete(); auditionFile[0] = null
                                    Toast.makeText(context, "Audition failed: ${error.message}", Toast.LENGTH_LONG).show()
                                } finally { exportBusy = false }
                            }
                        }
                    }) { Text("AUDITION (STOP)") }
                    OutlinedButton(enabled = !exportBusy && !state.isPlaying, onClick = {
                        val bank = auditionBank.toIntOrNull()
                        val pc = auditionPc.toIntOrNull()
                        val key = auditionKey.toIntOrNull()
                        val velocity = auditionVelocity.toIntOrNull()
                        if (bank != null && pc != null && key != null && velocity != null) {
                            exportBusy = true
                            exportScope.launch {
                                try {
                                    val wav = viewModel.diagnosticDrumWav(bank, pc, key, velocity)
                                    val name = if (wav.isEmpty()) null else withContext(Dispatchers.IO) {
                                        saveDrumAuditionWav(context, wav, bank, pc, key, velocity)
                                    }
                                    Toast.makeText(context, if (name != null) "WAV: Downloads/YamahaArranger/$name"
                                        else "WAV unavailable: STOP, actual style bin and valid zone required", Toast.LENGTH_LONG).show()
                                } catch (error: Exception) {
                                    Toast.makeText(context, "WAV failed: ${error.message}", Toast.LENGTH_LONG).show()
                                } finally { exportBusy = false }
                            }
                        }
                    }) { Text("SAVE WAV") }
                    Text("Isolated 2s / default CC; no kit installed.", color = InspectorDim, fontSize = 10.sp)
                }

                TabRow(selectedTabIndex = tab) {
                    Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("SF2") })
                    Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("STYLE") })
                    Tab(selected = tab == 2, onClick = { tab = 2 }, text = { Text("RESOLVER") })
                    Tab(selected = tab == 3, onClick = { tab = 3 }, text = { Text("VOICES") })
                }

                Spacer(Modifier.height(8.dp))
                when (tab) {
                    0 -> Sf2Inspector(state, query, { query = it }, viewModel::refreshSoundFontList)
                    1 -> StyleInspector(state)
                    2 -> ResolverInspector(state)
                    else -> StyleVoiceInspector(state, viewModel)
                }
            }
        }
    }
}

@Composable
private fun Sf2Inspector(
    state: MainUiState,
    query: String,
    onQuery: (String) -> Unit,
    onRefresh: () -> Unit
) {
    Text("Managed SF2 files: ${state.availableSoundFonts.size}", color = InspectorText, fontWeight = FontWeight.Bold)
    Text(
        if (state.sf2ScanInProgress) {
            "Scanning all SF2 files… ${state.sf2Reports.size}/${state.availableSoundFonts.size}"
        } else {
            "Inspected=${state.sf2Reports.size} • Loaded-engine presets=${state.sf2Presets.size}"
        },
        color = InspectorDim,
        fontSize = 11.sp
    )
    Spacer(Modifier.height(6.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = query,
            onValueChange = onQuery,
            modifier = Modifier.weight(1f),
            singleLine = true,
            label = { Text("Filter file / preset / bank / program") }
        )
        Button(enabled = !state.sf2ScanInProgress, onClick = onRefresh) {
            Text(if (state.sf2ScanInProgress) "SCANNING…" else "SCAN ALL SF2")
        }
    }
    Spacer(Modifier.height(6.dp))

    val reports = state.sf2Reports
    if (reports.isEmpty()) {
        if (state.sf2ScanInProgress) {
            Text("Reading SF2 metadata without loading sample audio into RAM…", color = InspectorDim, fontSize = 11.sp)
        } else {
            Text("Press SCAN ALL SF2 to inspect every managed .sf2 file.", color = InspectorDim, fontSize = 11.sp)
            Spacer(Modifier.height(6.dp))
            val filtered = state.sf2Presets.filter {
                query.isBlank() || it.name.contains(query, true) ||
                    it.bank.toString().contains(query) || it.program.toString().contains(query)
            }
            LazyColumn(Modifier.fillMaxSize()) {
                items(filtered) { p ->
                    val bankText = if (p.bank >= 128) "packed=${p.bank} / ${p.bank / 128}:${p.bank % 128}" else "${p.bank} / ${p.bank}:0"
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(p.role, color = InspectorDim, modifier = Modifier.width(70.dp), fontSize = 11.sp)
                        Text(bankText, color = InspectorText, modifier = Modifier.width(110.dp), fontSize = 11.sp)
                        Text(p.program.toString(), color = InspectorText, modifier = Modifier.width(45.dp), fontSize = 11.sp)
                        Text(p.name.ifBlank { "(unnamed)" }, color = InspectorText, fontSize = 11.sp)
                    }
                }
            }
        }
        return
    }

    LazyColumn(Modifier.fillMaxSize()) {
        reports.forEach { report ->
            val matching = report.presets.filter {
                query.isBlank() ||
                    report.fileName.contains(query, true) ||
                    it.name.contains(query, true) ||
                    it.bank.toString().contains(query) ||
                    it.program.toString().contains(query)
            }
            if (query.isBlank() || matching.isNotEmpty()) {
                item(key = "header:${report.fileName}") {
                    Column(Modifier.fillMaxWidth().background(InspectorPanel).padding(9.dp)) {
                        Text(
                            "${if (report.validSf2) "✓" else "✗"} ${report.fileName}",
                            color = if (report.validSf2) InspectorGood else InspectorBad,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                        Text(
                            "${report.fileSize / 1024.0 / 1024.0} MB • presets=${report.presets.size} • instruments=${report.instrumentCount} • samples=${report.sampleCount}",
                            color = InspectorDim,
                            fontSize = 10.sp
                        )
                        report.soundFontName?.takeIf { it.isNotBlank() }?.let {
                            Text("Name: $it", color = InspectorText, fontSize = 10.sp)
                        }
                        report.engine?.takeIf { it.isNotBlank() }?.let {
                            Text("Engine: $it", color = InspectorDim, fontSize = 10.sp)
                        }
                    }
                }
                items(
                    items = matching,
                    key = { "${report.fileName}:${it.bank}:${it.program}:${it.name}" }
                ) { p ->
                    val bankText = if (p.bank >= 128) "${p.bank / 128}:${p.bank % 128} (packed=${p.bank})" else "${p.bank}:0"
                    Row(Modifier.fillMaxWidth().padding(start = 8.dp, top = 5.dp, bottom = 5.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(bankText, color = InspectorText, modifier = Modifier.width(105.dp), fontSize = 10.sp)
                        Text(p.program.toString(), color = InspectorText, modifier = Modifier.width(35.dp), fontSize = 10.sp)
                        Text(p.name.ifBlank { "(unnamed)" }, color = InspectorText, fontSize = 10.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun StyleInspector(state: MainUiState) {
    Text("STYLE: ${state.styleName}", color = InspectorText, fontSize = 16.sp, fontWeight = FontWeight.Bold)
    Text("Active section=${state.activeSection} • tempo=${state.tempoBpm} BPM", color = InspectorDim, fontSize = 11.sp)
    Spacer(Modifier.height(8.dp))

    Row(Modifier.fillMaxWidth().background(InspectorPanel).padding(7.dp)) {
        Text("CH", color = InspectorDim, modifier = Modifier.width(38.dp), fontSize = 10.sp)
        Text("VOICE", color = InspectorDim, modifier = Modifier.width(145.dp), fontSize = 10.sp)
        Text("YAMAHA BANK", color = InspectorDim, modifier = Modifier.width(110.dp), fontSize = 10.sp)
        Text("PC", color = InspectorDim, modifier = Modifier.width(45.dp), fontSize = 10.sp)
        Text("MIX", color = InspectorDim, fontSize = 10.sp)
    }

    LazyColumn(Modifier.fillMaxSize()) {
        items(state.voiceAssignments) { v ->
            val msb = if (v.bank >= 128) v.bank / 128 else v.bank
            val lsb = if (v.bank >= 128) v.bank % 128 else 0
            Row(Modifier.fillMaxWidth().padding(vertical = 7.dp)) {
                Text(v.channel.toString(), color = InspectorText, modifier = Modifier.width(38.dp), fontSize = 11.sp)
                Text(v.displayName(), color = InspectorText, modifier = Modifier.width(145.dp), fontSize = 11.sp)
                Text("${msb}:${lsb} (${v.bank})", color = InspectorText, modifier = Modifier.width(110.dp), fontSize = 11.sp)
                Text(v.program.toString(), color = InspectorText, modifier = Modifier.width(45.dp), fontSize = 11.sp)
                Text("${v.styleVolume}/${v.stylePan}/${v.styleExpression}", color = if (v.styleMuted) InspectorBad else InspectorDim, fontSize = 11.sp)
            }
        }
    }
}

@Composable
private fun ResolverInspector(state: MainUiState) {
    Text("STYLE → SF2 → BASSMIDI", color = InspectorText, fontSize = 16.sp, fontWeight = FontWeight.Bold)
    Text("Exact-match diagnostic. It does not modify the selected voice.", color = InspectorDim, fontSize = 11.sp)
    Spacer(Modifier.height(8.dp))

    LazyColumn(Modifier.fillMaxSize()) {
        items(state.voiceAssignments) { v ->
            val exact = state.sf2Presets.firstOrNull { it.bank == v.bank && it.program == v.program }
            val packedMsb = if (v.bank >= 128) v.bank / 128 else v.bank
            val packedLsb = if (v.bank >= 128) v.bank % 128 else 0
            val sameProgram = state.sf2Presets.filter { it.program == v.program }
            val closest = sameProgram.firstOrNull()

            Column(Modifier.fillMaxWidth().background(InspectorPanel).padding(9.dp)) {
                Text("Ch${v.channel} • ${v.displayName()}", color = InspectorText, fontWeight = FontWeight.Bold)
                Text("REQUEST  Yamaha bank=${packedMsb}:${packedLsb} packed=${v.bank} PC=${v.program}", color = InspectorDim, fontSize = 10.sp)
                if (exact != null) {
                    Text("✓ EXACT SF2 MATCH → bank=${exact.bank} PC=${exact.program} '${exact.name}'", color = InspectorGood, fontSize = 11.sp)
                } else if (closest != null) {
                    Text("⚠ NO EXACT MATCH → same PC found at bank=${closest.bank} '${closest.name}'", color = InspectorWarn, fontSize = 11.sp)
                } else {
                    Text("✗ NO SF2 PRESET MATCH for this bank/program", color = InspectorBad, fontSize = 11.sp)
                }
            }
            Spacer(Modifier.height(5.dp))
        }
    }
}

private fun saveInspectorReport(context: Context, state: MainUiState, kitAudit: String, voiceText: String = "", latencyText: String = ""): String? {
    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
    val fileName = "YamahaArranger_Inspector_$stamp.txt"

    val report = buildString {
        appendLine("YAMAHA ARRANGER — SF2 / STYLE INSPECTOR")
        appendLine("Generated: $stamp")
        appendLine()
        appendLine("=== LATENCY PROBE (counters since app start or last RESET LATENCY) ===")
        appendLine(latencyText)
        appendLine()
        appendLine("=== STYLE VOICE INSPECTOR (requested vs actual) ===")
        appendLine(voiceText)
        appendLine()
        appendLine("=== NOTE ZONES / ALL DEDICATED KITS PER SECTION ===")
        appendLine(kitAudit)
        appendLine()
        appendLine("=== SF2 ===")
        appendLine("Loaded SF2: ${state.soundFontName}")
        appendLine("Preset count: ${state.sf2Presets.size}")
        appendLine("Managed SF2 files: ${state.availableSoundFonts.size}")
        state.availableSoundFonts.forEach { appendLine("  FILE: $it") }
        appendLine()
        appendLine("=== ALL MANAGED SF2 INVENTORY ===")
        appendLine("Inspected files: ${state.sf2Reports.size}")
        state.sf2Reports.forEach { report ->
            appendLine()
            appendLine("FILE: ${report.fileName}")
            appendLine("  sizeBytes=${report.fileSize}")
            appendLine("  validSf2=${report.validSf2}")
            appendLine("  name='${report.soundFontName.orEmpty()}'")
            appendLine("  engine='${report.engine.orEmpty()}'")
            appendLine("  instruments=${report.instrumentCount} samples=${report.sampleCount} presets=${report.presets.size}")
            report.presets.forEach { p ->
                appendLine("  PRESET bank=${p.bank} pc=${p.program} name='${p.name}'")
            }
        }
        appendLine()
        appendLine("=== LOADED ENGINE SF2 PRESETS ===")
        state.sf2Presets.forEach { p ->
            val msb = if (p.bank >= 128) p.bank / 128 else p.bank
            val lsb = if (p.bank >= 128) p.bank % 128 else 0
            appendLine("PRESET role=${p.role} bank=$msb:$lsb packed=${p.bank} pc=${p.program} name='${p.name}'")
        }

        appendLine()
        appendLine("=== STYLE === legacy_ui_map_not_engine_binding")
        appendLine("Style: ${state.styleName}")
        appendLine("Active section: ${state.activeSection}")
        appendLine("Tempo: ${state.tempoBpm}")
        state.voiceAssignments.forEach { v ->
            val msb = if (v.bank >= 128) v.bank / 128 else v.bank
            val lsb = if (v.bank >= 128) v.bank % 128 else 0
            appendLine("VOICE ch=${v.channel} name='${v.displayName()}' bank=$msb:$lsb packed=${v.bank} pc=${v.program} volume=${v.styleVolume} pan=${v.stylePan} expression=${v.styleExpression} muted=${v.styleMuted}")
        }

        appendLine()
        appendLine("=== RESOLVER === legacy_ui_map_not_engine_binding")
        state.voiceAssignments.forEach { v ->
            val exact = state.sf2Presets.firstOrNull { it.bank == v.bank && it.program == v.program }
            val sameProgram = state.sf2Presets.firstOrNull { it.program == v.program }
            val msb = if (v.bank >= 128) v.bank / 128 else v.bank
            val lsb = if (v.bank >= 128) v.bank % 128 else 0
            appendLine("REQUEST ch=${v.channel} name='${v.displayName()}' bank=$msb:$lsb packed=${v.bank} pc=${v.program}")
            when {
                exact != null -> appendLine("  EXACT MATCH bank=${exact.bank} pc=${exact.program} name='${exact.name}'")
                sameProgram != null -> appendLine("  NO EXACT MATCH; SAME PC bank=${sameProgram.bank} name='${sameProgram.name}'")
                else -> appendLine("  NO SF2 PRESET MATCH")
            }
        }
    }

    return try {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/YamahaArranger")
        }
        val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
        context.contentResolver.openOutputStream(uri)?.bufferedWriter().use { writer ->
            writer?.write(report)
        }
        fileName
    } catch (_: Exception) {
        null
    }
}


private fun saveChordReport(context: Context, report: String, prefix: String = "YamahaArranger_ChordCapture"): String? {
    val bytes = report.toByteArray(Charsets.UTF_8)
    if(bytes.size > 48 * 1024) return null
    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
    val name = "${prefix}_$stamp.txt"
    var target: android.net.Uri? = null
    return try {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/YamahaArranger")
        }
        target = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
        val stream = context.contentResolver.openOutputStream(target!!) ?: error("output stream unavailable")
        stream.use { it.write(bytes) }
        name
    } catch (_: Exception) {
        target?.let { runCatching { context.contentResolver.delete(it, null, null) } }
        null
    }
}

/** Preserve the existing verified isolated audition PCM without normalization or replay changes. */
private fun saveDrumAuditionWav(context: Context, wav: ByteArray, bank: Int, pc: Int, key: Int, velocity: Int): String? {
    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
    val name = "YamahaArranger_DrumAudition_B${bank}_PC${pc}_K${key}_V${velocity}_$stamp.wav"
    var target: android.net.Uri? = null
    return try {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "audio/wav")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/YamahaArranger")
        }
        target = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
        val stream = context.contentResolver.openOutputStream(target!!) ?: error("output stream unavailable")
        stream.use { it.write(wav) }
        name
    } catch (_: Exception) {
        target?.let { runCatching { context.contentResolver.delete(it, null, null) } }
        null
    }
}


/** Stream full metadata to compressed storage; no giant report String or sample data retained. */
private suspend fun saveSf2Metadata(context: Context, viewModel: MainViewModel, full: Boolean): String? {
    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
    val name = if (full) "YamahaArranger_SF2MetadataFull_$stamp.zip" else "YamahaArranger_SemanticInventory_$stamp.txt"
    return withContext(Dispatchers.IO) {
        var target: android.net.Uri? = null
        try {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, if (full) "application/zip" else "text/plain")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/YamahaArranger")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            target = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: return@withContext null
            val output = context.contentResolver.openOutputStream(target!!) ?: error("output unavailable")
            val summary = output.use { viewModel.exportSf2Metadata(it, full) }
            context.contentResolver.update(target!!, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null)
            DebugLog.add("SF2 METADATA files=${summary.files} valid=${summary.valid} failed=${summary.failed} compactBytes=${summary.compactBytes} playback=UNCHANGED")
            name
        } catch (error: Exception) {
            target?.let { runCatching { context.contentResolver.delete(it, null, null) } }
            throw error
        }
    }
}

/** Requested style voice per section/part next to the channel's actual native binding. */
@Composable
private fun StyleVoiceInspector(state: MainUiState, viewModel: MainViewModel) {
    var refresh by remember { mutableStateOf(0) }
    val requests = remember(state.styleName, refresh) { viewModel.styleVoiceRequests() }
    val bindings = remember(state.styleName, state.activeSection, refresh) { viewModel.channelBindings() }
    val sections = remember(requests) { requests.map { it.section }.distinct() }
    var section by remember(state.styleName) { mutableStateOf<String?>(null) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("STYLE VOICES: ${state.styleName}", color = InspectorText, fontSize = 14.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f))
        OutlinedButton(onClick = { refresh++ }) { Text("REFRESH") }
    }
    Text("Request = MSB:LSB:PC from the style (\"-\" = not sent). Actual = current engine binding; UNRESOLVED channels are silent, never substituted.",
        color = InspectorDim, fontSize = 10.sp)
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedButton(onClick = { section = null }) { Text((if (section == null) "✓ " else "") + "ALL", fontSize = 10.sp) }
        sections.forEach { name ->
            OutlinedButton(onClick = { section = name }) { Text((if (section == name) "✓ " else "") + name, fontSize = 10.sp) }
        }
    }
    Row(Modifier.fillMaxWidth().background(InspectorPanel).padding(5.dp)) {
        Text("SECTION", color = InspectorDim, modifier = Modifier.width(78.dp), fontSize = 9.sp)
        Text("SRC→DST", color = InspectorDim, modifier = Modifier.width(56.dp), fontSize = 9.sp)
        Text("PART / CASM", color = InspectorDim, modifier = Modifier.width(120.dp), fontSize = 9.sp)
        Text("REQ MSB:LSB:PC", color = InspectorDim, modifier = Modifier.width(92.dp), fontSize = 9.sp)
        Text("DYNAMIC PC", color = InspectorDim, modifier = Modifier.width(110.dp), fontSize = 9.sp)
        Text("ACTUAL (current)", color = InspectorDim, fontSize = 9.sp)
    }
    if (requests.isEmpty()) {
        Text("Load a style first.", color = InspectorDim, fontSize = 11.sp)
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        items(requests.filter { section == null || it.section == section }) { r ->
            val binding = bindings[r.destinationChannel]
            val actualColor = when {
                !r.appliedToDestination -> InspectorDim
                binding == null -> InspectorDim
                binding.resolved -> InspectorGood
                else -> InspectorBad
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Text(r.section, color = InspectorText, modifier = Modifier.width(78.dp), fontSize = 10.sp)
                Text("${r.sourceChannel}→${r.destinationChannel}${if (r.drum) " D" else ""}", color = InspectorText,
                    modifier = Modifier.width(56.dp), fontSize = 10.sp)
                Text("${r.partName.take(10)} / ${r.casmVoiceName.ifBlank { if (r.hasCasm) "?" else "no CASM" }}",
                    color = InspectorText, modifier = Modifier.width(120.dp), fontSize = 10.sp)
                Text("${r.bankText}:${r.programText}", color = if (r.program == null) InspectorWarn else InspectorText,
                    modifier = Modifier.width(92.dp), fontSize = 10.sp)
                Text(r.dynamicChanges.take(3).joinToString(" ") { "${it.msb ?: "-"}:${it.lsb ?: "-"}:${it.program}" }
                    .let { if (r.dynamicChanges.size > 3) "$it +${r.dynamicChanges.size - 3}" else it }.ifEmpty { "-" },
                    color = InspectorDim, modifier = Modifier.width(110.dp), fontSize = 10.sp)
                Text(if (!r.appliedToDestination) "(not applied: another part owns ch${r.destinationChannel})"
                    else binding?.let { "${it.status} ${it.source} ${it.summary()}" } ?: "-",
                    color = actualColor, fontSize = 10.sp)
            }
        }
    }
}
