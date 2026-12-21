#!/usr/bin/env python3
"""DIAGNOSTICS_MINIMAL Stage 1 on the host (production BassMidiPlayer + mock BASS). HOST evidence only.
G2/G5/G3a: tests/diag_minimal_native_test.cpp built plain, with the debug-build flags (compatible percussion + role PCM meters
+ headroom), with ASan+UBSan and with TSan.
G4: the unchanged ROSITA kit-change test (tests/pb1a_kit_change_test.cpp) built twice, normal and with the native gates forced ON
(tests/diag_minimal_force_on.h); its event/binding summary lines must be identical."""
import argparse, subprocess, sys, tempfile
from pathlib import Path
ROOT = Path(__file__).resolve().parents[1]
DEBUG = ['-DYAMAHA_COMPATIBLE_PERCUSSION=1', '-DYAMAHA_ROLE_PCM_METERS=1', '-DYAMAHA_PCM_HEADROOM=1']


def run_native(out: Path, name: str, extra: list) -> None:
    exe = out / name
    subprocess.run(['g++', '-std=c++17', '-Wall', '-Wextra', '-pthread', *extra, '-Itests/mocks', '-Iapp/src/main/cpp', '-Itests',
                    'tests/diag_minimal_native_test.cpp', 'app/src/main/cpp/bassmidi_player.cpp', '-o', str(exe)], cwd=ROOT, check=True)
    with tempfile.TemporaryDirectory() as d:
        r = subprocess.run([str(exe), d], cwd=ROOT, text=True, capture_output=True)
    text = r.stdout + r.stderr; (out / f'{name}.log').write_text(text); print(f'== {name}\n{text[-700:]}', end='')
    assert r.returncode == 0 and 'DIAG MINIMAL NATIVE PASS' in r.stdout, f'{name} failed'


def kit_change(out: Path, r23: Path, forced: bool) -> list:
    name = 'pb1a_kit_change' + ('-minimal' if forced else '-normal')
    exe = out / name
    flags = DEBUG + ['-I' + str(r23 / 'mocks'), '-Iapp/src/main/cpp', '-Itests'] + (['-include', 'tests/diag_minimal_force_on.h'] if forced else [])
    subprocess.run(['g++', '-std=c++17', '-pthread', '-O2', *flags, 'tests/pb1a_kit_change_test.cpp', 'app/src/main/cpp/bassmidi_player.cpp', '-o', str(exe)], cwd=ROOT, check=True)
    r = subprocess.run([str(exe), str(r23 / 'golden-fixtures')], cwd=ROOT, text=True, capture_output=True)
    text = r.stdout + r.stderr; (out / f'{name}.log').write_text(text); print(f'== {name}\n{text[-500:]}', end='')
    assert r.returncode == 0 and 'PB1A KIT CHANGE PASS' in r.stdout, f'{name} failed'
    return [l for l in r.stdout.splitlines() if l.strip()]


def main():
    a = argparse.ArgumentParser(); a.add_argument('--out', required=True)
    out = Path(a.parse_args().out).resolve(); out.mkdir(parents=True, exist_ok=True)
    run_native(out, 'diag-minimal', ['-O2'])
    run_native(out, 'diag-minimal-debugflags', ['-O2', *DEBUG])
    run_native(out, 'diag-minimal-asan', ['-O1', '-g', '-fno-omit-frame-pointer', '-fsanitize=address,undefined', '-fno-sanitize-recover=undefined', *DEBUG])
    run_native(out, 'diag-minimal-tsan', ['-O1', '-g', '-fsanitize=thread', *DEBUG])
    r23 = out / 'r23'
    subprocess.run([sys.executable, str(ROOT / 'tools/test_r23_native.py'), '--out', str(r23)], cwd=ROOT, check=True, stdout=subprocess.DEVNULL)
    normal, minimal = kit_change(out, r23, False), kit_change(out, r23, True)
    if normal != minimal:
        for x, y in zip(normal, minimal):
            if x != y: print('NORMAL : ' + x + '\nMINIMAL: ' + y)
    assert normal == minimal, 'G4: ROSITA kit-change output differs with the native gates ON'
    print('DIAG MINIMAL NATIVE HOST: PASS (plain + debug flags + ASan/UBSan + TSan; G4 ROSITA kit change identical with gates ON)')


if __name__ == '__main__':
    main()
