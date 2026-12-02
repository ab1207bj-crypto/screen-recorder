<p align="center">
  <img src="app/src/main/res/drawable-nodpi/logo_ard.png" width="320" alt="Abipraya Rekacipta Digital" />
</p>

<h1 align="center">ARD Recorder</h1>
<p align="center">Aplikasi perekam layar Android sederhana, ditulis dengan Kotlin.<br/>oleh <b>Abipraya Rekacipta Digital</b></p>

---

## ✨ Fitur
- Rekam layar HP dalam format MP4 (H.264, 30 fps)
- Rekam suara mikrofon (bisa dinyalakan atau dimatikan)
- **Tombol rekam melayang** di atas aplikasi lain: ketuk untuk mulai atau berhenti, geser untuk memindahkan, tekan lama untuk menyembunyikan
- Bisa merekam **seluruh layar** atau **satu aplikasi** saja (Android 14+)
- Notifikasi dengan tombol **Berhenti**, jadi rekaman bisa dihentikan dari mana saja
- Video otomatis tersimpan di Galeri (`Movies/ScreenRecorder`)
- **Bagikan video** ke WhatsApp, Telegram, Drive, dan aplikasi lain
  - Ketuk: bagikan rekaman terakhir
  - Tekan lama: pilih video lain dari galeri
- Tampilan bertema hitam dan emas sesuai identitas ARD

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

## 🗂️ Struktur
```
app/src/main/java/id/abipraya/ardrecorder/
├── MainActivity.kt            # UI, izin, tombol rekam & bagikan
├── ScreenRecordService.kt     # Foreground service: MediaProjection + MediaRecorder
├── FloatingButtonService.kt   # Tombol rekam/berhenti melayang (overlay)
└── ProjectionActivity.kt      # Activity transparan untuk dialog izin rekam
```

## 🔐 Izin yang digunakan
| Izin | Kegunaan |
|---|---|
| `RECORD_AUDIO` | Merekam suara mikrofon |
| `POST_NOTIFICATIONS` | Menampilkan notifikasi saat merekam (Android 13+) |
| `FOREGROUND_SERVICE_MEDIA_PROJECTION` | Merekam layar di latar belakang |
| `FOREGROUND_SERVICE_MICROPHONE` | Merekam suara di latar belakang |
| `SYSTEM_ALERT_WINDOW` | Menampilkan tombol melayang di atas aplikasi lain |
| `FOREGROUND_SERVICE_SPECIAL_USE` | Menjaga tombol melayang tetap aktif |

---
© Abipraya Rekacipta Digital
