package id.abipraya.ardrecorder

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlin.math.abs

/**
 * Tombol bulat melayang di atas semua aplikasi.
 *  - Ketuk  : mulai rekam / berhenti
 *  - Geser  : pindahkan posisi (menempel ke tepi layar)
 *  - Tekan lama : sembunyikan tombol
 */
class FloatingButtonService : Service() {

    companion object {
        const val ACTION_HIDE = "HIDE"
        private const val CHANNEL_ID = "floating_button"
        private const val NOTIF_ID = 2
        private const val TAG = "FloatingButton"

        @Volatile
        var isShowing = false
            private set
    }

    private lateinit var wm: WindowManager
    private var bubble: FrameLayout? = null
    private var inner: View? = null
    private var params: WindowManager.LayoutParams? = null
    private var pulse: ObjectAnimator? = null

    private val gold by lazy { ContextCompat.getColor(this, R.color.ard_gold) }
    private val red by lazy { ContextCompat.getColor(this, R.color.ard_red) }
    private val dark by lazy { ContextCompat.getColor(this, R.color.ard_black) }

    private val stateListener: (Boolean) -> Unit = { updateBubble(it) }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                ServiceCompat.startForeground(
                    this, NOTIF_ID, buildNotification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(NOTIF_ID, buildNotification())
            }
        } catch (e: Exception) {
            Log.e(TAG, "startForeground gagal", e)
            stopSelf(); return
        }

        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Izin tampil di atas aplikasi lain belum diberikan", Toast.LENGTH_LONG).show()
            stopSelf(); return
        }

        wm = getSystemService(WindowManager::class.java)
        showBubble()
        ScreenRecordService.addListener(stateListener)
        isShowing = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_HIDE) stopSelf()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        ScreenRecordService.removeListener(stateListener)
        pulse?.cancel()
        bubble?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        bubble = null
        isShowing = false
        super.onDestroy()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    @SuppressLint("ClickableViewAccessibility")
    private fun showBubble() {
        val size = dp(56)
        val container = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor((0xE6 shl 24) or (dark and 0x00FFFFFF))
                setStroke(dp(2), gold)
            }
            elevation = dp(6).toFloat()
            contentDescription = "Tombol rekam ARD"
        }
        val dot = View(this)
        container.addView(dot, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
        inner = dot

        val lp = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = resources.displayMetrics.widthPixels - size - dp(8)
            y = resources.displayMetrics.heightPixels / 3
        }
        params = lp

        // --- Sentuhan: ketuk, geser, tekan lama ---
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        val handler = Handler(Looper.getMainLooper())
        var startX = 0; var startY = 0
        var downRawX = 0f; var downRawY = 0f
        var dragging = false
        var longPressed = false
        val longPress = Runnable {
            longPressed = true
            Toast.makeText(this, "Tombol melayang disembunyikan", Toast.LENGTH_SHORT).show()
            stopSelf()
        }

        container.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = lp.x; startY = lp.y
                    downRawX = e.rawX; downRawY = e.rawY
                    dragging = false; longPressed = false
                    v.animate().scaleX(0.9f).scaleY(0.9f).setDuration(80).start()
                    handler.postDelayed(longPress, 700)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downRawX
                    val dy = e.rawY - downRawY
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragging = true
                        handler.removeCallbacks(longPress)
                    }
                    if (dragging) {
                        lp.x = startX + dx.toInt()
                        lp.y = startY + dy.toInt()
                        wm.updateViewLayout(v, lp)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(longPress)
                    v.animate().scaleX(1f).scaleY(1f).setDuration(80).start()
                    if (dragging) snapToEdge(v, lp)
                    else if (!longPressed && e.actionMasked == MotionEvent.ACTION_UP) onTap()
                }
            }
            true
        }

        wm.addView(container, lp)
        bubble = container
        updateBubble(ScreenRecordService.isRecording)
    }

    /** Tempelkan tombol ke tepi kiri/kanan terdekat. */
    private fun snapToEdge(v: View, lp: WindowManager.LayoutParams) {
        val screenW = resources.displayMetrics.widthPixels
        val target = if (lp.x + lp.width / 2 < screenW / 2) dp(8) else screenW - lp.width - dp(8)
        ValueAnimator.ofInt(lp.x, target).apply {
            duration = 200
            addUpdateListener {
                lp.x = it.animatedValue as Int
                if (v.isAttachedToWindow) wm.updateViewLayout(v, lp)
            }
            start()
        }
    }

    private fun onTap() {
        if (ScreenRecordService.isRecording) {
            ScreenRecordService.stop(this)
        } else {
            // Buka dialog izin rekam layar lewat activity transparan
            val i = Intent(this, ProjectionActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(i)
        }
    }

    /** Idle: titik merah bulat. Merekam: kotak merah (stop) + berkedip. */
    private fun updateBubble(recording: Boolean) {
        val dot = inner ?: return
        val container = bubble ?: return
        dot.background = GradientDrawable().apply {
            if (recording) {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(4).toFloat()
            } else {
                shape = GradientDrawable.OVAL
            }
            setColor(red)
        }
        (container.background as? GradientDrawable)?.setStroke(dp(2), if (recording) red else gold)

        pulse?.cancel(); dot.alpha = 1f
        if (recording) {
            pulse = ObjectAnimator.ofFloat(dot, View.ALPHA, 1f, 0.35f).apply {
                duration = 700
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                start()
            }
        }
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Tombol melayang", NotificationManager.IMPORTANCE_MIN)
        )
        val hideIntent = PendingIntent.getService(
            this, 10,
            Intent(this, FloatingButtonService::class.java).setAction(ACTION_HIDE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val openIntent = PendingIntent.getActivity(
            this, 11, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Tombol rekam melayang aktif")
            .setContentText("Ketuk tombol bulat untuk merekam atau berhenti")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentIntent(openIntent)
            .addAction(0, "Sembunyikan", hideIntent)
            .setOngoing(true)
            .build()
    }
}
