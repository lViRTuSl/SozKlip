package com.virtus.sozklip.pc

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.virtus.sozklip.MainActivity
import com.virtus.sozklip.R
import com.virtus.sozklip.data.Gallery
import com.virtus.sozklip.data.Prefs
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import org.json.JSONObject
import java.io.File

/** Bilgisayardaki işleri arka planda izler; bitince videoyu galeriye indirir ve bildirim gönderir. */
@android.annotation.SuppressLint("MissingPermission")
class JobService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loop: Job? = null

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannels(this)
        val n = progressNote(this, "İşler takip ediliyor", null)
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(1, n)
        if (loop?.isActive != true) loop = scope.launch { run() }
        return START_STICKY
    }

    private suspend fun run() {
        val prefs = Prefs(this)
        val pc = PcClient(OkHttpClient()).also { it.host = prefs.pcHost }
        var idle = 0
        while (true) {
            try {
                val arr = org.json.JSONArray(pc.get("/jobs"))
                val seen = JSONObject(prefs.jobSeen)
                var active = 0; var line: String? = null; var prog = 0f
                for (k in 0 until arr.length()) {
                    val j = arr.getJSONObject(k); val id = j.getString("id"); val st = j.optString("status")
                    if (st == "queued" || st == "running") { active++; if (line == null) { line = "${j.optString("title")}: ${j.optString("step")}"; prog = j.optDouble("progress", 0.0).toFloat() } }
                    val prev = seen.optString(id)
                    if (st == "done" && prev != "done" && prev.isNotEmpty()) {
                        val f = File(cacheDir, "pc_$id.mp4")
                        pc.downloadTo("/jobs/$id/file?name=final.mp4", f)
                        val uri = Gallery.saveVideo(this, f, j.optString("title")); f.delete()
                        notifyDone(this, id.hashCode(), "Klip hazır: ${j.optString("title")}", "Galeriye kaydedildi. Açmak için dokun.",
                            Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    }
                    if (st == "error" && prev != "error" && prev.isNotEmpty())
                        notifyDone(this, id.hashCode(), "Klip hatası: ${j.optString("title")}", j.optString("error").take(120), null)
                    seen.put(id, st)
                }
                prefs.jobSeen = seen.toString()
                if (active == 0) { if (++idle >= 2) break } else idle = 0
                NotificationManagerCompat.from(this).runCatching { notify(1, progressNote(this@JobService, line ?: "İşler takip ediliyor", prog)) }
            } catch (_: Exception) { if (++idle >= 40) break }
            delay(15_000)
        }
        stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    companion object {
        fun start(ctx: Context) {
            val i = Intent(ctx, JobService::class.java)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun ensureChannels(ctx: Context) {
            if (Build.VERSION.SDK_INT < 26) return
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel("jobs", "Klip işleri", NotificationManager.IMPORTANCE_LOW))
            nm.createNotificationChannel(NotificationChannel("done", "Klip hazır", NotificationManager.IMPORTANCE_HIGH))
        }

        private fun openApp(ctx: Context) = PendingIntent.getActivity(ctx, 0,
            Intent(ctx, MainActivity::class.java).putExtra("openJobs", true).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        fun progressNote(ctx: Context, text: String, p: Float?): Notification =
            NotificationCompat.Builder(ctx, "jobs").setSmallIcon(R.drawable.ic_launcher).setContentTitle("SözKlip")
                .setContentText(text).setOngoing(true).setOnlyAlertOnce(true).setContentIntent(openApp(ctx))
                .apply { if (p != null) setProgress(100, (p * 100).toInt(), false) }.build()

        fun notifyDone(ctx: Context, id: Int, title: String, text: String, open: Intent?) {
            val pi = if (open != null) PendingIntent.getActivity(ctx, id, open, PendingIntent.FLAG_IMMUTABLE) else openApp(ctx)
            val n = NotificationCompat.Builder(ctx, "done").setSmallIcon(R.drawable.ic_launcher).setContentTitle(title)
                .setContentText(text).setAutoCancel(true).setContentIntent(pi).build()
            runCatching { NotificationManagerCompat.from(ctx).notify(id, n) }
        }
    }
}
