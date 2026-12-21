package id.abipraya.ardrecorder

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.activity.result.IntentSenderRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import id.abipraya.ardrecorder.databinding.ActivitySettingsBinding

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private val prefs by lazy { getSharedPreferences(ScreenRecordService.PREFS, MODE_PRIVATE) }

    /** Menunggu user kembali dari pengaturan izin overlay. */
    private var pendingOverlay = false

    private val stateListener: (Boolean) -> Unit = { updateUi() }

    // Izin notifikasi sebelum menampilkan tombol melayang
    private val notifForOverlayLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            enableFloatingButton()
        }

    private val notifForDriveLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { authorizeDrive() }

    // Persetujuan akses Google Drive (muncul sekali)
    private val driveAuthLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
            try {
                Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(r.data)
                setDrive(true)
                Toast.makeText(this, "Google Drive tersambung", Toast.LENGTH_SHORT).show()
            } catch (e: ApiException) {
                setDrive(false)
                Toast.makeText(this, "Izin Google Drive tidak diberikan", Toast.LENGTH_SHORT).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnBack.setOnClickListener { finish() }

        binding.switchAudio.isChecked = prefs.getBoolean(ScreenRecordService.KEY_AUDIO, true)
        binding.switchAudio.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(ScreenRecordService.KEY_AUDIO, checked).apply()
            if (checked && !granted(Manifest.permission.RECORD_AUDIO)) {
                permissionLauncherAudioOnly.launch(Manifest.permission.RECORD_AUDIO)
            }
        }

        binding.btnAudioSource.setOnClickListener { chooseAudioSource() }

        binding.switchFullScreen.isChecked = prefs.getBoolean(ScreenRecordService.KEY_FULLSCREEN, false)
        binding.switchFullScreen.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(ScreenRecordService.KEY_FULLSCREEN, checked).apply()
        }
        if (Build.VERSION.SDK_INT < 34) {
            // Android 13 ke bawah selalu merekam seluruh layar
            binding.switchFullScreen.isEnabled = false
            binding.switchFullScreen.isChecked = true
        }

        // Google Drive
        binding.switchDrive.isChecked = prefs.getBoolean(ScreenRecordService.KEY_DRIVE_AUTO, false)
        binding.switchDrive.setOnClickListener {
            if (binding.switchDrive.isChecked) {
                if (!Edition.require(this, "Unggah otomatis ke Google Drive")) {
                    binding.switchDrive.isChecked = false
                } else enableDrive()
            } else setDrive(false)
        }
        binding.switchWifiOnly.isChecked = prefs.getBoolean(ScreenRecordService.KEY_WIFI_ONLY, true)
        binding.switchWifiOnly.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(ScreenRecordService.KEY_WIFI_ONLY, checked).apply()
        }

        binding.switchDeleteAfter.isChecked = prefs.getBoolean(ScreenRecordService.KEY_DELETE_AFTER, false)
        binding.switchDeleteAfter.setOnClickListener {
            val want = binding.switchDeleteAfter.isChecked
            if (!want) {
                prefs.edit().putBoolean(ScreenRecordService.KEY_DELETE_AFTER, false).apply()
            } else {
                // Tindakan menghapus: minta konfirmasi dulu
                binding.switchDeleteAfter.isChecked = false
                AlertDialog.Builder(this)
                    .setTitle("Hapus video dari HP?")
                    .setMessage(
                        "Setelah Google Drive memastikan unggahan berhasil, video di HP akan dihapus " +
                                "dan hanya tersisa di Drive. Jika unggahan gagal, video tidak dihapus."
                    )
                    .setPositiveButton("Aktifkan") { _, _ ->
                        prefs.edit().putBoolean(ScreenRecordService.KEY_DELETE_AFTER, true).apply()
                        binding.switchDeleteAfter.isChecked = true
                    }
                    .setNegativeButton("Batal", null)
                    .show()
            }
        }

        binding.btnStorage.setOnClickListener { chooseStorage() }
        binding.btnOrientation.setOnClickListener { chooseOrientation() }
        binding.btnQuality.setOnClickListener { chooseQuality() }

        // Edisi
        binding.tvEdition.text = if (Edition.PREMIUM) "Edisi: Premium ✓  Terima kasih sudah mendukung!"
            else "Edisi: Gratis · ketuk untuk melihat Premium"
        binding.tvEdition.setOnClickListener {
            if (!Edition.PREMIUM) Edition.showUpgrade(this, "Semua fitur lengkap")
        }

        // Tema dan identitas
        binding.btnTheme.text = "Tema: " + ThemeHelper.label(this)
        binding.btnTheme.setOnClickListener { chooseTheme() }
        binding.etName.setText(UserProfile.name(this))
        binding.etOrg.setText(UserProfile.org(this))
        binding.etName.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                prefs.edit().putString(UserProfile.KEY_NAME, s?.toString().orEmpty().trim()).apply()
            }
        })
        binding.etOrg.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                prefs.edit().putString(UserProfile.KEY_ORG, s?.toString().orEmpty().trim()).apply()
            }
        })

        // Tombol melayang
        binding.switchFloating.setOnClickListener {
            if (binding.switchFloating.isChecked) enableFloatingButton()
            else stopService(Intent(this, FloatingButtonService::class.java))
            binding.root.postDelayed({ updateUi() }, 300)
        }

    }

    private val permissionLauncherAudioOnly =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
            if (!ok) binding.switchAudio.isChecked = false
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
        if (pendingOverlay) {
            pendingOverlay = false
            if (Settings.canDrawOverlays(this)) enableFloatingButton()
            else Toast.makeText(this, "Izin tampil di atas aplikasi lain belum diberikan", Toast.LENGTH_LONG).show()
        }
        updateUi()
    }

    // ---------- Tema ----------

    private fun chooseTheme() {
        val opts = ThemeHelper.options
        val cur = opts.indexOfFirst { it.first == ThemeHelper.current(this) }.coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle("Tema tampilan")
            .setSingleChoiceItems(opts.map { it.second }.toTypedArray(), cur) { dialog, which ->
                prefs.edit().putString(ThemeHelper.KEY_THEME, opts[which].first).apply()
                dialog.dismiss()
                ThemeHelper.apply(this)   // layar dibuat ulang otomatis dengan tema baru
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    // ---------- Kualitas rekaman ----------

    private fun chooseQuality() {
        val qs = ScreenRecordService.QUALITIES
        val cur = ScreenRecordService.qualityOf(
            prefs.getString(ScreenRecordService.KEY_QUALITY, ScreenRecordService.DEFAULT_QUALITY)
        )
        AlertDialog.Builder(this)
            .setTitle("Kualitas rekaman")
            .setSingleChoiceItems(
                qs.map { if (ScreenRecordService.isLocked(it)) it.label + "  🔒 Premium" else it.label }.toTypedArray(),
                qs.indexOf(cur).coerceAtLeast(0)
            ) { dialog, which ->
                dialog.dismiss()
                if (ScreenRecordService.isLocked(qs[which])) {
                    Edition.showUpgrade(this, "Kualitas ${qs[which].label}")
                } else {
                    prefs.edit().putString(ScreenRecordService.KEY_QUALITY, qs[which].key).apply()
                    updateUi()
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    // ---------- Orientasi rekaman ----------

    private val orientations = listOf(
        ScreenRecordService.ORIENT_AUTO to "Otomatis (ikuti layar HP)",
        ScreenRecordService.ORIENT_PORTRAIT to "Portrait (tegak)",
        ScreenRecordService.ORIENT_LANDSCAPE to "Landscape (mendatar)"
    )

    private fun orientationLabel(): String {
        val cur = prefs.getString(ScreenRecordService.KEY_ORIENTATION, ScreenRecordService.ORIENT_AUTO)
        return (orientations.firstOrNull { it.first == cur } ?: orientations[0]).second.substringBefore(" (")
    }

    private val audioSources = listOf(
        ScreenRecordService.SRC_MIC to "Mikrofon",
        ScreenRecordService.SRC_INTERNAL to "Suara internal (game/aplikasi langsung)",
        ScreenRecordService.SRC_BOTH to "Internal + mikrofon (komentar suara)"
    )

    private fun audioSourceLabel(): String {
        val cur = prefs.getString(ScreenRecordService.KEY_AUDIO_SOURCE, ScreenRecordService.SRC_MIC)
        return when (cur) {
            ScreenRecordService.SRC_INTERNAL -> "Suara internal"
            ScreenRecordService.SRC_BOTH -> "Internal + mikrofon"
            else -> "Mikrofon"
        }
    }

    private fun chooseAudioSource() {
        val cur = prefs.getString(ScreenRecordService.KEY_AUDIO_SOURCE, ScreenRecordService.SRC_MIC)
        AlertDialog.Builder(this)
            .setTitle("Sumber suara rekaman layar")
            .setSingleChoiceItems(
                audioSources.map { it.second }.toTypedArray(),
                audioSources.indexOfFirst { it.first == cur }.coerceAtLeast(0)
            ) { dialog, which ->
                val key = audioSources[which].first
                if (key != ScreenRecordService.SRC_MIC) {
                    if (Build.VERSION.SDK_INT < 29) {
                        android.widget.Toast.makeText(this, "Suara internal butuh Android 10 ke atas", android.widget.Toast.LENGTH_LONG).show()
                        return@setSingleChoiceItems
                    }
                    if (!Edition.require(this, "Rekam suara internal (game)")) { dialog.dismiss(); return@setSingleChoiceItems }
                    if (!granted(Manifest.permission.RECORD_AUDIO)) permissionLauncherAudioOnly.launch(Manifest.permission.RECORD_AUDIO)
                    android.widget.Toast.makeText(this,
                        "Catatan: sebagian game/aplikasi melarang perekaman suaranya, hasilnya bisa hening.",
                        android.widget.Toast.LENGTH_LONG).show()
                }
                prefs.edit().putString(ScreenRecordService.KEY_AUDIO_SOURCE, key).apply()
                updateUi()
                dialog.dismiss()
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun chooseOrientation() {
        val cur = prefs.getString(ScreenRecordService.KEY_ORIENTATION, ScreenRecordService.ORIENT_AUTO)
        AlertDialog.Builder(this)
            .setTitle("Orientasi rekaman")
            .setSingleChoiceItems(
                orientations.map { it.second }.toTypedArray(),
                orientations.indexOfFirst { it.first == cur }.coerceAtLeast(0)
            ) { dialog, which ->
                prefs.edit().putString(ScreenRecordService.KEY_ORIENTATION, orientations[which].first).apply()
                updateUi()
                dialog.dismiss()
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    // ---------- Lokasi penyimpanan ----------

    private fun chooseStorage() {
        if (!Edition.require(this, "Penyimpanan di kartu SD")) return
        val vols = StorageHelper.volumes(this)
        val current = vols.indexOfFirst { it.name == StorageHelper.resolve(this) }.coerceAtLeast(0)
        if (vols.size == 1) {
            Toast.makeText(this, "Kartu SD tidak terdeteksi. Pasang kartu SD lalu coba lagi.", Toast.LENGTH_LONG).show()
        }
        AlertDialog.Builder(this)
            .setTitle("Simpan rekaman di")
            .setSingleChoiceItems(vols.map { it.label }.toTypedArray(), current) { dialog, which ->
                prefs.edit().putString(StorageHelper.KEY_VOLUME, vols[which].name).apply()
                updateUi()
                dialog.dismiss()
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    // ---------- Google Drive ----------

    private fun setDrive(on: Boolean) {
        prefs.edit().putBoolean(ScreenRecordService.KEY_DRIVE_AUTO, on).apply()
        binding.switchDrive.isChecked = on
        if (!on) {
            // Tanpa unggah Drive, fitur hapus otomatis harus mati supaya video tidak hilang
            prefs.edit().putBoolean(ScreenRecordService.KEY_DELETE_AFTER, false).apply()
            binding.switchDeleteAfter.isChecked = false
        }
    }

    private fun enableDrive() {
        // Android 13+: izin notifikasi dulu supaya progres unggah terlihat
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !granted(Manifest.permission.POST_NOTIFICATIONS)
        ) {
            notifForDriveLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            authorizeDrive()
        }
    }

    private fun authorizeDrive() {
        Identity.getAuthorizationClient(this)
            .authorize(DriveUploader.authRequest())
            .addOnSuccessListener { res ->
                val pi = res.pendingIntent
                if (res.hasResolution() && pi != null) {
                    driveAuthLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
                } else {
                    setDrive(true)
                    Toast.makeText(this, "Google Drive tersambung", Toast.LENGTH_SHORT).show()
                }
            }
            .addOnFailureListener { e ->
                setDrive(false)
                Toast.makeText(
                    this,
                    "Gagal menyambung Google Drive: ${e.message}\nPeriksa pengaturan OAuth (lihat README)",
                    Toast.LENGTH_LONG
                ).show()
            }
    }

    // ---------- Tombol melayang ----------

    private fun enableFloatingButton() {
        // Android 13+: minta izin notifikasi dulu (untuk notifikasi service)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !granted(Manifest.permission.POST_NOTIFICATIONS) &&
            !prefs.getBoolean("notif_asked", false)
        ) {
            prefs.edit().putBoolean("notif_asked", true).apply()
            notifForOverlayLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            pendingOverlay = true
            Toast.makeText(
                this, "Aktifkan \"Tampilkan di atas aplikasi lain\" untuk ARD Recorder",
                Toast.LENGTH_LONG
            ).show()
            startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
            return
        }
        try {
            ContextCompat.startForegroundService(this, Intent(this, FloatingButtonService::class.java))
            Toast.makeText(this, "Tombol melayang aktif. Ketuk untuk rekam/berhenti.", Toast.LENGTH_SHORT).show()
            // Kembali ke layar utama HP supaya bisa langsung dipakai
            moveTaskToBack(true)
        } catch (e: Exception) {
            Toast.makeText(this, "Gagal menampilkan tombol melayang", Toast.LENGTH_SHORT).show()
        }
    }

    // ---------- Tampilan ----------

    private fun updateUi() {
        val rec = ScreenRecordService.isRecording
        binding.switchAudio.isEnabled = !rec
        binding.btnQuality.text = "Kualitas: " + ScreenRecordService.qualityOf(
            prefs.getString(ScreenRecordService.KEY_QUALITY, ScreenRecordService.DEFAULT_QUALITY)
        ).label
        binding.btnQuality.isEnabled = !rec
        binding.btnAudioSource.text = "Sumber suara: " + audioSourceLabel()
        binding.btnAudioSource.isEnabled = !rec
        binding.btnOrientation.text = "Orientasi rekaman: ${orientationLabel()}"
        binding.btnOrientation.isEnabled = !rec
        binding.switchFullScreen.isEnabled = !rec && Build.VERSION.SDK_INT >= 34
        binding.switchFloating.isChecked = FloatingButtonService.isShowing

        val volLabel = StorageHelper.label(this, StorageHelper.resolve(this))
        binding.btnStorage.text = "Lokasi simpan: $volLabel"
        binding.btnStorage.isEnabled = !rec
        binding.tvSavePath.text = "Video disimpan di $volLabel / Movies/ScreenRecorder"
    }

    private fun granted(p: String) =
        ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED
}
