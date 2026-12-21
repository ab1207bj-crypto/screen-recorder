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
import android.media.AudioFormat
import android.media.MediaRecorder
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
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
        const val KEY_LAST_TEXT_URI = "last_text_uri"
        const val KEY_LAST_TEXT_NAME = "last_text_name"
        const val KEY_STT = "stt_enabled"
        const val KEY_STT_LANG = "stt_lang"
        const val KEY_SAVE_AUDIO = "audio_save_file"
        const val LANG_SYSTEM = "system"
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

        /** Teks hasil pengenalan suara yang sudah final (bertambah selama merekam). */
        @Volatile
        var transcript = ""
            private set(value) { field = value; notifyListeners() }

        /** Teks sementara yang sedang diucapkan (belum final). */
        @Volatile
        var partialText = ""
            private set(value) { field = value; notifyListeners() }

        /** Pesan status/galat pengenalan suara (mis. tidak ada internet). */
        @Volatile
        var sttMessage: String? = null
            private set(value) { field = value; notifyListeners() }

        @Volatile
        var sttRunning = false
            private set(value) { field = value; notifyListeners() }

        fun fullText(): String =
            listOf(transcript, partialText).filter { it.isNotBlank() }.joinToString(" ").trim()

        @Volatile private var accumulated = 0L
        @Volatile private var segmentStart = 0L
        @Volatile private var recorderRef: MediaRecorder? = null
        @Volatile private var combinedRef: CombinedRecorder? = null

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
        fun level(): Int = try { combinedRef?.peak ?: recorderRef?.maxAmplitude ?: 0 } catch (e: Exception) { 0 }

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
    private var combined: CombinedRecorder? = null
    private var silentFailures = 0
    private var pfd: ParcelFileDescriptor? = null
    private var audioUri: Uri? = null
    private var audioName: String? = null
    private var baseName: String = ""

    // --- Suara ke teks ---
    private var recognizer: SpeechRecognizer? = null
    private var consecutiveFailures = 0
    private val restartRunnable = Runnable { createRecognizerAndListen() }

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
        val prefs = getSharedPreferences(ScreenRecordService.PREFS, MODE_PRIVATE)
        var transcribe = prefs.getBoolean(KEY_STT, false)
        if (transcribe && !SpeechRecognizer.isRecognitionAvailable(this)) {
            toast("Pengenal suara tidak tersedia di HP ini (pasang/aktifkan aplikasi Google)")
            transcribe = false
        }
        // Sesi baru: kosongkan teks sesi sebelumnya
        transcript = ""
        partialText = ""
        sttMessage = null
        prefs.edit().remove(KEY_LAST_TEXT_URI).remove(KEY_LAST_TEXT_NAME).apply()
        // Kalau teks dimatikan, file audio selalu disimpan
        val saveAudio = prefs.getBoolean(KEY_SAVE_AUDIO, true) || !transcribe
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        baseName = (if (saveAudio) "Audio_" else "Teks_") + stamp
        try {
            if (saveAudio) {
                val name = "$baseName.m4a"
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
                // Audio + teks bersamaan (Android 13+): satu mikrofon dipakai bersama lewat pipa
                val combine = transcribe && Build.VERSION.SDK_INT >= 33
                pfd = contentResolver.openFileDescriptor(audioUri!!, if (combine) "rw" else "w")
                if (transcribe && !combine) {
                    toast("Android 12 ke bawah: teks bersamaan dengan audio mungkin tidak berjalan. " +
                            "Jika teks kosong, matikan \"Simpan file audio\".")
                }
                if (combine) {
                    combined = CombinedRecorder(pfd!!.fileDescriptor).also { it.start() }
                    combinedRef = combined
                } else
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
            }
            accumulated = 0L
            segmentStart = SystemClock.elapsedRealtime()
            isPaused = false
            isRecording = true
            mainHandler.removeCallbacks(limitRunnable)
            mainHandler.postDelayed(limitRunnable, 1000)
            if (transcribe) startRecognition(prefs.getString(KEY_STT_LANG, "id-ID") ?: "id-ID")
            updateNotification()
        } catch (e: Exception) {
            Log.e(TAG, "Gagal mulai merekam audio", e)
            toast("Gagal mulai merekam audio: ${e.message}")
            stopRecording()
        }
    }

    // ---------- Suara ke teks (SpeechRecognizer) ----------

    private var sttLanguage = "id-ID"

    private val sttListener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) { sttMessage = null }
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onPartialResults(partialResults: Bundle?) {
            consecutiveFailures = 0
            silentFailures = 0
            partialText = partialResults
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
        }

        override fun onResults(results: Bundle?) {
            consecutiveFailures = 0
            var text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            // Jika hasil akhir kosong tapi sempat ada teks sementara, jangan dibuang
            if (text.isBlank()) text = partialText
            partialText = ""
            silentFailures = 0
            if (text.isNotBlank()) appendTranscript(text)
            scheduleRestart(50)
        }

        override fun onError(error: Int) {
            // Simpan dulu teks sementara agar tidak hilang saat pengenal suara dimulai ulang
            if (partialText.isNotBlank()) { appendTranscript(partialText); partialText = "" }
            val c = combined
            if (c != null && c.consumeLoud() &&
                (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
                        error == SpeechRecognizer.ERROR_AUDIO)) {
                silentFailures++
                if (silentFailures >= 4) {
                    sttFatal("Pengenal suara di HP ini tidak menerima suara bersama perekaman audio. " +
                            "Audio tetap direkam. Untuk teks, matikan \"Simpan file audio\".")
                    return
                }
            }
            when (error) {
                // Diam sebentar / tidak ada ucapan: wajar, dengarkan lagi
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
                SpeechRecognizer.ERROR_CLIENT -> scheduleRestart(100)

                SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_TOO_MANY_REQUESTS,
                11 /* SERVER_DISCONNECTED */ -> scheduleRestart(800)

                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
                SpeechRecognizer.ERROR_SERVER -> {
                    sttMessage = "Tidak ada koneksi internet, teks tertunda"
                    scheduleRestart(3000)
                }

                SpeechRecognizer.ERROR_AUDIO -> {
                    consecutiveFailures++
                    if (consecutiveFailures >= 3) {
                        sttFatal("Mikrofon dipakai bersamaan dan tidak bisa dibagi di HP ini. " +
                                "Matikan \"Simpan file audio\" untuk mode teks saja.")
                    } else scheduleRestart(1500)
                }

                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> sttFatal("Izin mikrofon belum diberikan")
                12, 13 -> sttFatal("Bahasa ini tidak didukung pengenal suara di HP ini")
                else -> {
                    consecutiveFailures++
                    if (consecutiveFailures >= 5) sttFatal("Pengenal suara berhenti (kode $error)")
                    else scheduleRestart(500)
                }
            }
        }
    }

    /** Tambahkan satu potongan ucapan ke teks, lengkap dengan tanda baca. */
    private fun appendTranscript(raw: String) {
        val formatted = Punctuator.format(raw, sttLanguage)
        if (formatted.isBlank()) return
        val sep = if (transcript.endsWith("\n") || transcript.isEmpty()) "" else " "
        transcript = transcript + sep + formatted
    }

    private fun startRecognition(language: String) {
        sttLanguage = if (language == LANG_SYSTEM) Locale.getDefault().toLanguageTag() else language
        transcript = ""
        partialText = ""
        sttMessage = null
        consecutiveFailures = 0
        silentFailures = 0
        sttRunning = true
        createRecognizerAndListen()
    }

    private fun createRecognizerAndListen() {
        if (!sttRunning || !isRecording || isPaused) return
        destroyRecognizer()
        try {
            recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(sttListener)
                startListening(
                    Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, sttLanguage)
                        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                        // Toleransi jeda bicara lebih lama supaya tidak terpotong di tengah kalimat
                        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 3000L)
                        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L)
                        putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
                        if (Build.VERSION.SDK_INT >= 33) {
                            // Minta tanda baca otomatis (jika didukung pengenal suara)
                            putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, RecognizerIntent.FORMATTING_OPTIMIZE_QUALITY)
                            putExtra(RecognizerIntent.EXTRA_HIDE_PARTIAL_TRAILING_PUNCTUATION, true)
                            // Suara dari mikrofon kita sendiri (lewat pipa), bukan dari mikrofon kedua
                            combined?.let { c ->
                                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, c.openRecognizerSource())
                                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, CombinedRecorder.RATE)
                            }
                        }
                    }
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Gagal memulai pengenal suara", e)
            consecutiveFailures++
            if (consecutiveFailures >= 5) sttFatal("Pengenal suara tidak bisa dimulai") else scheduleRestart(1000)
        }
    }

    private fun scheduleRestart(delayMs: Long) {
        mainHandler.removeCallbacks(restartRunnable)
        if (sttRunning && isRecording && !isPaused) mainHandler.postDelayed(restartRunnable, delayMs)
    }

    private fun destroyRecognizer() {
        try { recognizer?.cancel() } catch (_: Exception) {}
        try { recognizer?.destroy() } catch (_: Exception) {}
        recognizer = null
        combined?.closeRecognizerSource()
    }

    /** Hentikan teks, simpan sisa ucapan yang belum final. */
    private fun stopRecognition() {
        mainHandler.removeCallbacks(restartRunnable)
        if (partialText.isNotBlank()) {
            appendTranscript(partialText)
            partialText = ""
        }
        destroyRecognizer()
        sttRunning = false
    }

    private fun sttFatal(msg: String) {
        mainHandler.removeCallbacks(restartRunnable)
        destroyRecognizer()
        sttRunning = false
        sttMessage = msg
        toast(msg)
    }

    private fun pauseRecording() {
        if (!isRecording || isPaused) return
        try {
            recorder?.pause()
            combined?.paused = true
            if (sttRunning) { stopRecognitionKeepRunning() }
            accumulated += SystemClock.elapsedRealtime() - segmentStart
            isPaused = true
            updateNotification()
        } catch (e: Exception) {
            Log.w(TAG, "pause gagal", e)
        }
    }

    /** Jeda: simpan ucapan sementara dan hentikan mendengarkan, tapi mode teks tetap aktif. */
    private fun stopRecognitionKeepRunning() {
        mainHandler.removeCallbacks(restartRunnable)
        if (partialText.isNotBlank()) {
            appendTranscript(partialText)
            partialText = ""
        }
        destroyRecognizer()
    }

    private fun resumeRecording() {
        if (!isRecording || !isPaused) return
        try {
            recorder?.resume()
            combined?.paused = false
            segmentStart = SystemClock.elapsedRealtime()
            isPaused = false
            if (sttRunning) scheduleRestart(100)
            updateNotification()
        } catch (e: Exception) {
            Log.w(TAG, "resume gagal", e)
        }
    }

    /** Batas edisi Gratis: audio maks 5 menit, suara ke teks maks 2 menit. */
    private val limitRunnable = object : Runnable {
        override fun run() {
            if (!isRecording) return
            if (!Edition.PREMIUM) {
                val e = elapsedMs()
                if (e >= Edition.FREE_AUDIO_LIMIT_MS) {
                    toast("Batas 5 menit versi Gratis tercapai. Rekaman disimpan. Upgrade ke Premium untuk tanpa batas.")
                    stopRecording()
                    return
                }
                if (sttRunning && e >= Edition.FREE_STT_LIMIT_MS) {
                    val msg = "Batas teks versi Gratis (2 menit) tercapai. Upgrade ke Premium untuk tanpa batas."
                    if (combined != null || recorder != null) sttFatal(msg)
                    else { toast(msg); stopRecording(); return }
                }
            }
            mainHandler.postDelayed(this, 1000)
        }
    }

    private fun stopRecording() {
        mainHandler.removeCallbacks(limitRunnable)
        if (!isRecording && recorder == null && combined == null) {
            stopRecognition()
            deleteUnfinished()
            stopForegroundCompat(); stopSelf(); return
        }
        val wasRecording = isRecording
        stopRecognition()   // ambil sisa ucapan terakhir

        var ok = wasRecording
        if (combined != null) {
            ok = combined!!.stop() && ok
            combined = null
            combinedRef = null
        }
        if (recorder != null) {
            try { recorder?.stop() } catch (e: Exception) { ok = false; Log.w(TAG, "stop() gagal", e) }
            try { recorder?.release() } catch (_: Exception) {}
        }
        recorder = null
        recorderRef = null
        try { pfd?.close() } catch (_: Exception) {}
        pfd = null
        isPaused = false
        isRecording = false

        val prefs = getSharedPreferences(ScreenRecordService.PREFS, MODE_PRIVATE)
        val driveOn = prefs.getBoolean(ScreenRecordService.KEY_DRIVE_AUTO, false)
        val messages = mutableListOf<String>()

        // --- File audio ---
        val uri = audioUri
        val name = audioName
        if (uri != null) {
            if (!ok) {
                try { contentResolver.delete(uri, null, null) } catch (_: Exception) {}
            } else {
                val v = ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }
                contentResolver.update(uri, v, null, null)
                prefs.edit().putString(KEY_LAST_URI, uri.toString()).putString(KEY_LAST_NAME, name).apply()
                if (driveOn && name != null) DriveUploadWorker.enqueue(applicationContext, uri, name, MIME)
                messages += "Audio disimpan: $name"
            }
        }

        // --- File teks ---
        val text = transcript.trim()
        if (wasRecording && text.isNotEmpty()) {
            val saved = saveTranscript(text)
            if (saved != null) {
                val (tUri, tName) = saved
                prefs.edit().putString(KEY_LAST_TEXT_URI, tUri.toString()).putString(KEY_LAST_TEXT_NAME, tName).apply()
                if (driveOn) DriveUploadWorker.enqueue(applicationContext, tUri, tName, "text/plain")
                messages += "Teks disimpan: $tName"
            }
        }
        if (driveOn && messages.isNotEmpty()) messages += "Akan diunggah ke Google Drive"
        if (messages.isNotEmpty()) toast(messages.joinToString("\n"))

        audioUri = null
        audioName = null

        stopForegroundCompat()
        stopSelf()
    }

    /** Simpan teks ke Documents/ARD Recorder/<nama>.txt */
    private fun saveTranscript(text: String): Pair<Uri, String>? {
        val name = "$baseName.txt"
        val values = ContentValues().apply {
            put(MediaStore.Files.FileColumns.DISPLAY_NAME, name)
            put(MediaStore.Files.FileColumns.MIME_TYPE, "text/plain")
            put(MediaStore.Files.FileColumns.RELATIVE_PATH, Environment.DIRECTORY_DOCUMENTS + "/ARD Recorder")
        }
        return try {
            val volume = StorageHelper.resolve(this)
            val uri = try {
                contentResolver.insert(MediaStore.Files.getContentUri(volume), values)
            } catch (e: Exception) { null }
                ?: contentResolver.insert(MediaStore.Files.getContentUri(StorageHelper.PRIMARY), values)
                ?: return null
            contentResolver.openOutputStream(uri)?.use { it.write((text + "\n").toByteArray(Charsets.UTF_8)) }
            uri to name
        } catch (e: Exception) {
            Log.e(TAG, "Gagal menyimpan teks", e)
            null
        }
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
            .setContentTitle(
                when {
                    paused -> "Rekaman audio dijeda"
                    sttRunning -> "Merekam & mengubah suara ke teks"
                    else -> "Sedang merekam audio"
                }
            )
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
