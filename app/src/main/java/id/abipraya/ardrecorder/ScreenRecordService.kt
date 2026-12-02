package id.abipraya.ardrecorder

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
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
import androidx.core.app.NotificationCompat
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
        private const val CHANNEL_ID = "screen_record"
        private const val NOTIF_ID = 1
        private const val TAG = "ScreenRecordService"

        @Volatile
        var isRecording = false
            private set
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
                val withAudio = intent.getBooleanExtra(EXTRA_AUDIO, true) &&
                        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
                        PackageManager.PERMISSION_GRANTED

                if (data == null) { stopSelf(); return START_NOT_STICKY }
                startRecording(resultCode, data, withAudio)
            }
            ACTION_STOP -> stopRecording()
        }
        return START_NOT_STICKY
    }

    private fun startRecording(resultCode: Int, data: Intent, withAudio: Boolean) {
        // Wajib: jalankan sebagai foreground service SEBELUM mengambil MediaProjection
        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        if (withAudio) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        startForeground(NOTIF_ID, buildNotification(), type)

        try {
            val mpm = getSystemService(MediaProjectionManager::class.java)
            projection = mpm.getMediaProjection(resultCode, data)

            // Ukuran video = ukuran layar (dibulatkan genap, maks 1920 sisi panjang)
            val metrics = resources.displayMetrics
            var w = metrics.widthPixels
            var h = metrics.heightPixels
            val maxSide = 1920
            if (maxOf(w, h) > maxSide) {
                val scale = maxSide.toFloat() / maxOf(w, h)
                w = (w * scale).toInt(); h = (h * scale).toInt()
            }
            w -= w % 2; h -= h % 2

            // Siapkan file di galeri: Movies/ScreenRecorder
            val name = "Rekaman_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4"
            videoName = name
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/ScreenRecorder")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            videoUri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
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

            // Android 14+: callback wajib didaftarkan sebelum createVirtualDisplay
            projection!!.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { stopRecording() }
            }, Handler(Looper.getMainLooper()))

            virtualDisplay = projection!!.createVirtualDisplay(
                "ScreenRecorder", w, h, metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                recorder!!.surface, null, null
            )

            recorder!!.start()
            isRecording = true
        } catch (e: Exception) {
            Log.e(TAG, "Gagal mulai merekam", e)
            stopRecording()
        }
    }

    private fun stopRecording() {
        if (!isRecording && recorder == null && projection == null) {
            stopSelf(); return
        }
        isRecording = false
        var ok = recorder != null
        try { recorder?.stop() } catch (e: Exception) { ok = false; Log.w(TAG, "stop() gagal", e) }
        recorder?.release(); recorder = null
        virtualDisplay?.release(); virtualDisplay = null
        projection?.stop(); projection = null
        pfd?.close(); pfd = null

        // Tandai file selesai supaya muncul di galeri
        // Rekaman gagal/kosong: hapus file yang belum jadi
        if (!ok) videoUri?.let { contentResolver.delete(it, null, null) }
        if (!ok) videoUri = null

        videoUri?.let {
            val v = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
            contentResolver.update(it, v, null, null)
            // Simpan sebagai "video terakhir" untuk tombol Bagikan
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString(KEY_LAST_URI, it.toString())
                .putString(KEY_LAST_NAME, videoName)
                .apply()
        }
        videoUri = null
        videoName = null

        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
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
