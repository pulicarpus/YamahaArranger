# DIAG MINIMAL TAHAP 1: VALIDASI AKHIR

- **Branch:** `experiment/diag-minimal` (dari `experiment/pb02-sched-split` @ `eb26e9f`).
- **Bukti:** host saja (mock BASS, rantai produksi RtRig, BASSMIDI Linux asli, Compose Desktop). **Tidak ada klaim timing Redmi Pad.**
- **Guard P1:** `StyleSequencer.kt` SHA-256 `240c4145bfaf315f2b0f5875cd47f7d8cea9d0d640dd5163d0eb2be8358614a2` **identik**. File FROZEN tidak tersentuh.

**Catatan pembangunan ulang:**
- Implementasi pertama (divalidasi 2026-11-13) hilang karena container diganti sebelum di-commit.
- Versi ini dibangun ulang dari catatan sesi dengan isi yang sama, lalu **seluruh validasi dijalankan ulang** di container baru.
- **Satu perubahan pada tes:** di G1b (akor cepat), asersi "set pitch per channel identik" diganti pemeriksaan yang tidak bergantung waktu. Alasannya ada di §4.

## 1. SDK BASS Linux (G3)

**Sumber resmi** (URL yang sama dengan workflow repo):
- `https://www.un4seen.com/files/bass24-linux.zip`
- `https://www.un4seen.com/files/bassmidi24-linux.zip`

**Lokasi:** diekstrak ke scratchpad sesi. **Tidak ada SDK atau binary di Git.**

| Item | Nilai |
|---|---|
| Arsitektur | x86_64 ELF 64-bit (= host) |
| Runtime | BASS **2.4.18.3**, BASSMIDI **2.4.16.0** |

| File | SHA-256 |
|---|---|
| `bass24-linux.zip` | `9bf723dbf750d665c14cfc099f96a056483dc35de6850d2df76af8b640435ca9` (unduhan 2026-11 dan 2026-12 identik) |
| `bassmidi24-linux.zip` | `a8dcd8edc886d8b7759fe85a99c77a30ebeeccebe6208cd531b34b9e6c9de872` (identik) |
| `bass.h` | `deb66f150ceada5370a13c9b96879105b9237f1bc5bf5f2f01b77eaecb524b78` |
| `bassmidi.h` | `6fede34e385adcac14f117566943fbc76c02b87433c6f88b1d97117311475eb9` |
| `libbass.so` | `bd0841d0c14f25065a16192be07c20b045e384199a86a00892cc3864474dbc51` |
| `libbassmidi.so` | `6ab325ca32aff9c77643c301d25b6e5ccd89ea9ad17e1bc62eef6c8497fa73e6` |

## 2. G3: PCM float dengan BASSMIDI asli

### Cara uji

- **Tes:** `tests/diag_minimal_real_bass_test.cpp` + `tools/test_diag_minimal_real_bass.py`.
- **Engine:** `BassMidiPlayer` produksi + BASSMIDI asli.
- **Mode:** setiap mode di proses baru:

| Mode | P-A | MINIMAL |
|---|---|---|
| `off` | LEGACY | OFF |
| `off-opt` | OPTIMIZED | OFF |
| `on` | OPTIMIZED | ON |
| `off` lagi | LEGACY | OFF (kontrol) |

- **Skenario:** measured balance aktif ch11–14 (DSP gain menulis PCM), role PCM meters, keyboard + drum + 6 part, Main → Fill → Main dengan pergantian voice dan request kit drum, swell CC11, panic.
- **Ukuran:** 315 392 float, 1852 event BASSMIDI.

### Hasil

| Varian | PCM SHA-256 (keempat mode) | Jejak event | Hasil |
|---|---|---|---|
| Flag debug (meters + headroom + percussion) | `5660989ebd27ae90e9143c52668809ee2d3686902f2c87f6ad5d5c9cd1cbc192` | `019146e6…3a7a29` | **BIT-IDENTIK** |
| Rilis | `5660989e…cbc192` (sama) | sama | **BIT-IDENTIK** |

- **Gate aktif saat `on`:** 86 baris AUDIO CC, 3696 blok tap, dan 616 callback headroom dilewati. Saat `off`: 0.
- **Uji mutasi** (dijalankan pada implementasi pertama dengan kode native yang sama byte demi byte): bila `ramp.process` di-gate, PCM berubah (`efdb9e1b…`). Tes G3 peka terhadap perubahan gain.
- **Status PCM: IDENTIK** antara MINIMAL OFF dan ON.

## 3. Tombol Inspector + uji UI

| Uji | Hasil |
|---|---|
| Compose Desktop `DiagMinimalToggleTest` | **2/2 PASS**: label dari state nyata; terkunci saat playing dan klik tidak sampai ke engine; state berubah di luar UI tampil `ON (INCONSISTENT)`; switch ditolak tetap menampilkan state nyata; terkunci saat export |
| Suite UI desktop lain | E343ExperimentPanel 4/4, RotaryDataKnob 8/8, SongPanel 11/11 (total **25/25**) |
| Mutasi "tidak dikunci saat playing" (implementasi pertama, sumber tombol sama) | tes gagal sesuai harapan |
| JVM `statusLabelReflectsRealState` | PASS |
| Kompilasi Android Inspector / ViewModel | belum (butuh build APK); dicek lewat pin guard |

**Lingkungan:** JDK 17 dipasang lewat apt di container; host `www.un4seen.com` dan `dl.google.com` diizinkan di lingkungan pribadi; JAR JVM yang di-pin diambil ulang dengan cek SHA-256 (`tests/fixtures/sff1_jvm_dependencies.json`).

## 4. G1–G9

| Gate | Hasil | Ringkasan |
|---|---|---|
| G1 rantai produksi (RtRig, ROSITA) | **PASS** 8/8, diulang 2× | **Transisi Main/Fill:** 626 event, 792 byte MIDI OUT, 26 panggilan voice / kit identik OFF / ON / OFF2. **Pb02 identity:** 316 / 457 identik. **Akor ½ bar:** voice / kit identik, NOTE ON/OFF seimbang, channel dan status MIDI OUT sama. |
| G2 identitas native (mock) | **PASS** | 4882 event identik; presence dan topologi DSP identik |
| G3 PCM BASSMIDI asli | **PASS** | §2 |
| G4 ROSITA kit change, gate ON | **PASS** | 25 / 14 / 11 / 284, identik |
| G5 gate efektif | **PASS** | AUDIO CC 148 → 0; headroom 1024 dilewati; baris HOT 531–589 → 0 |
| G6 OFF = sekarang | **PASS** | rtdiag default 52/52; P-A, P-B0.1, P-B1a, R23, latency_ab, rtdiag_native, r22_shadow lulus |
| G7 guard repo | **PASS** | ADDITIVE, FROZEN, P1, P-A / P-B0.1 / P-B1a / P-B0.2 / DIAG_MINIMAL + pin tombol |
| G8 sanitizer | **PASS** | ASan + UBSan, TSan |
| G9 kegagalan lama | lihat §5 | |

### Perubahan pada G1b (akor cepat)

Di container baru (lebih lambat), **kontrol OFF vs OFF2** (dua run sama-sama tanpa MINIMAL) menghasilkan set pitch berbeda. Artinya asersi itu mengukur timing waktu dinding, bukan MINIMAL. Asersi itu diganti dengan pemeriksaan yang tidak bergantung waktu:
- panggilan voice / kit identik dan berurutan sama;
- NOTE ON/OFF seimbang;
- channel yang berbunyi sama;
- status byte MIDI OUT sama.

Kesamaan set pitch tetap dicetak sebagai bukti. Di dua run validasi, OFF vs ON dan OFF vs OFF2 **sama**.

**Temuan sampingan (INFERRED):**
- Run OFF di host lambat menghasilkan lebih banyak event retarget: 728–856, sedangkan ON stabil 724.
- Penjelasan yang konsisten: overhead log menggeser kapan akor diterapkan relatif terhadap onset. Itu efek timing yang justru akan diukur di Redmi Pad, bukan perubahan logika musik.
- Uji transisi yang deterministik (G1a) tetap identik.

## 5. Kegagalan

**Tiga kegagalan lama** (penyebab sama seperti sebelumnya):

1. `test_voice_resolver`: `Unreviewed F12 file: …/StyleSequencer.kt`, **sama**.
2. `test_realtime_guard`: `Unapproved file changed: .github/workflows/…`, **sama**.
3. `test_r20_jvm`: `unresolved reference: DrumKitShadowRuntime`, **sama**.

Tidak ada kegagalan baru.

**Kegagalan baseline lain:**
- Pada validasi pertama, perbandingan penuh 106+ tool baseline vs perubahan tidak menemukan regresi.
- Semua kegagalan lain adalah guard historis (commit dasar lama), tool yang butuh argumen, dan guard F12 historis (`test_f12_pcm`, `test_pcm_headroom`, `test_f03_p1_native`), sama di kedua salinan.
- **Pada pembangunan ulang ini, perbandingan penuh tidak diulang.** Yang diulang adalah suite yang menyentuh area perubahan (§4 G6), guard, dan tiga kegagalan lama.

## 6. File berubah

| File | Isi |
|---|---|
| `app/src/main/cpp/diag_minimal.h` (baru) | flag native, counter, report |
| `app/src/main/cpp/bassmidi_player.cpp` | +14, penambahan saja |
| `app/src/main/cpp/audio_engine.cpp` | +9 |
| `app/src/main/cpp/native_lib.cpp` | +3 |
| `.../audio/NativeAudioBridge.kt` | +2 |
| `.../audio/AudioEngineManager.kt` | +5 |
| `.../audio/PcmSessionControls.kt` | +104 / −1 (`NoteLogTuning.skip`) |
| `.../ui/MainViewModel.kt` | +20 |
| `.../ui/DiagMinimalToggle.kt` (baru) | tombol sementara |
| `.../ui/Sf2StyleInspectorScreen.kt` | +6 |
| `tools/test_midi_song_guard.py` | entri ALLOWED + pin |
| `tools/ui_preview/build.gradle.kts` | +2 |
| Tes baru | `tests/diag_minimal_native_test.cpp`, `tests/diag_minimal_force_on.h`, `tests/diag_minimal_real_bass_test.cpp`, `tests/rtdiag/DiagMinimalTest.kt`, `tools/test_diag_minimal_native.py`, `tools/test_diag_minimal_real_bass.py`, `tools/ui_preview/src/test/kotlin/DiagMinimalToggleTest.kt` |
| Dokumen | `diagnostics/DIAGNOSTICS_MINIMAL_STAGE1.md`, laporan ini |

## 7. Risiko yang tersisa

1. **Bukti host ≠ perangkat.** SF2 Colombo, BASS Android, dan timing Redmi Pad belum diuji.
2. **Kompilasi Android** untuk call site Inspector / ViewModel baru terbukti saat build APK.
3. **Overhead Kotlin di file FROZEN tetap ada:** string `detail`, monitor `chordTrace` / `allow`, lambda, `dlog` dst13, log LEFT. Hasil B ≈ A tidak membuktikan overhead nol.
4. **R2-2 masih bisa diubah manual saat MINIMAL ON.** Tampil `ON (INCONSISTENT)` / `consistent=0`; buang run seperti itu.
5. **Perbandingan penuh seluruh tool** belum diulang pada pembangunan ulang (lihat §5).

## 8. GO / NO-GO

| Langkah | Status |
|---|---|
| Validasi host | **PASS** |
| Commit + push ke `experiment/diag-minimal` | **GO** (disetujui pengguna) |
| APK Redmi Pad | **menunggu persetujuan terpisah** |
| Default ON / merge / Tahap 2 (StyleSequencer) / M3–M4 | **NO-GO** |

## 9. Build APK pertama (CI run 50827406367): GAGAL, lalu diperbaiki

1. **Kompilasi Android gagal** (risiko 2 di §7 benar-benar terjadi). `DiagMinimalToggle.kt` ditulis dengan package `com.yourapp.ui`, padahal folder `ui/` memakai `com.yourapp.yamahaarranger.ui`.
   - Harness desktop tidak menangkapnya karena tesnya meng-import package yang sama-sama salah.
   - **Perbaikan:** package dibetulkan, import tes disesuaikan, dan guard kini mem-pin bahwa package tombol = package Inspector.
2. **Langkah "DEVICE ROUTING V1" gagal karena image runner baru** (`ubuntu-26.04`, libstdc++ lebih baru): mock `tests/mocks/oboe/Oboe.h` memakai `int32_t` tanpa `<cstdint>`.
   - File ini dan tesnya tidak diubah oleh DIAG MINIMAL; kerusakan ini akan menimpa branch lain juga.
   - **Perbaikan test-only:** satu baris `#include <cstdint>` di mock. Tidak ada kode aplikasi yang berubah.

**Setelah perbaikan (lokal):**
- guard PASS;
- `test_device_routing_native` PASS;
- UI desktop 25/25 PASS.

Kompilasi Android dibuktikan oleh run CI berikutnya.
