package id.abipraya.ardrecorder

import android.content.Context

/** Identitas pengguna (nama & instansi) untuk QR code pada hasil pindaian. */
object UserProfile {
    const val KEY_NAME = "user_name"
    const val KEY_ORG = "user_org"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(ScreenRecordService.PREFS, Context.MODE_PRIVATE)
    fun name(ctx: Context): String = prefs(ctx).getString(KEY_NAME, "").orEmpty().trim()
    fun org(ctx: Context): String = prefs(ctx).getString(KEY_ORG, "").orEmpty().trim()
    fun isSet(ctx: Context) = name(ctx).isNotEmpty() || org(ctx).isNotEmpty()
}
