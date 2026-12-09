package id.abipraya.ardrecorder

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Toast
import android.speech.SpeechRecognizer
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import id.abipraya.ardrecorder.databinding.ActivityAudioBinding
import java.util.Locale
import kotlin.math.sqrt

class AudioRecorderActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAudioBinding
    private val prefs by lazy { getSharedPreferences(ScreenRecordService.PREFS, MODE_PRIVATE) }
    private val handler = Handler(Looper.getMainLooper())

    private val stateListener: () -> Unit = { updateUi() }

    private val ticker = object : Runnable {
        override fun run() {
            refreshTimer()
            handler.postDelayed(this, 100)
        }
    }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (granted(Manifest.permission.RECORD_AUDIO)) AudioRecordService.start(this)
            else Toast.makeText(this, "Izin mikrofon diperlukan untuk merekam audio", Toast.LENGTH_LONG).show()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAudioBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnBack.setOnClickListener { finish() }

        binding.btnRec.setOnClickListener {
            if (AudioRecordService.isRecording) AudioRecordService.send(this, AudioRecordService.ACTION_STOP)
            else startFlow()
        }

        binding.btnPause.setOnClickListener {
            AudioRecordService.send(
                this,
                if (AudioRecordService.isPaused) AudioRecordService.ACTION_RESUME else AudioRecordService.ACTION_PAUSE
            )
        }

        // --- Suara ke teks ---
        binding.switchStt.isChecked = prefs.getBoolean(AudioRecordService.KEY_STT, false)
        binding.switchSaveAudio.isChecked = prefs.getBoolean(AudioRecordService.KEY_SAVE_AUDIO, true)
        binding.switchStt.setOnClickListener {
            val on = binding.switchStt.isChecked
            if (on && !SpeechRecognizer.isRecognitionAvailable(this)) {
                binding.switchStt.isChecked = false
                Toast.makeText(
                    this, "Pengenal suara tidak tersedia. Pasang atau aktifkan aplikasi Google.",
                    Toast.LENGTH_LONG
                ).show()
                return@setOnClickListener
            }
            prefs.edit().putBoolean(AudioRecordService.KEY_STT, on).apply()
            if (!on) {
                // Tanpa teks, file audio wajib disimpan
                prefs.edit().putBoolean(AudioRecordService.KEY_SAVE_AUDIO, true).apply()
                binding.switchSaveAudio.isChecked = true
            }
            updateUi()
        }
        binding.switchSaveAudio.setOnClickListener {
            val save = binding.switchSaveAudio.isChecked
            if (!save && !binding.switchStt.isChecked) {
                binding.switchSaveAudio.isChecked = true
                Toast.makeText(this, "Nyalakan \"Tulis ucapan jadi teks\" dulu untuk mode teks saja", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            prefs.edit().putBoolean(AudioRecordService.KEY_SAVE_AUDIO, save).apply()
        }
        binding.btnLang.setOnClickListener { chooseLanguage() }
        binding.btnCopyText.setOnClickListener {
            val text = currentText()
            if (text.isNotBlank()) {
                getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("Teks ARD Recorder", text))
                Toast.makeText(this, "Teks disalin", Toast.LENGTH_SHORT).show()
            }
        }
        binding.btnShareText.setOnClickListener {
            val text = currentText()
            if (text.isNotBlank()) {
                startActivity(Intent.createChooser(
                    Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, text)
                    }, "Bagikan teks lewat"
                ))
            }
        }

        binding.btnPlayAudio.setOnClickListener { lastAudioUri()?.let { playAudio(it) } }
        binding.btnShareAudio.setOnClickListener { lastAudioUri()?.let { shareAudio(it) } }
    }

    override fun onStart() {
        super.onStart()
        AudioRecordService.addListener(stateListener)
    }

    override fun onStop() {
        AudioRecordService.removeListener(stateListener)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        updateUi()
        handler.post(ticker)
    }

    override fun onPause() {
        handler.removeCallbacks(ticker)
        super.onPause()
    }

    // ---------- Rekam ----------

    private fun startFlow() {
        if (ScreenRecordService.isRecording) {
            Toast.makeText(this, "Sedang merekam layar. Hentikan dulu sebelum merekam audio.", Toast.LENGTH_LONG).show()
            return
        }
        val needed = mutableListOf<String>()
        if (!granted(Manifest.permission.RECORD_AUDIO)) needed += Manifest.permission.RECORD_AUDIO
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !granted(Manifest.permission.POST_NOTIFICATIONS)
        ) needed += Manifest.permission.POST_NOTIFICATIONS

        if (needed.isEmpty()) AudioRecordService.start(this)
        else permissionLauncher.launch(needed.toTypedArray())
    }

    // ---------- Tampilan ----------

    private fun updateUi() {
        val rec = AudioRecordService.isRecording
        val paused = AudioRecordService.isPaused

        binding.btnRec.setBackgroundResource(if (rec) R.drawable.btn_circle_red else R.drawable.btn_circle_gold)
        binding.btnRec.setImageResource(if (rec) R.drawable.ic_stop else R.drawable.ic_mic)
        binding.btnRec.setColorFilter(
            ContextCompat.getColor(this, if (rec) R.color.ard_red else R.color.ard_black)
        )
        binding.btnRec.contentDescription = if (rec) "Berhenti dan simpan" else "Mulai rekam audio"

        binding.btnPause.visibility = if (rec) View.VISIBLE else View.INVISIBLE
        binding.btnPause.setImageResource(if (paused) R.drawable.ic_play else R.drawable.ic_pause)
        binding.btnPause.contentDescription = if (paused) "Lanjutkan" else "Jeda"

        binding.tvStatus.text = when {
            rec && paused -> "DIJEDA"
            rec -> "● SEDANG MEREKAM"
            else -> "SIAP MEREKAM"
        }
        binding.tvStatus.setTextColor(
            ContextCompat.getColor(this, if (rec && !paused) R.color.ard_red else R.color.ard_gold)
        )

        val vol = StorageHelper.label(this, StorageHelper.resolve(this))
        binding.tvSavePath.text = "Disimpan di $vol / Music/ARD Recorder"

        val last = if (rec) null else lastAudioUri()
        binding.cardLast.visibility = if (last != null) View.VISIBLE else View.GONE
        binding.tvLastAudio.text = prefs.getString(AudioRecordService.KEY_LAST_NAME, "")
        updateTextUi(rec)
        refreshTimer()
    }

    // ---------- Suara ke teks ----------

    private val languages = listOf(
        "id-ID" to "Indonesia",
        "en-US" to "English (US)",
        AudioRecordService.LANG_SYSTEM to "Ikuti bahasa HP"
    )

    private fun langLabel(): String {
        val cur = prefs.getString(AudioRecordService.KEY_STT_LANG, "id-ID")
        return languages.firstOrNull { it.first == cur }?.second ?: "Indonesia"
    }

    private fun chooseLanguage() {
        val cur = prefs.getString(AudioRecordService.KEY_STT_LANG, "id-ID")
        AlertDialog.Builder(this)
            .setTitle("Bahasa pengenalan suara")
            .setSingleChoiceItems(
                languages.map { it.second }.toTypedArray(),
                languages.indexOfFirst { it.first == cur }.coerceAtLeast(0)
            ) { dialog, which ->
                prefs.edit().putString(AudioRecordService.KEY_STT_LANG, languages[which].first).apply()
                updateUi()
                dialog.dismiss()
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    /** Teks yang tampil: dari sesi berjalan/terakhir, atau dibaca dari file teks terakhir. */
    private var cachedFileText: String? = null

    private fun currentText(): String {
        val live = AudioRecordService.fullText()
        if (live.isNotBlank()) return live
        if (AudioRecordService.isRecording) return ""
        return cachedFileText ?: readLastTextFile().also { cachedFileText = it }.orEmpty()
    }

    private fun readLastTextFile(): String? {
        val str = prefs.getString(AudioRecordService.KEY_LAST_TEXT_URI, null) ?: return null
        return try {
            contentResolver.openInputStream(Uri.parse(str))?.use { it.readBytes().toString(Charsets.UTF_8).trim() }
        } catch (e: Exception) {
            null
        }
    }

    private fun updateTextUi(rec: Boolean) {
        val sttOn = binding.switchStt.isChecked
        binding.switchStt.isEnabled = !rec
        binding.switchSaveAudio.isEnabled = !rec && sttOn
        binding.btnLang.isEnabled = !rec
        binding.btnLang.text = "Bahasa: ${langLabel()}"

        if (!rec) cachedFileText = null
        val text = currentText()
        val showCard = (rec && AudioRecordService.sttRunning) || text.isNotBlank() || AudioRecordService.sttMessage != null
        binding.cardText.visibility = if (showCard) View.VISIBLE else View.GONE
        binding.tvTranscript.text = when {
            text.isNotBlank() -> text
            rec && AudioRecordService.sttRunning -> "Mendengarkan…"
            else -> ""
        }
        val msg = AudioRecordService.sttMessage
        binding.tvSttState.visibility = if (msg != null) View.VISIBLE else View.GONE
        binding.tvSttState.text = msg.orEmpty()
        binding.btnCopyText.isEnabled = text.isNotBlank()
        binding.btnShareText.isEnabled = text.isNotBlank()
    }

    private fun refreshTimer() {
        val rec = AudioRecordService.isRecording
        val ms = AudioRecordService.elapsedMs()
        val s = ms / 1000
        binding.tvTimer.text = String.format(Locale.US, "%02d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)

        val level = if (rec && !AudioRecordService.isPaused) AudioRecordService.level() else 0
        binding.levelBar.progress = (sqrt(level / 32767.0) * 100).toInt().coerceIn(0, 100)
    }

    // ---------- Putar & bagikan ----------

    private fun lastAudioUri(): Uri? {
        val str = prefs.getString(AudioRecordService.KEY_LAST_URI, null) ?: return null
        val uri = Uri.parse(str)
        return try {
            contentResolver.openFileDescriptor(uri, "r")?.use { uri }
        } catch (e: Exception) {
            null // file sudah dihapus
        }
    }

    private fun playAudio(uri: Uri) {
        val view = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, contentResolver.getType(uri) ?: "audio/*")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(view)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "Tidak ada aplikasi pemutar audio", Toast.LENGTH_SHORT).show()
        }
    }

    private fun shareAudio(uri: Uri) {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = contentResolver.getType(uri) ?: "audio/*"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, "Direkam dengan ARD Recorder")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(send, "Bagikan audio lewat"))
    }

    private fun granted(p: String) =
        ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED
}
