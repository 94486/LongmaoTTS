package com.longmao.tts.client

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
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/** 客户端阅读连续朗读前台服务：退到后台/锁屏时保持朗读进程存活，通知栏可停止。 */
class ClientReaderService : Service() {
    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            runCatching { ClientReaderController.get(applicationContext).stop() }
            stopSelf()
            return START_NOT_STICKY
        }
        val title = intent?.getStringExtra(EXTRA_TITLE).orEmpty()
        val notification = buildNotification(title)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFY_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else {
                startForeground(NOTIFY_ID, notification)
            }
        } catch (_: Throwable) {
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "阅读朗读", NotificationManager.IMPORTANCE_LOW).apply {
                        setShowBadge(false)
                    }
                )
            }
        }
    }

    private fun buildNotification(bookTitle: String): Notification {
        val open = Intent(this, ClientMainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(ClientMainActivity.EXTRA_OPEN_READER, true)
        }
        val pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stopPi = PendingIntent.getService(
            this, 1, Intent(this, ClientReaderService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val title = if (bookTitle.isBlank()) "龙猫朗读 · 客户端" else "龙猫朗读 · $bookTitle"
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(com.longmao.tts.R.drawable.ic_reader)
            .setContentTitle(title)
            .setContentText("正在通过服务端合成朗读")
            .setContentIntent(pi)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, "停止朗读", stopPi)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "longmao_client_reader"
        private const val NOTIFY_ID = 0x5245
        private const val EXTRA_TITLE = "title"
        const val ACTION_STOP = "com.longmao.tts.client.STOP_READER"

        fun start(context: Context, bookTitle: String) {
            try {
                val intent = Intent(context, ClientReaderService::class.java).putExtra(EXTRA_TITLE, bookTitle)
                ContextCompat.startForegroundService(context, intent)
            } catch (_: Throwable) {
            }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, ClientReaderService::class.java)) }
        }
    }
}