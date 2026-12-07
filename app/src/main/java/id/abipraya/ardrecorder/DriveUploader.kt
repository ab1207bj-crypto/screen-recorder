package id.abipraya.ardrecorder

import android.content.Context
import android.net.Uri
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Unggah file ke Google Drive lewat REST API (scope drive.file: hanya file buatan aplikasi ini). */
object DriveUploader {

    const val FOLDER_NAME = "ARD Recorder"
    private const val SCOPE = "https://www.googleapis.com/auth/drive.file"
    private const val KEY_FOLDER_ID = "drive_folder_id"

    /** Izin login/otorisasi Google Drive sudah ada tapi butuh persetujuan ulang. */
    class NeedsConsentException : IOException("Perlu izin Google Drive")

    fun authRequest(): AuthorizationRequest =
        AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(SCOPE)))
            .build()

    /** Panggil dari thread background. Mengembalikan access token, atau lempar NeedsConsentException. */
    fun accessToken(context: Context): String {
        val result = Tasks.await(Identity.getAuthorizationClient(context).authorize(authRequest()))
        if (result.hasResolution()) throw NeedsConsentException()
        return result.accessToken ?: throw NeedsConsentException()
    }

    /** Unggah video. Mengembalikan ID file di Drive. */
    fun upload(
        context: Context, token: String, uri: Uri, name: String,
        mime: String = "video/mp4", onProgress: (Int) -> Unit = {}
    ): String {
        val folderId = ensureFolder(context, token)
        val size = context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize }
            ?: throw IOException("File tidak ditemukan")
        if (size <= 0) throw IOException("File kosong")

        // 1) Mulai sesi unggah resumable
        val metadata = JSONObject()
            .put("name", name)
            .put("parents", org.json.JSONArray().put(folderId))
            .toString()
        val init = open("https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable", token, "POST").apply {
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            setRequestProperty("X-Upload-Content-Type", mime)
            setRequestProperty("X-Upload-Content-Length", size.toString())
            outputStream.use { it.write(metadata.toByteArray()) }
        }
        checkOk(init)
        val location = init.getHeaderField("Location") ?: throw IOException("Drive tidak memberi alamat unggah")
        init.disconnect()

        // 2) Kirim isi file (streaming, tidak dimuat ke memori)
        val put = open(location, token, "PUT").apply {
            doOutput = true
            setFixedLengthStreamingMode(size)
            setRequestProperty("Content-Type", mime)
        }
        context.contentResolver.openInputStream(uri)!!.use { input ->
            put.outputStream.use { out ->
                val buf = ByteArray(256 * 1024)
                var sent = 0L
                var lastPct = -1
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    sent += n
                    val pct = (sent * 100 / size).toInt()
                    if (pct != lastPct) { lastPct = pct; onProgress(pct) }
                }
            }
        }
        checkOk(put)
        val id = JSONObject(put.inputStream.bufferedReader().readText()).getString("id")
        put.disconnect()
        return id
    }

    // ---------- Folder "ARD Recorder" ----------

    private fun ensureFolder(context: Context, token: String): String {
        val prefs = context.getSharedPreferences(ScreenRecordService.PREFS, Context.MODE_PRIVATE)

        prefs.getString(KEY_FOLDER_ID, null)?.let { cached ->
            val c = open("https://www.googleapis.com/drive/v3/files/$cached?fields=id,trashed", token, "GET")
            if (c.responseCode == 200) {
                val trashed = JSONObject(c.inputStream.bufferedReader().readText()).optBoolean("trashed")
                c.disconnect()
                if (!trashed) return cached
            } else if (c.responseCode == 401) {
                throw NeedsConsentException()
            }
        }

        // Cari folder yang sudah ada
        val q = "name='$FOLDER_NAME' and mimeType='application/vnd.google-apps.folder' and trashed=false"
        val search = open(
            "https://www.googleapis.com/drive/v3/files?fields=files(id)&q=" + URLEncoder.encode(q, "UTF-8"),
            token, "GET"
        )
        checkOk(search)
        val files = JSONObject(search.inputStream.bufferedReader().readText()).getJSONArray("files")
        search.disconnect()
        if (files.length() > 0) {
            return files.getJSONObject(0).getString("id").also { prefs.edit().putString(KEY_FOLDER_ID, it).apply() }
        }

        // Buat folder baru
        val create = open("https://www.googleapis.com/drive/v3/files?fields=id", token, "POST").apply {
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            outputStream.use {
                it.write(
                    JSONObject().put("name", FOLDER_NAME)
                        .put("mimeType", "application/vnd.google-apps.folder").toString().toByteArray()
                )
            }
        }
        checkOk(create)
        val id = JSONObject(create.inputStream.bufferedReader().readText()).getString("id")
        create.disconnect()
        prefs.edit().putString(KEY_FOLDER_ID, id).apply()
        return id
    }

    // ---------- HTTP ----------

    private fun open(url: String, token: String, method: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 30_000
            readTimeout = 120_000
            setRequestProperty("Authorization", "Bearer $token")
        }

    private fun checkOk(c: HttpURLConnection) {
        val code = c.responseCode
        if (code in 200..299) return
        val body = try { c.errorStream?.bufferedReader()?.readText() } catch (_: Exception) { null }
        if (code == 401) throw NeedsConsentException()
        throw IOException("Drive HTTP $code ${body?.take(200).orEmpty()}")
    }
}
