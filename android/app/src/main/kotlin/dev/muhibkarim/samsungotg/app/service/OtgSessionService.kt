package dev.muhibkarim.samsungotg.app.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import dev.muhibkarim.samsungotg.app.R

class OtgSessionService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, "USB OTG Sessions", NotificationManager.IMPORTANCE_LOW))
            val notif = NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_otg_launcher).setContentTitle("Universal Android Flasher")
                .setContentText(intent?.getStringExtra(EXTRA_STATUS) ?: "USB OTG session active").setOngoing(true).build()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            else startForeground(NOTIF_ID, notif)
            releaseWakeLock()
            wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "UniversalAndroidFlasher::OtgSession").apply { acquire(3_600_000L) }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() { releaseWakeLock(); super.onDestroy() }
    private fun releaseWakeLock() { runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }; wakeLock = null }

    companion object {
        const val CHANNEL_ID = "otg_session_channel"
        const val NOTIF_ID = 1042
        const val EXTRA_STATUS = "status"
        fun start(context: Context, status: String) { runCatching { context.startForegroundService(Intent(context, OtgSessionService::class.java).putExtra(EXTRA_STATUS, status)) } }
        fun stop(context: Context) { runCatching { context.stopService(Intent(context, OtgSessionService::class.java)) } }
    }
}
