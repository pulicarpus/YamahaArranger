#!/usr/bin/env python3
"""MIDI SONG V1 isolation guard (branch feature/midi-song-v1). Baseline 0cdcb48 (E343 SHORT_GATE checkpoint + DATA CONTROL UI).
The Song is additive: its own package, its own BASSMIDI stream, a raw MIDI OUT path, a SONG page. The Style engine, CASM/NTT, the
style parser, the MIDI OUT router, MIDI IN/split, the E343 experiment and the DATA CONTROL UI stay byte-identical."""
import re, subprocess
from pathlib import Path
ROOT = Path(__file__).resolve().parents[1]
BASE = '0cdcb48'
J = 'app/src/main/java/com/yourapp/'; C = 'app/src/main/cpp/'
def git(*a): return subprocess.check_output(['git', *a], cwd=ROOT, text=True)
changed = set(git('diff', '--name-only', BASE, 'HEAD').split()) | set(git('diff', '--name-only', BASE).split()) | \
    {p for p in git('ls-files', '--others', '--exclude-standard').split() if not p.startswith(('evidence/', 'build/')) and '__pycache__' not in p}
ADDITIVE = [J + 'yamahaarranger/audio/AudioEngineManager.kt', J + 'yamahaarranger/audio/NativeAudioBridge.kt', J + 'midi/MidiInputManager.kt',
            C + 'bassmidi_player.h', C + 'bassmidi_player.cpp', C + 'audio_engine.h', C + 'audio_engine.cpp', C + 'native_lib.cpp', 'tests/mocks/bassmidi.h', J + 'ui/ContentResolverProvider.kt']
ALLOWED = set(ADDITIVE) | {J + 'ui/MainViewModel.kt', J + 'ui/SxMainScreen.kt', J + 'ui/SongPanel.kt', J + 'ui/SongPage.kt', J + 'ui/SongMixerPanel.kt',
           'tests/song_native_test.cpp', 'tests/song_xg_real_bass_test.cpp', 'tools/midi_fixture_gen.py', 'tests/rtdiag/RecorderRtTest.kt', 'tools/check_recorded_midi.py', 'tests/rtdiag/FullArrangerRecorderRtTest.kt', 'tests/rtdiag/RecorderParityRtTest.kt', 'tests/rtdiag/StyleBalanceAuditRtTest.kt', J + 'yamahaarranger/audio/VirtualKeyRouter.kt',
           # E343 AUTO VOICE / BALANCE (MIDI OUT only): panel + Style Voice Editor button/detail line + tests
           J + 'ui/E343OutPanel.kt', J + 'ui/StyleVoiceEditorScreen.kt', J + 'ui/StyleVoiceEditorOverlay.kt', 'tests/rtdiag/E343AutoMapRtTest.kt',
           # DEVICE ROUTING V1: SETTINGS -> MIDI & AUDIO panel and its host line, tests, mocks/stubs extended for device ids and the Oboe error callback
           J + 'ui/DeviceRoutingPanel.kt', J + 'ui/MainActivity.kt', 'tests/rtdiag/DeviceRoutingRtTest.kt', 'tests/device_routing_native_test.cpp',
           'tests/mocks/oboe/Oboe.h', 'tests/sff5_jvm_stubs/MidiPlatform.kt',
           # P1 experiment (diagnostics/PSR_E343_FILL_P1_EXPERIMENT.md): the hash-pinned 11-line block below and its regression test
           J + 'yamahaarranger/arranger/StyleSequencer.kt', 'tests/rtdiag/FillNoteReleaseP1RtTest.kt',
           # P-A experiment (diagnostics/BASSMIDI_PA_MUTEX_AB_EXPERIMENT.md): mode header, Inspector toggle, late-count report line, host A/B test.
           # The native note-path edits stay additive (ADDITIVE rule) and are pinned below.
           C + 'pa_diag_mode.h', J + 'ui/Sf2StyleInspectorScreen.kt', J + 'yamahaarranger/audio/PcmSessionControls.kt', 'tests/pa_mutex_ab_test.cpp',
           # P-B0.1 targeted probes (diagnostics/PB01_TARGETED_INSTRUMENTATION.md): observer-only header and its host test
           C + 'pb01_probe.h', 'tests/pb01_probe_test.cpp',
           # P-B1a experiment (diagnostics/PB1A_DRUM_BIND_CACHE_EXPERIMENT.md): flag header and its host test
           C + 'pb1a_drum_bind_cache.h', 'tests/pb1a_drum_bind_cache_test.cpp', 'tests/pb1a_kit_change_test.cpp',
           # P-B0.2 scheduler lateness split (diagnostics/PB02_SCHEDULER_LATENESS_SPLIT.md): host tests (classifier lives in PcmSessionControls.kt)
           'tests/rtdiag/Pb02ClassifierTest.kt', 'tests/rtdiag/Pb02EventIdentityRtTest.kt',
           # DIAGNOSTICS_MINIMAL Stage 1 (diagnostics/DIAGNOSTICS_MINIMAL_STAGE1.md): native flag header, temporary Inspector button and tests (gates pinned below)
           C + 'diag_minimal.h', J + 'ui/DiagMinimalToggle.kt', 'tests/diag_minimal_native_test.cpp', 'tests/diag_minimal_force_on.h',
           'tests/diag_minimal_real_bass_test.cpp', 'tests/rtdiag/DiagMinimalTest.kt',
           # DIAGNOSTICS CLEANUP (diagnostics/DIAGNOSTICS_CLEANUP.md): finished experiments removed; every removed line is pinned below
           'app/build.gradle.kts', J + 'ui/LatencyAbOverlay.kt', J + 'ui/ToolPanels.kt', 'tests/rtdiag/RealtimeMidiStressTest.kt',
           'tests/cleanup_identity_real_bass_test.cpp', 'tests/rtdiag/CleanupIdentityDumpTest.kt',
           # TRANSITION TAIL (diagnostics/TRANSITION_GAP_AUDIT.md): voice changes never cut sounding notes, never log under the synth mutex
           'tests/transition_tail_real_bass_test.cpp', 'tests/lockprobe/android/log.h', 'tests/rtdiag/StyleLibraryTransitionTest.kt', 'tests/rtdiag/SectionStateResetTest.kt', 'tests/rtdiag/E343DanceKitRtTest.kt', 'tests/rtdiag/MidiOutOnlyRtTest.kt',
           # LIVE STYLE / VOICE LIST (diagnostics/LIVE_STYLE_VOICE_PICKER.md): the HOME browsers shown on the LIVE page; removed lines pinned below
           J + 'ui/LivePicker.kt', J + 'ui/LiveControlScreen.kt', J + 'ui/BrowserLcd.kt',
           J + 'chord/ChordDetector.kt', 'tests/rtdiag/AiFingeredRtTest.kt', J + 'yamahaarranger/audio/ChordModeStore.kt',
           # MEGA VOICE (diagnostics/SX920_STYLE_SUPPORT.md): one pure load-time step before the Style reaches the arranger; pinned below
           J + 'yamahaarranger/megavoice/MegaVoicePreparation.kt', J + 'yamahaarranger/megavoice/Sff2ChordRules.kt', J + 'yamahaarranger/arranger/CasmNoteTransformer.kt',
           'tests/native_resolver_test.cpp'}  # cleanup: per-note diagnostic log / zone-audit assertions replaced by 'no log under the lock'
PREFIX = (J + 'yamahaarranger/song/', J + 'yamahaarranger/e343out/', J + 'yamahaarranger/routing/', 'app/src/main/assets/e343/', 'tests/cpv/', 'tests/fixtures/midi/', 'tools/test_', 'tools/ui_preview/', 'diagnostics/', '.github/workflows/', 'docs/')
extra = {p for p in changed if p not in ALLOWED and not p.startswith(PREFIX)}
assert not extra, 'Unapproved file changed: ' + ', '.join(sorted(extra))
FROZEN = [J + 'yamahaarranger/arranger', J + 'arranger', J + 'style', J + 'yamahaarranger/style', J + 'chord', J + 'yamahaarranger/registration',
          J + 'midi/MidiMixerOutput.kt', C + 'style_parser.cpp', C + 'style_parser.h', C + 'smf_reader.cpp', C + 'smf_reader.h',
          J + 'ui/RotaryDataKnob.kt', J + 'ui/RotaryKnobMath.kt', J + 'ui/E343ExperimentPanel.kt', J + 'ui/RightVoiceDiagOverlay.kt',
          'tests/fixtures/englishwaltz2', 'tests/fixtures/r23', 'tests/fixtures/hardrock2', '.github/workflows/e343-quick-apk.yml']
# P1 (experiment/e343-fill-note-release-p1): the ONLY change allowed inside FROZEN is the reviewed P1 block in StyleSequencer.kt
# (release a naturally ended section's own notes at the boundary). Pinned twice: the exact added lines (no line removed) and the whole file.
P1_FILE = J + 'yamahaarranger/arranger/StyleSequencer.kt'
P1_FILE_SHA256 = '14ccf71bc95999a22380cde85127fd68ca7ec9a225118a96c6e602b5e0eec650'
# SECTION STATE fix (diagnostics/TRANSITION_GAP_AUDIT.md, section 7; allowed by the user 2026-12-22): five added lines, pinned literally. Without them the
# file must still be the reviewed P1 file.
P1_BEFORE_SECTION_STATE_SHA256 = '240c4145bfaf315f2b0f5875cd47f7d8cea9d0d640dd5163d0eb2be8358614a2'
SECTION_STATE_LINES = [
    '// SECTION STATE: SInt carries GM System On (CC11 = 127); a fade-out of the previous section must not mute this one.',
    'state.expression = 127',
    '// SECTION STATE: remember the voice that is now live, or the next section skips the voice it needs as "already applied".',
    'if(dynamicPin==null && !(drum && audioEngine.drumABResolved)) appliedChannelStates[destination]?.let {',
    'appliedChannelStates[destination] = it.copy(program = program, bank = bank) }']
P1_BLOCK_SHA256 = '420be0459a22253116976a22dc6f040ad2e0b5bf09575aff043fdd8fb91d5f10'
# AI FINGERED (diagnostics/AI_FINGERED_RESEARCH.md; allowed by the user 2026-12-22): the ONLY change inside chord/ is ChordDetector.kt, AI mode only.
AI_FILE = J + 'chord/ChordDetector.kt'
# SFF2 CHORD RULES (diagnostics/SX920_STYLE_SUPPORT.md; allowed by the user 2026-12-23): only additions, pinned as a whole file. Without the two imports, the
# single SFF2 branch, the slash-bass line (Bass part, Bass On, AI Fingered only) and the marked block, the file must be the baseline, so SFF1 Styles keep the old code.
SFF2_FILE = J + 'yamahaarranger/arranger/CasmNoteTransformer.kt'
SFF2_FILE_SHA256 = '904044b1ee07162b5105aa98d03980b77b012516dd6bad611bac8d3c8399b34d'
_s2 = (ROOT / SFF2_FILE).read_text(); _s20 = git('show', BASE + ':' + SFF2_FILE)
if _s2 != _s20:
    import hashlib
    assert hashlib.sha256(_s2.encode()).hexdigest() == SFF2_FILE_SHA256, 'SFF2 CHORD RULES: CasmNoteTransformer.kt is not the reviewed file'
    _s2 = _s2[:_s2.index('    // SFF2 RULES BEGIN')] + _s2[_s2.index('    // SFF2 RULES END\n\n') + len('    // SFF2 RULES END\n\n'):]
    for _l in ['import com.yourapp.yamahaarranger.chord.ChordMode\n', 'import com.yourapp.yamahaarranger.chord.ChordModeController\n',
               '        if (ntt and SFF2 != 0) return sff2(note, chord, policy, sourceRoot, targetRoot, ntr, ntt and 0x3f)\n',
               '        if (ntt != 3 && policy.destinationChannel == 10 && slashBass(chord, policy, targetRoot)) return transform(note, chord, policy.copy(ntt = 3))\n']:
        assert _s2.count(_l) == 1, 'SFF2 CHORD RULES: ' + _l.strip()
        _s2 = _s2.replace(_l, '')
    assert _s2 == _s20, 'SFF2 CHORD RULES: the SFF1 code changed'
assert not git('diff', BASE, '--', *FROZEN, ':(exclude)' + P1_FILE, ':(exclude)' + AI_FILE, ':(exclude)' + SFF2_FILE).strip(), 'Style engine / CASM / style parser / router / E343 / DATA CONTROL changed'
_p1 = [l for l in git('diff', '-U0', BASE, '--', P1_FILE).splitlines() if l[:1] in '+-' and not l.startswith(('+++', '---'))]
if _p1:
    import hashlib
    assert not [l for l in _p1 if l.startswith('-')], 'P1: StyleSequencer.kt may only gain the P1 block (a line was removed)'
    _all = [l[1:].strip() for l in _p1]
    assert [l for l in _all if l in SECTION_STATE_LINES] == SECTION_STATE_LINES, 'SECTION STATE: StyleSequencer.kt fix is not the reviewed one'
    _p1 = [l for l in _all if l not in SECTION_STATE_LINES]
    _added = '\n'.join(_p1)
    assert len(_p1) == 11 and hashlib.sha256(_added.encode()).hexdigest() == P1_BLOCK_SHA256, 'P1: StyleSequencer.kt delta is not the reviewed P1 block'
    assert hashlib.sha256((ROOT / P1_FILE).read_bytes()).hexdigest() == P1_FILE_SHA256, 'P1: StyleSequencer.kt differs from the reviewed P1 file'
    _without = ''.join(l for l in (ROOT / P1_FILE).read_text().splitlines(True) if l.strip() not in SECTION_STATE_LINES)
    assert hashlib.sha256(_without.encode()).hexdigest() == P1_BEFORE_SECTION_STATE_SHA256, 'SECTION STATE: something else in the P1 file changed'
def removed(f): return [l[1:].strip() for l in git('diff', '-U0', BASE, '--', f).splitlines() if l.startswith('-') and not l.startswith('---')]
AEM_ALLOWED = ['fun allNotesOff() { DebugLog.traceAudio("ALL_NOTES_OFF"); bridge.nativeAllNotesOff() }',
               # MIDI OUT mode no longer plays Style NOTE ONs in the silenced synth: only this comment line is replaced
               '/** OUTPUT MODE: true = BASSMIDI renders but its signal is silenced (mode MIDI OUT). Notes and controllers keep running. */']   # V1C: + noteTap?.allStopped()
# E343 AUTO: the two router calls now go through e343Out (ORIGINAL returns its input unchanged)
MIM_ALLOWED = ['fun setMixerControllers(channel: Int, pairs: IntArray) = mixerOutput.update(channel, pairs)', 'mixerOutput.program(channel, program, bankMsb, bankLsb)']
# DIAGNOSTICS CLEANUP: the ONLY removals allowed beyond the lists above are the reviewed diagnostic lines, pinned as the SHA-256 of
# the sorted removed lines per file (per-note / sampled logs, the P-A LEGACY log block, LEAN, the R2-2 toggle, CHORD TEST, the overlays).
import hashlib as _h
def _sha(lines): return _h.sha256('\n'.join(sorted(lines)).encode()).hexdigest()
CLEANUP_REMOVED = {J + 'yamahaarranger/audio/AudioEngineManager.kt': '4ac17fe2ffc04641744fb6b7517021100674fa21ff30cb1402f8cd76579d4d4d',
                   C + 'bassmidi_player.cpp': '86cc4a7963f2bb289d19765b7ed45975da290923f8dc796c4fa7fea7b5c7fef0'}
CLEANUP_VM_REMOVED = '5a0a49fb8b3be4a625e97695f20407557c72748e69920d6c7159b8ede76470f3'
CLEANUP_SX_REMOVED = '6ed003f9097ea8f2648a88569b163ff7f4fe91f2d883134e952998bd0a3086c3'
for f in ADDITIVE:
    r = [x for x in removed(f) if not (f.endswith('AudioEngineManager.kt') and x in AEM_ALLOWED) and not (f.endswith('MidiInputManager.kt') and x in MIM_ALLOWED) and \
         not (f.endswith('ContentResolverProvider.kt') and x == 'arrayOf("%.sty", "%.prs", "%.sst"),')]   # .fps .bcs .pcs join the MediaStore fallback query
    assert not r or (f in CLEANUP_REMOVED and _sha(r) == CLEANUP_REMOVED[f]), f + ': only additions (or the pinned cleanup removals) allowed, removed ' + (r[0][:100] if r else '')
VM_ALLOWED = {'fun onStartStop() = arrangerBrain.startStop()',
              # MEGA VOICE: this line gained the load-time preparation step (pinned below)
              'val parsed = withContext(Dispatchers.Default) { styleRepository.loadStyle(fileName, bytes) }',
              # V1C: the on-screen keyboard sink calls the VirtualKeyRouter (lower area = USB ACMP/LEFT policy) instead of the RIGHT path directly
              'if (picked != null) applySplit(picked) else base.noteOn(pitch, velocity127)',
              'override fun noteOff(pitch: Int) { if (!splitByKey.onRelease(com.yourapp.yamahaarranger.audio.KeySource.TOUCH, pitch)) base.noteOff(pitch) }',
              'override fun releaseAll() = base.releaseAll()'}
# DEVICE ROUTING V1: exactly the old "first device for IN and OUT" auto-connect body may go (AUTO keeps that rule in RoutingResolver)
VM_ROUTING_BODY = ['viewModelScope.launch {', 'repeat(5) { attempt ->', 'val ok = midiInputManager.connectFirstAvailableDevice()', 'if (ok) {',
                   '_midiStatus.value = midiInputManager.connectedDeviceName ?: "MIDI connected"', 'DebugLog.add("✅ MIDI: ${_midiStatus.value}")',
                   'return@launch', '}', 'delay(1500L)', '}', '_midiStatus.value = "No MIDI device"', '}']
vm_removed = list(removed(J + 'ui/MainViewModel.kt'))
if 'val ok = midiInputManager.connectFirstAvailableDevice()' in vm_removed:
    for x in VM_ROUTING_BODY:
        assert x in vm_removed, 'VM routing body: ' + x
        vm_removed.remove(x)
assert set(vm_removed) <= VM_ALLOWED or _sha([x for x in vm_removed if x not in VM_ALLOWED]) == CLEANUP_VM_REMOVED, vm_removed
SX_BAR = [x for x in removed(J + 'ui/SxMainScreen.kt') if x.startswith('@Composable private fun SxMidiBar(')]
SX_SETTINGS = 'Spacer(Modifier.width(4.dp)); SxToolButton("SETTINGS", DeviceRoutingHost.visible, height, compact, DeviceRoutingHost::toggle); Spacer(Modifier.width(8.dp));'
if SX_BAR:   # DEVICE ROUTING V1: the bar line may only gain the SETTINGS button
    sx = (ROOT / J / 'ui/SxMainScreen.kt').read_text()
    _bar = SX_BAR[0].replace('Spacer(Modifier.width(8.dp));', SX_SETTINGS, 1)
    # DIAGNOSTICS CLEANUP: the LATENCY and RIGHT DIAG tool buttons are the only other change allowed on that line
    _bar = _bar.replace(' SxToolButton("LATENCY", ToolPanels.latency, height, compact, ToolPanels::toggleLatency); Spacer(Modifier.width(4.dp));', '', 1)
    _bar = _bar.replace(' SxToolButton("RIGHT DIAG", ToolPanels.diag, height, compact, ToolPanels::toggleDiag); Spacer(Modifier.width(4.dp));', '', 1)
    assert _bar in sx, 'SxMidiBar changed beyond the SETTINGS button and the removed diagnostic tool buttons'
_sx_removed = sorted(x for x in removed(J + 'ui/SxMainScreen.kt') if x not in SX_BAR and x not in ('onInspector: () -> Unit', 'onInspector = onOpenInspector'))
assert not _sx_removed or _sha(_sx_removed) == CLEANUP_SX_REMOVED, removed(J + 'ui/SxMainScreen.kt')
# Song invariants
song = ''.join((ROOT / J / 'yamahaarranger/song' / n).read_text() for n in ['Smf.kt', 'SongTimeline.kt', 'SongPlayer.kt', 'SongOutputs.kt'])
assert 'allNotesOff' not in song and 'allNotesOff' not in (ROOT / J / 'ui/SongPage.kt').read_text(), 'the Song never sends All Notes Off'
mim = (ROOT / J / 'midi/MidiInputManager.kt').read_text()
assert '!in 0x80..0xEF) return false' in mim[mim.index('fun sendSongBytes'):], 'MIDI OUT Song path must refuse SysEx/system bytes'
cpp = (ROOT / C / 'bassmidi_player.cpp').read_text()
assert 'data[i] >= 0xF0' in cpp[cpp.index('bool BassMidiPlayer::songEvents'):], 'native Song path must refuse SysEx/system bytes'
# V1A.1: setup SysEx only through songSysEx, whitelisted, Song stream only; MIDI OUT never takes SysEx
sx = cpp[cpp.index('bool BassMidiPlayer::songSysEx'):cpp.index('void BassMidiPlayer::songReset')]
assert "data[0] != 0xF0 || data[length - 1] != 0xF7" in sx and 'data[3] == 0x4C' in sx and 'BASS_MIDI_StreamEvents(songStream_' in sx and 'stream_,' not in sx.replace('songStream_', ''), 'songSysEx whitelist / Song stream only'
outs = (ROOT / J / 'yamahaarranger/song/SongOutputs.kt').read_text()
ext = outs[outs.index('class ExternalSongOutput'):outs.index('fun songOutputsFor')]
assert 'override val acceptsSysEx get() = false' in ext and '< 0xF0) sink(bytes)' in ext, 'MIDI OUT output never forwards SysEx'
pl = (ROOT / J / 'yamahaarranger/song/SongPlayer.kt').read_text()
assert 'for (o in outputs) if (o.acceptsSysEx) { o.send(e.bytes); applyOverridesLocked(o) }' in pl, 'player sends SysEx only to SysEx-capable outputs'
assert 'm.dbank = 0;' in cpp[cpp.index('bool BassMidiPlayer::ensureSongStreamLocked'):] and 'm.dbank = -1' not in cpp, 'Song font map keeps bank numbers (dbank offset 0)'
assert 'BASS_ATTRIB_MIDI_SRC, static_cast<float>(interpolation_)' in cpp[cpp.index('bool BassMidiPlayer::ensureSongStreamLocked'):], 'Song stream SRC = main stream SRC'
assert cpp.count('renderSong(out,numFrames);') == 1 and 'BASS_MIDI_StreamEvents(stream_' not in cpp, 'Song events go only to songStream_'
vm = (ROOT / J / 'ui/MainViewModel.kt').read_text()
assert 'fun onStartStop() { if (!arrangerBrain.state.value.isPlaying) stopSongForStyle(); arrangerBrain.startStop() }' in vm, 'Song/Style policy'
assert 'songNote = "STYLE is playing: stop the Style first' in vm, 'PLAY SONG refused while the Style runs'
# V1A.2 SONG MIXER: voice pins live on songStream_ only; the keyboard/Style font table (applyFonts) never sees them
pin = cpp[cpp.index('int BassMidiPlayer::songSetChannelVoice'):cpp.index('std::string BassMidiPlayer::songChannelReport')]
assert 'songStream_' in pin and 'applyFonts' not in pin and 'BASS_MIDI_StreamEvent(stream_' not in pin and 'BASS_MIDI_StreamSetFonts(stream_' not in pin, 'Song voice pins: Song stream only'
apply = cpp[cpp.index('bool BassMidiPlayer::applyFonts'):cpp.index('bool BassMidiPlayer::publishedFontTableIntact')]
assert 'songPins_' not in apply, 'the keyboard/Style font table never includes Song pins'
mix = (ROOT / J / 'yamahaarranger/song/SongMixer.kt').read_text()
assert 'val voice = if (internal) o.voice else null' in mix, 'voice overrides never reach MIDI OUT'
assert 'allNotesOff' not in mix and '120' not in mix.split('fun transform')[1].split('fun state')[0], 'sustain filter never uses All Notes/Sound Off'
# V1B MIDI RECORDER: one tap at the engine, after the native call; MIDI OUT / Style router never tapped; brain unchanged (FROZEN arranger)
aem = (ROOT / J / 'yamahaarranger/audio/AudioEngineManager.kt').read_text()
on_ch = aem[aem.index('    fun noteOnChannel('):aem.index('    fun noteOnStyleChannel(')]
assert on_ch.index('bridge.nativeSfNoteOnChannel(channel, midiNote, velocity01)') < on_ch.index('noteTap?.noteOn(channel, midiNote, velocity01)'), 'tap after the native NOTE ON'
sty = aem[aem.index('    fun noteOnStyleChannel('):aem.index('    fun armChordDiagnostic(')]
assert sty.index('bridge.nativeSfNoteOnStyleChannel(') < sty.index('if (soundFontLoaded) noteTap?.noteOn(channel, note, velocity)'), 'V1C: Style tap after the native NOTE ON'
assert 'bridge.nativeAllNotesOff(); noteTap?.allStopped()' in aem, 'V1C: All Notes Off closes the recorded notes'
for f in [J + 'midi/MidiInputManager.kt', J + 'midi/MidiMixerOutput.kt', J + 'yamahaarranger/arranger/StyleSequencer.kt']:
    assert 'noteTap' not in (ROOT / f).read_text(), f + ' must not record (no double recording through MIDI OUT / Style)'
# V1C.1 YAMAP: routes live on songStream_ only; the main-stream readback only reads
rt = cpp[cpp.index('bool BassMidiPlayer::songSetVoiceRoute'):cpp.index('std::string BassMidiPlayer::channelResolvedSource')]
rd = cpp[cpp.index('std::string BassMidiPlayer::channelResolvedSource'):cpp.index('std::string BassMidiPlayer::songChannelReport')]
assert 'StreamEvent' not in rt and 'StreamSetFonts' not in rt and 'applyFonts' not in rt, 'routes: Song map only'
assert 'StreamEvent' not in rd and 'StreamSetFonts' not in rd and 'BASS_MIDI_StreamGetPreset(stream_' in rd, 'readback: read-only on the main stream'
assert 'songRoutes_' not in apply, 'the keyboard/Style font table never includes Song routes'
# SONG TEMPO / TRANSPOSE: Song player only; never the Style tempo or Master Transpose; drums never transposed; NOTE OFF at the sent pitch
assert 'arrangerBrain.setTempo' not in vm[vm.index('fun songNudgeTempo'):vm.index('fun songSetTranspose') + 300] and 'setKeyboardTranspose' not in vm[vm.index('fun songNudgeTempo'):vm.index('fun songSetTranspose') + 300], 'Song tempo / transpose independent of Style tempo and Master Transpose'
assert 'if (transpose == 0 || ch in (timeline?.drumChannels ?: setOf(9))) return note' in pl, 'drum channels never transposed'
assert 'val p = q.removeFirst()' in pl and 'sentFor[k].clear()' in pl, 'NOTE OFF pairs with the SENT pitch; panic clears the ledger'
# E343 AUTO VOICE / BALANCE: MIDI OUT only, default ORIGINAL, bundled lists identical to docs, never the internal engine / Style / notes
eo = ''.join((ROOT / J / 'yamahaarranger/e343out' / n).read_text() for n in ['E343OutAdapter.kt', 'E343VoiceMapper.kt', 'E343StylePlan.kt', 'E343Catalog.kt'])
assert '@Volatile var mode: E343OutMode = E343OutMode.ORIGINAL' in eo, 'E343 OUT default mode ORIGINAL'
assert 'if (channel !in 8..15) return raw' in eo and 'if (channel !in 8..15) return pairs' in eo, 'E343 OUT: Style channels 8..15 only'
for bad in ['audioEngine', 'nativeS', 'noteOn(', 'setChannelProgram', 'SysEx', '0xF0.toByte']:
    assert bad not in eo, 'E343 OUT must not touch the engine / notes / SysEx: ' + bad
for n in ['E343_VOICES.tsv', 'E343_DRUMKITS.tsv']:
    assert (ROOT / 'app/src/main/assets/e343' / n).read_bytes() == (ROOT / 'docs/yamaha' / n).read_bytes(), n + ' asset differs from docs/yamaha'
assert 'val out = e343Out.voice(channel, program, bankMsb, bankLsb)' in mim and 'mixerOutput.update(channel, e343Out.controllers(channel, pairs))' in mim, 'E343 OUT wiring'
# E343 DANCE KIT: the only automatic note replacement is note 32 -> 31 of kit 127/0/28, on Rhythm 1/2, on MIDI OUT, never over a drum map made by the user
assert eo.count('DANCE_NOTES = mapOf(32 to 31)') == 1 and eo.count('DANCE_NOTES') == 2 and eo.count('noteMap: Map<Int, Int> = emptyMap()') == 1 and eo.count('noteMap') == 3 and eo.count('cov.warnings, shift)') == 1, 'E343 DANCE KIT: one pinned note replacement'
assert 'private const val DANCE_MSB = 127; private const val DANCE_LSB = 0; private const val DANCE_PROGRAM = 27 ' in eo and 'if (msb == DANCE_MSB && lsb == DANCE_LSB && program == DANCE_PROGRAM) danceKit(' in eo, 'E343 DANCE KIT: kit 127/0/28 only'
assert 'if (channel !in 8..9 || note !in 0..127) return note' in eo and '?.takeIf { !manualDrumMap(channel) } ?: note' in eo, 'E343 DANCE KIT: Rhythm parts only, the user drum map wins'
assert mim.count('e343Out.drumNote(') == 2 and 'e343Out.drumNote(channel, note, on = true)' in mim[mim.index('fun sendNoteOn('):mim.index('fun sendReleaseTime(')] and 'e343Out.drumNote(channel, note, on = false)' in mim[mim.index('fun sendNoteOff('):mim.index('fun sendRightPartSoundOff(')], 'E343 DANCE KIT: NOTE ON and NOTE OFF both translated'
# MIDI OUT ONLY: Style NOTE ONs skip the synth only while it is silenced; the recorder still gets them; NOTE OFFs and keyboard notes are never skipped
aem = (ROOT / J / 'yamahaarranger/audio/AudioEngineManager.kt').read_text()
assert aem.count('skipSilentStyleNote(') == 3 and 'if (channel >= 4 && skipSilentStyleNote(channel, midiNote, velocity01)) return' in aem and 'if (skipSilentStyleNote(channel, note, velocity)) return' in aem, 'MIDI OUT ONLY: exactly two gated NOTE ON paths'
assert 'if (!internalMuted || !soundFontLoaded) return false\n        noteTap?.noteOn(channel, note, velocity01)\n        return true' in aem, 'MIDI OUT ONLY: only while silenced, recorder kept'
# AI FINGERED: without the AI functions, the four lines that remember the previous chord and the release lines (allowed 2026-12-23), the file must be the original one
_ai = (ROOT / AI_FILE).read_text(); _ai0 = git('show', BASE + ':' + AI_FILE)
def _without_ai(s):
    a = s.index('    /** AI Fingered follows full ACMP') if '    /** AI Fingered follows full ACMP' in s else s.index('    /**\n     * AI Fingered: like Fingered'); return s[:a] + s[s.index('    /** Legacy exact matcher'):]
_rest = _without_ai(_ai)
for _l in ['    /** AI Fingered: last chord of two or more notes. The first finger of a new chord must not wipe it. */\n', '    private var aiPrevious: DetectedChord? = null\n',
           '        if (detected != null && heldNotes.map { it % 12 }.distinct().size > 1) aiPrevious = detected\n', '        aiPrevious = null\n',
           '    private val aiHands = AiHands()\n    /** Milliseconds; replaced in tests only. */\n    internal var clock: () -> Long = { System.nanoTime() / 1_000_000 }\n',
           '        aiHands.pressed(midiNote, clock(), aiPrevious)\n', '        aiHands.clear()\n',
           '        val leftOver = aiHands.released(midiNote, clock())\n        if (leftOver && activeMode == ChordMode.AiFingered) aiAfterRelease()\n']:
    assert _rest.count(_l) == 1, 'AI FINGERED: ' + _l.strip()
    _rest = _rest.replace(_l, '')
assert _rest == _without_ai(_ai0), 'AI FINGERED: another chord mode or shared code changed'
_vmc = (ROOT / J / 'ui/MainViewModel.kt').read_text()
assert _vmc.count('chordModeStore.') == 2 and '?: chosen.mode.value' in _vmc, 'CHORD MODE: read once at start, written on change'
# LIVE STYLE / VOICE LIST: the same browsers, no new load / voice path; LIVE screen and browser lose only the lines that gained a parameter
_live = (ROOT / J / 'ui/LiveControlScreen.kt').read_text(); _pick = (ROOT / J / 'ui/LivePicker.kt').read_text(); _sxm = (ROOT / J / 'ui/SxMainScreen.kt').read_text()
assert [x[:26] for x in removed(J + 'ui/LiveControlScreen.kt')] == ['fun LiveControlScreen(stat', 'Text(state.styleName,color'], 'LIVE LIST: LiveControlScreen.kt lost another line'
assert [x[:26] for x in removed(J + 'ui/BrowserLcd.kt')] == ['fun BrowserLcdPage(kind: B', 'TextButton(onClick = onHom'], 'LIVE LIST: BrowserLcd.kt lost another line'
assert 'homeLabel: String = "HOME"' in (ROOT / J / 'ui/BrowserLcd.kt').read_text(), 'LIVE LIST: the HOME page browser keeps its HOME label'
for bad in ('viewModel', 'audioEngine', 'midiInputManager', 'arrangerBrain', 'onStyleFilePicked', 'setKeyboardVoice'):
    assert bad not in _pick and bad not in _live, 'LIVE LIST: presentation only: ' + bad
assert _sxm.count('viewModel.onStyleFilePicked(') == 4 and _sxm.count('viewModel.setKeyboardVoice(') == 3, 'LIVE LIST: no new Style load / voice call'
assert 'onLong={externalPart=ch;panel="EXTERNAL"}' in _live and 'onClick={if(ch==3) vm.toggleLeftVoice() else vm.toggleRightVoice(ch)}' in _live, 'LIVE LIST: voice chips keep tap = on/off and hold = EXTERNAL'
# MEGA VOICE: runs once at Style load on the parsed copy; never on drums, never on Styles without bank 8 / unnamed bank 104 voices, no engine access
_mv = (ROOT / J / 'yamahaarranger/megavoice/MegaVoicePreparation.kt').read_text(); _vmv = (ROOT / J / 'ui/MainViewModel.kt').read_text()
assert _vmv.count('MegaVoicePreparation.prepare(') == 1 and _vmv.index('MegaVoicePreparation.prepare(raw)') < _vmv.index('arrangerBrain.loadStyle(parsed)'), 'MEGA VOICE: one call, before the Style is loaded'
assert 'if (policy.destinationChannel !in 10..15) return null' in _mv, 'MEGA VOICE: Rhythm 1/2 are never touched'
assert 'private fun rewrites(msb: Int, name: String) = msb == MEGA_MSB || (msb == PANEL_MSB && !namesAnInstrument(name))' in _mv, 'MEGA VOICE: only bank 8 and unnamed bank 104 voices'
assert 'if (msb != MEGA_MSB || lsb >= 32 || program !in 0..127)' in _mv, 'MEGA VOICE: notes and loudness change for Mega Voices only'
for bad in ('import android', 'audioEngine', 'midiInputManager', 'arrangerBrain', 'tick ='):
    assert bad not in _mv, 'MEGA VOICE: pure data step, timing untouched: ' + bad
_crp = (ROOT / J / 'ui/ContentResolverProvider.kt').read_text()
assert _crp.count('"sty", "prs", "sst" -> true') == 1 and _crp.count('"fps" -> true') == 1 and _crp.count('"bcs", "pcs" -> true') == 1 and 'arrayOf("%.sty", "%.prs", "%.sst", "%.fps", "%.bcs", "%.pcs")' in _crp and \
    _crp.count('DISPLAY_NAME} LIKE ?') == 6, 'STYLE FILES: .sty .prs .sst .fps .bcs .pcs'
_s2r = (ROOT / J / 'yamahaarranger/megavoice/Sff2ChordRules.kt').read_text()
assert _vmv.count('Sff2ChordRules.prepare(ready, bytes)') == 1 and _vmv.index('Sff2ChordRules.prepare(ready, bytes)') < _vmv.index('arrangerBrain.loadStyle(parsed)'), 'SFF2 CHORD RULES: marked once, at load'
assert 'if (!contains(file, "Ctb2") || contains(file, "Ctab")) return style' in _s2r and 'if (p.destinationChannel in 10..15) p.copy(ntt = p.ntt or CasmNoteTransformer.SFF2) else p' in _s2r, 'SFF2 CHORD RULES: SFF2 files, chord parts only'
# APK UPDATE KEY: the repository is public; the key and its password only ever come from the build machine
_gr = (ROOT / 'app/build.gradle.kts').read_text(); _wf = (ROOT / '.github/workflows/midi-song-quick-apk.yml').read_text()
assert not [p for p in git('ls-files').split('\n') if p.lower().endswith(('.p12', '.jks', '.keystore', '.pfx')) or 'kunci-apk' in p.lower()], 'APK KEY: key file in Git'
assert _gr.count('Password =') == 2 and _gr.count('Password = System.getenv("APK_KEYSTORE_PASSWORD")') == 2, 'APK KEY: password must come from the environment'
assert _wf.count('secrets.') == 1 and 'APK_SIGNING_KEY: ${{ secrets.APK_SIGNING_KEY }}' in _wf and 'pull_request_target' not in _wf, 'APK KEY: one secret, one step'
# DEVICE ROUTING V1: decisions are pure; MIDI OUT never redirected; Oboe error callback only flags (reopen happens off the audio thread)
rt = (ROOT / J / 'yamahaarranger/routing/DeviceRouting.kt').read_text()
assert 'import android' not in rt, 'routing rules must stay pure (JVM-tested)'
assert 'not connected: nothing is sent' in rt, 'a missing saved MIDI OUT device is never replaced'
eh = (ROOT / C / 'audio_engine.h').read_text()
cb = eh[eh.index('struct OutputErrorCallback'):eh.index('std::atomic<int> preferredDeviceId_')]
assert 'start(' not in cb and 'openStream' not in cb, 'the Oboe error callback must not reopen the stream itself'
ae = (ROOT / C / 'audio_engine.cpp').read_text()
assert 'if (wantDevice > 0) builder.setDeviceId(wantDevice);' in ae and 'builder.setErrorCallback(&outputError_);' in ae, 'Oboe device selection on the real stream'
assert 'midiInputManager.e343Out.setMode(mode)' not in vm and 'e343ApplyEffective()' in vm, 'E343 profile only on a confirmed PSR-E343 MIDI OUT device'
assert 'fun connectRouting(' in mim and 'port.send(byteArrayOf((0xB0 or ch).toByte(), 123, 0), 0, 3)' in mim, 'old MIDI OUT device released before switching'
print('MIDI SONG GUARD PASS changed=' + ','.join(sorted(changed)))
# DIAGNOSTICS CLEANUP pins (experiment/diag-cleanup): the finished experiments are gone, their minimal behaviour is permanent,
# the sound path is untouched, and nothing reached the Style engine / CASM / P1 file.
for _gone in ('pa_diag_mode.h', 'pb01_probe.h', 'pb1a_drum_bind_cache.h', 'diag_minimal.h'):
    assert not (ROOT / C / _gone).exists(), 'CLEANUP: experiment header still present: ' + _gone
for _f in (ROOT / C).glob('*.[ch]*'):
    _t = _f.read_text(errors='ignore')
    assert not any(k in _t for k in ('pa_mode::', 'pb01::', 'pb1a::', 'diag_minimal::')), 'CLEANUP: experiment code left in ' + _f.name
for _f in (ROOT / 'app/src/main/java').rglob('*.kt'):
    _t = _f.read_text()
    assert not any(k in _t for k in ('Pb02', 'DiagMinimal', 'DiagUi', 'pbRole', 'nativePb', 'PaDiagnostic', 'LatencyAbOverlay(')), 'CLEANUP: experiment code left in ' + _f.name
_c = (ROOT / C / 'bassmidi_player.cpp').read_text()
_lap = _c[_c.index('void BassMidiPlayer::logAudioPath'):_c.index('void BassMidiPlayer::noteOn(')]
assert 'LOGI(' not in _lap and 'LOGE(' not in _lap and _lap.rstrip().endswith('if (d.summaryDue(now)) d.resetSummary();\n}'.rstrip()), 'CLEANUP: no log under the note lock (former P-A OPTIMIZED is permanent)'
_on = _c[_c.index('void BassMidiPlayer::noteOn('):_c.index('void BassMidiPlayer::noteOff(')]
assert 'const bool sent = send(channel, MIDI_EVENT_NOTE,' in _on, 'CLEANUP: NOTE ON dispatch unchanged'
_mb = _c[_c.index('void CALLBACK BassMidiPlayer::measuredBalanceTap'):_c.index('void BassMidiPlayer::clearMeasuredBalance')]
assert '    if(buffer)static_cast<MeasuredBalance*>(user)->ramp.process(static_cast<float*>(buffer),length/sizeof(float));' in _mb, 'CLEANUP: measured balance gain unchanged'
_bind = _c[_c.index('bool BassMidiPlayer::bindDrumAB('):_c.index('bool BassMidiPlayer::bindDrumManual(')]
assert 'auto& b=drumABBindings_[ch-8];b={};b.section=section;' in _bind, 'CLEANUP: drum AB binding always rebinds (former P-B1a OFF)'
_k = (ROOT / J / 'yamahaarranger/audio/PcmSessionControls.kt').read_text()
assert 'fun skip(): Boolean = true' in _k and 'object HotLogFilter' in _k, 'CLEANUP: per-note / HOT log lines never kept'
assert 'if (com.yourapp.yamahaarranger.audio.HotLogFilter.drop(msg)) return' in (ROOT / J / 'ui/MainViewModel.kt').read_text(), 'CLEANUP: DebugLog filter'
assert 'init { com.yourapp.yamahaarranger.arranger.DrumKitShadowRuntime.setEnabled(false) }' in (ROOT / J / 'ui/MainViewModel.kt').read_text(), 'CLEANUP: R2-2 shadow observe OFF at startup'
_g = (ROOT / 'app/build.gradle.kts').read_text()
assert 'arguments += listOf("-DYAMAHA_COMPATIBLE_PERCUSSION=ON") }' in _g and 'ROLE_PCM_METERS' not in _g, 'CLEANUP: device build keeps percussion lanes, drops the diagnostic PCM meters'
print('DIAGNOSTICS CLEANUP GUARD PASS')
# TRANSITION TAIL pins
_t = (ROOT / C / 'bassmidi_player.cpp').read_text()
_l = _t.splitlines()
assert all('keepVoiceTails_ = false;' in _l[i - 1] for i, x in enumerate(_l) if 'BASS_MIDI_FontFree(' in x and not x.strip().startswith('//')), 'TRANSITION: kept mappings are dropped before every FontFree'
for _f in ('void BassMidiPlayer::setChannelPreset(', 'bool BassMidiPlayer::bindDrumAB(', 'bool BassMidiPlayer::bindDrumManual('):
    _b2 = _t[_t.index(_f):]; assert _b2.index('DeferredLog deferredLog_;') < _b2.index('lock(mutex_'), 'TRANSITION: the deferred log scope is declared before the lock'
print('TRANSITION TAIL GUARD PASS')
