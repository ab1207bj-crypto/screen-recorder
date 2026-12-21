package id.abipraya.ardrecorder

import android.content.Context
import android.os.Build
import android.os.storage.StorageManager
import android.provider.MediaStore

/** Daftar lokasi penyimpanan (memori internal & kartu SD) yang bisa dipakai MediaStore. */
object StorageHelper {

    const val PRIMARY = MediaStore.VOLUME_EXTERNAL_PRIMARY
    const val KEY_VOLUME = "storage_volume"

    data class Vol(val name: String, val label: String)

    fun volumes(ctx: Context): List<Vol> {
        val result = mutableListOf<Vol>()
        try {
            val available = MediaStore.getExternalVolumeNames(ctx)
            val sm = ctx.getSystemService(StorageManager::class.java)
            for (sv in sm.storageVolumes) {
                val name = when {
                    sv.isPrimary -> PRIMARY
                    Build.VERSION.SDK_INT >= 30 -> sv.mediaStoreVolumeName
                    else -> sv.uuid?.lowercase()
                } ?: continue
                if (name !in available) continue
                val label = if (sv.isPrimary) "Memori internal"
                else "Kartu SD (${sv.getDescription(ctx) ?: name})"
                result += Vol(name, label)
            }
        } catch (_: Exception) {}
        if (result.none { it.name == PRIMARY }) result.add(0, Vol(PRIMARY, "Memori internal"))
        return result
    }

    /** Volume pilihan pengguna; kembali ke memori internal jika kartu SD sudah dicabut. */
    fun resolve(ctx: Context): String {
        if (!Edition.PREMIUM) return PRIMARY   // kartu SD: khusus Premium
        val saved = ctx.getSharedPreferences(ScreenRecordService.PREFS, Context.MODE_PRIVATE)
            .getString(KEY_VOLUME, PRIMARY) ?: PRIMARY
        return if (volumes(ctx).any { it.name == saved }) saved else PRIMARY
    }

    fun label(ctx: Context, name: String): String =
        volumes(ctx).firstOrNull { it.name == name }?.label ?: "Memori internal"
}
