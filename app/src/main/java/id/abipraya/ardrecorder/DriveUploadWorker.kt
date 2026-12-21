package id.abipraya.ardrecorder

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** Mengunggah satu rekaman ke Google Drive di latar belakang, dengan percobaan ulang otomatis. */
class DriveUploadWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    companion object {
        private const val TAG = "DriveUploadWorker"
        private const val CHANNEL_ID = "drive_upload"
        private const val KEY_URI = "uri"
        private const val KEY_NAME = "name"
        private const val KEY_MIME = "mime"
        private const val MAX_ATTEMPTS = 6

        fun enqueue(context: Context, uri: Uri, name: String, mime: String = "video/mp4") {
            if (!Edition.PREMIUM) return   // unggah Drive: khusus Premium
            val wifiOnly = context.getSharedPreferences(ScreenRecordService.PREFS, Context.MODE_PRIVATE)
                .getBoolean(ScreenRecordService.KEY_WIFI_ONLY, true)
            val request = OneTimeWorkRequestBuilder<DriveUploadWorker>()
                .setInputData(workDataOf(KEY_URI to uri.toString(), KEY_NAME to name, KEY_MIME to mime))
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                        .build()
                )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork("drive_upload_$name", ExistingWorkPolicy.KEEP, request)
        }
    }

    private val notifId = (inputData.getString(KEY_NAME) ?: "").hashCode() and 0x7FFFFFFF or 0x1000

    override suspend fun doWork(): Result {
        val uri = Uri.parse(inputData.getString(KEY_URI) ?: return Result.failure())
        val name = inputData.getString(KEY_NAME) ?: return Result.failure()
        val mime = inputData.getString(KEY_MIME) ?: "video/mp4"

        try { setForeground(foregroundInfo(name, 0)) } catch (e: Exception) {
            Log.w(TAG, "Tidak bisa jalan sebagai foreground, lanjut biasa", e)
        }

        return withContext(Dispatchers.IO) {
            try {
                val token = DriveUploader.accessToken(applicationContext)
                var last = -10
                DriveUploader.upload(applicationContext, token, uri, name, mime) { pct ->
                    if (pct >= last + 5) {
                        last = pct
                        notify(progressNotification(name, pct))
                    }
                }
                // Hapus salinan di HP HANYA setelah Drive mengonfirmasi unggahan berhasil
                val deleteAfter = applicationContext
                    .getSharedPreferences(ScreenRecordService.PREFS, Context.MODE_PRIVATE)
                    .getBoolean(ScreenRecordService.KEY_DELETE_AFTER, false)
                val deleted = deleteAfter && try {
                    applicationContext.contentResolver.delete(uri, null, null) > 0
                } catch (e: Exception) {
                    Log.w(TAG, "Gagal menghapus file lokal", e); false
                }
                notifyDone(
                    doneNotification(
                        "Tersimpan di Google Drive",
                        "$name → folder ${DriveUploader.FOLDER_NAME}" +
                                if (deleted) "\nSalinan di HP sudah dihapus" else ""
                    )
                )
                Result.success()
            } catch (e: DriveUploader.NeedsConsentException) {
                notifyDone(doneNotification("Unggah Drive gagal", "Buka ARD Recorder dan nyalakan lagi sakelar Google Drive"))
                Result.failure()
            } catch (e: Exception) {
                Log.w(TAG, "Unggah gagal (percobaan ${runAttemptCount + 1})", e)
                if (runAttemptCount + 1 >= MAX_ATTEMPTS) {
                    notifyDone(doneNotification("Unggah Drive gagal", "${e.message ?: "Kesalahan jaringan"}"))
                    Result.failure()
                } else Result.retry()
            }
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo =
        foregroundInfo(inputData.getString(KEY_NAME) ?: "video", 0)

    private fun foregroundInfo(name: String, pct: Int) =
        ForegroundInfo(notifId, progressNotification(name, pct), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)

    private fun channel() {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Unggah Google Drive", NotificationManager.IMPORTANCE_LOW)
        )
    }

    private fun progressNotification(name: String, pct: Int): Notification {
        channel()
        return NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setContentTitle("Mengunggah ke Google Drive")
            .setContentText("$name  ($pct%)")
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setProgress(100, pct, pct == 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun doneNotification(title: String, text: String): Notification {
        channel()
        return NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setAutoCancel(true)
            .build()
    }

    private fun notifyDone(n: Notification) {
        try {
            applicationContext.getSystemService(NotificationManager::class.java).notify(notifId xor 0x2000, n)
        } catch (_: Exception) {}
    }

    private fun notify(n: Notification) {
        try {
            applicationContext.getSystemService(NotificationManager::class.java).notify(notifId, n)
        } catch (_: Exception) {}
    }
}
