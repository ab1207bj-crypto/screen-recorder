package id.abipraya.ardrecorder

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

/** Edisi aplikasi: Gratis atau Premium (ditentukan product flavor saat build). */
object Edition {
    /**
     * SAKELAR SEMENTARA: true = semua fitur Premium terbuka di edisi apa pun (masa uji).
     * Ubah ke false sebelum dijual di Lynk agar edisi Gratis kembali dibatasi.
     */
    const val UNLOCK_ALL = true

    val PREMIUM: Boolean = BuildConfig.PREMIUM || UNLOCK_ALL

    // Batas versi Gratis
    const val FREE_AUDIO_LIMIT_MS = 5 * 60_000L   // rekam audio maks 5 menit
    const val FREE_STT_LIMIT_MS = 2 * 60_000L     // suara ke teks maks 2 menit
    const val FREE_SCAN_PAGES = 5                 // pindai maks 5 halaman sekali pindai

    fun label(): String = if (PREMIUM) "Premium" else "Gratis"

    const val PREMIUM_FEATURES = "• Kualitas rekam layar 2K dan 4K\n" +
            "• Unggah otomatis ke Google Drive\n" +
            "• Simpan ke kartu SD\n" +
            "• Rekam audio tanpa batas waktu\n" +
            "• Suara ke teks tanpa batas waktu\n" +
            "• Pindai sampai 30 halaman, kualitas Tinggi\n" +
            "• OCR teks dokumen, QR identitas, dan gabungkan dokumen\n" +
            "• Perkecil video: semua kualitas, tanpa batas durasi\n" +
            "• Rekam suara internal (game langsung, bukan dari speaker)"

    /** true jika boleh lanjut; jika versi Gratis, tampilkan ajakan upgrade dan kembalikan false. */
    fun require(activity: AppCompatActivity, feature: String): Boolean {
        if (PREMIUM) return true
        showUpgrade(activity, feature)
        return false
    }

    fun showUpgrade(activity: AppCompatActivity, feature: String) {
        if (activity.isFinishing) return
        AlertDialog.Builder(activity)
            .setTitle("Fitur Premium")
            .setMessage("$feature hanya ada di ARD Recorder Premium.\n\nPremium mencakup:\n" + PREMIUM_FEATURES)
            .setPositiveButton("Beli Premium") { _, _ ->
                try {
                    activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(BuildConfig.PREMIUM_URL)))
                } catch (e: ActivityNotFoundException) {
                    Toast.makeText(activity, BuildConfig.PREMIUM_URL, Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Nanti", null)
            .show()
    }
}
