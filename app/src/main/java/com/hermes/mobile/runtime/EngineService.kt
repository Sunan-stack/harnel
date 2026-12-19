package com.hermes.mobile.runtime

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import com.hermes.mobile.AppTier

/**
 * 后台服务：保证 dsh web 常驻。
 * 平时不进入前台、不显示常驻通知；只有打开 DeepSeek 账号授权页时才显示一条提醒授权的通知。
 */
class EngineService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, AppTier.name, NotificationManager.IMPORTANCE_LOW),
            )
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val authAction = intent?.action == ACTION_AUTH
        if (authAction) {
            lastAuthNeeded = intent.getBooleanExtra(EXTRA_AUTH, false)
        }
        // 授权页打开时显示提醒通知，普通启动不显示常驻通知
        if (lastAuthNeeded) {
            startForeground(NOTIFICATION_ID, notification("需要在页面登录 DeepSeek 账号完成授权"))
        } else {
            stopForeground(STOP_FOREGROUND_REMOVE)
            manager.cancel(NOTIFICATION_ID)
        }
        // 进程被杀后系统按 START_STICKY 拉起服务：此时没有 Activity 来触发启动，
        // 这里补一次，否则服务活着但 dsh 并没有起来。
        // 切换授权页通知只是改通知状态，不能顺带拉起或重启 dsh（尤其失败状态下会绕过自愈上限）。
        if (!authAction) {
            DshServer.start()
        }
        return START_STICKY
    }

    private fun notification(text: String): Notification = Notification.Builder(this, CHANNEL_ID)
        .setContentTitle(AppTier.name)
        .setContentText(text)
        .setSmallIcon(android.R.drawable.stat_notify_sync)
        .setOngoing(true)
        .build()

    companion object {
        private const val CHANNEL_ID = "dsh_engine"
        private const val NOTIFICATION_ID = 1001
        private const val ACTION_AUTH = "com.hermes.mobile.AUTH_STATE"
        private const val EXTRA_AUTH = "auth_needed"
        @Volatile
        private var lastAuthNeeded = false

        /** 平时用普通 startService，不触发前台服务常驻通知。 */
        fun start(context: Context) {
            runCatching {
                context.startService(Intent(context, EngineService::class.java))
            }
        }

        /** 只有授权页打开时才显示通知，回到应用页面后立即移除。 */
        fun setAuthNeeded(context: Context, needed: Boolean) {
            if (needed == lastAuthNeeded) return
            runCatching {
                context.startService(
                    Intent(context, EngineService::class.java)
                        .setAction(ACTION_AUTH)
                        .putExtra(EXTRA_AUTH, needed),
                )
                lastAuthNeeded = needed
            }
        }

        fun stop(context: Context) {
            lastAuthNeeded = false
            runCatching { context.stopService(Intent(context, EngineService::class.java)) }
        }
    }
}
