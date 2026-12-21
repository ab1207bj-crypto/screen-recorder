package id.abipraya.ardrecorder

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.media.ExifInterface
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.appcompat.app.AlertDialog
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import android.view.View
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import id.abipraya.ardrecorder.databinding.ActivityScanBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Pindai dokumen: kamera + deteksi tepi (ML Kit Document Scanner) -> PDF + foto, dengan OCR opsional. */
class ScanActivity : AppCompatActivity() {

    companion object {
        const val KEY_LAST_SCAN_URI = "last_scan_uri"
        const val KEY_LAST_SCAN_NAME = "last_scan_name"
        const val KEY_LAST_SCAN_PAGES = "last_scan_pages"
        const val KEY_OCR = "scan_ocr"
        const val KEY_QUALITY = "scan_quality"
        const val KEY_APPEND = "scan_append"
        const val KEY_QR = "scan_qr"
        /** nama, sisi terpanjang (px), kualitas JPEG */
        val QUALITIES = listOf(
            Triple("Hemat (file kecil)", 1240, 60),
            Triple("Standar", 1754, 80),
            Triple("Tinggi (tajam)", 3508, 92)
        )
        private const val TAG = "ScanActivity"
    }

    private lateinit var binding: ActivityScanBinding
    private val prefs by lazy { getSharedPreferences(ScreenRecordService.PREFS, MODE_PRIVATE) }
    private val ui = Handler(Looper.getMainLooper())
    private var ocrText = ""

    private val scanLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
            if (res.resultCode == RESULT_OK) {
                val r = GmsDocumentScanningResult.fromActivityResultIntent(res.data)
                if (r != null) processResult(r) else toast("Tidak ada hasil pindaian")
            }
        }

    private val mergeLauncher =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (!uris.isNullOrEmpty()) mergeFiles(uris)
        }

    private fun qualityIndex(): Int {
        val i = prefs.getInt(KEY_QUALITY, 1).coerceIn(0, QUALITIES.lastIndex)
        return if (!Edition.PREMIUM && i == 2) 1 else i
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityScanBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnBack.setOnClickListener { finish() }
        binding.switchOcr.isChecked = prefs.getBoolean(KEY_OCR, false)
        binding.switchOcr.isChecked = binding.switchOcr.isChecked && Edition.PREMIUM
        binding.switchOcr.setOnCheckedChangeListener { _, on ->
            if (on && !Edition.PREMIUM) { binding.switchOcr.isChecked = false; Edition.showUpgrade(this, "OCR teks dokumen") }
            else prefs.edit().putBoolean(KEY_OCR, on).apply()
        }
        binding.btnScan.setOnClickListener { startScan() }
        binding.switchQr.isChecked = prefs.getBoolean(KEY_QR, true) && Edition.PREMIUM
        binding.switchQr.setOnCheckedChangeListener { _, on ->
            if (on && !Edition.PREMIUM) { binding.switchQr.isChecked = false; Edition.showUpgrade(this, "QR code identitas pada hasil pindai") }
            else prefs.edit().putBoolean(KEY_QR, on).apply()
        }
        binding.switchAppend.isChecked = prefs.getBoolean(KEY_APPEND, false) && Edition.PREMIUM
        binding.switchAppend.setOnCheckedChangeListener { _, on ->
            if (on && !Edition.PREMIUM) { binding.switchAppend.isChecked = false; Edition.showUpgrade(this, "Gabungkan dokumen") }
            else prefs.edit().putBoolean(KEY_APPEND, on).apply()
        }
        updateQualityLabel()
        binding.btnQuality.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Kualitas hasil pindaian")
                .setSingleChoiceItems(
                    QUALITIES.mapIndexed { i, q -> if (!Edition.PREMIUM && i == 2) q.first + "  🔒 Premium" else q.first }.toTypedArray(),
                    qualityIndex()
                ) { d, which ->
                    d.dismiss()
                    if (!Edition.PREMIUM && which == 2) Edition.showUpgrade(this, "Kualitas pindaian Tinggi")
                    else { prefs.edit().putInt(KEY_QUALITY, which).apply(); updateQualityLabel() }
                }
                .setNegativeButton("Batal", null)
                .show()
        }
        binding.btnMerge.setOnClickListener {
            if (!Edition.require(this, "Gabungkan dokumen")) return@setOnClickListener
            toast("Pilih beberapa file PDF/foto sesuai urutan yang diinginkan")
            mergeLauncher.launch(arrayOf("application/pdf", "image/*"))
        }
        updateQualityLabel()
        binding.btnOpenPdf.setOnClickListener { lastUri()?.let { openPdf(it) } }
        binding.btnSharePdf.setOnClickListener { lastUri()?.let { sharePdf(it) } }
        binding.btnCopyOcr.setOnClickListener {
            if (ocrText.isNotBlank()) {
                getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("Teks dokumen", ocrText))
                toast("Teks disalin")
            }
        }
        binding.btnShareOcr.setOnClickListener {
            if (ocrText.isNotBlank()) startActivity(Intent.createChooser(
                Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"; putExtra(Intent.EXTRA_TEXT, ocrText)
                }, "Bagikan teks lewat"))
        }
        refreshLast()
    }

    private fun startScan() {
        val options = GmsDocumentScannerOptions.Builder()
            .setGalleryImportAllowed(true)
            .setPageLimit(if (Edition.PREMIUM) 30 else Edition.FREE_SCAN_PAGES)
            .setResultFormats(
                GmsDocumentScannerOptions.RESULT_FORMAT_JPEG,
                GmsDocumentScannerOptions.RESULT_FORMAT_PDF
            )
            .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
            .build()
        GmsDocumentScanning.getClient(options)
            .getStartScanIntent(this)
            .addOnSuccessListener { sender ->
                scanLauncher.launch(IntentSenderRequest.Builder(sender).build())
            }
            .addOnFailureListener { e ->
                Log.e(TAG, "Pemindai gagal dibuka", e)
                toast("Pemindai tidak bisa dibuka. Pastikan Google Play Services terbaru dan internet aktif " +
                        "saat pertama kali (modul pemindai diunduh sekali).")
            }
    }

    private fun processResult(r: GmsDocumentScanningResult) {
        val scannerPdf = r.pdf?.uri
        val pages = r.pages.orEmpty().map { it.imageUri }
        val append = binding.switchAppend.isChecked
        val stamp = binding.switchQr.isChecked && Edition.PREMIUM && UserProfile.isSet(this)
        if (binding.switchQr.isChecked && !stamp) toast("QR tidak ditambahkan: isi Nama/Instansi di Pengaturan dulu")
        val stampSet = if (stamp) pages.toSet() else emptySet()
        val sources = mutableListOf<Uri>()
        if (append) lastUri()?.let { sources += it }
        sources += pages
        setBusy("Menyimpan hasil pindaian...")
        val ocr = binding.switchOcr.isChecked && Edition.PREMIUM
        Thread {
            val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val base = "Scan_$ts"
            val driveOn = prefs.getBoolean(ScreenRecordService.KEY_DRIVE_AUTO, false)
            var pdfSaved: Pair<Uri, String>? = null
            var pageCount = 0
            try {
                if (sources.isNotEmpty()) {
                    val res = buildPdf(sources, "$base.pdf", stampSet)
                    pdfSaved = res?.first
                    pageCount = res?.second ?: 0
                }
                if (pdfSaved == null && scannerPdf != null) {   // cadangan: PDF bawaan pemindai
                    pdfSaved = saveWith("$base.pdf", "application/pdf", Environment.DIRECTORY_DOCUMENTS, false) { o ->
                        contentResolver.openInputStream(scannerPdf)?.use { it.copyTo(o) }
                    }
                    pageCount = pages.size
                }
                pages.forEachIndexed { i, u ->
                    saveWith("${base}_${i + 1}.jpg", "image/jpeg", Environment.DIRECTORY_PICTURES, true) { o ->
                        if (stamp) {
                            readImage(u, 3508, 92, true)?.let { o.write(it.jpeg) }
                        } else contentResolver.openInputStream(u)?.use { it.copyTo(o) }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Gagal menyimpan", e)
            }
            finishWork(pdfSaved, pageCount, driveOn, if (ocr) pages else emptyList())
        }.start()
    }

    /** Gabungkan beberapa file PDF/foto pilihan pengguna menjadi satu PDF. */
    private fun mergeFiles(uris: List<Uri>) {
        setBusy("Menggabungkan ${uris.size} file...")
        Thread {
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val driveOn = prefs.getBoolean(ScreenRecordService.KEY_DRIVE_AUTO, false)
            var saved: Pair<Uri, String>? = null
            var count = 0
            try {
                val res = buildPdf(uris, "Gabung_$stamp.pdf")
                saved = res?.first; count = res?.second ?: 0
            } catch (e: Exception) {
                Log.e(TAG, "Gagal menggabungkan", e)
            }
            finishWork(saved, count, driveOn, emptyList())
        }.start()
    }

    private fun finishWork(pdfSaved: Pair<Uri, String>?, pageCount: Int, driveOn: Boolean, ocrPages: List<Uri>) {
        var text = ""
        if (ocrPages.isNotEmpty()) {
            ui.post { setBusy("Membaca teks dokumen...") }
            text = runOcr(ocrPages)
        }
        var txtSaved: Pair<Uri, String>? = null
        if (text.isNotBlank() && pdfSaved != null) {
            txtSaved = saveText(text, pdfSaved.second.substringBeforeLast('.') + ".txt")
        }
        if (pdfSaved != null) {
            prefs.edit()
                .putString(KEY_LAST_SCAN_URI, pdfSaved.first.toString())
                .putString(KEY_LAST_SCAN_NAME, pdfSaved.second)
                .putInt(KEY_LAST_SCAN_PAGES, pageCount)
                .apply()
            if (driveOn) DriveUploadWorker.enqueue(applicationContext, pdfSaved.first, pdfSaved.second, "application/pdf")
        }
        if (txtSaved != null && driveOn) {
            DriveUploadWorker.enqueue(applicationContext, txtSaved.first, txtSaved.second, "text/plain")
        }
        ui.post {
            setBusy(null)
            ocrText = text.trim()
            binding.cardOcr.visibility = if (ocrText.isNotEmpty()) View.VISIBLE else View.GONE
            binding.tvOcr.text = ocrText
            if (ocrPages.isNotEmpty() && ocrText.isEmpty()) toast("Tidak ada teks yang terbaca")
            refreshLast()
            toast(if (pdfSaved != null) "Tersimpan: ${pdfSaved.second} ($pageCount halaman)" else "Gagal menyimpan PDF")
        }
    }

    // ---------- Susun PDF sesuai kualitas ----------

    /** Baca semua halaman dari [sources] (PDF atau foto), kecilkan + kompres JPEG sesuai kualitas, tulis PDF. */
    private fun buildPdf(sources: List<Uri>, name: String, stampSet: Set<Uri> = emptySet()): Pair<Pair<Uri, String>, Int>? {
        val (_, maxDim, jpegQ) = QUALITIES[qualityIndex()]
        val pages = mutableListOf<PdfWriter.Page>()
        for (u in sources) {
            try {
                val mime = contentResolver.getType(u).orEmpty()
                val isPdf = mime == "application/pdf" || u.toString().lowercase(Locale.ROOT).endsWith(".pdf")
                if (isPdf) readPdf(u, maxDim, jpegQ, pages) else readImage(u, maxDim, jpegQ, u in stampSet)?.let { pages += it }
            } catch (e: Exception) {
                Log.w(TAG, "Lewati file yang tak terbaca: $u", e)
            }
        }
        if (pages.isEmpty()) return null
        val saved = saveWith(name, "application/pdf", Environment.DIRECTORY_DOCUMENTS, false) { o ->
            PdfWriter.write(pages, o)
        } ?: return null
        return saved to pages.size
    }

    private fun encode(bmp: Bitmap, q: Int): PdfWriter.Page {
        val bos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, q, bos)
        return PdfWriter.Page(bos.toByteArray(), bmp.width, bmp.height)
    }

    private fun readImage(u: Uri, maxDim: Int, q: Int, stamp: Boolean = false): PdfWriter.Page? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxDim) sample *= 2
        var bmp = contentResolver.openInputStream(u)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return null
        // Putar sesuai EXIF (foto dari galeri)
        val rot = try {
            contentResolver.openInputStream(u)?.use {
                when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            } ?: 0f
        } catch (_: Exception) { 0f }
        val m = Matrix()
        if (rot != 0f) m.postRotate(rot)
        val longest = maxOf(bmp.width, bmp.height)
        if (longest > maxDim) { val sc = maxDim.toFloat() / longest; m.postScale(sc, sc) }
        if (!m.isIdentity) {
            val t = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            if (t !== bmp) bmp.recycle()
            bmp = t
        }
        if (stamp) {
            val mb = if (bmp.isMutable) bmp else bmp.copy(Bitmap.Config.ARGB_8888, true)
            if (mb !== bmp) { bmp.recycle(); bmp = mb }
            try { QrStamp.draw(bmp, UserProfile.name(this), UserProfile.org(this)) } catch (e: Exception) { Log.w(TAG, "QR gagal", e) }
        }
        val page = encode(bmp, q)
        bmp.recycle()
        return page
    }

    private fun readPdf(u: Uri, maxDim: Int, q: Int, into: MutableList<PdfWriter.Page>) {
        val pfd: ParcelFileDescriptor = contentResolver.openFileDescriptor(u, "r") ?: return
        pfd.use {
            PdfRenderer(it).use { renderer ->
                for (i in 0 until renderer.pageCount) {
                    renderer.openPage(i).use { page ->
                        val sc = maxDim.toFloat() / maxOf(page.width, page.height)
                        val w = (page.width * sc).toInt().coerceAtLeast(1)
                        val h = (page.height * sc).toInt().coerceAtLeast(1)
                        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(android.graphics.Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                        into += encode(bmp, q)
                        bmp.recycle()
                    }
                }
            }
        }
    }

    private fun runOcr(pages: List<Uri>): String {
        val rec = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        val sb = StringBuilder()
        try {
            for (u in pages) {
                try {
                    val result = Tasks.await(rec.process(InputImage.fromFilePath(this, u)))
                    if (result.text.isNotBlank()) {
                        if (sb.isNotEmpty()) sb.append("\n\n")
                        sb.append(result.text.trim())
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "OCR halaman gagal", e)
                }
            }
        } finally {
            rec.close()
        }
        return sb.toString()
    }

    /** Simpan ke MediaStore (agar tampil di galeri/File); isi ditulis oleh [writer]. */
    private fun saveWith(
        name: String, mime: String, dir: String, image: Boolean, writer: (OutputStream) -> Unit
    ): Pair<Uri, String>? {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$dir/ARD Recorder")
        }
        val volume = StorageHelper.resolve(this)
        fun uriFor(vol: String) = if (image) MediaStore.Images.Media.getContentUri(vol) else MediaStore.Files.getContentUri(vol)
        val out = try { contentResolver.insert(uriFor(volume), values) } catch (e: Exception) { null }
            ?: contentResolver.insert(uriFor(StorageHelper.PRIMARY), values) ?: return null
        try {
            contentResolver.openOutputStream(out)?.use { writer(it) } ?: return null
        } catch (e: Exception) {
            try { contentResolver.delete(out, null, null) } catch (_: Exception) {}
            throw e
        }
        return out to name
    }

    private fun saveText(text: String, name: String): Pair<Uri, String>? {
        val values = ContentValues().apply {
            put(MediaStore.Files.FileColumns.DISPLAY_NAME, name)
            put(MediaStore.Files.FileColumns.MIME_TYPE, "text/plain")
            put(MediaStore.Files.FileColumns.RELATIVE_PATH, Environment.DIRECTORY_DOCUMENTS + "/ARD Recorder")
        }
        return try {
            val volume = StorageHelper.resolve(this)
            val uri = try { contentResolver.insert(MediaStore.Files.getContentUri(volume), values) } catch (e: Exception) { null }
                ?: contentResolver.insert(MediaStore.Files.getContentUri(StorageHelper.PRIMARY), values) ?: return null
            contentResolver.openOutputStream(uri)?.use { it.write((text + "\n").toByteArray(Charsets.UTF_8)) }
            uri to name
        } catch (e: Exception) { Log.e(TAG, "Gagal menyimpan teks", e); null }
    }

    private fun lastUri(): Uri? = prefs.getString(KEY_LAST_SCAN_URI, null)?.let {
        val u = Uri.parse(it)
        try { contentResolver.openInputStream(u)?.close(); u } catch (e: Exception) { null }
    }

    private fun refreshLast() {
        val u = lastUri()
        binding.cardLast.visibility = if (u != null) View.VISIBLE else View.GONE
        if (u != null) {
            val pages = prefs.getInt(KEY_LAST_SCAN_PAGES, 0)
            binding.tvLastScan.text = prefs.getString(KEY_LAST_SCAN_NAME, "") +
                    if (pages > 0) " ($pages halaman)" else ""
            binding.tvSavePath.text = "Documents/ARD Recorder (PDF), Pictures/ARD Recorder (foto)"
        }
    }

    private fun openPdf(uri: Uri) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/pdf")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            })
        } catch (e: ActivityNotFoundException) {
            toast("Tidak ada aplikasi pembaca PDF. Gunakan Bagikan.")
        }
    }

    private fun sharePdf(uri: Uri) {
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }, "Bagikan PDF lewat"))
    }

    private fun updateQualityLabel() {
        binding.btnQuality.text = "Kualitas: " + QUALITIES[qualityIndex()].first
    }

    private fun setBusy(msg: String?) {
        binding.tvBusy.visibility = if (msg != null) View.VISIBLE else View.GONE
        binding.tvBusy.text = msg.orEmpty()
        binding.btnScan.isEnabled = msg == null
        binding.btnScan.alpha = if (msg == null) 1f else 0.5f
        binding.btnMerge.isEnabled = msg == null
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()
}
