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
           'tests/diag_minimal_real_bass_test.cpp', 'tests/rtdiag/DiagMinimalTest.kt'}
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
P1_FILE_SHA256 = '240c4145bfaf315f2b0f5875cd47f7d8cea9d0d640dd5163d0eb2be8358614a2'
P1_BLOCK_SHA256 = '420be0459a22253116976a22dc6f040ad2e0b5bf09575aff043fdd8fb91d5f10'
assert not git('diff', BASE, '--', *FROZEN, ':(exclude)' + P1_FILE).strip(), 'Style engine / CASM / style parser / router / E343 / DATA CONTROL changed'
_p1 = [l for l in git('diff', '-U0', BASE, '--', P1_FILE).splitlines() if l[:1] in '+-' and not l.startswith(('+++', '---'))]
if _p1:
    import hashlib
    assert not [l for l in _p1 if l.startswith('-')], 'P1: StyleSequencer.kt may only gain the P1 block (a line was removed)'
    _added = '\n'.join(l[1:].strip() for l in _p1)
    assert len(_p1) == 11 and hashlib.sha256(_added.encode()).hexdigest() == P1_BLOCK_SHA256, 'P1: StyleSequencer.kt delta is not the reviewed P1 block'
    assert hashlib.sha256((ROOT / P1_FILE).read_bytes()).hexdigest() == P1_FILE_SHA256, 'P1: StyleSequencer.kt differs from the reviewed P1 file'
def removed(f): return [l[1:].strip() for l in git('diff', '-U0', BASE, '--', f).splitlines() if l.startswith('-') and not l.startswith('---')]
AEM_ALLOWED = ['fun allNotesOff() { DebugLog.traceAudio("ALL_NOTES_OFF"); bridge.nativeAllNotesOff() }']   # V1C: + noteTap?.allStopped()
# E343 AUTO: the two router calls now go through e343Out (ORIGINAL returns its input unchanged)
MIM_ALLOWED = ['fun setMixerControllers(channel: Int, pairs: IntArray) = mixerOutput.update(channel, pairs)', 'mixerOutput.program(channel, program, bankMsb, bankLsb)']
for f in ADDITIVE:
    r = [x for x in removed(f) if not (f.endswith('AudioEngineManager.kt') and x in AEM_ALLOWED) and not (f.endswith('MidiInputManager.kt') and x in MIM_ALLOWED)]
    assert not r, f + ': only additions allowed, removed ' + (r[0][:100] if r else '')
VM_ALLOWED = {'fun onStartStop() = arrangerBrain.startStop()',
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
assert set(vm_removed) <= VM_ALLOWED, vm_removed
SX_BAR = [x for x in removed(J + 'ui/SxMainScreen.kt') if x.startswith('@Composable private fun SxMidiBar(')]
SX_SETTINGS = 'Spacer(Modifier.width(4.dp)); SxToolButton("SETTINGS", DeviceRoutingHost.visible, height, compact, DeviceRoutingHost::toggle); Spacer(Modifier.width(8.dp));'
if SX_BAR:   # DEVICE ROUTING V1: the bar line may only gain the SETTINGS button
    sx = (ROOT / J / 'ui/SxMainScreen.kt').read_text()
    assert SX_BAR[0].replace('Spacer(Modifier.width(8.dp));', SX_SETTINGS, 1) in sx, 'SxMidiBar changed beyond the SETTINGS button'
assert sorted(x for x in removed(J + 'ui/SxMainScreen.kt') if x not in SX_BAR) in ([], sorted(['onInspector: () -> Unit', 'onInspector = onOpenInspector'])), removed(J + 'ui/SxMainScreen.kt')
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
# P-A experiment pins: the mode gates diagnostics only (two call sites, after the BASSMIDI event), never the scheduler / router / CASM.
_pa = (ROOT / C / 'bassmidi_player.cpp').read_text()
assert _pa.count('pa_mode::optimized()') == 2, 'P-A: OPTIMIZED may gate only logAudioPath and the AUDIO OFF line'
_lap = _pa[_pa.index('void BassMidiPlayer::logAudioPath'):_pa.index('void BassMidiPlayer::noteOn(')]
assert _lap.index('pa_mode::optimized()') > _lap.index('++presence.attempts'), 'P-A: counters stay before the OPTIMIZED return'
_on = _pa[_pa.index('void BassMidiPlayer::noteOn('):_pa.index('void BassMidiPlayer::noteOff(')]
assert 'pa_mode::optimized' not in _on and 'const bool sent = send(channel, MIDI_EVENT_NOTE,' in _on, 'P-A: NOTE ON dispatch is mode-independent'
for _d in (J + 'yamahaarranger/arranger', J + 'arranger', J + 'midi'):
    for _f in (ROOT / _d).rglob('*.kt'):
        assert 'PaDiagnostic' not in _f.read_text() and 'pa_mode' not in _f.read_text(), 'P-A must not reach ' + str(_f)
print('P-A GUARD PASS')
# P-B0.1 pins: probes are observer-only. Every Scope is declared before its lock and closed after it; no probe in the Kotlin engine dirs.
_pb = (ROOT / C / 'bassmidi_player.cpp').read_text()
assert _pb.count('pb01::Scope pbScope_(') == 6 and _pb.count('pbScope_.locked();') == 6, 'P-B0.1: exactly the six reviewed lock sites'
assert _pb.count('pb01::FontsTimer pbFonts_;') == 1 and _pb.count('pb01::setFontsDone(') == 1, 'P-B0.1: one applyFonts timer, one SetFonts stamp'
for _d in (J + 'yamahaarranger/arranger', J + 'arranger', J + 'midi'):
    for _f in (ROOT / _d).rglob('*.kt'):
        assert 'pb01' not in _f.read_text() and 'pbRole' not in _f.read_text(), 'P-B0.1 must not reach ' + str(_f)
print('P-B0.1 GUARD PASS')
# P-B1a pins: the cache only short-circuits bindDrumAB on an identical, verified binding with exact live readback; default OFF.
_b = (ROOT / C / 'bassmidi_player.cpp').read_text()
_bind = _b[_b.index('bool BassMidiPlayer::bindDrumAB('):_b.index('bool BassMidiPlayer::bindDrumManual(')]
assert _b.count('pb1a::on()') == 1 and 'pb1a::on()' in _bind, 'P-B1a: the flag is read only inside bindDrumAB'
assert '!pb1a::tableStale.load(std::memory_order_relaxed) && prev.verified && prev.font && !pdta.empty() && prev.pdta==pdta && prev.rawBank==bank && prev.pc==pc' in _bind and 'live.preset==pc' in _bind, 'P-B1a: skip guard unchanged'
assert 'inline std::atomic<int> mode{0};' in (ROOT / C / 'pb1a_drum_bind_cache.h').read_text(), 'P-B1a: default OFF'
print('P-B1a GUARD PASS')
# P-B0.2 pins: observer-only, default OFF, never reaches the Style engine / CASM / P1 file.
_p2 = (ROOT / J / 'yamahaarranger/audio/PcmSessionControls.kt').read_text()
assert 'object Pb02 {\n    @Volatile var enabled = false; private set' in _p2, 'P-B0.2: default OFF'
for _d in (J + 'yamahaarranger/arranger', J + 'arranger', J + 'style', J + 'yamahaarranger/style'):
    for _f in (ROOT / _d).rglob('*.kt'):
        assert 'Pb02' not in _f.read_text(), 'P-B0.2 must not reach ' + str(_f)
print('P-B0.2 GUARD PASS')
# DIAGNOSTICS_MINIMAL pins: observer-only gates at the reviewed sites; default OFF; never the ledger, a BASSMIDI event, a stream/DSP
# creation, measured balance gain, resolveAB/prepare or any FROZEN file.
_dm = (ROOT / C / 'bassmidi_player.cpp').read_text()
assert 'inline std::atomic<int> on{0};' in (ROOT / C / 'diag_minimal.h').read_text(), 'DIAG_MINIMAL: native default OFF'
assert _dm.count('diag_minimal::') == 8 and _dm.count('dmHeadroom_') == 5, 'DIAG_MINIMAL: exactly the reviewed native gate sites (send CC log 2, render headroom 2 + 3 dmHeadroom_ blocks, role tap 2, measured balance headroom 2)'
_send = _dm[_dm.index('bool BassMidiPlayer::send('):_dm.index('void BassMidiPlayer::logAudioPath')]
assert _send.index('const bool sent = BASS_MIDI_StreamEvent(') < _send.index('diag_minimal::') and 'if (diag_minimal::active()) diag_minimal::skippedCcLog(); else' in _send, 'DIAG_MINIMAL: send() gates only the AUDIO CC line after the event'
_lap2 = _dm[_dm.index('void BassMidiPlayer::logAudioPath'):_dm.index('void BassMidiPlayer::noteOff(')]
assert 'diag_minimal' not in _lap2, 'DIAG_MINIMAL: the audio_path NOTE ON/OFF ledger is not gated (M3/M4 deferred)'
_mb = _dm[_dm.index('void CALLBACK BassMidiPlayer::measuredBalanceTap'):_dm.index('void BassMidiPlayer::clearMeasuredBalance')]
_ramp = '    if(buffer)static_cast<MeasuredBalance*>(user)->ramp.process(static_cast<float*>(buffer),length/sizeof(float));'
assert _ramp in _mb and 'diag_minimal' not in _mb.split(_ramp)[0].splitlines()[-1], 'DIAG_MINIMAL: measured balance gain (ramp.process) is never gated'
_rm = _dm[_dm.index('void BassMidiPlayer::updateRolePcmMeter'):_dm.index('void BassMidiPlayer::observeRolePcmNote')]
assert 'diag_minimal' not in _rm, 'DIAG_MINIMAL: role meter stream / DSP attachment unchanged'
_dmk = (ROOT / J / 'yamahaarranger/audio/PcmSessionControls.kt').read_text()
assert 'object DiagMinimal {\n    @Volatile var on = false' in _dmk and 'if (port.playing()) { refusals.incrementAndGet(); return false }' in _dmk, 'DIAG_MINIMAL: default OFF, refused while playing'
for _d in (J + 'yamahaarranger/arranger', J + 'arranger', J + 'style', J + 'yamahaarranger/style', J + 'chord'):
    for _f in (ROOT / _d).rglob('*.kt'):
        assert 'DiagMinimal' not in _f.read_text() and 'diag_minimal' not in _f.read_text(), 'DIAG_MINIMAL must not reach ' + str(_f)
_tg = (ROOT / J / 'ui/DiagMinimalToggle.kt').read_text()
assert 'OutlinedButton(enabled = !busy && !playing,' in _tg and 'label = status()' in _tg, 'DIAG_MINIMAL button: locked while playing, label read back from the real state'
_ins = (ROOT / J / 'ui/Sf2StyleInspectorScreen.kt').read_text()
assert _tg.splitlines()[0] == _ins.splitlines()[0], 'DIAG_MINIMAL button: same Kotlin package as the Inspector (the desktop harness cannot see this; the Android build can)'
assert _ins.count('DiagMinimalToggle(') == 1 and 'DiagMinimalToggle(playing = state.isPlaying, busy = exportBusy, status = viewModel::diagMinimalLabel, toggle = viewModel::toggleDiagMinimal,' in _ins, 'DIAG_MINIMAL button: one Inspector call site wired to the ViewModel'
# CLEAN UI (experiment/clean-ui): one switch hides the diagnostic entry points and makes DIAG MINIMAL the startup state.
assert 'const val VISIBLE = false' in _tg and 'val HIDDEN_TOOLS = setOf("LATENCY", "RIGHT DIAG")' in _tg and 'const val HIDDEN_TAB = "UTILITY"' in _tg, 'CLEAN UI: switch and hidden set pinned'
_sx = (ROOT / J / 'ui/SxMainScreen.kt').read_text()
assert _sx.count('DiagUi.') == 5 and 'if (!DiagUi.VISIBLE && label in DiagUi.HIDDEN_TOOLS) return' in _sx and 'if (DiagUi.VISIBLE) { // CLEAN UI: Inspector icon hidden' in _sx, 'CLEAN UI: only the reviewed hide sites in SxMainScreen'
_vm2 = (ROOT / J / 'ui/MainViewModel.kt').read_text()
assert _vm2.count('init { if (!DiagUi.VISIBLE) setDiagMinimal(true) }') == 1, 'CLEAN UI: DIAG MINIMAL at startup only through the reviewed switch'
print('DIAG_MINIMAL GUARD PASS')
