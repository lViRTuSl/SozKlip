package com.virtus.sozklip

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat

/** Uzun işler (görsel üretimi, video çizimi) sürerken uygulamayı ön planda tutar: ekran kapansa ya da başka uygulamaya geçilse de iş yarıda kalmaz. */
class WorkService : Service() {
    private var lock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val n = build(this, intent?.getStringExtra("text") ?: "Klip hazırlanıyor…", intent?.getIntExtra("p", -1) ?: -1)
        runCatching {
            ServiceCompat.startForeground(this, ID, n, if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0)
        }.onFailure { stopSelf(); return START_NOT_STICKY }
        if (lock == null) lock = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sozmuzik:work").apply { acquire(3 * 60 * 60_000L) }
        return START_NOT_STICKY
    }

    override fun onDestroy() { lock?.takeIf { it.isHeld }?.release(); lock = null; super.onDestroy() }

    companion object {
        private const val ID = 7; private const val CH = "work"
        private var running = false

        private fun build(ctx: Context, text: String, p: Int): Notification {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CH) == null)
                nm.createNotificationChannel(NotificationChannel(CH, "Klip hazırlama", NotificationManager.IMPORTANCE_LOW))
            val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            return NotificationCompat.Builder(ctx, CH).setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle("SözMüZiK KliP AI").setContentText(text).setOngoing(true).setOnlyAlertOnce(true)
                .setContentIntent(open).apply { if (p in 0..100) setProgress(100, p, false) else setProgress(0, 0, true) }.build()
        }

        fun start(ctx: Context, text: String) {
            if (running) return
            running = runCatching {
                val i = Intent(ctx, WorkService::class.java).putExtra("text", text)
                if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
            }.isSuccess
        }

        fun update(ctx: Context, text: String, p: Int) {
            if (!running) return
            runCatching { ctx.getSystemService(NotificationManager::class.java).notify(ID, build(ctx, text, p)) }
        }

        fun stop(ctx: Context) {
            if (!running) return
            running = false
            runCatching { ctx.stopService(Intent(ctx, WorkService::class.java)) }
        }
    }
}
