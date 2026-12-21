<p align="center">
  <img src="app/src/main/res/drawable-nodpi/logo_mark.png" width="140" alt="Abipraya" /><br/>
  <img src="app/src/main/res/drawable-nodpi/logo_abipraya.png" width="220" alt="ABIPRAYA" />
</p>

<h1 align="center">ARD Recorder</h1>
<p align="center">Aplikasi perekam layar Android sederhana, ditulis dengan Kotlin.<br/>oleh <b>Abipraya Rekacipta Digital</b></p>

---

## ✨ Fitur
- Rekam layar HP dalam MP4 H.264, 30 fps
- Rekam suara mikrofon (bisa dinyalakan atau dimatikan)
- **Perekam audio** (suara mikrofon, format M4A/AAC): jeda/lanjut, indikator level suara, tetap merekam saat layar mati, bisa diputar, dibagikan, dan ikut diunggah ke Google Drive
- **Tema terang/gelap/ikuti sistem** dan **identitas pengguna** (nama, instansi) di Pengaturan; hasil pindaian bisa diberi **QR code** berisi nama dan instansi (plus keterangan teks kecil di pojok kanan bawah)
- **Suara internal**: Pengaturan > Sumber suara. Merekam suara game/aplikasi langsung dari sistem (AudioPlaybackCapture, Android 10+), bisa dicampur mikrofon. Game/aplikasi yang melarang perekaman audio tetap hening; suara panggilan tidak bisa direkam
- **Perkecil video** (converter): pilih video dari galeri, pilih kualitas 480p/720p/1080p, hasil H.264 lebih kecil disimpan sebagai file baru di `Movies/ARD Recorder`. Menampilkan perkiraan ukuran, progres, dan bisa dibatalkan
- **Daftar hasil rekaman**: tombol di halaman depan membuka daftar video, audio, teks, dan dokumen (buka, bagikan, hapus)
- **Pindai dokumen** (ML Kit Document Scanner): deteksi tepi otomatis, banyak halaman, simpan PDF (`Documents/ARD Recorder`) dan foto (`Pictures/ARD Recorder`), pilihan **kualitas** (Hemat/Standar/Tinggi), **gabungkan** halaman ke pindaian terakhir atau gabungkan beberapa PDF/foto jadi satu PDF, OCR teks opsional, bagikan, dan unggah ke Drive
- **Suara ke teks** saat merekam audio (Indonesia, English, atau bahasa HP): teks tampil langsung, bisa disalin, dibagikan, dan disimpan sebagai `.txt` di `Documents/ARD Recorder`. Ada mode **teks saja** tanpa file audio
- Pilihan kualitas: **720p, 1080p, 2K, 4K** (otomatis turun jika HP tidak mendukung)
- Pilihan orientasi rekaman: **otomatis**, **portrait**, atau **landscape**
- **Tombol rekam melayang** di atas aplikasi lain: ketuk untuk mulai atau berhenti, geser untuk memindahkan, tekan lama untuk menyembunyikan
- Mode **seluruh layar** (bawaan, semua aplikasi terekam) atau **satu aplikasi** (Android 14+, daftar aplikasi ditentukan sistem)
- Notifikasi dengan tombol **Berhenti**, jadi rekaman bisa dihentikan dari mana saja
- **Simpan otomatis ke Google Drive** (folder `ARD Recorder`), dengan pilihan hanya lewat Wi-Fi, percobaan ulang otomatis, dan opsi hapus salinan di HP setelah unggahan sukses
- Pilih lokasi simpan: **memori internal** atau **kartu SD** (jika terpasang). Video tersimpan di `Movies/ScreenRecorder` dan muncul di Galeri
- **Bagikan video** ke WhatsApp, Telegram, Drive, dan aplikasi lain
  - Ketuk ikon Bagikan: bagikan rekaman terakhir
  - Tekan lama ikon Bagikan: pilih video lain dari galeri
- Halaman depan ringkas: thumbnail rekaman terakhir (ketuk untuk memutar), ikon Pengaturan, Bagikan, Keluar, dan tombol Mulai Rekam
- Tampilan bertema hitam dan emas sesuai identitas Abipraya

## 🆓 Edisi Gratis dan 💎 Premium

Satu kode, dua edisi (product flavor `free` dan `premium`). Keduanya bisa terpasang bersamaan karena ID aplikasinya beda:

| | Gratis (`id.abipraya.ardrecorder.free`) | Premium (`id.abipraya.ardrecorder`) |
|---|---|---|
| Rekam layar | 720p dan 1080p | + 2K dan 4K |
| Rekam audio | maks 5 menit | tanpa batas |
| Suara ke teks | maks 2 menit | tanpa batas |
| Unggah otomatis Google Drive | terkunci | ya |
| Simpan ke kartu SD | terkunci | ya |
| Perkecil video | 720p saja, maks 3 menit | 480p/720p/1080p, tanpa batas |
| Suara internal (game) | – | ✓ (Android 10+) |
| Pindai dokumen | maks 5 halaman/pindai, kualitas Hemat/Standar | sampai 30 halaman, kualitas Tinggi |
| OCR, QR identitas, gabung dokumen | terkunci | ya |

Fitur terkunci menampilkan ajakan "Beli Premium" yang membuka link produk Anda.

**Sebelum menjual:** ganti `premiumUrl` di `app/build.gradle.kts` dengan link produk Premium di Lynk.

Build lokal: `./gradlew assembleFreeDebug` atau `./gradlew assemblePremiumDebug` (rilis: `assembleFreeRelease`, `assemblePremiumRelease`). `./gradlew assembleDebug` membangun keduanya.

### Tanda tangan rilis (disarankan untuk dijual)
Tanpa pengaturan di bawah, APK rilis ditandatangani kunci debug bawaan repo. Untuk kunci sendiri, tambahkan GitHub Secrets: `RELEASE_KEYSTORE_BASE64` (isi file .jks di-base64), `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD`. Simpan file .jks Anda baik-baik: kehilangan kunci berarti pembeli tidak bisa memperbarui aplikasi. Jika memakai Google Drive, daftarkan SHA-1 kunci rilis di Google Cloud Console.

## 🧰 Kebutuhan
- Android Studio Ladybug (2024.2) atau lebih baru
- JDK 17
- HP Android 10 (API 29) atau lebih baru

## 🚀 Menjalankan
```bash
git clone https://github.com/<username>/ARD-Recorder.git
cd ARD-Recorder
./gradlew assembleDebug
```
APK hasil build ada di `app/build/outputs/apk/debug/`.
Cara lain: buka folder proyek di Android Studio, lalu klik **Run ▶**.

## 🤖 Build otomatis (GitHub Actions)
Setiap kali ada push ke branch `main`, GitHub otomatis mem-build APK debug.
Unduh hasilnya dari tab **Actions**, buka build terbaru, lalu bagian **Artifacts** (`ARD-Recorder-debug`).

## ☁️ Mengaktifkan Google Drive (sekali saja)
Unggah ke Drive butuh OAuth Client milik kamu sendiri di Google Cloud:

1. Buka [Google Cloud Console](https://console.cloud.google.com/), buat project baru.
2. **APIs & Services > Library**, aktifkan **Google Drive API**.
3. **OAuth consent screen**: pilih *External*, isi nama aplikasi dan email. Tambahkan scope `.../auth/drive.file`.
   Klik **Publish app** supaya login tidak kedaluwarsa tiap 7 hari. Scope `drive.file` tidak perlu verifikasi Google.
   (Kalau tetap berstatus *Testing*, tambahkan akun Google kamu di **Test users**.)
4. **Credentials > Create credentials > OAuth client ID**, tipe **Android**:
   - Package name: `id.abipraya.ardrecorder`
   - SHA-1: `78:B9:9C:DC:B4:BB:13:5F:B8:9E:14:8C:06:D0:64:94:CF:D4:10:03`
     (dari `app/debug.keystore` di repo ini; sama untuk Android Studio dan GitHub Actions)
5. Pasang APK, nyalakan **Simpan otomatis ke Google Drive**, lalu pilih akun Google.

Aplikasi hanya meminta scope `drive.file`: hanya bisa melihat dan mengubah file yang dibuatnya sendiri, tidak bisa membaca isi Drive lainnya.

> `app/debug.keystore` adalah kunci *debug* standar (sandi `android`) dan memang sengaja ikut di repo.
> Untuk rilis ke Google Play, buat kunci rilis sendiri, simpan di luar repo, dan daftarkan SHA-1-nya sebagai OAuth client baru.

## 🗣️ Catatan suara ke teks
- Memakai pengenal suara bawaan Android (aplikasi Google), biasanya butuh **internet**. Suara dikirim ke layanan Google untuk diubah menjadi teks.
- **Audio + teks bersamaan** (Android 13+): satu mikrofon direkam ke M4A dan suaranya diteruskan ke pengenal suara lewat `EXTRA_AUDIO_SOURCE`. Belum semua pengenal suara menghormati opsi ini; bila tidak, aplikasi memberi pesan dan audio tetap tersimpan. Alternatifnya matikan **Simpan juga file audio** (mode teks saja). Di Android 12 ke bawah, keduanya sekaligus mungkin tidak jalan.
- **Tanda baca otomatis**: meminta pemformatan dari pengenal suara (Android 13+), lalu melengkapi dengan aturan sederhana (huruf kapital, titik, tanda tanya, koma sebelum "tetapi/namun"). Perintah suara: "koma", "tanda tanya", "tanda seru", "titik dua", "titik koma", "baris baru", "titik" (di akhir kalimat). Hasilnya heuristik, bukan sempurna.

## 🗂️ Struktur
```
app/src/main/java/id/abipraya/ardrecorder/
├── MainActivity.kt            # Halaman depan: thumbnail, Pengaturan/Bagikan/Keluar, Mulai Rekam
├── AudioRecorderActivity.kt   # Halaman perekam audio
├── CombinedRecorder.kt        # Satu mikrofon -> file M4A + pipa ke pengenal suara
├── Punctuator.kt              # Tanda baca otomatis untuk teks
├── PdfWriter.kt               # Penulis PDF dari halaman JPEG (kontrol kualitas)
├── RecordingsActivity.kt      # Daftar hasil (video/audio/teks/dokumen)
├── ThemeHelper.kt / ArdApp.kt # Tema terang/gelap
├── UserProfile.kt / QrStamp.kt # Identitas pengguna dan stempel QR di hasil pindai
├── ConvertActivity.kt         # Perkecil ukuran video (Media3 Transformer)
├── ScanActivity.kt            # Pindai dokumen (PDF/foto/OCR)
├── AudioRecordService.kt      # Foreground service perekam audio (MediaRecorder, M4A) + suara ke teks (SpeechRecognizer)
├── SettingsActivity.kt        # Pengaturan: suara, mode layar, tombol melayang, penyimpanan, Drive
├── ScreenRecordService.kt     # Foreground service: MediaProjection + MediaRecorder
├── FloatingButtonService.kt   # Tombol rekam/berhenti melayang (overlay)
├── StorageHelper.kt           # Daftar & pemilihan memori internal / kartu SD
├── DriveUploader.kt           # Unggah ke Google Drive (REST, resumable)
├── DriveUploadWorker.kt       # WorkManager: unggah di latar belakang + retry
└── ProjectionActivity.kt      # Activity transparan untuk dialog izin rekam
```

## 🔐 Izin yang digunakan
| Izin | Kegunaan |
|---|---|
| `RECORD_AUDIO` | Merekam suara mikrofon (rekaman layar dan perekam audio) |
| `POST_NOTIFICATIONS` | Menampilkan notifikasi saat merekam (Android 13+) |
| `FOREGROUND_SERVICE_MEDIA_PROJECTION` | Merekam layar di latar belakang |
| `FOREGROUND_SERVICE_MICROPHONE` | Merekam suara di latar belakang |
| `INTERNET` | Mengunggah video ke Google Drive |
| `SYSTEM_ALERT_WINDOW` | Menampilkan tombol melayang di atas aplikasi lain |
| `FOREGROUND_SERVICE_SPECIAL_USE` | Menjaga tombol melayang tetap aktif |

---
© Abipraya Rekacipta Digital

> **Catatan:** `Edition.UNLOCK_ALL = true` (di `Edition.kt`) membuka semua fitur Premium di edisi Gratis selama masa uji. Ubah ke `false` sebelum dijual.
