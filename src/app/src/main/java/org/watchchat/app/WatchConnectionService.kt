package org.watchchat.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.Looper
import android.os.PowerManager

class WatchConnectionService : Service() {
    companion object {
        internal const val REALTIME_PREFERENCE = "backgroundConnection.realtime"
        private const val PLAYBACK_WAKE_TIMEOUT_MS = 10 * 60_000L
    }

    private val controller get() = (application as WatchChatApplication).watchControl
    private val speech get() = (application as WatchChatApplication).backgroundSpeech
    private val taskWatch get() = (application as WatchChatApplication).taskWatch
    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }
    private val prefs by lazy { getSharedPreferences("connection", MODE_PRIVATE) }
    private val wakeLock by lazy {
        getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WatchChat:backgroundConnection")
            .apply { setReferenceCounted(false) }
    }
    private var watchingNetwork = false
    private var network: Network? = null
    private var reading = false
    private var wakeMode: WakeMode? = null
    private enum class WakeMode { REALTIME, PLAYBACK }
    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == REALTIME_PREFERENCE) updateWakeLock()
    }
    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(available: Network) {
            if (!watchingNetwork) return
            network = available
            updateWakeLock()
            controller.networkAvailable()
        }

        override fun onLost(lost: Network) {
            if (network != lost) return
            network = null
            updateWakeLock()
        }
    }

    @Suppress("WakelockTimeout") // Continuous holding is explicitly enabled by the user.
    private fun updateWakeLock() {
        val mode = when {
            watchingNetwork && network != null && prefs.getBoolean(REALTIME_PREFERENCE, false) ->
                WakeMode.REALTIME
            watchingNetwork && reading -> WakeMode.PLAYBACK
            else -> null
        }
        if (wakeMode == mode) return
        if (wakeLock.isHeld) wakeLock.release()
        wakeMode = mode
        when (mode) {
            WakeMode.REALTIME -> wakeLock.acquire()
            WakeMode.PLAYBACK -> wakeLock.acquire(PLAYBACK_WAKE_TIMEOUT_MS)
            null -> Unit
        }
    }

    override fun onBind(intent: Intent?) = null

    internal fun setReading(reading: Boolean) {
        this.reading = reading
        updateWakeLock()
        val channel = "watch_background_connection"
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(channel, "后台连接", NotificationManager.IMPORTANCE_LOW)
        )
        val launch = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = Notification.Builder(this, channel)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("WatchChat 后台连接")
            .setContentText(if (reading) "正在朗读新回复" else "正在维持与已配对电脑的连接")
            .setContentIntent(launch)
            .setOngoing(true)
            .build()
        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        if (reading) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        startForeground(4101, notification, type)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        setReading(reading)
        controller.setBackgroundActive(true)
        if (!controller.connectionServiceRequested()) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        speech.attachService(this)
        taskWatch.attachService(true)
        if (!watchingNetwork) {
            watchingNetwork = true
            connectivity.registerDefaultNetworkCallback(callback, Handler(Looper.getMainLooper()))
            prefs.registerOnSharedPreferenceChangeListener(preferenceListener)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        taskWatch.attachService(false)
        speech.attachService(null)
        if (watchingNetwork) {
            watchingNetwork = false
            prefs.unregisterOnSharedPreferenceChangeListener(preferenceListener)
            connectivity.unregisterNetworkCallback(callback)
            updateWakeLock()
        }
        controller.setBackgroundActive(false)
        super.onDestroy()
    }
}
