package id.abipraya.ardrecorder

import android.app.Activity
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

/**
 * Activity transparan tanpa tampilan. Dipanggil dari tombol melayang
 * hanya untuk memunculkan dialog izin "Mulai merekam layar?".
 */
class ProjectionActivity : ComponentActivity() {

    private val captureLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val data = result.data
            if (result.resultCode == Activity.RESULT_OK && data != null) {
                ScreenRecordService.start(applicationContext, result.resultCode, data)
            } else {
                Toast.makeText(this, "Izin rekam layar ditolak", Toast.LENGTH_SHORT).show()
            }
            finish()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (AudioRecordService.isRecording) {
            Toast.makeText(this, "Sedang merekam audio. Hentikan dulu sebelum merekam layar.", Toast.LENGTH_LONG).show()
            finish(); return
        }
        if (savedInstanceState == null) {
            captureLauncher.launch(ScreenRecordService.captureIntent(this))
        }
    }
}
