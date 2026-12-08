package com.fy.facetranslate.call

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.fy.facetranslate.MainActivity
import com.fy.facetranslate.R

/**
 * Keeps the AI Call alive in the background with microphone, camera, and/or MediaProjection
 * foreground service types dynamically matched to currently active & granted capabilities.
 */
class CallForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_HANG_UP -> {
                CallManager.endCall()
                stopSelfCleanly()
            }
            ACTION_STOP -> {
                stopSelfCleanly()
            }
            ACTION_START_SCREEN_CAPTURE -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val resultData = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                val fgsTypes = intent.getIntExtra(EXTRA_FGS_TYPES, 0) or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                val statusText = intent.getStringExtra(EXTRA_STATUS_TEXT) ?: "正在共享屏幕"
                promoteForeground(fgsTypes, statusText)
                if (resultCode == Activity.RESULT_OK && resultData != null) {
                    val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                    val projection = runCatching { mpm.getMediaProjection(resultCode, resultData) }.getOrNull()
                    if (projection != null) {
                        CallManager.onMediaProjectionReady(projection)
                    } else {
                        CallManager.onScreenShareFailed("无法启动屏幕录制")
                    }
                } else {
                    CallManager.onScreenShareFailed("已取消屏幕录制")
                }
            }
            else -> {
                val fgsTypes = intent?.getIntExtra(EXTRA_FGS_TYPES, 0) ?: 0
                val statusText = intent?.getStringExtra(EXTRA_STATUS_TEXT) ?: "AI 通话进行中"
                if (fgsTypes == 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    stopSelfCleanly()
                } else {
                    promoteForeground(fgsTypes, statusText)
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun promoteForeground(fgsTypes: Int, statusText: String) {
        val notification = buildNotification(statusText)
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsTypes)
        } catch (_: SecurityException) {
            // Fall back to microphone-only if camera/projection type was rejected by OS policy.
            val fallback = fgsTypes and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            if (fallback != 0) {
                runCatching { ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fallback) }
            } else {
                stopSelfCleanly()
            }
        }
    }

    private fun stopSelfCleanly() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun ensureChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "AI 实时通话",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "保持 AI 实时语音、摄像头与屏幕共享通话在后台持续运行"
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(statusText: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(MainActivity.EXTRA_OPEN_CALL, true)
        }
        val openPending = PendingIntent.getActivity(
            this,
            100,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val hangUpIntent = Intent(this, CallForegroundService::class.java).apply {
            action = ACTION_HANG_UP
        }
        val hangUpPending = PendingIntent.getService(
            this,
            101,
            hangUpIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle("AI 实时通话")
            .setContentText(statusText)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openPending)
            .addAction(0, "返回通话", openPending)
            .addAction(0, "挂断", hangUpPending)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "ai_call_channel"
        private const val NOTIFICATION_ID = 2001

        const val ACTION_UPDATE = "com.fy.facetranslate.call.UPDATE"
        const val ACTION_START_SCREEN_CAPTURE = "com.fy.facetranslate.call.START_SCREEN_CAPTURE"
        const val ACTION_HANG_UP = "com.fy.facetranslate.call.HANG_UP"
        const val ACTION_STOP = "com.fy.facetranslate.call.STOP"

        const val EXTRA_FGS_TYPES = "fgs_types"
        const val EXTRA_STATUS_TEXT = "status_text"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"

        fun sync(context: Context, fgsTypes: Int, statusText: String) {
            if (fgsTypes == 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                stop(context)
                return
            }
            val intent = Intent(context, CallForegroundService::class.java).apply {
                action = ACTION_UPDATE
                putExtra(EXTRA_FGS_TYPES, fgsTypes)
                putExtra(EXTRA_STATUS_TEXT, statusText)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun startScreenCapture(
            context: Context,
            resultCode: Int,
            resultData: Intent,
            fgsTypes: Int,
            statusText: String,
        ) {
            val intent = Intent(context, CallForegroundService::class.java).apply {
                action = ACTION_START_SCREEN_CAPTURE
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, resultData)
                putExtra(EXTRA_FGS_TYPES, fgsTypes)
                putExtra(EXTRA_STATUS_TEXT, statusText)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, CallForegroundService::class.java))
        }
    }
}
