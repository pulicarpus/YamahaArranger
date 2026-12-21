# DIAGNOSTICS_MINIMAL TAHAP 1: IMPLEMENTASI

- **Branch:** `experiment/diag-minimal`, dari `experiment/pb02-sched-split` @ `eb26e9f`.
- **Status:** eksperimen; default OFF; **tidak di-merge**.
- **Guard P1:** `StyleSequencer.kt` SHA-256 `240c4145bfaf315f2b0f5875cd47f7d8cea9d0d640dd5163d0eb2be8358614a2` identik.
- **FROZEN** (`arranger/`, `yamahaarranger/arranger/`, `style/`, `chord/`, router, parser): tidak tersentuh.
- **Hasil validasi:** `DIAG_MINIMAL_STAGE1_FINAL_VALIDATION.md`.

## 1. Saklar

| Item | Isi |
|---|---|
| Kotlin | `DiagMinimal` (`PcmSessionControls.kt`) |
| Native | `diag_minimal.h` |
| Default | OFF; **ditolak saat playing** |
| ON | P-A OPTIMIZED, P-B0.1 OFF, R2-2 shadow observe OFF, flag native ON (nilai lama disimpan) |
| OFF | memulihkan persis nilai yang disimpan |

**Tombol sementara** `DiagMinimalToggle` (`ui/DiagMinimalToggle.kt`):
- dipasang di baris Eksperimen Inspector;
- terkunci saat playing atau saat export berjalan;
- label dibaca dari state nyata: `OFF` / `ON` / `ON (INCONSISTENT)` / `OFF (NATIVE ON!)`.

`togglePbProbes` dan `togglePaDiagnosticMode` ditolak saat MINIMAL ON.

## 2. Gate (hanya observasi)

| ID | Lokasi | Dihentikan saat ON |
|---|---|---|
| M1 | `NoteLogTuning.skip()` | string log per not tidak dibangun (MIDI IN, AudioEngineManager, ArrangerBrain RIGHT IN) |
| M2 | `DebugLog.add` | 18 prefix HOT dipin, dibuang sebelum timestamp, lock, dan retensi (concat di pemanggil FROZEN tetap ada) |
| M2b | `AudioEngineManager.setChannelProgram` | 2 baris log per perubahan program tidak dibangun |
| M5 | `send()` native | baris `AUDIO CC` di bawah `mutex_` (pelacakan `cc7` / `cc11` tetap) |
| M7 | `rolePcmTap` | isi tap (stream dan DSP tetap terpasang) |
| M8 | `measuredBalanceTap` | hanya blok headroom; **`ramp.process` selalu jalan** |
| M9 | `render()` | observer headroom |
| M10 / M11 | lewat Port | shadow observe OFF (tanpa JNI), P-A OPTIMIZED, `pb01` OFF |

**Tidak diubah:**

| Item | Keterangan |
|---|---|
| M3 / M4 (ledger NOTE ON/OFF) | ditunda |
| M6 | tidak dibuat |
| Lainnya | channel stream, DSP attachment, gain, `resolveAB` / `prepare`, controller, event BASSMIDI, `requestedBank` / `Pc`, percussion lanes, LatencyProbe, Pb02, ID event |

## 3. Metrik A/B/A (SAVE REPORT)

| Baris report | Isi |
|---|---|
| `DIAG_METRICS_KOTLIN` | scheduler lateness (wake / dispatch), transisi Main/Fill (request → boundary, voice apply, boundary → not pertama, lateness not pertama), retarget akor (durasi, tombol terakhir → selesai) |
| `DIAG_METRICS_NATIVE` | callbacks, overBudget, over80pct, xrunsSinceReset |
| `DIAG_MINIMAL ...` / `DIAG_MINIMAL_NATIVE ...` | status gate dan counter |
