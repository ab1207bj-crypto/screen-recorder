package id.abipraya.ardrecorder

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodecList
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ScreenRecordService : Service() {

    companion object {
        const val ACTION_START = "START"
        const val ACTION_STOP = "STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "data"
        const val EXTRA_AUDIO = "audio"
        const val PREFS = "ard_prefs"
        const val KEY_LAST_URI = "last_uri"
        const val KEY_LAST_NAME = "last_name"
        const val KEY_AUDIO = "audio_enabled"
        const val KEY_AUDIO_SOURCE = "audio_source"
        const val SRC_MIC = "mic"
        const val SRC_INTERNAL = "internal"
        const val SRC_BOTH = "both"
        const val KEY_FULLSCREEN = "fullscreen_only"
        const val KEY_DRIVE_AUTO = "drive_auto"
        const val KEY_WIFI_ONLY = "drive_wifi_only"
        const val KEY_DELETE_AFTER = "drive_delete_after"
        const val KEY_ORIENTATION = "orientation"
        const val KEY_QUALITY = "quality"
        const val DEFAULT_QUALITY = "2k"
        const val ORIENT_AUTO = "auto"
        const val ORIENT_PORTRAIT = "portrait"
        const val ORIENT_LANDSCAPE = "landscape"
        private const val CHANNEL_ID = "screen_record"
        private const val NOTIF_ID = 1
        private const val TAG = "ScreenRecordService"

        /** Pilihan kualitas: panjang sisi terpanjang video (px) dan bitrate. */
        data class Quality(val key: String, val longSide: Int, val bitrate: Int, val label: String)

        val QUALITIES = listOf(
            Quality("720", 1280, 5_000_000, "720p (HD)"),
            Quality("1080", 1920, 8_000_000, "1080p (Full HD)"),
            Quality("2k", 2560, 16_000_000, "2K (QHD)"),
            Quality("4k", 3840, 35_000_000, "4K (Ultra HD)")
        )

        /** Kualitas 2K dan 4K hanya untuk edisi Premium. */
        fun isLocked(q: Quality) = !Edition.PREMIUM && q.longSide > 1920

        fun qualityOf(key: String?): Quality {
            val q = QUALITIES.firstOrNull { it.key == key } ?: QUALITIES.first { it.key == DEFAULT_QUALITY }
            return if (isLocked(q)) QUALITIES.first { it.key == "1080" } else q
        }

        private val mainHandler = Handler(Looper.getMainLooper())

        /** Progres penyimpanan setelah berhenti merekam: -1 = tidak sedang menyimpan, 0..100 = persen. */
        @Volatile var savingPercent: Int = -1
            private set
        private val listeners = mutableSetOf<(Boolean) -> Unit>()

        /** Status rekam. Perubahan dikabarkan ke UI & tombol melayang. */
        @Volatile
        var isRecording = false
            private set(value) {
                field = value
                mainHandler.post { listeners.toList().forEach { it(value) } }
            }

        fun addListener(l: (Boolean) -> Unit) { listeners += l }
        fun removeListener(l: (Boolean) -> Unit) { listeners -= l }

        /** Mulai service rekam setelah izin rekam layar diberikan. */
        fun start(context: Context, resultCode: Int, data: Intent) {
            val audio = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_AUDIO, true)
            val intent = Intent(context, ScreenRecordService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_DATA, data)
                putExtra(EXTRA_AUDIO, audio)
            }
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (e: Exception) {
                // Android 12+ bisa menolak start dari latar belakang
                Log.e(TAG, "Tidak bisa memulai service", e)
                Toast.makeText(
                    context,
                    "Gagal mulai merekam. Coba aktifkan tombol melayang lalu rekam dari sana.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }

        /**
         * Intent dialog izin rekam layar.
         * Android 14+: jika "seluruh layar" dipilih, opsi "satu aplikasi" disembunyikan
         * sehingga SEMUA aplikasi bisa direkam (tidak bergantung daftar app dari sistem).
         */
        fun captureIntent(context: Context): Intent {
            val mpm = context.getSystemService(MediaProjectionManager::class.java)
            val fullScreen = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_FULLSCREEN, false)
            return if (Build.VERSION.SDK_INT >= 34 && fullScreen) {
                mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
            } else {
                mpm.createScreenCaptureIntent()
            }
        }

        fun stop(context: Context) {
            context.startService(
                Intent(context, ScreenRecordService::class.java).setAction(ACTION_STOP)
            )
        }
    }

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var recorder: MediaRecorder? = null
    private var pfd: ParcelFileDescriptor? = null
    private var videoUri: Uri? = null
    private var videoName: String? = null
    private var internalRec: InternalAudioRecorder? = null
    private var tmpVideo: java.io.File? = null
    private var tmpAudio: java.io.File? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
                val data: Intent? = if (Build.VERSION.SDK_INT >= 33)
                    intent.getParcelableExtra(EXTRA_DATA, Intent::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableExtra(EXTRA_DATA)
                val wantAudio = intent.getBooleanExtra(EXTRA_AUDIO, true) &&
                        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
                        PackageManager.PERMISSION_GRANTED

                val src = getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_AUDIO_SOURCE, SRC_MIC)
                val internalOnly = src == SRC_INTERNAL && Build.VERSION.SDK_INT >= 29
                // Wajib: jadi foreground service SEBELUM mengambil MediaProjection
                val audioAllowed = try {
                    val micOk = startForegroundCompat(wantAudio && !internalOnly)
                    if (internalOnly) wantAudio else micOk
                } catch (e: Exception) {
                    Log.e(TAG, "startForeground gagal", e)
                    stopSelf(); return START_NOT_STICKY
                }

                if (data == null || isRecording) {
                    if (!isRecording) stopSelf()
                    return START_NOT_STICKY
                }
                startRecording(resultCode, data, audioAllowed)
            }
            ACTION_STOP -> stopRecording()
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    /**
     * Jalankan sebagai foreground service.
     * Saat memilih "satu aplikasi", aplikasi kita pindah ke latar belakang dan Android
     * bisa MENOLAK tipe mikrofon (ini penyebab force close sebelumnya).
     * Jika ditolak, rekam tanpa suara saja, jangan sampai crash.
     * @return true jika mikrofon boleh dipakai.
     */
    private fun startForegroundCompat(wantAudio: Boolean): Boolean {
        val notif = buildNotification()
        val projectionType = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        if (wantAudio && Build.VERSION.SDK_INT >= 30) {
            try {
                ServiceCompat.startForeground(
                    this, NOTIF_ID, notif,
                    projectionType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
                return true
            } catch (e: Exception) {
                Log.w(TAG, "Mikrofon ditolak saat di latar belakang, rekam tanpa suara", e)
                mainHandler.post {
                    Toast.makeText(this, "Merekam tanpa suara (mikrofon diblokir Android)", Toast.LENGTH_LONG).show()
                }
            }
        }
        ServiceCompat.startForeground(this, NOTIF_ID, notif, projectionType)
        return wantAudio && Build.VERSION.SDK_INT < 30
    }

    private fun startRecording(resultCode: Int, data: Intent, audioAllowed: Boolean) {
        var withAudio = audioAllowed
        var useInternal = false
        try {
            val source = getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_AUDIO_SOURCE, SRC_MIC)
            val mpm = getSystemService(MediaProjectionManager::class.java)
            projection = mpm.getMediaProjection(resultCode, data)
                ?: throw IllegalStateException("MediaProjection null")

            // Resolusi 2K: sisi panjang 2560 px (mis. HP 1080x2400 -> 1152x2560).
            // Jika encoder HP tidak mendukung, otomatis turun ke 1920 lalu 1280.
            // Ukuran layar asli saat ini (mengikuti rotasi HP)
            @Suppress("DEPRECATION")
            val metrics = android.util.DisplayMetrics().also {
                getSystemService(DisplayManager::class.java)
                    .getDisplay(android.view.Display.DEFAULT_DISPLAY).getRealMetrics(it)
            }
            val longSide = maxOf(metrics.widthPixels, metrics.heightPixels)
            val shortSide = minOf(metrics.widthPixels, metrics.heightPixels)
            // Orientasi video: otomatis (ikuti layar), portrait, atau landscape
            val orientation = getSharedPreferences(PREFS, MODE_PRIVATE)
                .getString(KEY_ORIENTATION, ORIENT_AUTO)
            val srcW: Int
            val srcH: Int
            when (orientation) {
                ORIENT_PORTRAIT -> { srcW = shortSide; srcH = longSide }
                ORIENT_LANDSCAPE -> { srcW = longSide; srcH = shortSide }
                else -> { srcW = metrics.widthPixels; srcH = metrics.heightPixels }
            }
            var w = srcW
            var h = srcH
            var density = metrics.densityDpi
            // Kualitas pilihan pengguna; jika encoder HP tidak mendukung, turun otomatis ke yang lebih rendah
            val chosen = qualityOf(getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_QUALITY, DEFAULT_QUALITY))
            val candidates = QUALITIES.filter { it.longSide <= chosen.longSide }.reversed()
            var used = candidates.last()
            for (q in candidates) {
                val scale = q.longSide.toFloat() / maxOf(srcW, srcH)
                w = (srcW * scale).toInt().let { it - it % 2 }
                h = (srcH * scale).toInt().let { it - it % 2 }
                density = (metrics.densityDpi * scale).toInt().coerceAtLeast(120)
                used = q
                if (encoderSupports(w, h)) break
            }
            if (used.key != chosen.key) {
                mainHandler.post {
                    Toast.makeText(
                        this, "${chosen.label} tidak didukung HP ini, merekam di ${used.label}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
            val bitrate = used.bitrate
            Log.i(TAG, "Resolusi rekam ${w}x$h ($orientation), bitrate $bitrate")

            // File di galeri: Movies/ScreenRecorder
            val name = "Rekaman_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4"
            videoName = name
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/ScreenRecorder")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val volume = StorageHelper.resolve(this)
            val saved = getSharedPreferences(PREFS, MODE_PRIVATE).getString(StorageHelper.KEY_VOLUME, StorageHelper.PRIMARY)
            if (saved != volume) {
                mainHandler.post {
                    Toast.makeText(this, "Kartu SD tidak ditemukan, disimpan di memori internal", Toast.LENGTH_LONG).show()
                }
            }
            videoUri = try {
                contentResolver.insert(MediaStore.Video.Media.getContentUri(volume), values)
            } catch (e: Exception) {
                Log.w(TAG, "Gagal menyimpan di $volume, pakai memori internal", e)
                null
            } ?: contentResolver.insert(
                MediaStore.Video.Media.getContentUri(StorageHelper.PRIMARY), values
            ) ?: throw IllegalStateException("Gagal membuat file video")
            // Suara internal (game/aplikasi langsung): butuh Android 10+
            if (audioAllowed && source != SRC_MIC && Build.VERSION.SDK_INT >= 29) {
                try {
                    val ta = java.io.File(cacheDir, "ard_audio_tmp.m4a").also { it.delete() }
                    val mixMic = source == SRC_BOTH
                    val ir = InternalAudioRecorder(projection!!, mixMic, ta)
                    ir.start()
                    internalRec = ir
                    tmpAudio = ta
                    tmpVideo = java.io.File(cacheDir, "ard_video_tmp.mp4").also { it.delete() }
                    useInternal = true
                    withAudio = false   // MediaRecorder hanya merekam gambar
                    if (mixMic && !ir.micMixed) mainHandler.post {
                        Toast.makeText(this, "Mikrofon tidak bisa dicampur, hanya suara internal", Toast.LENGTH_LONG).show()
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Suara internal gagal", e)
                    internalRec = null
                    withAudio = source != SRC_INTERNAL   // cadangan: mikrofon
                    mainHandler.post {
                        Toast.makeText(this,
                            if (withAudio) "Suara internal tidak tersedia, memakai mikrofon"
                            else "Suara internal tidak tersedia, video tanpa suara", Toast.LENGTH_LONG).show()
                    }
                }
            } else if (source != SRC_MIC && audioAllowed) {
                mainHandler.post {
                    Toast.makeText(this, "Suara internal butuh Android 10+, memakai mikrofon", Toast.LENGTH_LONG).show()
                }
            }
            pfd = contentResolver.openFileDescriptor(videoUri!!, if (useInternal) "rwt" else "w")

            recorder = (if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this)
            else @Suppress("DEPRECATION") MediaRecorder()).apply {
                if (withAudio) setAudioSource(MediaRecorder.AudioSource.MIC)
                setVideoSource(MediaRecorder.VideoSource.SURFACE)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                if (useInternal) setOutputFile(tmpVideo!!.absolutePath)
                else setOutputFile(pfd!!.fileDescriptor)
                setVideoEncoder(MediaRecorder.VideoEncoder.H264)
                if (withAudio) {
                    setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                    setAudioEncodingBitRate(128_000)
                    setAudioSamplingRate(44_100)
                }
                setVideoSize(w, h)
                setVideoFrameRate(30)
                setVideoEncodingBitRate(bitrate)
                prepare()
            }

            // Android 14+: callback wajib sebelum createVirtualDisplay
            projection!!.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { stopRecording() }
            }, mainHandler)

            virtualDisplay = projection!!.createVirtualDisplay(
                "ARDRecorder", w, h, density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                recorder!!.surface, null, null
            )

            recorder!!.start()
            isRecording = true
        } catch (e: Exception) {
            Log.e(TAG, "Gagal mulai merekam", e)
            mainHandler.post {
                Toast.makeText(this, "Gagal mulai merekam: ${e.message}", Toast.LENGTH_LONG).show()
            }
            stopRecording()
        }
    }

    /** Cek apakah encoder H.264 perangkat mendukung ukuran video ini pada 30 fps. */
    private fun encoderSupports(w: Int, h: Int): Boolean {
        return try {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
                info.isEncoder && info.supportedTypes.any { it.equals("video/avc", true) } &&
                        info.getCapabilitiesForType("video/avc").videoCapabilities
                            .areSizeAndRateSupported(w, h, 30.0)
            }
        } catch (e: Exception) {
            false
        }
    }

    private fun stopRecording() {
        if (!isRecording && recorder == null && projection == null) {
            stopForegroundCompat(); stopSelf(); return
        }
        val wasRecording = isRecording
        isRecording = false
        if (wasRecording) setSaving(0)

        var ok = wasRecording && recorder != null
        try { recorder?.stop() } catch (e: Exception) { ok = false; Log.w(TAG, "stop() gagal", e) }
        try { recorder?.release() } catch (_: Exception) {}
        recorder = null
        virtualDisplay?.release(); virtualDisplay = null
        val ir = internalRec; internalRec = null
        val audioOk = try { ir?.stop() ?: false } catch (_: Exception) { false }
        try { projection?.stop() } catch (_: Exception) {}
        projection = null
        val tv = tmpVideo; val ta = tmpAudio
        tmpVideo = null; tmpAudio = null
        val outPfd = pfd
        pfd = null

        if (tv != null && outPfd != null) {
            // Gabungkan video + suara internal di thread terpisah, lalu selesaikan
            val finalOk = ok
            Thread {
                var merged = false
                if (finalOk) {
                    val outTmp = java.io.File(cacheDir, "ard_out_tmp.mp4").also { it.delete() }
                    val badSrc = AvMuxer.badVideoSamples(tv)
                    val muxOk = AvMuxer.mux(tv, if (audioOk) ta else null, outTmp) { setSaving(it) }
                    val badOut = if (muxOk) AvMuxer.badVideoSamples(outTmp) else -1
                    Log.i(TAG, "Diagnosa: sampel rusak sumber=$badSrc hasil=$badOut")
                    val useOut = muxOk && badOut == 0
                    val src = if (useOut) outTmp else tv
                    val diag = when {
                        badSrc > 0 -> "Diagnosa: video sumber (perekam layar) sudah rusak, $badSrc sampel"
                        useOut -> null
                        else -> "Diagnosa: penggabungan suara merusak video (sumber $badSrc, hasil $badOut)"
                    }
                    if (diag != null) mainHandler.post { Toast.makeText(this, diag, Toast.LENGTH_LONG).show() }
                    val uri = videoUri
                    val srcCrc = crcOf { java.io.FileInputStream(src) }
                    merged = try {
                        java.io.FileOutputStream(outPfd.fileDescriptor).use { os ->
                            java.io.FileInputStream(src).use { copyStream(it, os) }
                            os.flush()
                            try { os.fd.sync() } catch (_: Exception) {}
                        }
                        // Baca ulang dari galeri dan cocokkan; jika beda, tulis ulang dengan cara lain
                        var good = uri != null && crcOf { contentResolver.openInputStream(uri)!! } == srcCrc
                        if (!good && uri != null) {
                            contentResolver.openOutputStream(uri, "wt")?.use { os ->
                                java.io.FileInputStream(src).use { copyStream(it, os) }
                                os.flush()
                            }
                            good = crcOf { contentResolver.openInputStream(uri)!! } == srcCrc
                        }
                        if (!good) mainHandler.post {
                            Toast.makeText(this, "Peringatan: file hasil mungkin rusak, coba rekam ulang", Toast.LENGTH_LONG).show()
                        }
                        if (!useOut) mainHandler.post {
                            Toast.makeText(this, "Suara gagal digabung, video disimpan tanpa suara", Toast.LENGTH_LONG).show()
                        }
                        true
                    } catch (e: Exception) { Log.e(TAG, "Menyalin hasil gagal", e); false }
                    outTmp.delete()
                }
                try { outPfd.close() } catch (_: Exception) {}
                tv.delete(); ta?.delete()
                mainHandler.post { setSaving(100); finishSaving(merged); setSaving(-1); stopForegroundCompat(); stopSelf() }
            }.start()
            return
        }
        try { outPfd?.close() } catch (_: Exception) {}
        setSaving(100)
        finishSaving(ok)
        setSaving(-1)

        stopForegroundCompat()
        stopSelf()
    }

    private fun copyStream(ins: java.io.InputStream, os: java.io.OutputStream) {
        val b = ByteArray(1 shl 20)
        while (true) {
            val n = ins.read(b)
            if (n < 0) break
            os.write(b, 0, n)
        }
    }

    private fun crcOf(open: () -> java.io.InputStream): Long {
        return try {
            val c = java.util.zip.CRC32()
            open().use { ins ->
                val b = ByteArray(1 shl 20)
                while (true) { val n = ins.read(b); if (n < 0) break; c.update(b, 0, n) }
            }
            c.value
        } catch (e: Exception) { -1L }
    }

    private fun setSaving(p: Int) {
        savingPercent = p
        if (p < 0) return
        try {
            val n = NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle("Menyimpan video… $p%")
                .setContentText("Jangan tutup aplikasi sampai selesai")
                .setSmallIcon(android.R.drawable.stat_sys_upload)
                .setProgress(100, p, false)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build()
            getSystemService(NotificationManager::class.java).notify(NOTIF_ID, n)
        } catch (_: Exception) {}
    }

    private fun finishSaving(ok: Boolean) {
        videoUri?.let { uri ->
            if (!ok) {
                // Rekaman gagal/kosong: hapus file yang belum jadi
                try { contentResolver.delete(uri, null, null) } catch (_: Exception) {}
            } else {
                val v = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                contentResolver.update(uri, v, null, null)
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putString(KEY_LAST_URI, uri.toString())
                    .putString(KEY_LAST_NAME, videoName)
                    .apply()
                val driveOn = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_DRIVE_AUTO, false)
                if (driveOn && videoName != null) DriveUploadWorker.enqueue(applicationContext, uri, videoName!!)
                mainHandler.post {
                    Toast.makeText(
                        this,
                        "Video disimpan: $videoName" + if (driveOn) "\nAkan diunggah ke Google Drive" else "",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
        videoUri = null
    }

    private fun stopForegroundCompat() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    override fun onDestroy() {
        if (isRecording) stopRecording()
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Perekam Layar", NotificationManager.IMPORTANCE_LOW)
        )
        val stopIntent = PendingIntent.getService(
            this, 0,
            Intent(this, ScreenRecordService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val openIntent = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Sedang merekam layar")
            .setContentText("Ketuk Berhenti untuk menyimpan video")
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_media_pause, "Berhenti", stopIntent)
            .setOngoing(true)
            .build()
    }
}
