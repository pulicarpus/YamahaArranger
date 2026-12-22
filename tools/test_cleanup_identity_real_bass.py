#!/usr/bin/env python3
"""DIAGNOSTICS CLEANUP identity: real Linux BASS/BASSMIDI. Usage:
  test_cleanup_identity_real_bass.py /path/bass-sdk /path/bassmidi-sdk --out DIR [--reference-tree PATH]
Builds tests/cleanup_identity_real_bass_test.cpp against this tree (and, with --reference-tree, against that tree's
bassmidi_player sources) for the device-build flags of each tree and requires bit-identical PCM float + BASSMIDI event trace.
Without a reference it checks that two runs are identical (determinism). The SDK is never copied into the repository."""
import argparse, hashlib, shutil, subprocess
from pathlib import Path
ROOT = Path(__file__).resolve().parents[1]


def build_run(tree: Path, flags: list, bass: Path, midi: Path, out: Path, name: str) -> tuple:
    exe = out / name
    cmd = ['g++', '-std=c++17', '-O2', '-pthread', *flags]
    for p in (bass / 'c', midi / 'c', ROOT / 'tests/mocks', tree / 'app/src/main/cpp', ROOT / 'tests'): cmd += ['-I', str(p)]
    cmd += [str(ROOT / 'tests/cleanup_identity_real_bass_test.cpp'), str(tree / 'app/src/main/cpp/bassmidi_player.cpp')]
    for sdk in (bass, midi): cmd += ['-L', str(sdk / 'libs/x86_64'), '-Wl,-rpath,' + str(sdk / 'libs/x86_64')]
    cmd += ['-Wl,--wrap=BASS_MIDI_StreamEvent', '-Wl,--wrap=BASS_MIDI_StreamGetChannel', '-lbassmidi', '-lbass', '-o', str(exe)]
    subprocess.run(cmd, check=True, stderr=subprocess.DEVNULL)
    d = out / (name + '-run'); shutil.rmtree(d, ignore_errors=True); d.mkdir(parents=True)
    r = subprocess.run([str(exe), str(d)], text=True, capture_output=True)
    print(f'== {name}: rc={r.returncode} {r.stdout.strip()} {r.stderr.strip()[-200:]}')
    assert r.returncode == 0, name
    pcm, trace = (d / 'pcm.bin').read_bytes(), (d / 'midi.bin').read_bytes()
    print(f'   pcm sha256={hashlib.sha256(pcm).hexdigest()} trace sha256={hashlib.sha256(trace).hexdigest()} floats={len(pcm)//4}')
    return pcm, trace


def main():
    a = argparse.ArgumentParser(); a.add_argument('bass'); a.add_argument('bassmidi'); a.add_argument('--out', required=True); a.add_argument('--reference-tree')
    a = a.parse_args(); bass, midi, out = Path(a.bass).resolve(), Path(a.bassmidi).resolve(), Path(a.out).resolve(); out.mkdir(parents=True, exist_ok=True)
    new = build_run(ROOT, ['-DYAMAHA_COMPATIBLE_PERCUSSION=1'], bass, midi, out, 'new-devicebuild')
    if a.reference_tree:
        ref = Path(a.reference_tree).resolve()
        # the reference device build had the diagnostic PCM meters compiled in; both variants are compared
        for name, flags in (('ref-devicebuild-meters', ['-DYAMAHA_COMPATIBLE_PERCUSSION=1', '-DYAMAHA_ROLE_PCM_METERS=1']), ('ref-percussion-only', ['-DYAMAHA_COMPATIBLE_PERCUSSION=1'])):
            r = build_run(ref, flags, bass, midi, out, name)
            assert r[0] == new[0], f'PCM differs: {name} vs new'
            assert r[1] == new[1], f'BASSMIDI event trace differs: {name} vs new'
        print('CLEANUP IDENTITY: PCM float + BASSMIDI event trace bit-identical to the reference tree')
    else:
        again = build_run(ROOT, ['-DYAMAHA_COMPATIBLE_PERCUSSION=1'], bass, midi, out, 'new-again')
        assert again == new, 'not deterministic'
    print('CLEANUP IDENTITY REAL BASS: PASS')


if __name__ == '__main__':
    main()
