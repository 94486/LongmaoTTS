package com.longmao.tts.share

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
import com.longmao.tts.App
import com.longmao.tts.R
import com.longmao.tts.ui.MainActivity

/**
 * 共享服务前台服务（connectedDevice）：保持 TCP 共享服务在后台可用，并在通知栏展示地址/配对码/连接状态。
 */
class ShareService : Service() {
    private val onChange: () -> Unit = { updateNotification() }

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        startForegroundCompat(buildNotification())
        ShareBus.addListener(onChange)
        val server = (application as App).graph.shareServer
        Thread({ server.start() }, "LongmaoShareStart").start()
    }

    override fun onDestroy() {
        ShareBus.removeListener(onChange)
        runCatching { (application as App).graph.shareServer.stop() }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun updateNotification() {
        runCatching { NotificationManagerCompat.from(this).notify(NOTIFY_ID, buildNotification()) }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(CHANNEL_ID, "TTS 共享服务", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "在局域网内向其它设备提供文字转语音"
                    setShowBadge(false)
                }
                nm.createNotificationChannel(ch)
            }
        }
    }

    private fun buildNotification(): Notification {
        val status = (application as App).graph.shareServer.status()
        val title = when {
            !status.running -> "龙猫TTS 共享服务未启动"
            status.serving -> "龙猫TTS 正在为 ${status.clientName ?: "客户端"} 朗读"
            status.clientConnected -> "龙猫TTS 已连接 ${status.clientName ?: "客户端"}"
            else -> "龙猫TTS 共享服务运行中"
        }
        val addr = if (status.addresses.isEmpty()) "未连接局域网" else status.addresses.joinToString(" / ") { "$it:${status.port}" }
        val text = buildString {
            append(addr)
            if (status.running) append(" · 配对码 ${status.pairCode}")
            status.activeVoiceName?.let { append(" · 音色「$it」") }
            if (!status.running && status.lastError != null) append(" · ${status.lastError}")
        }
        val open = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val pi = PendingIntent.getActivity(
            this, 0, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, ShareService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_share)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(pi)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, "停止共享", stop)
            .build()
    }

    private fun startForegroundCompat(notification: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFY_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            } else {
                startForeground(NOTIFY_ID, notification)
            }
        } catch (_: Throwable) {
            // 某些 ROM 限制后台启动前台服务；服务逻辑仍可在进程内存活一段时间
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            SharePrefs(this).enabled = false
            runCatching { (application as App).graph.shareServer.stop() }
            stopForegroundCompat()
            stopSelf()
            return START_NOT_STICKY
        }
        updateNotification()
        return START_STICKY
    }

    private fun stopForegroundCompat() {
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Throwable) {
        }
    }

    companion object {
        private const val CHANNEL_ID = "longmao_share_service"
        private const val NOTIFY_ID = 0x5348
        const val ACTION_STOP = "com.longmao.tts.share.STOP"

        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, ShareService::class.java))
            } catch (_: Throwable) {
            }
        }

        fun stop(context: Context) {
            SharePrefs(context).enabled = false
            runCatching { context.stopService(Intent(context, ShareService::class.java)) }
        }

        fun stopAction(context: Context) {
            runCatching { context.startService(Intent(context, ShareService::class.java).setAction(ACTION_STOP)) }
        }
    }
}