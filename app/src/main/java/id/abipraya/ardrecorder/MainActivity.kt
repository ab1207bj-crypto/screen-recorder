package id.abipraya.ardrecorder

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.provider.MediaStore
import android.content.res.ColorStateList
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

        binding.btnConvert.setOnClickListener {
            startActivity(Intent(this, ConvertActivity::class.java))
        }

        binding.btnScan.setOnClickListener {
            startActivity(Intent(this, ScanActivity::class.java))
        }

        binding.btnSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        // Ketuk: bagikan rekaman terakhir. Tekan lama: pilih video lain dari galeri.
        binding.btnShare.setOnClickListener {
            val last = latest()
            if (last != null) shareItem(last) else pickVideoLauncher.launch("video/*")
        }
        binding.btnShare.setOnLongClickListener {
            pickVideoLauncher.launch("video/*"); true
        }

        binding.btnExit.setOnClickListener { exitApp() }

        // Ketuk thumbnail: putar video
        binding.thumbCard.setOnClickListener {
            latest()?.let { openItem(it) }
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

    private val storageTick = object : Runnable {
        override fun run() {
            val sp = ScreenRecordService.savingPercent
            if (sp >= 0) {
                binding.storageBar.progress = sp * 10
                binding.tvStorage.text = "Menyimpan video… $sp%\nTunggu sampai selesai sebelum memutar"
                binding.btnRecord.isEnabled = false
                binding.root.postDelayed(this, 500)
                return
            }
            binding.btnRecord.isEnabled = true
            // Saat merekam, jangan menyentuh MediaStore/berkas (hindari mengganggu penulisan video)
            if (ScreenRecordService.isRecording) {
                binding.tvStorage.text = "Sedang merekam…"
            } else {
                refreshStorage()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        updateUi()
        binding.root.removeCallbacks(storageTick)
        binding.root.post(storageTick)
    }

    override fun onPause() {
        binding.root.removeCallbacks(storageTick)
        super.onPause()
    }

    /** Bar penyimpanan: ruang terpakai di lokasi simpan + total ukuran video hasil rekaman. */
    private fun refreshStorage() {
        try {
            val vol = StorageHelper.resolve(this)
            val sm = getSystemService(android.os.storage.StorageManager::class.java)
            val sv = sm.storageVolumes.firstOrNull {
                if (vol == StorageHelper.PRIMARY) it.isPrimary
                else if (Build.VERSION.SDK_INT >= 30) it.mediaStoreVolumeName == vol else it.uuid?.lowercase() == vol
            }
            val dir = if (Build.VERSION.SDK_INT >= 30) sv?.directory else null
            val path = (dir ?: android.os.Environment.getExternalStorageDirectory()).path
            val st = android.os.StatFs(path)
            val total = st.totalBytes
            val free = st.availableBytes
            val used = (total - free).coerceAtLeast(0)

            var videos = 0L
            var count = 0
            contentResolver.query(
                android.provider.MediaStore.Video.Media.getContentUri(vol),
                arrayOf(android.provider.MediaStore.Video.Media.SIZE),
                android.provider.MediaStore.Video.Media.RELATIVE_PATH + " LIKE ?",
                arrayOf("Movies/ScreenRecorder%"), null
            )?.use { c ->
                while (c.moveToNext()) { videos += c.getLong(0); count++ }
            }

            binding.storageBar.progress = if (total > 0) (used * 1000 / total).toInt() else 0
            binding.tvStorage.text = StorageHelper.label(this, vol) + ": terpakai " + fmtSize(used) +
                    " dari " + fmtSize(total) + " · sisa " + fmtSize(free) +
                    "\nVideo rekaman: $count file, " + fmtSize(videos)
        } catch (e: Exception) {
            binding.tvStorage.text = "Penyimpanan tidak terbaca"
        }
    }

    private fun fmtSize(b: Long): String {
        val gb = b / 1_073_741_824.0
        return if (gb >= 1) String.format(java.util.Locale.US, "%.1f GB", gb)
        else String.format(java.util.Locale.US, "%.0f MB", b / 1_048_576.0)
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

        binding.root.removeCallbacks(storageTick)
        binding.root.post(storageTick)
        refreshThumbnail()
    }

    private enum class Type(val label: String) { VIDEO("Video"), AUDIO("Audio"), SCAN("Pindai") }

    private class Last(val uri: Uri, val type: Type, val name: String, val date: Long)

    /** Hasil terbaru di antara video layar, audio, dan pindaian dokumen (yang masih ada di HP). */
    private fun latest(): Last? {
        val candidates = listOf(
            Triple(ScreenRecordService.KEY_LAST_URI, ScreenRecordService.KEY_LAST_NAME, Type.VIDEO),
            Triple(AudioRecordService.KEY_LAST_URI, AudioRecordService.KEY_LAST_NAME, Type.AUDIO),
            Triple(ScanActivity.KEY_LAST_SCAN_URI, ScanActivity.KEY_LAST_SCAN_NAME, Type.SCAN)
        )
        var best: Last? = null
        for ((uriKey, nameKey, type) in candidates) {
            val str = prefs.getString(uriKey, null) ?: continue
            val uri = Uri.parse(str)
            try {
                contentResolver.query(
                    uri, arrayOf(MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.DISPLAY_NAME),
                    null, null, null
                )?.use { c ->
                    if (c.moveToFirst()) {
                        val date = c.getLong(0)
                        val name = c.getString(1) ?: prefs.getString(nameKey, "").orEmpty()
                        if (best == null || date >= best!!.date) best = Last(uri, type, name, date)
                    }
                }
            } catch (_: Exception) { /* file sudah dihapus */ }
        }
        return best
    }

    /** Tampilkan hasil terakhir (video / audio / pindaian), atau teks kosong jika belum ada. */
    private fun refreshThumbnail() {
        val item = latest()
        if (item == null) {
            shownThumbUri = null
            resetThumb()
            binding.imgThumb.setImageDrawable(null)
            binding.imgPlay.visibility = View.GONE
            binding.tvEmpty.visibility = View.VISIBLE
            binding.tvLastVideo.text = ""
            return
        }
        binding.tvEmpty.visibility = View.GONE
        binding.tvLastVideo.text = "${item.type.label} · ${item.name}"

        val key = item.uri.toString()
        if (key == shownThumbUri) return
        shownThumbUri = key
        resetThumb()
        when (item.type) {
            Type.AUDIO -> {
                val pad = (56 * resources.displayMetrics.density).toInt()
                binding.imgThumb.setPadding(pad, pad, pad, pad)
                binding.imgThumb.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.ard_gold))
                binding.imgThumb.setImageResource(R.drawable.ic_mic)
                binding.imgPlay.visibility = View.GONE
            }
            Type.VIDEO -> {
                binding.imgThumb.setImageDrawable(null)
                binding.imgPlay.visibility = View.GONE
                loadAsync(key) {
                    try { contentResolver.loadThumbnail(item.uri, Size(1080, 1080), null) } catch (e: Exception) { null }
                }
            }
            Type.SCAN -> {
                binding.imgThumb.setImageDrawable(null)
                binding.imgPlay.visibility = View.GONE
                loadAsync(key) { renderPdfFirstPage(item.uri) }
            }
        }
    }

    private fun resetThumb() {
        binding.imgThumb.setPadding(0, 0, 0, 0)
        binding.imgThumb.imageTintList = null
    }

    private fun loadAsync(key: String, producer: () -> Bitmap?) {
        Thread {
            val bmp = producer()
            runOnUiThread {
                if (isDestroyed || shownThumbUri != key) return@runOnUiThread
                if (bmp != null) binding.imgThumb.setImageBitmap(bmp)
                // Video: tampilkan tombol putar di atas thumbnail
                if (key == latest()?.uri?.toString() && latest()?.type == Type.VIDEO) binding.imgPlay.visibility = View.VISIBLE
            }
        }.start()
    }

    private fun renderPdfFirstPage(uri: Uri): Bitmap? = try {
        contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
            PdfRenderer(pfd).use { r ->
                r.openPage(0).use { page ->
                    val sc = 1080f / maxOf(page.width, page.height)
                    val bmp = Bitmap.createBitmap(
                        (page.width * sc).toInt().coerceAtLeast(1), (page.height * sc).toInt().coerceAtLeast(1),
                        Bitmap.Config.ARGB_8888
                    )
                    bmp.eraseColor(Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bmp
                }
            }
        }
    } catch (e: Exception) { null }

    // ---------- Putar & bagikan ----------

    private fun openItem(item: Last) {
        val mime = when (item.type) {
            Type.VIDEO -> contentResolver.getType(item.uri) ?: "video/*"
            Type.AUDIO -> contentResolver.getType(item.uri) ?: "audio/*"
            Type.SCAN -> "application/pdf"
        }
        try {
            startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(item.uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            })
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "Tidak ada aplikasi untuk membuka file ini", Toast.LENGTH_SHORT).show()
        }
    }

    private fun shareItem(item: Last) {
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = contentResolver.getType(item.uri) ?: "*/*"
            putExtra(Intent.EXTRA_STREAM, item.uri)
            putExtra(Intent.EXTRA_TEXT, "Dibuat dengan ARD Recorder")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }, "Bagikan lewat"))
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
