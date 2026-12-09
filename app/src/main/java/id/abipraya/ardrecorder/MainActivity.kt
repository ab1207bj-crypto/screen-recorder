package id.abipraya.ardrecorder

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Size
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import id.abipraya.ardrecorder.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val prefs by lazy { getSharedPreferences(ScreenRecordService.PREFS, MODE_PRIVATE) }

    /** URI video yang thumbnail-nya sedang tampil (supaya tidak dimuat ulang terus). */
    private var shownThumbUri: String? = null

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

    // Pilih video lain dari galeri untuk dibagikan (jika belum ada rekaman)
    private val pickVideoLauncher =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null) shareVideo(uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnRecord.setOnClickListener {
            if (ScreenRecordService.isRecording) ScreenRecordService.stop(this) else startFlow()
        }

        binding.btnAudio.setOnClickListener {
            startActivity(Intent(this, AudioRecorderActivity::class.java))
        }

        binding.btnList.setOnClickListener {
            startActivity(Intent(this, RecordingsActivity::class.java))
        }

        binding.btnScan.setOnClickListener {
            startActivity(Intent(this, ScanActivity::class.java))
        }

        binding.btnSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        // Ketuk: bagikan rekaman terakhir. Tekan lama: pilih video lain dari galeri.
        binding.btnShare.setOnClickListener {
            val last = lastVideoUri()
            if (last != null) shareVideo(last) else pickVideoLauncher.launch("video/*")
        }
        binding.btnShare.setOnLongClickListener {
            pickVideoLauncher.launch("video/*"); true
        }

        binding.btnExit.setOnClickListener { exitApp() }

        // Ketuk thumbnail: putar video
        binding.thumbCard.setOnClickListener {
            lastVideoUri()?.let { playVideo(it) }
        }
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
        updateUi()
    }

    // ---------- Rekam ----------

    private fun startFlow() {
        if (AudioRecordService.isRecording) {
            Toast.makeText(this, "Sedang merekam audio. Hentikan dulu sebelum merekam layar.", Toast.LENGTH_LONG).show()
            return
        }
        val wantAudio = prefs.getBoolean(ScreenRecordService.KEY_AUDIO, true)
        val needed = mutableListOf<String>()
        if (wantAudio && !granted(Manifest.permission.RECORD_AUDIO)) {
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
        captureLauncher.launch(ScreenRecordService.captureIntent(this))
    }

    // ---------- Keluar ----------

    private fun exitApp() {
        if (ScreenRecordService.isRecording) {
            AlertDialog.Builder(this)
                .setTitle("Sedang merekam")
                .setMessage("Hentikan rekaman dan simpan videonya, lalu keluar?")
                .setPositiveButton("Berhenti & keluar") { _, _ ->
                    ScreenRecordService.stop(this)
                    finishAffinity()
                }
                .setNegativeButton("Batal", null)
                .show()
        } else {
            finishAffinity()
        }
    }

    // ---------- Tampilan ----------

    private fun updateUi() {
        val rec = ScreenRecordService.isRecording
        val red = ContextCompat.getColor(this, R.color.ard_red)
        val black = ContextCompat.getColor(this, R.color.ard_black)

        binding.btnRecord.text = if (rec) "BERHENTI" else "MULAI REKAM"
        binding.btnRecord.setBackgroundResource(if (rec) R.drawable.btn_stop else R.drawable.btn_gold)
        binding.btnRecord.setTextColor(if (rec) red else black)
        binding.tvRecording.visibility = if (rec) View.VISIBLE else View.GONE
        binding.btnShare.isEnabled = !rec
        binding.btnShare.alpha = if (rec) 0.4f else 1f

        refreshThumbnail()
    }

    /** Tampilkan thumbnail rekaman terakhir (atau teks kosong jika belum ada). */
    private fun refreshThumbnail() {
        val uri = lastVideoUri()
        if (uri == null) {
            shownThumbUri = null
            binding.imgThumb.setImageDrawable(null)
            binding.imgPlay.visibility = View.GONE
            binding.tvEmpty.visibility = View.VISIBLE
            binding.tvLastVideo.text = ""
            return
        }
        binding.tvEmpty.visibility = View.GONE
        binding.tvLastVideo.text = prefs.getString(ScreenRecordService.KEY_LAST_NAME, "")

        val key = uri.toString()
        if (key == shownThumbUri) {
            binding.imgPlay.visibility = View.VISIBLE
            return
        }
        shownThumbUri = key
        Thread {
            val bmp: Bitmap? = try {
                contentResolver.loadThumbnail(uri, Size(1080, 1080), null)
            } catch (e: Exception) {
                null
            }
            runOnUiThread {
                if (isDestroyed || shownThumbUri != key) return@runOnUiThread
                if (bmp != null) binding.imgThumb.setImageBitmap(bmp)
                else binding.imgThumb.setImageResource(android.R.color.transparent)
                binding.imgPlay.visibility = View.VISIBLE
            }
        }.start()
    }

    // ---------- Putar & bagikan ----------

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

    private fun playVideo(uri: Uri) {
        val view = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, contentResolver.getType(uri) ?: "video/*")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(view)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "Tidak ada aplikasi pemutar video", Toast.LENGTH_SHORT).show()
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
