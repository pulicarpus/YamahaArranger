#!/usr/bin/env python3
"""DIAGNOSTICS_MINIMAL G3: real Linux BASS/BASSMIDI. Usage: test_diag_minimal_real_bass.py /path/bass-sdk /path/bassmidi-sdk --out DIR
Builds tests/diag_minimal_real_bass_test.cpp with the debug-build flags (role PCM meters + headroom + compatible percussion) and
with no flags (release-like), runs every mode in a fresh process (off, off-opt, on, off again as control) and requires the rendered
PCM float stream and the routed BASSMIDI event trace to be bit-identical. The SDK is never copied into the repository."""
import argparse, hashlib, subprocess
from pathlib import Path
ROOT = Path(__file__).resolve().parents[1]
VARIANTS = {'debugflags': ['-DYAMAHA_ROLE_PCM_METERS=1', '-DYAMAHA_COMPATIBLE_PERCUSSION=1'], 'release': []}


def main():
    a = argparse.ArgumentParser(); a.add_argument('bass'); a.add_argument('bassmidi'); a.add_argument('--out', required=True); a = a.parse_args()
    bass, midi, out = Path(a.bass).resolve(), Path(a.bassmidi).resolve(), Path(a.out).resolve(); out.mkdir(parents=True, exist_ok=True)
    for sdk, lib in ((bass, 'libbass.so'), (midi, 'libbassmidi.so')):
        print('SDK', lib, hashlib.sha256((sdk / 'libs/x86_64' / lib).read_bytes()).hexdigest())
    for variant, flags in VARIANTS.items():
        exe = out / f'diag-minimal-real-{variant}'
        cmd = ['g++', '-std=c++17', '-O2', '-pthread', *flags]
        for p in (bass / 'c', midi / 'c', ROOT / 'tests/mocks', ROOT / 'app/src/main/cpp', ROOT / 'tests'): cmd += ['-I', str(p)]
        cmd += [str(ROOT / 'tests/diag_minimal_real_bass_test.cpp'), str(ROOT / 'app/src/main/cpp/bassmidi_player.cpp')]
        for sdk in (bass, midi): cmd += ['-L', str(sdk / 'libs/x86_64'), '-Wl,-rpath,' + str(sdk / 'libs/x86_64')]
        cmd += ['-Wl,--wrap=BASS_MIDI_StreamEvent', '-Wl,--wrap=BASS_MIDI_StreamGetChannel', '-lbassmidi', '-lbass', '-o', str(exe)]
        subprocess.run(cmd, check=True, stderr=subprocess.DEVNULL)
        res = {}
        for mode in ('off', 'off-opt', 'on', 'off'):
            d = out / variant / (mode + ('-2' if mode in res else '')); d.mkdir(parents=True, exist_ok=True)
            r = subprocess.run([str(exe), str(d), mode], text=True, capture_output=True)
            (d / 'run.log').write_text(r.stdout + r.stderr); print(f'== {variant} {d.name}: rc={r.returncode} {r.stdout.strip()} {r.stderr.strip()[-200:]}')
            assert r.returncode == 0, f'{variant} {mode} failed'
            pcm, trace = (d / 'pcm.bin').read_bytes(), (d / 'midi.bin').read_bytes()
            res[d.name] = (pcm, trace)
            print(f'   pcm={len(pcm)} bytes sha256={hashlib.sha256(pcm).hexdigest()} midiTrace sha256={hashlib.sha256(trace).hexdigest()}')
        ref_pcm, ref_trace = res['off']
        for name, (pcm, trace) in res.items():
            if pcm != ref_pcm:
                i = next(k for k in range(0, min(len(pcm), len(ref_pcm)), 4) if pcm[k:k + 4] != ref_pcm[k:k + 4])
                raise SystemExit(f'G3 FAIL {variant}: PCM {name} differs from off at float index {i // 4}')
            assert trace == ref_trace, f'G3 FAIL {variant}: BASSMIDI event trace {name} differs from off'
        print(f'G3 {variant}: PCM float bit-identical across {", ".join(res)} ({len(ref_pcm) // 4} floats); event trace identical')
    print('DIAG MINIMAL REAL BASS: PASS')


if __name__ == '__main__':
    main()
