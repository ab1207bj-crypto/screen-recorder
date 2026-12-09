package id.abipraya.ardrecorder

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentUris
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.format.DateFormat
import android.text.format.Formatter
import android.util.Size
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.tabs.TabLayout
import id.abipraya.ardrecorder.databinding.ActivityRecordingsBinding
import java.util.Date
import java.util.concurrent.Executors

/** Daftar semua hasil: video layar, audio, teks, dan dokumen pindaian. */
class RecordingsActivity : AppCompatActivity() {

    private enum class Kind(val title: String, val mime: String) {
        VIDEO("Video", "video/mp4"), AUDIO("Audio", "audio/*"),
        TEXT("Teks", "text/plain"), DOC("Dokumen", "application/pdf")
    }

    private data class Item(val uri: Uri, val name: String, val size: Long, val dateSec: Long)

    private lateinit var binding: ActivityRecordingsBinding
    private val ui = Handler(Looper.getMainLooper())
    private val io = Executors.newFixedThreadPool(3)
    private var kind = Kind.VIDEO
    private var items: List<Item> = emptyList()
    private val adapter = Adapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityRecordingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.btnBack.setOnClickListener { finish() }
        binding.list.layoutManager = LinearLayoutManager(this)
        binding.list.adapter = adapter
        Kind.values().forEach { binding.tabs.addTab(binding.tabs.newTab().setText(it.title)) }
        binding.tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) { kind = Kind.values()[tab.position]; load() }
            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) { load() }
        })
    }

    override fun onResume() { super.onResume(); load() }

    override fun onDestroy() { io.shutdownNow(); super.onDestroy() }

    private fun load() {
        val k = kind
        io.execute {
            val list = query(k)
            ui.post {
                if (k != kind || isFinishing) return@post
                items = list
                adapter.notifyDataSetChanged()
                binding.tvEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
                binding.tvEmpty.text = "Belum ada ${k.title.lowercase()}"
            }
        }
    }

    private fun query(k: Kind): List<Item> {
        val out = mutableListOf<Item>()
        val proj = arrayOf(
            MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_ADDED
        )
        val rel = MediaStore.MediaColumns.RELATIVE_PATH
        for (v in StorageHelper.volumes(this)) {
            try {
                val collection: Uri
                val sel: String
                val args: Array<String>
                when (k) {
                    Kind.VIDEO -> {
                        collection = MediaStore.Video.Media.getContentUri(v.name)
                        sel = "$rel LIKE ? OR $rel LIKE ?"
                        args = arrayOf("Movies/ScreenRecorder%", "Movies/ARD Recorder%")
                    }
                    Kind.AUDIO -> {
                        collection = MediaStore.Audio.Media.getContentUri(v.name)
                        sel = "$rel LIKE ?"; args = arrayOf("Music/ARD Recorder%")
                    }
                    Kind.TEXT -> {
                        collection = MediaStore.Files.getContentUri(v.name)
                        sel = "$rel LIKE ? AND ${MediaStore.MediaColumns.MIME_TYPE} = ?"
                        args = arrayOf("Documents/ARD Recorder%", "text/plain")
                    }
                    Kind.DOC -> {
                        collection = MediaStore.Files.getContentUri(v.name)
                        sel = "$rel LIKE ? AND ${MediaStore.MediaColumns.MIME_TYPE} = ?"
                        args = arrayOf("Documents/ARD Recorder%", "application/pdf")
                    }
                }
                contentResolver.query(collection, proj, sel, args, null)?.use { c ->
                    while (c.moveToNext()) {
                        out += Item(
                            ContentUris.withAppendedId(collection, c.getLong(0)),
                            c.getString(1).orEmpty(), c.getLong(2), c.getLong(3)
                        )
                    }
                }
            } catch (_: Exception) {}
        }
        return out.sortedByDescending { it.dateSec }
    }

    // ---------- Aksi ----------

    private fun open(item: Item) {
        if (kind == Kind.TEXT) { showText(item); return }
        try {
            startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(item.uri, kind.mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            })
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "Tidak ada aplikasi untuk membuka file ini. Gunakan Bagikan.", Toast.LENGTH_LONG).show()
        }
    }

    private fun showText(item: Item) {
        val text = try {
            contentResolver.openInputStream(item.uri)?.use { String(it.readBytes().take(300_000).toByteArray(), Charsets.UTF_8) }.orEmpty()
        } catch (e: Exception) { "" }
        val tv = TextView(this).apply {
            this.text = text.ifBlank { "(kosong)" }
            setTextIsSelectable(true)
            textSize = 15f
            setPadding(48, 24, 48, 24)
        }
        val sv = android.widget.ScrollView(this).apply { addView(tv) }
        AlertDialog.Builder(this)
            .setTitle(item.name)
            .setView(sv)
            .setPositiveButton("Salin") { _, _ ->
                getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("Teks", text))
                Toast.makeText(this, "Teks disalin", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("Bagikan") { _, _ -> share(item) }
            .setNegativeButton("Tutup", null)
            .show()
    }

    private fun share(item: Item) {
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = contentResolver.getType(item.uri) ?: kind.mime
            putExtra(Intent.EXTRA_STREAM, item.uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }, "Bagikan lewat"))
    }

    private fun confirmDelete(item: Item) {
        AlertDialog.Builder(this)
            .setTitle("Hapus file?")
            .setMessage("${item.name}\n\nFile dihapus dari HP dan tidak bisa dikembalikan.")
            .setPositiveButton("Hapus") { _, _ ->
                try {
                    val n = contentResolver.delete(item.uri, null, null)
                    if (n > 0) load() else toast("Tidak bisa menghapus file ini")
                } catch (e: Exception) {
                    toast("Tidak bisa menghapus (file dibuat oleh pemasangan aplikasi lain). Hapus lewat aplikasi File.")
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()

    // ---------- Adapter ----------

    private inner class Adapter : RecyclerView.Adapter<Adapter.VH>() {
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val img: ImageView = v.findViewById(R.id.imgThumb)
            val name: TextView = v.findViewById(R.id.tvName)
            val meta: TextView = v.findViewById(R.id.tvMeta)
            val share: View = v.findViewById(R.id.btnShare)
            val del: View = v.findViewById(R.id.btnDelete)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_recording, parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(h: VH, position: Int) {
            val item = items[position]
            h.name.text = item.name
            h.meta.text = DateFormat.format("dd MMM yyyy HH:mm", Date(item.dateSec * 1000)).toString() +
                    " · " + Formatter.formatShortFileSize(this@RecordingsActivity, item.size)
            h.itemView.setOnClickListener { open(item) }
            h.share.setOnClickListener { share(item) }
            h.del.setOnClickListener { confirmDelete(item) }

            h.img.setPadding(0, 0, 0, 0)
            h.img.imageTintList = null
            h.img.tag = item.uri
            val icon = when (kind) {
                Kind.VIDEO -> R.drawable.ic_play
                Kind.AUDIO -> R.drawable.ic_mic
                else -> R.drawable.ic_file
            }
            if (kind == Kind.VIDEO) {
                h.img.setImageDrawable(null)
                io.execute {
                    val bmp = try { contentResolver.loadThumbnail(item.uri, Size(160, 160), null) } catch (_: Exception) { null }
                    ui.post {
                        if (h.img.tag == item.uri) {
                            if (bmp != null) h.img.setImageBitmap(bmp) else setIcon(h.img, icon)
                        }
                    }
                }
            } else setIcon(h.img, icon)
        }

        private fun setIcon(v: ImageView, res: Int) {
            val p = (18 * resources.displayMetrics.density).toInt()
            v.setPadding(p, p, p, p)
            v.setImageResource(res)
            v.imageTintList = android.content.res.ColorStateList.valueOf(ContextCompat.getColor(this@RecordingsActivity, R.color.ard_gold))
        }
    }
}
