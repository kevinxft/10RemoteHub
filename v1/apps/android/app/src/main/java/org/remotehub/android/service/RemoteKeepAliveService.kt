package org.remotehub.android.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.content.ContextCompat
import org.remotehub.android.R
import org.remotehub.android.ui.MainActivity

/**
 * Lightweight silent foreground service started while [RemoteAccessibilityService] is active.
 * Prevents OEM background freezers (e.g. Xiaomi HyperOS Millet / SmartPower) from freezing our
 * process and causing `AccessibilityService.onKeyEvent` dispatch timeouts in WeChat / Douyin / SMS!
 */
class RemoteKeepAliveService : Service() {

    companion object {
        private const val CHANNEL_ID = "remotehub_keepalive"
        private const val NOTIFICATION_ID = 1001

        fun start(context: Context) {
            runCatching {
                val intent = Intent(context.applicationContext, RemoteKeepAliveService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.applicationContext.startForegroundService(intent)
                } else {
                    context.applicationContext.startService(intent)
                }
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.applicationContext.stopService(
                    Intent(context.applicationContext, RemoteKeepAliveService::class.java)
                )
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel()
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val pi = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("10RemoteHub 遥控器运行中")
            .setContentText("正在后台保持遥控器按键响应")
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()

        val started = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val hasBtConnect = ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.BLUETOOTH_CONNECT,
                ) == PackageManager.PERMISSION_GRANTED
                val fgsType = if (hasBtConnect) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                } else {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                }
                startForeground(NOTIFICATION_ID, notification, fgsType)
                Log.i("10RemoteHub", "RemoteKeepAliveService started fgsType=$fgsType")
            } else {
                startForeground(NOTIFICATION_ID, notification)
                Log.i("10RemoteHub", "RemoteKeepAliveService started legacy")
            }
            true
        }.getOrElse { err ->
            Log.w("10RemoteHub", "RemoteKeepAliveService startForeground failed: ${err.message}")
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    startForeground(
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                    )
                    Log.i("10RemoteHub", "RemoteKeepAliveService fallback specialUse started")
                    true
                } else {
                    false
                }
            }.getOrElse {
                stopSelf()
                false
            }
        }
        return if (started) START_STICKY else START_NOT_STICKY
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "遥控器后台保活",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                setShowBadge(false)
                description = "防止系统在后台冻结遥控器按键接管服务"
            }
            nm.createNotificationChannel(ch)
        }
    }
}
