package com.longmao.tts.reader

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
import com.longmao.tts.R
import com.longmao.tts.ui.MainActivity

/** 阅读朗读前台服务：保证退到后台后继续合成/播放，并提供通知栏暂停、继续、停止。 */
class ReaderService : Service() {
    override fun onCreate() {
        super.onCreate()
        isRunning = true
        ensureChannel()
    }

    override fun onDestroy() {
        isRunning = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val controller = ReaderController.get(applicationContext)
        if (intent == null && !controller.state.playing) {
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_STOP -> {
                controller.stop()
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE -> {
                controller.togglePause()
                val state = controller.state
                if (!state.playing) {
                    stopForegroundCompat()
                    stopSelf()
                    return START_NOT_STICKY
                }
                notifyNow(buildNotification(state))
                return START_NOT_STICKY
            }
        }
        val notification = buildNotification(controller.state)
        if (intent?.action == ACTION_UPDATE) {
            notifyNow(notification)
        } else {
            startForegroundCompat(notification)
        }
        return START_NOT_STICKY
    }

    private fun startForegroundCompat(notification: android.app.Notification) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (_: Throwable) {
            // 某些 ROM 对后台启动前台服务有限制：通知失败不影响进程内播放
        }
    }

    private fun stopForegroundCompat() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        } catch (_: Throwable) {
        }
    }

    private fun notifyNow(notification: android.app.Notification) {
        try {
            NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, notification)
        } catch (_: Throwable) {
        }
    }

    private fun buildNotification(state: ReaderState): android.app.Notification {
        val open = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(MainActivity.EXTRA_OPEN_READER, true)
        }
        val contentIntent = PendingIntent.getActivity(
            this, REQ_OPEN, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val toggleIntent = Intent(this, ReaderService::class.java).setAction(ACTION_TOGGLE)
        val togglePi = PendingIntent.getService(
            this, REQ_TOGGLE, toggleIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = Intent(this, ReaderService::class.java).setAction(ACTION_STOP)
        val stopPi = PendingIntent.getService(
            this, REQ_STOP, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val title = if (state.bookTitle.isBlank()) "龙猫朗读" else "龙猫朗读 · ${state.bookTitle}"
        val status = when {
            state.paused -> "已暂停"
            state.busy -> "正在朗读"
            else -> "准备中"
        }
        val chapter = state.chapterTitle.ifBlank { "阅读" }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title)
            .setContentText("$chapter · $status")
            .setContentIntent(contentIntent)
            .setOngoing(state.playing)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(
                android.R.drawable.ic_media_pause,
                if (state.paused) "继续" else "暂停",
                togglePi
            )
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "停止", stopPi)
            .build()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "阅读朗读",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "后台连续朗读 TXT 书籍的播放控制"
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    companion object {
        const val CHANNEL_ID = "longmao_reader_playback"
        const val NOTIFICATION_ID = 4201
        private const val ACTION_SHOW = "com.longmao.tts.reader.SHOW"
        private const val ACTION_UPDATE = "com.longmao.tts.reader.UPDATE"
        private const val ACTION_TOGGLE = "com.longmao.tts.reader.TOGGLE"
        private const val ACTION_STOP = "com.longmao.tts.reader.STOP"
        private const val REQ_OPEN = 11
        private const val REQ_TOGGLE = 12
        private const val REQ_STOP = 13

        @Volatile
        private var isRunning = false

        fun start(context: Context) {
            try {
                val i = Intent(context, ReaderService::class.java).setAction(ACTION_SHOW)
                ContextCompat.startForegroundService(context, i)
            } catch (_: Throwable) {
            }
        }

        fun update(context: Context) {
            if (!isRunning) return
            try {
                val i = Intent(context, ReaderService::class.java).setAction(ACTION_UPDATE)
                context.startService(i)
            } catch (_: Throwable) {
                // Android 8+ 后台不允许普通 startService 时忽略，通知在下次前台状态刷新时纠正
            }
        }

        fun stop(context: Context) {
            isRunning = false
            try {
                context.stopService(Intent(context, ReaderService::class.java))
            } catch (_: Throwable) {
            }
        }
    }
}
