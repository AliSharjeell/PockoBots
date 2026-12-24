package dev.pocket.agent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper

/**
 * Foreground service required on Android 10+ (API 29+) while capturing a MediaProjection frame.
 *
 * Started right before acquiring the MediaProjection and stopped immediately after the single frame
 * is captured. Callers use [startAndThen] so [MediaProjectionManager.getMediaProjection] never
 * races ahead of [startForeground].
 */
class ScreenCaptureService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager?.createNotificationChannel(
            NotificationChannel(CHANNEL, "Screenshots", NotificationManager.IMPORTANCE_LOW)
        )
        val notification: Notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("PockoBots · Screenshot")
            .setContentText("Taking one picture of the screen")
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(ID, notification)
        }
        val callback = pendingReady
        pendingReady = null
        if (callback != null) {
            Handler(Looper.getMainLooper()).post(callback)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        pendingReady = null
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (ignored: Exception) {}
        super.onDestroy()
    }

    companion object {
        private const val ID = 7
        private const val CHANNEL = "screen-capture"
        @Volatile private var pendingReady: Runnable? = null

        /** Starts the media-projection FGS on API 29+ and invokes [ready] once foregrounded. */
        @JvmStatic
        fun startAndThen(context: Context, ready: Runnable) {
            if (Build.VERSION.SDK_INT < 29) {
                ready.run()
                return
            }
            pendingReady = ready
            try {
                context.startForegroundService(Intent(context, ScreenCaptureService::class.java))
            } catch (error: Exception) {
                pendingReady = null
                ready.run()
            }
        }

        /** Stops the screenshot FGS if running. */
        @JvmStatic
        fun stop(context: Context) {
            pendingReady = null
            if (Build.VERSION.SDK_INT >= 29) {
                try { context.stopService(Intent(context, ScreenCaptureService::class.java)) } catch (ignored: Exception) {}
            }
        }
    }
}
