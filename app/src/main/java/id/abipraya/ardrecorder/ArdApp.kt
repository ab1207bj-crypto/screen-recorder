package id.abipraya.ardrecorder

import android.app.Application

class ArdApp : Application() {
    override fun onCreate() {
        super.onCreate()
        ThemeHelper.apply(this)
    }
}
