# BacaBuku TTS 📖🔊

**Aplikasi Android ringan untuk membaca buku PDF dengan suara (Text-to-Speech) secara offline.**

Menggunakan **TTS bawaan Android** → ukuran APK kecil, tanpa model AI yang berat.  
Bisa berjalan di **background**, dan yang paling penting: **otomatis melewati header & footer** setiap halaman supaya hanya isi buku yang dibacakan.

## Fitur Utama

| Fitur | Keterangan |
|-------|------------|
| 📄 Support PDF + TXT | PdfBox untuk PDF teks, ML Kit OCR untuk PDF scanned |
| 🔍 OCR otomatis | Kalau text layer kosong → render halaman + OCR on-device |
| 🔇 Skip Header/Footer | Deteksi otomatis teks yang berulang di atas/bawah halaman |
| 🔊 TTS Bawaan | Android TextToSpeech (suara sistem, bisa diganti di Settings) |
| 📱 Background | Foreground Service + notifikasi kontrol play/pause/stop |
| 📚 Riwayat baca | Hasil ekstraksi/OCR dan posisi terakhir disimpan lokal untuk melanjutkan bacaan |
| ⚡ Ringan | Offline, tanpa internet, minSdk 26 |
| 🎛️ Kecepatan | Slider 0.5x – 2.0x |
| 📚 Share/Open | Bisa dibuka dari file manager atau aplikasi lain |

## Screenshots (konsep)

```
┌─────────────────────────┐
│  BacaBuku TTS      🔊   │
├─────────────────────────┤
│ [ Pilih PDF ]           │
│ novel.pdf               │
│ Siap • 142 halaman      │
│                         │
│ ☑ Lewati header & footer│
│ Kecepatan: 1.2x  ────●──│
│                         │
│    ⏮   ⏯   ⏭   ⏹     │
│      Hal 23 / 142       │
│ ┌─────────────────────┐ │
│ │ Isi halaman saat    │ │
│ │ ini ditampilkan...  │ │
│ └─────────────────────┘ │
└─────────────────────────┘
```

## Cara Build

### Prasyarat
- Android Studio Ladybug (2024.2+) atau lebih baru
- JDK 17
- Android SDK 35

### Langkah

```bash
git clone https://github.com/YOUR_USERNAME/BacaBukuTTS.git
cd BacaBukuTTS

# Generate gradle wrapper (jika belum ada)
gradle wrapper --gradle-version 8.9

# Build debug APK
./gradlew assembleDebug

# APK ada di:
# app/build/outputs/apk/debug/app-debug.apk
```

Atau buka langsung di Android Studio → Sync → Run.

## Struktur Project

```
BacaBukuTTS/
├── app/
│   └── src/main/java/com/bacabuku/tts/
│       ├── MainActivity.kt          # UI Compose
│       ├── data/ReaderViewModel.kt  # State management
│       ├── pdf/PdfTextExtractor.kt  # Ekstraksi + skip header/footer
│       ├── tts/TtsManager.kt        # Wrapper TextToSpeech
│       └── service/TtsReaderService.kt  # Background foreground service
├── .github/workflows/android.yml    # CI build
└── README.md
```

## Cara Kerja Skip Header/Footer

1. Setiap halaman dipecah menjadi baris-baris teks.
2. Baris pertama & kedua (kandidat header) + baris terakhir & kedua terakhir (kandidat footer) dikumpulkan dari semua halaman.
3. Baris yang muncul di ≥ 35% halaman dianggap header/footer berulang.
4. Nomor halaman murni juga dibuang.
5. Hanya body yang dibacakan.

Heuristik ini cukup efektif untuk novel, laporan, dan kebanyakan e-book.

## Pengaturan Suara TTS

Aplikasi memakai engine TTS yang terpasang di perangkat.

- Buka **Settings → Accessibility → Text-to-speech** (atau lewat tombol 🔊 di app)
- Download voice pack yang bagus (Google TTS biasanya paling natural)
- Pilih bahasa Indonesia / English sesuai buku

## Izin

- `FOREGROUND_SERVICE` + `MEDIA_PLAYBACK` → supaya bisa baca saat layar mati
- `POST_NOTIFICATIONS` → kontrol dari notifikasi
- Tidak ada akses internet, kamera, lokasi, dll.

## Roadmap (opsional)

- [ ] Support EPUB & TXT
- [x] Riwayat buku, hasil OCR tersimpan, dan progress per buku
- [ ] Sleep timer
- [ ] Highlight kalimat yang sedang dibaca
- [ ] Export ke audio file (opsional, butuh engine yang support)

## Lisensi

MIT License – bebas dipakai, dimodifikasi, dan didistribusikan.

---

**Gas baca buku tanpa pegal mata!** 📚  
Dibuat dengan Kotlin + Jetpack Compose + Android TTS bawaan.
