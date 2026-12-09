package id.abipraya.ardrecorder

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate

/** Tema tampilan: ikuti sistem / terang / gelap. */
object ThemeHelper {
    const val KEY_THEME = "app_theme"
    const val SYSTEM = "system"
    const val LIGHT = "light"
    const val DARK = "dark"

    val options = listOf(
        SYSTEM to "Ikuti sistem",
        LIGHT to "Terang",
        DARK to "Gelap"
    )

    fun current(ctx: Context): String =
        ctx.getSharedPreferences(ScreenRecordService.PREFS, Context.MODE_PRIVATE).getString(KEY_THEME, DARK) ?: DARK

    fun label(ctx: Context): String = options.firstOrNull { it.first == current(ctx) }?.second ?: "Gelap"

    fun apply(ctx: Context) {
        AppCompatDelegate.setDefaultNightMode(
            when (current(ctx)) {
                LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
                SYSTEM -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                else -> AppCompatDelegate.MODE_NIGHT_YES
            }
        )
    }
}
