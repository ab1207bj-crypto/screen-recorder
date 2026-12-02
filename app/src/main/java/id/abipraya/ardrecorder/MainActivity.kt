package id.abipraya.ardrecorder

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import id.abipraya.ardrecorder.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var projectionManager: MediaProjectionManager

    // 1) Minta izin (mikrofon & notifikasi), lalu lanjut minta izin rekam layar
    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            requestScreenCapture()
        }

    // 2) Dialog sistem "Mulai merekam layar?"
    private val captureLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK && result.data != null) {
                val intent = Intent(this, ScreenRecordService::class.java).apply {
                    action = ScreenRecordService.ACTION_START
                    putExtra(ScreenRecordService.EXTRA_RESULT_CODE, result.resultCode)
                    putExtra(ScreenRecordService.EXTRA_DATA, result.data)
                    putExtra(ScreenRecordService.EXTRA_AUDIO, binding.switchAudio.isChecked)
                }
                ContextCompat.startForegroundService(this, intent)
                // Beri jeda singkat supaya status service sempat berubah
                binding.root.postDelayed({ updateUi() }, 500)
            } else {
                Toast.makeText(this, "Izin rekam layar ditolak", Toast.LENGTH_SHORT).show()
            }
        }

    // Pilih video lain dari galeri untuk dibagikan
    private val pickVideoLauncher =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null) shareVideo(uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        projectionManager = getSystemService(MediaProjectionManager::class.java)

        binding.btnRecord.setOnClickListener {
            if (ScreenRecordService.isRecording) stopRecording() else startFlow()
        }

        // Ketuk: bagikan rekaman terakhir. Tekan lama: pilih video lain.
        binding.btnShare.setOnClickListener {
            val last = lastVideoUri()
            if (last != null) shareVideo(last) else pickVideoLauncher.launch("video/*")
        }
        binding.btnShare.setOnLongClickListener {
            pickVideoLauncher.launch("video/*"); true
        }
    }

    override fun onResume() {
        super.onResume()
        updateUi()
    }

    private fun startFlow() {
        val needed = mutableListOf<String>()
        if (binding.switchAudio.isChecked && !granted(Manifest.permission.RECORD_AUDIO)) {
            needed += Manifest.permission.RECORD_AUDIO
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !granted(Manifest.permission.POST_NOTIFICATIONS)
        ) {
            needed += Manifest.permission.POST_NOTIFICATIONS
        }
        if (needed.isEmpty()) requestScreenCapture()
        else permissionLauncher.launch(needed.toTypedArray())
    }

    private fun requestScreenCapture() {
        captureLauncher.launch(projectionManager.createScreenCaptureIntent())
    }

    private fun stopRecording() {
        startService(Intent(this, ScreenRecordService::class.java).apply {
            action = ScreenRecordService.ACTION_STOP
        })
        Toast.makeText(this, "Video disimpan ke Movies/ScreenRecorder", Toast.LENGTH_LONG).show()
        binding.root.postDelayed({ updateUi() }, 300)
    }

    private fun updateUi() {
        val rec = ScreenRecordService.isRecording
        val gold = ContextCompat.getColor(this, R.color.ard_gold)
        val red = ContextCompat.getColor(this, R.color.ard_red)
        val black = ContextCompat.getColor(this, R.color.ard_black)

        binding.btnRecord.text = if (rec) "BERHENTI" else "MULAI REKAM"
        binding.btnRecord.setBackgroundResource(if (rec) R.drawable.btn_stop else R.drawable.btn_gold)
        binding.btnRecord.setTextColor(if (rec) red else black)
        binding.tvStatus.text = if (rec) "Sedang merekam..." else "Siap merekam"
        binding.dotStatus.background.mutate().setTint(if (rec) red else gold)
        binding.switchAudio.isEnabled = !rec

        binding.btnShare.isEnabled = !rec
        val lastName = getSharedPreferences(ScreenRecordService.PREFS, MODE_PRIVATE)
            .getString(ScreenRecordService.KEY_LAST_NAME, null)
        binding.tvLastVideo.text = when {
            lastVideoUri() != null -> "Terakhir: $lastName\nTekan lama untuk memilih video lain"
            else -> "Belum ada rekaman. Ketuk untuk memilih dari galeri"
        }

        // Titik status berkedip saat merekam
        binding.dotStatus.animate().cancel()
        binding.dotStatus.alpha = 1f
        if (rec) pulse()
    }

    private fun pulse() {
        if (!ScreenRecordService.isRecording) return
        val target = if (binding.dotStatus.alpha > 0.5f) 0.2f else 1f
        binding.dotStatus.animate().alpha(target).setDuration(600)
            .withEndAction { pulse() }.start()
    }

    /** URI rekaman terakhir, atau null jika belum ada / sudah dihapus. */
    private fun lastVideoUri(): Uri? {
        val str = getSharedPreferences(ScreenRecordService.PREFS, MODE_PRIVATE)
            .getString(ScreenRecordService.KEY_LAST_URI, null) ?: return null
        val uri = Uri.parse(str)
        return try {
            contentResolver.openFileDescriptor(uri, "r")?.use { uri }
        } catch (e: Exception) {
            null // file sudah dihapus dari galeri
        }
    }

    private fun shareVideo(uri: Uri) {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = contentResolver.getType(uri) ?: "video/*"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, "Direkam dengan ARD Recorder")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(send, "Bagikan video lewat"))
    }

    private fun granted(p: String) =
        ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED
}
