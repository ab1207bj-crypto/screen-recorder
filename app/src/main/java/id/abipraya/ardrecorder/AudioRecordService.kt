package id.abipraya.ardrecorder

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Perekam audio (suara mikrofon) yang tetap berjalan walau layar mati atau aplikasi ditutup. */
class AudioRecordService : Service() {

    companion object {
        const val ACTION_START = "AUDIO_START"
        const val ACTION_STOP = "AUDIO_STOP"
        const val ACTION_PAUSE = "AUDIO_PAUSE"
        const val ACTION_RESUME = "AUDIO_RESUME"
        const val KEY_LAST_URI = "last_audio_uri"
        const val KEY_LAST_NAME = "last_audio_name"
        const val MIME = "audio/mp4"
        private const val CHANNEL_ID = "audio_record"
        private const val NOTIF_ID = 3
        private const val TAG = "AudioRecordService"

        private val mainHandler = Handler(Looper.getMainLooper())
        private val listeners = mutableSetOf<() -> Unit>()

        @Volatile
        var isRecording = false
            private set(value) { field = value; notifyListeners() }

        @Volatile
        var isPaused = false
            private set(value) { field = value; notifyListeners() }

        @Volatile private var accumulated = 0L
        @Volatile private var segmentStart = 0L
        @Volatile private var recorderRef: MediaRecorder? = null

        fun addListener(l: () -> Unit) { listeners += l }
        fun removeListener(l: () -> Unit) { listeners -= l }
        private fun notifyListeners() {
            mainHandler.post { listeners.toList().forEach { it() } }
        }

        /** Lama rekaman (ms), tidak menghitung waktu saat dijeda. */
        fun elapsedMs(): Long {
            if (!isRecording) return 0L
            return accumulated + if (isPaused) 0L else SystemClock.elapsedRealtime() - segmentStart
        }

        /** Level suara terkini (0..32767) untuk indikator. */
        fun level(): Int = try { recorderRef?.maxAmplitude ?: 0 } catch (e: Exception) { 0 }

        fun start(context: Context) {
            ContextCompat.startForegroundService(
                context, Intent(context, AudioRecordService::class.java).setAction(ACTION_START)
            )
        }

        fun send(context: Context, action: String) {
            context.startService(Intent(context, AudioRecordService::class.java).setAction(action))
        }
    }

    private var recorder: MediaRecorder? = null
    private var pfd: ParcelFileDescriptor? = null
    private var audioUri: Uri? = null
    private var audioName: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                if (isRecording) return START_NOT_STICKY
                try {
                    ServiceCompat.startForeground(
                        this, NOTIF_ID, buildNotification(),
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                    )
                } catch (e: Exception) {
                    Log.e(TAG, "startForeground gagal", e)
                    toast("Tidak bisa memulai rekaman audio: ${e.message}")
                    stopSelf(); return START_NOT_STICKY
                }
                startRecording()
            }
            ACTION_PAUSE -> pauseRecording()
            ACTION_RESUME -> resumeRecording()
            ACTION_STOP -> stopRecording()
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startRecording() {
        try {
            val name = "Audio_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".m4a"
            audioName = name
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, name)
                put(MediaStore.Audio.Media.MIME_TYPE, MIME)
                put(MediaStore.Audio.Media.RELATIVE_PATH, Environment.DIRECTORY_MUSIC + "/ARD Recorder")
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            val volume = StorageHelper.resolve(this)
            audioUri = try {
                contentResolver.insert(MediaStore.Audio.Media.getContentUri(volume), values)
            } catch (e: Exception) {
                Log.w(TAG, "Gagal menyimpan di $volume, pakai memori internal", e)
                null
            } ?: contentResolver.insert(
                MediaStore.Audio.Media.getContentUri(StorageHelper.PRIMARY), values
            ) ?: throw IllegalStateException("Gagal membuat file audio")
            pfd = contentResolver.openFileDescriptor(audioUri!!, "w")

            recorder = (if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this)
            else @Suppress("DEPRECATION") MediaRecorder()).apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioEncodingBitRate(128_000)
                setAudioSamplingRate(44_100)
                setOutputFile(pfd!!.fileDescriptor)
                prepare()
                start()
            }
            recorderRef = recorder
            accumulated = 0L
            segmentStart = SystemClock.elapsedRealtime()
            isPaused = false
            isRecording = true
            updateNotification()
        } catch (e: Exception) {
            Log.e(TAG, "Gagal mulai merekam audio", e)
            toast("Gagal mulai merekam audio: ${e.message}")
            stopRecording()
        }
    }

    private fun pauseRecording() {
        if (!isRecording || isPaused) return
        try {
            recorder?.pause()
            accumulated += SystemClock.elapsedRealtime() - segmentStart
            isPaused = true
            updateNotification()
        } catch (e: Exception) {
            Log.w(TAG, "pause gagal", e)
        }
    }

    private fun resumeRecording() {
        if (!isRecording || !isPaused) return
        try {
            recorder?.resume()
            segmentStart = SystemClock.elapsedRealtime()
            isPaused = false
            updateNotification()
        } catch (e: Exception) {
            Log.w(TAG, "resume gagal", e)
        }
    }

    private fun stopRecording() {
        if (recorder == null && !isRecording) {
            deleteUnfinished()
            stopForegroundCompat(); stopSelf(); return
        }
        var ok = isRecording
        try { recorder?.stop() } catch (e: Exception) { ok = false; Log.w(TAG, "stop() gagal", e) }
        try { recorder?.release() } catch (_: Exception) {}
        recorder = null
        recorderRef = null
        try { pfd?.close() } catch (_: Exception) {}
        pfd = null
        isPaused = false
        isRecording = false

        val uri = audioUri
        val name = audioName
        if (uri != null) {
            if (!ok) {
                try { contentResolver.delete(uri, null, null) } catch (_: Exception) {}
            } else {
                val v = ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }
                contentResolver.update(uri, v, null, null)
                getSharedPreferences(ScreenRecordService.PREFS, MODE_PRIVATE).edit()
                    .putString(KEY_LAST_URI, uri.toString())
                    .putString(KEY_LAST_NAME, name)
                    .apply()
                val driveOn = getSharedPreferences(ScreenRecordService.PREFS, MODE_PRIVATE)
                    .getBoolean(ScreenRecordService.KEY_DRIVE_AUTO, false)
                if (driveOn && name != null) DriveUploadWorker.enqueue(applicationContext, uri, name, MIME)
                toast("Audio disimpan: $name" + if (driveOn) "\nAkan diunggah ke Google Drive" else "")
            }
        }
        audioUri = null
        audioName = null

        stopForegroundCompat()
        stopSelf()
    }

    private fun deleteUnfinished() {
        audioUri?.let { try { contentResolver.delete(it, null, null) } catch (_: Exception) {} }
        audioUri = null
    }

    private fun stopForegroundCompat() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    private fun toast(msg: String) {
        mainHandler.post { Toast.makeText(applicationContext, msg, Toast.LENGTH_LONG).show() }
    }

    override fun onDestroy() {
        if (isRecording) stopRecording()
        super.onDestroy()
    }

    // ---------- Notifikasi ----------

    private fun updateNotification() {
        try {
            getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification())
        } catch (_: Exception) {}
    }

    private fun action(code: Int, action: String): PendingIntent = PendingIntent.getService(
        this, code, Intent(this, AudioRecordService::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun buildNotification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Perekam Audio", NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 30, Intent(this, AudioRecorderActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val paused = isPaused
        val b = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(if (paused) "Rekaman audio dijeda" else "Sedang merekam audio")
            .setContentText("Ketuk untuk membuka perekam audio")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        if (isRecording && !paused) {
            b.setUsesChronometer(true).setWhen(System.currentTimeMillis() - elapsedMs())
        }
        if (isRecording) {
            if (paused) b.addAction(0, "Lanjut", action(31, ACTION_RESUME))
            else b.addAction(0, "Jeda", action(32, ACTION_PAUSE))
        }
        b.addAction(0, "Berhenti", action(33, ACTION_STOP))
        return b.build()
    }
}
