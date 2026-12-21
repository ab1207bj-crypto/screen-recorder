package id.abipraya.ardrecorder

import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.text.format.Formatter
import android.util.Log
import android.util.Size
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import id.abipraya.ardrecorder.databinding.ActivityConvertBinding
import java.io.File
import kotlin.math.min

/** Perkecil ukuran video: turunkan resolusi dan bitrate (H.264), hasil disimpan sebagai file baru. */
class ConvertActivity : AppCompatActivity() {

    private class Preset(val label: String, val shortSide: Int, val bitrate: Int)

    private class Source(
        val uri: Uri, val name: String, val size: Long, val durationMs: Long,
        val width: Int, val height: Int   // ukuran tampil (sudah memperhitungkan rotasi)
    )

    companion object {
        private const val TAG = "ConvertActivity"
        private const val AUDIO_BITRATE = 128_000
        private const val FREE_MAX_MS = 3 * 60_000L
        private val PRESETS = listOf(
            Preset("Kecil · 480p (hemat maksimal)", 480, 1_000_000),
            Preset("Sedang · 720p (seimbang)", 720, 2_500_000),
            Preset("Bagus · 1080p (tajam)", 1080, 5_000_000)
        )
        private const val FREE_PRESET = 1
    }

    private lateinit var binding: ActivityConvertBinding
    private val ui = Handler(Looper.getMainLooper())
    private var source: Source? = null
    private var presetIndex = 1
    private var transformer: Transformer? = null
    private var outFile: File? = null
    private var resultUri: Uri? = null
    private var running = false

    private val pickLauncher =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri -> if (uri != null) loadSource(uri) }

    private val progressTick = object : Runnable {
        override fun run() {
            val t = transformer ?: return
            val h = ProgressHolder()
            if (t.getProgress(h) != Transformer.PROGRESS_STATE_NOT_STARTED) {
                binding.progress.progress = h.progress
                binding.tvProgress.text = "Memproses… ${h.progress}%"
            }
            ui.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityConvertBinding.inflate(layoutInflater)
        setContentView(binding.root)

        presetIndex = if (Edition.PREMIUM) 1 else FREE_PRESET
        binding.btnBack.setOnClickListener { onBackPressedDispatcher.onBackPressed() }
        binding.btnPick.setOnClickListener { pickLauncher.launch("video/*") }
        binding.btnPreset.setOnClickListener { choosePreset() }
        binding.btnStart.setOnClickListener { start() }
        binding.btnCancel.setOnClickListener { cancel() }
        binding.btnPlay.setOnClickListener { resultUri?.let { open(it) } }
        binding.btnShare.setOnClickListener { resultUri?.let { share(it) } }
    }

    override fun onDestroy() {
        ui.removeCallbacks(progressTick)
        transformer?.cancel()
        outFile?.delete()
        super.onDestroy()
    }

    // ---------- Pilih video ----------

    private fun loadSource(uri: Uri) {
        var name = "video"
        var size = 0L
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
                if (it.moveToFirst()) { name = it.getString(0) ?: name; size = it.getLong(1) }
            }
        } catch (_: Exception) {}
        var dur = 0L; var w = 0; var h = 0
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(this, uri)
            dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            w = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            h = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (rot == 90 || rot == 270) { val t = w; w = h; h = t }
        } catch (e: Exception) {
            Log.w(TAG, "Metadata gagal", e)
        } finally { try { mmr.release() } catch (_: Exception) {} }
        if (w <= 0 || h <= 0 || dur <= 0) {
            toast("File ini tidak terbaca sebagai video"); return
        }
        source = Source(uri, name, size, dur, w, h)
        resultUri = null
        binding.cardResult.visibility = View.GONE
        binding.cardInfo.visibility = View.VISIBLE
        binding.tvName.text = name
        binding.tvInfo.text = "${w}×${h} · ${formatDuration(dur)} · ${Formatter.formatShortFileSize(this, size)}"
        binding.imgThumb.setImageDrawable(null)
        Thread {
            val bmp: Bitmap? = try { contentResolver.loadThumbnail(uri, Size(640, 640), null) } catch (_: Exception) { null }
            ui.post { if (!isDestroyed && source?.uri == uri && bmp != null) binding.imgThumb.setImageBitmap(bmp) }
        }.start()
        updatePresetUi()
    }

    private fun choosePreset() {
        AlertDialog.Builder(this)
            .setTitle("Kualitas hasil")
            .setSingleChoiceItems(
                PRESETS.mapIndexed { i, p -> if (!Edition.PREMIUM && i != FREE_PRESET) p.label + "  🔒 Premium" else p.label }.toTypedArray(),
                presetIndex
            ) { d, which ->
                d.dismiss()
                if (!Edition.PREMIUM && which != FREE_PRESET) Edition.showUpgrade(this, "Pilihan kualitas ${PRESETS[which].label.substringBefore(" ·")}")
                else { presetIndex = which; updatePresetUi() }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    /** Bitrate video yang dipakai: tidak melebihi ~80% bitrate asli supaya hasil benar-benar lebih kecil. */
    private fun targetVideoBitrate(s: Source, p: Preset): Int {
        val origTotal = if (s.size > 0) (s.size * 8_000L / s.durationMs) else Long.MAX_VALUE
        val origVideo = (origTotal - AUDIO_BITRATE).coerceAtLeast(200_000)
        return min(p.bitrate.toLong(), (origVideo * 0.8).toLong()).toInt().coerceAtLeast(200_000)
    }

    private fun updatePresetUi() {
        val s = source ?: return
        val p = PRESETS[presetIndex]
        binding.btnPreset.text = "Kualitas: ${p.label}"
        val est = (targetVideoBitrate(s, p) + AUDIO_BITRATE).toLong() * s.durationMs / 8_000L
        val pct = if (s.size > 0) (100 - est * 100 / s.size).coerceIn(0, 99) else 0
        binding.tvEstimate.text = "Perkiraan hasil: ±${Formatter.formatShortFileSize(this, est)}" +
                if (s.size > 0) " (hemat ±$pct%)" else ""
    }

    // ---------- Proses ----------

    private fun start() {
        val s = source ?: return
        if (running) return
        if (!Edition.PREMIUM && s.durationMs > FREE_MAX_MS) {
            Edition.showUpgrade(this, "Memperkecil video lebih dari 3 menit"); return
        }
        val p = PRESETS[presetIndex]
        val effects = mutableListOf<androidx.media3.common.Effect>()
        val short = min(s.width, s.height)
        if (short > p.shortSide) {
            val sc = p.shortSide.toDouble() / short
            val nw = ((s.width * sc).toInt() / 2) * 2
            val nh = ((s.height * sc).toInt() / 2) * 2
            effects += Presentation.createForWidthAndHeight(nw.coerceAtLeast(2), nh.coerceAtLeast(2), Presentation.LAYOUT_SCALE_TO_FIT)
        }
        val edited = EditedMediaItem.Builder(MediaItem.fromUri(s.uri))
            .setEffects(Effects(emptyList(), effects))
            .build()
        val encoder = DefaultEncoderFactory.Builder(this)
            .setRequestedVideoEncoderSettings(
                VideoEncoderSettings.Builder().setBitrate(targetVideoBitrate(s, p)).build()
            ).build()

        val file = File(cacheDir, "convert_${System.currentTimeMillis()}.mp4")
        outFile = file
        val t = Transformer.Builder(this)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .setEncoderFactory(encoder)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) { onDone(file, s, p) }
                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    Log.e(TAG, "Gagal memperkecil", exportException)
                    finishRun()
                    file.delete()
                    toast("Gagal memperkecil video. Coba kualitas lain atau video lain.")
                }
            }).build()
        transformer = t
        running = true
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        binding.btnStart.isEnabled = false; binding.btnStart.alpha = 0.5f
        binding.btnPick.isEnabled = false; binding.btnPreset.isEnabled = false
        binding.progress.progress = 0
        binding.progress.visibility = View.VISIBLE
        binding.tvProgress.visibility = View.VISIBLE
        binding.tvProgress.text = "Memproses… 0% (jangan tutup aplikasi)"
        binding.btnCancel.visibility = View.VISIBLE
        t.start(edited, file.absolutePath)
        ui.post(progressTick)
    }

    private fun cancel() {
        transformer?.cancel()
        outFile?.delete()
        finishRun()
        toast("Dibatalkan")
    }

    private fun finishRun() {
        running = false
        transformer = null
        ui.removeCallbacks(progressTick)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        binding.btnStart.isEnabled = true; binding.btnStart.alpha = 1f
        binding.btnPick.isEnabled = true; binding.btnPreset.isEnabled = true
        binding.progress.visibility = View.GONE
        binding.tvProgress.visibility = View.GONE
        binding.btnCancel.visibility = View.GONE
    }

    private fun onDone(file: File, s: Source, p: Preset) {
        ui.removeCallbacks(progressTick)
        binding.tvProgress.text = "Menyimpan…"
        val base = s.name.substringBeforeLast('.')
        val outName = "${base}_kecil_${p.shortSide}p.mp4"
        Thread {
            var saved: Uri? = null
            try {
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, outName)
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/ARD Recorder")
                }
                val volume = StorageHelper.resolve(this)
                val uri = try { contentResolver.insert(MediaStore.Video.Media.getContentUri(volume), values) } catch (e: Exception) { null }
                    ?: contentResolver.insert(MediaStore.Video.Media.getContentUri(StorageHelper.PRIMARY), values)
                if (uri != null) {
                    contentResolver.openOutputStream(uri)?.use { o -> file.inputStream().use { it.copyTo(o) } }
                    saved = uri
                }
            } catch (e: Exception) {
                Log.e(TAG, "Gagal menyimpan hasil", e)
            }
            val newSize = file.length()
            file.delete()
            if (saved != null && prefs().getBoolean(ScreenRecordService.KEY_DRIVE_AUTO, false)) {
                DriveUploadWorker.enqueue(applicationContext, saved, outName)
            }
            ui.post {
                finishRun()
                resultUri = saved
                if (saved == null) { toast("Gagal menyimpan hasil"); return@post }
                val pct = if (s.size > 0) (100 - newSize * 100 / s.size).coerceAtLeast(0) else 0
                val saving = if (s.size > 0) " (hemat $pct%)" else ""
                binding.tvResult.text = "$outName\n" +
                        "${Formatter.formatShortFileSize(this, s.size)} → ${Formatter.formatShortFileSize(this, newSize)}" +
                        saving + "\nDisimpan di Movies/ARD Recorder"
                binding.cardResult.visibility = View.VISIBLE
            }
        }.start()
    }

    private fun prefs() = getSharedPreferences(ScreenRecordService.PREFS, MODE_PRIVATE)

    private fun open(uri: Uri) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "video/mp4"); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            })
        } catch (e: ActivityNotFoundException) { toast("Tidak ada aplikasi pemutar video") }
    }

    private fun share(uri: Uri) {
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"; putExtra(Intent.EXTRA_STREAM, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }, "Bagikan video lewat"))
    }

    private fun formatDuration(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()
}
