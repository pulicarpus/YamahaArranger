# PEMBERSIHAN DIAGNOSTIK (eksperimen selesai)

- **Branch:** `experiment/diag-cleanup` (dari `experiment/clean-ui`).
- **Keputusan pengguna:**
  - semua eksperimen yang sudah selesai **dihapus** (bukan disembunyikan);
  - SAVE LOG sederhana dan pengukur xrun dasar tetap ada;
  - StyleSequencer (P1) dan file FROZEN tidak disentuh.
- Rangkuman hasil semua eksperimen ada di `DIAGNOSTICS_SUMMARY_AND_CLEAN_UI.md`.

## 1. Yang dihapus

| Eksperimen / alat | Yang terjadi |
|---|---|
| **P-A** (mode log di bawah lock synth) | **OPTIMIZED jadi permanen.** Blok log LEGACY di `logAudioPath` (DRUM ZONE, NOTE ZONE audit, AUDIO PATH / LIVE / DRUM PATH / SUMMARY), baris AUDIO OFF, `pa_diag_mode.h`, dan JNI dihapus |
| **P-B0.1** (probe terarah) | `pb01_probe.h`, 6 Scope di jalur lock, JNI, dan hook Kotlin dihapus |
| **P-B1a** (cache bind kit) | dihapus; perilaku = OFF (rebind selalu, sama seperti default sebelumnya) |
| **P-B0.2** (pemecahan lateness) | `Pb02` / `Pb02Core` dan semua stamp dihapus |
| **DIAG MINIMAL** | saklar, header native, dan tombol dihapus; perilakunya permanen (lihat §2) |
| **Overlay LATENCY + LEAN** | `LatencyAbOverlay.kt` dan tombol LATENCY dihapus; log per not tidak pernah dibuat lagi |
| **RIGHT DIAG** | tombol dan tampilan dihapus. File `RightVoiceDiagOverlay.kt` FROZEN, jadi tetap ada tapi tidak dipanggil |
| **CHORD TEST** (baris tombol akor uji) | dihapus dari layar utama |
| **Tombol eksperimen Inspector** | P-A, P-B0.1, P-B1a, P-B0.2, DIAG MINIMAL, R2-2 SHADOW, DRUM KIT SHADOW, SHADOW DRUM RESOLVER, CAPTURE / END CHORD, SAVE CHORD, MARK PCM SESSION |
| **Log AUDIO CC / PROGRAM / per not** | dihapus (sebelumnya ditulis di bawah lock atau per not) |
| **Role PCM meters + headroom** | tidak lagi dikompilasi ke build perangkat (`-DYAMAHA_ROLE_PCM_METERS` dibuang dari build debug); kodenya tetap untuk tes host |
| **R2-2 Shadow observe** | dimatikan sejak start (`DrumKitShadowRuntime` FROZEN, jadi file tetap; `prepare` / `resolveAB` untuk bunyi Drum AB tidak berubah) |

## 2. Yang tetap

| Item | Keterangan |
|---|---|
| Layar utama | KEYBOARD, METRONOME, SETTINGS, CONNECT, MIDI OUT |
| Tab **UTILITY** | log engine + **SAVE ALL LOG** |
| Ikon **🔍 Inspector** | SAVE REPORT, RESET LATENCY, mode Drum AB (LEGACY / RESOLVED, fitur bunyi), SAVE PARTS / DRUM, metadata SF2, audisi, SAVE WAV, tab SF2 / STYLE / VOICES |
| Pengukur dasar | LatencyProbe dan `latency_probe` (lateness scheduler, durasi callback, overBudget, **xrun**: baris `DIAG_METRICS_NATIVE` / `DIAG_METRICS_KOTLIN` di SAVE REPORT) |
| DebugLog | baris per event / per akor (daftar HOT) dibuang (`HotLogFilter`); status, error, dan section tetap |
| `NoteLogTuning.skip()` | selalu `true`; API tetap karena ArrangerBrain (FROZEN) memanggilnya |

## 3. Bukti tidak ada perubahan bunyi

| Uji | Hasil |
|---|---|
| **PCM + event BASSMIDI asli** (`tests/cleanup_identity_real_bass_test.cpp`, SDK Linux resmi 2.4.18.3 / 2.4.16.0) | build perangkat baru vs kode sebelum pembersihan (dengan dan tanpa meter): **PCM float bit-identik** (315 392 float, SHA-256 `5660989e…cbc192`) dan jejak event identik (1852 event, `019146e6…3a7a29`) |
| **Rantai produksi RtRig** (`tests/rtdiag/CleanupIdentityDumpTest.kt`, ROSITA Main A → Fill → Main B → Fill → Main A) | 626 event NOTE, 792 byte MIDI OUT, 26 panggilan voice / kit: **SHA-256 identik** (`97fffe29…`) antara pohon lama dan baru, 2 run masing-masing |
| Guard P1 | `StyleSequencer.kt` SHA-256 `240c4145…` **identik**; file FROZEN tidak berubah |

## 4. Tes dan guard

**Tes eksperimen yang dihapus** (fiturnya hilang):
- `pa_mutex_ab`, `pb01_probe`, `pb1a_*`;
- `Pb02ClassifierTest`, `Pb02EventIdentityRtTest`;
- `DiagMinimalTest`, `diag_minimal_*`, `DiagMinimalToggleTest`;
- `RightLatencyAbTest` (overlay LEAN).

**Tes yang disesuaikan:**
- `RealtimeMidiStressTest`: biaya log diukur sekali (LEAN permanen);
- `ToolBarLayoutTest`: urutan tombol baru, overlay tidak digambar.

**Guard `test_midi_song_guard.py`:**
- pin P-A / P-B0.1 / P-B1a / P-B0.2 / DIAG_MINIMAL diganti pin **DIAGNOSTICS CLEANUP**: eksperimen benar-benar hilang, OPTIMIZED permanen, gain measured balance dan event NOTE ON tidak berubah, Drum AB selalu rebind, build perangkat tanpa meter;
- setiap baris yang dihapus dari file ADDITIVE / ViewModel / SxMainScreen **di-pin dengan SHA-256** (hanya penghapusan yang ditinjau yang lolos).

## 5. Hasil tes host setelah pembersihan

| Suite | Hasil |
|---|---|
| guard `test_midi_song_guard.py` (+ pin CLEANUP) | PASS |
| rtdiag default (rantai produksi, termasuk `RealtimeMidiStressTest`) | 52/52 OK |
| cpv jvm (termasuk `ToolBarLayoutTest`) | 371/371 OK |
| UI desktop (Compose) | PASS |
| R22 / R23 native: kode lama vs baru, PCM + event | PASS |
| `rtdiag_native`, `device_routing`, `latency_ab`, `song_native` | PASS |
| real BASS: `measured_balance`, `percussion`, `rtdiag_real`, `drum_map`, `song_xg` | PASS |
| identitas real BASS sebelum vs sesudah (§3) | PASS |

**Tes yang disesuaikan karena diagnostiknya dihapus:** `tests/native_resolver_test.cpp`.
- Ia memeriksa keberadaan baris log sampel (AUDIO PATH / LIVE / DRUM PATH / DRUM ZONE) dan audit zona per not, yang ditulis saat lock synth dipegang.
- Driver ini juga dijalankan R22 / R23 terhadap kode lama yang di-pin, jadi asersinya dibuat netral: setiap not tetap tepat satu NOTE ON, tanpa drop dan tanpa remap.
- Larangan log di bawah lock dijaga di guard.

**Tiga kegagalan lama** tetap sama, tidak bertambah:
- `test_voice_resolver`: hash F12 vs P1;
- `test_realtime_guard`: daftar file usang;
- `test_r20_jvm`: daftar source tanpa `DrumKitShadowRuntime`.
