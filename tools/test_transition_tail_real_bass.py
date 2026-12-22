#!/usr/bin/env python3
"""Section transition, real Linux BASS/BASSMIDI: voice changes never cut sounding notes and never log under the synth mutex.
Usage: test_transition_tail_real_bass.py /path/bass-sdk /path/bassmidi-sdk --out DIR [--tree PATH]   (--tree: test another source tree)"""
import argparse, subprocess
from pathlib import Path
ROOT = Path(__file__).resolve().parents[1]
p = argparse.ArgumentParser(); p.add_argument('bass'); p.add_argument('bassmidi'); p.add_argument('--out', required=True); p.add_argument('--tree', default=str(ROOT)); a = p.parse_args()
bass, midi, out, tree = (Path(x).resolve() for x in (a.bass, a.bassmidi, a.out, a.tree)); out.mkdir(parents=True, exist_ok=True)
cmd = ['g++', '-std=c++17', '-O2', '-pthread', '-DYAMAHA_COMPATIBLE_PERCUSSION=1', '-DLOCK_PROBE=1']
for d in (ROOT / 'tests/lockprobe', bass / 'c', midi / 'c', ROOT / 'tests/mocks', tree / 'app/src/main/cpp', ROOT / 'tests'): cmd += ['-I', str(d)]
cmd += [str(ROOT / 'tests/transition_tail_real_bass_test.cpp'), str(tree / 'app/src/main/cpp/bassmidi_player.cpp')]
for sdk in (bass, midi): cmd += ['-L', str(sdk / 'libs/x86_64'), '-Wl,-rpath,' + str(sdk / 'libs/x86_64')]
exe = out / 'transition-tail'
subprocess.run(cmd + ['-Wl,--wrap=BASS_MIDI_StreamEvent', '-Wl,--wrap=BASS_MIDI_StreamGetChannel', '-lbassmidi', '-lbass', '-o', str(exe)], check=True)
r = subprocess.run([str(exe), str(out)], text=True, capture_output=True); print(r.stdout, r.stderr[-400:], end=''); raise SystemExit(r.returncode)
