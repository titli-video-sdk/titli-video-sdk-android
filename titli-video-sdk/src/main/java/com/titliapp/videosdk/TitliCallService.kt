package com.titliapp.videosdk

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
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference

/**
 * Keeps an ongoing call alive while the app is in the background: an ongoing "Call in progress" notification with a
 * timer and an End button. [TitliCall.join] starts it when `options.foregroundService` is true (default) and the call
 * stops it when it ends.
 *
 * Android 14+ (API 34) requires a foreground-service type that matches a granted permission: the service runs as
 * `microphone` when RECORD_AUDIO is granted, plus `camera` when CAMERA is granted and the camera is on. The library
 * manifest declares the service with `foregroundServiceType="microphone|camera"` and the FOREGROUND_SERVICE_MICROPHONE /
 * FOREGROUND_SERVICE_CAMERA permissions, so you do not need to add them.
 */
class TitliCallService : Service() {

    companion object {
        private const val TAG = "TitliCallService"
        const val CHANNEL_ID = "titli_video_sdk_calls"
        private const val NOTIFICATION_ID = 0x7171
        private const val ACTION_START = "com.titliapp.videosdk.START"
        private const val ACTION_UPDATE = "com.titliapp.videosdk.UPDATE"
        private const val ACTION_END = "com.titliapp.videosdk.END"

        @Volatile private var current: WeakReference<TitliCall>? = null
        @Volatile private var running = false

        internal fun start(context: Context, call: TitliCall) {
            if (!hasPermission(context, Manifest.permission.RECORD_AUDIO) && !hasPermission(context, Manifest.permission.CAMERA)) {
                Log.i(TAG, "No microphone or camera permission; not starting the foreground service")
                return
            }
            current = WeakReference(call)
            try {
                ContextCompat.startForegroundService(context, Intent(context, TitliCallService::class.java).setAction(ACTION_START))
            } catch (e: Exception) {
                // e.g. ForegroundServiceStartNotAllowedException when the app is already in the background
                Log.w(TAG, "Could not start the foreground service", e)
            }
        }

        internal fun update(context: Context, call: TitliCall) {
            if (!running || current?.get() !== call) return
            try {
                context.startService(Intent(context, TitliCallService::class.java).setAction(ACTION_UPDATE))
            } catch (_: Exception) { }
        }

        internal fun stop(context: Context) {
            current = null
            if (!running) return
            context.stopService(Intent(context, TitliCallService::class.java))
        }

        private fun hasPermission(c: Context, p: String) = ContextCompat.checkSelfPermission(c, p) == PackageManager.PERMISSION_GRANTED
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var startedAt = System.currentTimeMillis()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val call = current?.get()
        when (intent?.action) {
            ACTION_END -> {
                scope.launch { call?.leave(); stopSelf() }
                return START_NOT_STICKY
            }
            ACTION_START -> startedAt = System.currentTimeMillis()
        }
        if (call == null || call.state.value == TitliCallState.ENDED) {
            // Must still call startForeground once after startForegroundService, then stop.
            promote(null)
            stopSelf()
            return START_NOT_STICKY
        }
        promote(call)
        running = true
        return START_NOT_STICKY
    }

    private fun promote(call: TitliCall?) {
        ensureChannel()
        var type = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (hasPermission(this, Manifest.permission.RECORD_AUDIO)) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            if (call != null && !call.isAudioOnly && call.isCameraEnabled.value && hasPermission(this, Manifest.permission.CAMERA)) {
                type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            }
            if (type == 0 && hasPermission(this, Manifest.permission.CAMERA)) type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        }
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(call), type)
        } catch (e: Exception) {
            Log.w(TAG, "startForeground failed", e)
            stopSelf()
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, getString(R.string.titli_notification_channel), NotificationManager.IMPORTANCE_LOW).apply {
                    setShowBadge(false)
                },
            )
        }
    }

    private fun buildNotification(call: TitliCall?): Notification {
        val launch = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
        }
        val pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val content = launch?.let { PendingIntent.getActivity(this, 0, it, pendingFlags) }
        val end = PendingIntent.getService(this, 1, Intent(this, TitliCallService::class.java).setAction(ACTION_END), pendingFlags)
        val since = call?.let { System.currentTimeMillis() - it.durationSeconds() * 1000 } ?: startedAt
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.titli_ic_call)
            .setContentTitle(call?.notificationTitle ?: getString(R.string.titli_call))
            .setContentText(getString(R.string.titli_call_in_progress))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setUsesChronometer(true)
            .setWhen(since)
            .setShowWhen(true)
            .setContentIntent(content)
            .addAction(R.drawable.titli_ic_call_end, getString(R.string.titli_end), end)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // The user swiped the app away: end the call instead of leaving a headless one running.
        val call = current?.get()
        scope.launch { call?.leave(); stopSelf() }
    }

    override fun onDestroy() {
        running = false
        scope.cancel()
        super.onDestroy()
    }
}
