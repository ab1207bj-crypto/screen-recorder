package id.abipraya.ardrecorder

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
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
        refreshTimer()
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
