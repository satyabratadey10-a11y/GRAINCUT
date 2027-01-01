package com.example.engine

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
import com.example.MainActivity
import com.example.R

/**
 * Keeps the GrainCut local MCP HTTP server and any in-progress MP4 export alive
 * while the app is backgrounded or the screen is turned off.
 * Holds a PARTIAL_WAKE_LOCK while an export job is actively rendering.
 */
class GrainCutMcpService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                releaseWakeLock()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_UPDATE -> {
                val text = intent.getStringExtra(EXTRA_STATUS) ?: "MCP Server listening"
                val exportActive = intent.getBooleanExtra(EXTRA_EXPORT_ACTIVE, false)
                if (exportActive) acquireWakeLock() else releaseWakeLock()
                startForegroundCompat(buildNotification(text))
                return START_STICKY
            }
            else -> {
                val text = intent?.getStringExtra(EXTRA_STATUS) ?: "MCP Server listening on 127.0.0.1:8765"
                val exportActive = intent?.getBooleanExtra(EXTRA_EXPORT_ACTIVE, false) ?: false
                if (exportActive) acquireWakeLock()
                startForegroundCompat(buildNotification(text))
                return START_STICKY
            }
        }
    }

    override fun onDestroy() {
        releaseWakeLock()
        super.onDestroy()
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun acquireWakeLock() {
        val current = wakeLock
        if (current != null && current.isHeld) return
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "GrainCut::ExportWakeLock").apply {
            setReferenceCounted(false)
            acquire(30 * 60 * 1000L) // safety timeout 30 min max
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        "GrainCut MCP & Export",
                        NotificationManager.IMPORTANCE_LOW
                    ).apply {
                        description = "Keeps local MCP server and background MP4 exports running"
                        setShowBadge(false)
                    }
                )
            }
        }
    }

    private fun buildNotification(contentText: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("GrainCut Studio")
            .setContentText(contentText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(pi)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "graincut_mcp_export_channel"
        private const val NOTIFICATION_ID = 4765
        private const val ACTION_START = "com.example.action.MCP_START"
        private const val ACTION_UPDATE = "com.example.action.MCP_UPDATE"
        private const val ACTION_STOP = "com.example.action.MCP_STOP"
        private const val EXTRA_STATUS = "status"
        private const val EXTRA_EXPORT_ACTIVE = "export_active"

        fun startOrUpdate(context: Context, status: String, exportActive: Boolean) {
            val intent = Intent(context, GrainCutMcpService::class.java).apply {
                action = ACTION_UPDATE
                putExtra(EXTRA_STATUS, status)
                putExtra(EXTRA_EXPORT_ACTIVE, exportActive)
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, GrainCutMcpService::class.java).apply { action = ACTION_STOP }
            runCatching { context.startService(intent) }
        }
    }
}
