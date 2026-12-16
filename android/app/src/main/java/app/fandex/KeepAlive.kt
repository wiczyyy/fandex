package app.fandex

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

// Keeps a download (and the unpacking after it) going while the screen is
// off or another app is open. Android pauses or stops apps it thinks are idle;
// a "Downloading…" notification marks FanDex as busy, and the locks keep the
// processor and Wi-Fi awake until the work is done.
class KeepAlive : Service() {
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val n = build(this, intent?.getStringExtra("title") ?: "Downloading", intent?.getStringExtra("text") ?: "", intent?.getIntExtra("pct", -1) ?: -1)
        runCatching {
            if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else startForeground(ID, n)
        }
        if (wake == null) runCatching {
            wake = (getSystemService(POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FanDex:download").apply { acquire(3 * 60 * 60 * 1000L) }
            @Suppress("DEPRECATION")
            wifi = (applicationContext.getSystemService(WIFI_SERVICE) as WifiManager)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "FanDex:download").apply { acquire() }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        runCatching { wake?.takeIf { it.isHeld }?.release() }
        runCatching { wifi?.takeIf { it.isHeld }?.release() }
        super.onDestroy()
    }

    companion object {
        private const val ID = 4107
        private const val CHANNEL = "downloads"
        @Volatile private var running = false
        private var lastPct = -2
        private var lastAt = 0L

        private fun build(c: Context, title: String, text: String, pct: Int): Notification {
            val nm = c.getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null)
                nm.createNotificationChannel(NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW))
            val open = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(c, CHANNEL) else @Suppress("DEPRECATION") Notification.Builder(c)
            return b.setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(title).setContentText(text).setOngoing(true).setOnlyAlertOnce(true)
                .setContentIntent(open)
                .setProgress(100, pct.coerceAtLeast(0), pct < 0).build()
        }

        fun start(c: Context, title: String) {
            running = true; lastPct = -2
            runCatching {
                val i = Intent(c, KeepAlive::class.java).putExtra("title", title).putExtra("text", "Starting…")
                if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
            }
        }

        /** Updates the notification's progress (at most a few times a second). */
        fun progress(c: Context, title: String, text: String, pct: Int) {
            if (!running) return
            val now = System.currentTimeMillis()
            if (pct == lastPct || now - lastAt < 700) return
            lastPct = pct; lastAt = now
            runCatching { c.getSystemService(NotificationManager::class.java).notify(ID, build(c, title, text, pct)) }
        }

        fun stop(c: Context) {
            if (!running) return
            running = false
            runCatching { c.stopService(Intent(c, KeepAlive::class.java)) }
        }
    }
}
