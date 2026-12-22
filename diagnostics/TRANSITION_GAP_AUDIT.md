# AUDIT JEDA TRANSISI (Main A → Fill → Main B) DAN PERBAIKANNYA

- **Branch:** `experiment/transition-tail` (dari `experiment/diag-cleanup` @ `0a27b21`). Tidak di-merge.
- **P1 / FROZEN:** §1–6 tanpa perubahan P1. §7 menambah 5 baris di `StyleSequencer.kt` dengan izin pengguna (SHA-256 baru `14ccf71b…`); file FROZEN lain tidak berubah.
- **Label:** DEVICE = report Redmi Pad 2026-12-22; HOST = tes di komputer; BELUM DIUJI = belum ada bukti.

## 1. Penyebab yang terbukti

### A. Ganti voice memotong not yang masih berbunyi (HOST, BASSMIDI asli 2.4.16.0)

Style meminta bank Yamaha seperti `0:112`. Bank itu tidak ada di SF2, sehingga voice dicapai lewat entri khusus channel di tabel font. Saat section berganti, entri lama diganti, dan `BASS_MIDI_StreamSetFonts` menghentikan semua not yang sampelnya tidak lagi ada di tabel (perilaku resmi, §4).

| Keadaan (RMS setelah ganti voice) | Tanpa ganti voice | Kode lama | Setelah perbaikan |
|---|---|---|---|
| Not ditahan (Fill → Main) | 0,0400 | **0** | 0,0400 |
| Ekor release (Main → Fill) | 0,0124 | **0** | 0,0124 (bit-identik) |

Voice section berikutnya dipasang setelah *event terakhir* Fill, bukan di garis birama. Di ROSITA itu 170 ms (Fill CC) dan 233 ms (Fill DD) sebelum Fill selesai (dihitung pada 110 BPM), sementara pad dan akor masih ditahan.

### B. Log ditulis sambil memegang lock synth (DEVICE + HOST)

- HOST: satu `setChannelPreset` = 17 baris log, semuanya saat lock dipegang (tes: 20 dari 20 baris untuk satu voice + satu kit).
- DEVICE: satu `applyFonts` 3,75 ms, tetapi `StreamSetFonts` sendiri hanya 0,53 ms.
- HOST, biaya log 0,29 ms per baris (**diturunkan** dari angka DEVICE di atas, bukan diukur langsung):

| Voice berganti | Callback audio terlambat paling lama, lama | Setelah perbaikan |
|---|---|---|
| 1 | rata-rata 5,2 ms, maks 6,6 | ≤ 0,1 ms |
| 3 | rata-rata 17,4 ms, maks 20,3 | ≤ 0,2 ms |
| 5 | rata-rata 31,1 ms, maks 36,3 | ≤ 0,1 ms |

Batas callback 5,33 ms; buffer output di tablet 10,7 ms.

### Kenapa hanya beberapa Style

Panggilan ganti preset setelah start, Main A → Fill → Main B → Fill → Main A (rantai produksi): ROSITA 6; HardRock2 dan EnglishWaltz2 hampir hanya pemasangan awal.

## 2. Perbaikan (native, penambahan baris saja)

1. `appendVoiceTails`: entri voice sebelumnya pada channel yang sama tetap di tabel (maks. 6 per channel), tidak pernah untuk tujuan yang sedang aktif. Dibuang sebelum setiap `FontFree` dan saat mode Drum AB berubah.
2. `DeferredLog`: baris log ganti voice / kit ditulis setelah lock dilepas.
3. `HotLogFilter`: baris per voice yang ramai tidak masuk DebugLog (tetap di logcat). `VOICE FINAL SELECT` / `VOICE RESOLVE` tetap ada.

## 3. Bukti

| Uji | Hasil |
|---|---|
| `tests/transition_tail_real_bass_test.cpp` | kode lama: 4 gagal; kode baru: lulus. Juga: voice baru bit-identik dengan player tanpa voice lama; tabel terbatas setelah 400 pergantian; reload SF2 membuang entri lama |
| ASan + UBSan tes yang sama | PASS |
| PCM skenario identitas (tanpa pemetaan khusus) | hash sama dengan sebelumnya (`5660989e…`) |
| Rantai produksi ROSITA / HardRock2 / EnglishWaltz2 | urutan not, MIDI OUT, voice identik (1443 / 1116 / 920 baris) |
| rtdiag 52/52, JVM 371/371, R22, R23, percussion, balance, drum map, song, routing | PASS |
| Kegagalan lama (`voice_resolver`, `realtime_guard`, `r20_jvm`) | sama, tidak bertambah |

## 4. Referensi

- BASSMIDI, `BASS_MIDI_StreamSetFonts`: not yang memakai sampel yang sama tetap berbunyi, "while other notes will be stopped during the configuration change". https://www.un4seen.com/doc/bassmidi/BASS_MIDI_StreamSetFonts.html
- Android (AOSP), *Avoid priority inversion*: menahan mutex yang dipakai thread audio menimbulkan glitch; memperbesar buffer hanya menyembunyikannya. https://source.android.com/docs/core/audio/avoiding_pi
- Wierzba & Bedesem, *Style Files – Introduction and Details* v2.1: SFF / SInt dijalankan ulang setiap pindah section. Hanya kutipan hasil pencarian; PDF-nya tidak bisa dibuka dari sini. https://wierzba.hier-im-netz.de/StyleFileDescription_v21.pdf

## 5. Yang masih tersisa

1. **Belum diuji di perangkat.** Semua bukti perbaikan dari HOST.
2. **Main → Fill: voice dipasang setelah garis birama lewat** (DEVICE: not pertama terlambat rata-rata 40 ms, maks 81 ms, pada setelan diagnostik lama). Perbaikan ini mengurangi biayanya, tetapi urutannya ada di `StyleSequencer.kt` (P1), jadi butuh izin.
3. **BELUM DIUJI, dari membaca kode P1:** program change di tengah section tidak memperbarui cache voice, sehingga section berikutnya bisa memakai voice yang salah. Ketiga Style yang tersedia tidak punya program change di tengah section.
4. Voice keyboard (RIGHT / LEFT) tidak memakai mekanisme ini; not yang ditahan saat voice keyboard diganti tetap terpotong.

## 6. Uji dengan paket Style PSR-910 (1355 file, tidak dimasukkan ke Git)

Alat: `tests/rtdiag/StyleLibraryTransitionTest.kt` (rantai produksi, synth tiruan; daftar TSV lewat `STYLE_LIB_LIST`). HOST saja.

**Koreksi §1.** Paket ini mengubah ukuran masalahnya:

| | Hasil |
|---|---|
| Style yang voice-nya berganti antar Main/Fill, jadi berisiko not terpotong (A) | 34 dari 1355 (survei file) |
| Style yang memasang ulang voice saat pindah section, jadi terkena log di dalam lock (B) | 63 dari 100 acak; 18 dari 100 memasang ≥ 2 sekaligus, paling banyak 6 |

P1 memasang ulang voice juga ketika hanya volume / pan / expression yang berubah.

**Not hilang:** 92 Style (52 dicurigai + 40 acak), ±55.500 not birama pertama. Selisih not hanya muncul sekali-sekali saat komputer sibuk (ChaChaCha1, BroadwayBallad1, PopBossa5) dan tidak terulang saat diulang. Five-Four3 (5/4) berselisih karena tes memakai 4/4.

**Dua bug baru di P1, terbukti di rantai produksi (20 dari 92 file, termasuk salinan ganda):**

1. *Voice salah.* Program Change di tengah section tidak memperbarui `appliedChannelStates`, sehingga section berikutnya mengira voice-nya sudah benar. Contoh: 70'sTVTheme1, OrchestralBolero1/2, OrchestralMarch1, VienneseWaltz3, EpicBallad.
2. *Suara terlalu pelan atau bisu.* CC11 terakhir section lama terbawa ke section yang tidak menulis CC11. Contoh: ChartPop (strings 127 → 0, bisu), Sci-fiMarch1/2 (127 → 37), 40'sBigBand1/2 (127 → 50). Semua 1355 file memuat GM System On di SInt, yang mengembalikan CC11 ke 127. Bahwa SInt dijalankan di setiap pindah section berasal dari kutipan di §4, belum diuji pada keyboard asli.

**Percobaan perbaikan di worktree sementara (TIDAK di-commit ke P1, menunggu izin):** 20 file → 0 pada daftar yang sama.

```diff
diff --git a/app/src/main/java/com/yourapp/yamahaarranger/arranger/StyleSequencer.kt b/app/src/main/java/com/yourapp/yamahaarranger/arranger/StyleSequencer.kt
index 9ce4fb9..efbf008 100644
--- a/app/src/main/java/com/yourapp/yamahaarranger/arranger/StyleSequencer.kt
+++ b/app/src/main/java/com/yourapp/yamahaarranger/arranger/StyleSequencer.kt
@@ -1037,4 +1037,5 @@ class StyleSequencer(private val audioEngine: AudioEngineManager, private val mi
             if (prog !in 0..127) return@forEach
             val state = mixerStates[destination]
+            state.expression = 127 // SInt GM System On
             sourcePart.events.filter { it.tick == 0 && it.isControlChange }.forEach { e ->
                 when (e.note) {
@@ -1427,5 +1428,8 @@ class StyleSequencer(private val audioEngine: AudioEngineManager, private val mi
                             (styleBank ushr 7).takeIf { s.part.events.any { e->e.channel==s.event.channel && e.tick<=s.tick && e.isControlChange && e.note==0 } },
                             (styleBank and 127).takeIf { s.part.events.any { e->e.channel==s.event.channel && e.tick<=s.tick && e.isControlChange && e.note==32 } },program,"DYNAMIC_PC")
-                        else audioEngine.setChannelProgram(destination, program, bank)
+                        else {
+                            audioEngine.setChannelProgram(destination, program, bank)
+                            appliedChannelStates[destination]?.let { appliedChannelStates[destination] = it.copy(program = program, bank = bank) }
+                        }
                         // R22_OBSERVE_DYNAMIC_BEGIN
                         if(drum && DrumKitShadowRuntime.active) DrumKitShadowRuntime.observe(section,destination,
```

## 7. Perbaikan P1 (diizinkan pengguna 2026-12-22)

`StyleSequencer.kt`: 5 baris ditambah, 0 dihapus.

1. Program Change di tengah section dicatat di `appliedChannelStates` (kecuali voice di-pin atau kit diatur Drum AB).
2. CC11 dimulai dari 127 saat voice section dipasang, sebelum CC11 milik section itu sendiri dibaca. Trim expression pengguna tetap berlaku.

Guard mengunci kelima baris secara harfiah, hash file baru, **dan** hash P1 lama setelah kelima baris dibuang. Uji mutasi: baris tambahan atau baris yang hilang ditolak.

| Uji (HOST) | Sebelum | Sesudah |
|---|---|---|
| `SectionStateResetTest` (Style sintetis) | voice 0 → 40, CC11 127 → 0 | 4/4 lulus |
| 92 file PSR-910 | 20 file berselisih | 0 |
| ROSITA / HardRock2 / EnglishWaltz2: not, MIDI OUT, voice | — | identik |
| JVM 371, rtdiag 52 | lulus | lulus |
| `FillNoteReleaseP1RtTest` ROSITA / HardRock2 | lulus | lulus tanpa beban; HardRock2 pernah gagal 2/5 (tes waktu) saat suite lain berjalan bersamaan |

**Biaya:** pemasangan voice setelah START pada 92 file naik dari 664 ke 759, karena section yang tadinya salah kini dipulihkan.

**Belum diuji di perangkat.** CC11 = 127 di setiap pindah section berdasar GM System On di SInt dan kutipan dokumen format Style, bukan pengukuran pada keyboard asli.
