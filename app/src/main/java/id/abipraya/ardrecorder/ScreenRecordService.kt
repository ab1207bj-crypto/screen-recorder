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
import android.media.MediaRecorder
import android.media.projection.MediaProjection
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
        private const val CHANNEL_ID = "screen_record"
        private const val NOTIF_ID = 1
        private const val TAG = "ScreenRecordService"

        private val mainHandler = Handler(Looper.getMainLooper())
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

                // Wajib: jadi foreground service SEBELUM mengambil MediaProjection
                val audioAllowed = try {
                    startForegroundCompat(wantAudio)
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

    private fun startRecording(resultCode: Int, data: Intent, withAudio: Boolean) {
        try {
            val mpm = getSystemService(MediaProjectionManager::class.java)
            projection = mpm.getMediaProjection(resultCode, data)
                ?: throw IllegalStateException("MediaProjection null")

            // Ukuran video = ukuran layar (genap, maks 1920 sisi panjang)
            val metrics = resources.displayMetrics
            var w = metrics.widthPixels
            var h = metrics.heightPixels
            val maxSide = 1920
            if (maxOf(w, h) > maxSide) {
                val scale = maxSide.toFloat() / maxOf(w, h)
                w = (w * scale).toInt(); h = (h * scale).toInt()
            }
            w -= w % 2; h -= h % 2

            // File di galeri: Movies/ScreenRecorder
            val name = "Rekaman_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4"
            videoName = name
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/ScreenRecorder")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            videoUri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Gagal membuat file video")
            pfd = contentResolver.openFileDescriptor(videoUri!!, "w")

            recorder = (if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this)
            else @Suppress("DEPRECATION") MediaRecorder()).apply {
                if (withAudio) setAudioSource(MediaRecorder.AudioSource.MIC)
                setVideoSource(MediaRecorder.VideoSource.SURFACE)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setOutputFile(pfd!!.fileDescriptor)
                setVideoEncoder(MediaRecorder.VideoEncoder.H264)
                if (withAudio) {
                    setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                    setAudioEncodingBitRate(128_000)
                    setAudioSamplingRate(44_100)
                }
                setVideoSize(w, h)
                setVideoFrameRate(30)
                setVideoEncodingBitRate(6_000_000)
                prepare()
            }

            // Android 14+: callback wajib sebelum createVirtualDisplay
            projection!!.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { stopRecording() }
            }, mainHandler)

            virtualDisplay = projection!!.createVirtualDisplay(
                "ARDRecorder", w, h, metrics.densityDpi,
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

    private fun stopRecording() {
        if (!isRecording && recorder == null && projection == null) {
            stopForegroundCompat(); stopSelf(); return
        }
        val wasRecording = isRecording
        isRecording = false

        var ok = wasRecording && recorder != null
        try { recorder?.stop() } catch (e: Exception) { ok = false; Log.w(TAG, "stop() gagal", e) }
        try { recorder?.release() } catch (_: Exception) {}
        recorder = null
        virtualDisplay?.release(); virtualDisplay = null
        try { projection?.stop() } catch (_: Exception) {}
        projection = null
        try { pfd?.close() } catch (_: Exception) {}
        pfd = null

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
                mainHandler.post {
                    Toast.makeText(this, "Video disimpan: $videoName", Toast.LENGTH_SHORT).show()
                }
            }
        }
        videoUri = null

        stopForegroundCompat()
        stopSelf()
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
