package id.abipraya.ardrecorder

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import id.abipraya.ardrecorder.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var projectionManager: MediaProjectionManager
    private val prefs by lazy { getSharedPreferences(ScreenRecordService.PREFS, MODE_PRIVATE) }

    /** Menunggu user kembali dari pengaturan izin overlay. */
    private var pendingOverlay = false

    private val stateListener: (Boolean) -> Unit = { updateUi() }

    // 1) Izin mikrofon & notifikasi, lalu lanjut ke izin rekam layar
    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            requestScreenCapture()
        }

    // 2) Dialog sistem "Mulai merekam layar?"
    private val captureLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val data = result.data
            if (result.resultCode == Activity.RESULT_OK && data != null) {
                ScreenRecordService.start(applicationContext, result.resultCode, data)
            } else {
                Toast.makeText(this, "Izin rekam layar ditolak", Toast.LENGTH_SHORT).show()
            }
        }

    // Izin notifikasi sebelum menampilkan tombol melayang
    private val notifForOverlayLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            enableFloatingButton()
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

        binding.switchAudio.isChecked = prefs.getBoolean(ScreenRecordService.KEY_AUDIO, true)
        binding.switchAudio.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(ScreenRecordService.KEY_AUDIO, checked).apply()
            if (checked && !granted(Manifest.permission.RECORD_AUDIO)) {
                permissionLauncherAudioOnly.launch(Manifest.permission.RECORD_AUDIO)
            }
        }

        binding.btnRecord.setOnClickListener {
            if (ScreenRecordService.isRecording) ScreenRecordService.stop(this) else startFlow()
        }

        // Tombol melayang
        binding.switchFloating.setOnClickListener {
            if (binding.switchFloating.isChecked) enableFloatingButton()
            else stopService(Intent(this, FloatingButtonService::class.java))
            binding.root.postDelayed({ updateUi() }, 300)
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

    private val permissionLauncherAudioOnly =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
            if (!ok) binding.switchAudio.isChecked = false
        }

    override fun onStart() {
        super.onStart()
        ScreenRecordService.addListener(stateListener)
    }

    override fun onStop() {
        ScreenRecordService.removeListener(stateListener)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (pendingOverlay) {
            pendingOverlay = false
            if (Settings.canDrawOverlays(this)) enableFloatingButton()
            else Toast.makeText(this, "Izin tampil di atas aplikasi lain belum diberikan", Toast.LENGTH_LONG).show()
        }
        updateUi()
    }

    // ---------- Rekam dari dalam aplikasi ----------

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

    // ---------- Tombol melayang ----------

    private fun enableFloatingButton() {
        // Android 13+: minta izin notifikasi dulu (untuk notifikasi service)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !granted(Manifest.permission.POST_NOTIFICATIONS) &&
            !prefs.getBoolean("notif_asked", false)
        ) {
            prefs.edit().putBoolean("notif_asked", true).apply()
            notifForOverlayLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            pendingOverlay = true
            Toast.makeText(
                this, "Aktifkan \"Tampilkan di atas aplikasi lain\" untuk ARD Recorder",
                Toast.LENGTH_LONG
            ).show()
            startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
            return
        }
        try {
            ContextCompat.startForegroundService(this, Intent(this, FloatingButtonService::class.java))
            Toast.makeText(this, "Tombol melayang aktif. Ketuk untuk rekam/berhenti.", Toast.LENGTH_SHORT).show()
            // Kembali ke layar utama HP supaya bisa langsung dipakai
            moveTaskToBack(true)
        } catch (e: Exception) {
            Toast.makeText(this, "Gagal menampilkan tombol melayang", Toast.LENGTH_SHORT).show()
        }
    }

    // ---------- Tampilan ----------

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
        binding.switchFloating.isChecked = FloatingButtonService.isShowing

        binding.btnShare.isEnabled = !rec
        val lastName = prefs.getString(ScreenRecordService.KEY_LAST_NAME, null)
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

    // ---------- Berbagi ----------

    /** URI rekaman terakhir, atau null jika belum ada / sudah dihapus. */
    private fun lastVideoUri(): Uri? {
        val str = prefs.getString(ScreenRecordService.KEY_LAST_URI, null) ?: return null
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
