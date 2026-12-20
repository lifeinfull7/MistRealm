package com.local.statusmark

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

class StatusMonitorService : Service() {

    companion object {
        const val CHANNEL_KEEPALIVE = "ch_keepalive"
        const val CHANNEL_STATUS_ICON = "ch_status_icon"

        const val NOTIF_ID_KEEPALIVE = 1001
        const val NOTIF_ID_STATUS = 2001

        // Cleanup old v1.0.0 notification ID if upgraded in-place
        private const val LEGACY_NOTIF_ID_B = 2002

        const val ACTION_START = "com.local.statusmark.ACTION_START"
        const val ACTION_REFRESH = "com.local.statusmark.ACTION_REFRESH"
        const val ACTION_STOP = "com.local.statusmark.ACTION_STOP"
        const val ACTION_STATE_UPDATED = "com.local.statusmark.ACTION_STATE_UPDATED"

        @Volatile
        var isRunning: Boolean = false
            private set

        fun start(context: Context) {
            val intent = Intent(context, StatusMonitorService::class.java).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun refresh(context: Context) {
            if (!isRunning) return
            val intent = Intent(context, StatusMonitorService::class.java).apply {
                action = ACTION_REFRESH
            }
            context.startService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, StatusMonitorService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val activeVpnNetworks = mutableSetOf<Network>()
    private var connectivityManager: ConnectivityManager? = null
    private var vpnCallbackRegistered = false
    private var observerRegistered = false

    private val refreshRunnable = Runnable {
        applyCurrentState()
    }

    private val vpnNetworkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            mainHandler.post {
                activeVpnNetworks.add(network)
                scheduleRefresh(150L)
            }
        }

        override fun onLost(network: Network) {
            mainHandler.post {
                activeVpnNetworks.remove(network)
                scheduleRefresh(250L)
            }
        }

        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            mainHandler.post {
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                    activeVpnNetworks.add(network)
                } else {
                    activeVpnNetworks.remove(network)
                }
                scheduleRefresh(150L)
            }
        }
    }

    private val lockdownObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            scheduleRefresh(100L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        createNotificationChannels()
        startForeground(NOTIF_ID_KEEPALIVE, buildKeepaliveNotification())

        connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        registerMonitors()
        applyCurrentState()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                Prefs.setMonitorEnabled(this, false)
                cancelStatusIcons()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_REFRESH, ACTION_START, null -> {
                applyCurrentState()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        mainHandler.removeCallbacks(refreshRunnable)
        unregisterMonitors()
        cancelStatusIcons()
        sendStateBroadcast()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun registerMonitors() {
        connectivityManager?.let { cm ->
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
            runCatching {
                cm.registerNetworkCallback(request, vpnNetworkCallback)
                vpnCallbackRegistered = true
            }
        }

        runCatching {
            val uri = Settings.Secure.getUriFor(StatusProbe.KEY_ALWAYS_ON_LOCKDOWN)
            contentResolver.registerContentObserver(uri, false, lockdownObserver)
            observerRegistered = true
        }
    }

    private fun unregisterMonitors() {
        if (vpnCallbackRegistered) {
            runCatching { connectivityManager?.unregisterNetworkCallback(vpnNetworkCallback) }
            vpnCallbackRegistered = false
        }
        if (observerRegistered) {
            runCatching { contentResolver.unregisterContentObserver(lockdownObserver) }
            observerRegistered = false
        }
    }

    private fun scheduleRefresh(delayMs: Long) {
        mainHandler.removeCallbacks(refreshRunnable)
        mainHandler.postDelayed(refreshRunnable, delayMs)
    }

    private fun applyCurrentState() {
        val snap = StatusProbe.snapshot(this)
        val vpnActive = snap.isVpnActive || activeVpnNetworks.isNotEmpty()
        val lockdownActive = snap.isLockdownActive
        val hideAWhenB = Prefs.isHideAWhenBActive(this)

        val nm = getSystemService(NotificationManager::class.java)
        if (nm != null) {
            nm.cancel(LEGACY_NOTIF_ID_B)

            val iconRes: Int? = when {
                vpnActive && lockdownActive -> {
                    if (hideAWhenB) R.drawable.ic_stat_bars else R.drawable.ic_stat_ring_bars
                }
                lockdownActive -> R.drawable.ic_stat_bars
                vpnActive -> R.drawable.ic_stat_ring
                else -> null
            }

            if (iconRes != null) {
                val title = when (iconRes) {
                    R.drawable.ic_stat_ring_bars -> "状态 A + B"
                    R.drawable.ic_stat_bars -> "状态 B"
                    else -> "状态 A"
                }
                val text = when (iconRes) {
                    R.drawable.ic_stat_ring_bars -> "通道已激活 · 阻断已锁定"
                    R.drawable.ic_stat_bars -> "阻断已锁定"
                    else -> "通道已激活"
                }
                nm.notify(NOTIF_ID_STATUS, buildStatusNotification(iconRes, title, text))
            } else {
                nm.cancel(NOTIF_ID_STATUS)
            }
        }

        sendStateBroadcast()
    }

    private fun cancelStatusIcons() {
        val nm = getSystemService(NotificationManager::class.java)
        nm?.cancel(NOTIF_ID_STATUS)
        nm?.cancel(LEGACY_NOTIF_ID_B)
    }

    private fun sendStateBroadcast() {
        val intent = Intent(ACTION_STATE_UPDATED).setPackage(packageName)
        sendBroadcast(intent)
    }

    private fun createNotificationChannels() {
        val nm = getSystemService(NotificationManager::class.java) ?: return

        val chKeepalive = NotificationChannel(
            CHANNEL_KEEPALIVE,
            "后台保活",
            NotificationManager.IMPORTANCE_MIN
        ).apply {
            description = "维持后台监测运行（建议在通知设置中关闭其状态栏图标）"
            setShowBadge(false)
            enableLights(false)
            enableVibration(false)
            setSound(null, null)
        }

        val chStatus = NotificationChannel(
            CHANNEL_STATUS_ICON,
            "状态图标（○ / || / ○||）",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "在状态栏实时显示通道与阻断状态图标"
            setShowBadge(false)
            enableLights(false)
            enableVibration(false)
            setSound(null, null)
        }

        nm.createNotificationChannel(chKeepalive)
        nm.createNotificationChannel(chStatus)
    }

    private fun mainPendingIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun buildKeepaliveNotification(): Notification {
        return NotificationCompat.Builder(this, CHANNEL_KEEPALIVE)
            .setSmallIcon(R.drawable.ic_stat_silent)
            .setContentTitle("状态监测运行中")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setContentIntent(mainPendingIntent())
            .build()
    }

    private fun buildStatusNotification(iconRes: Int, title: String, text: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_STATUS_ICON)
            .setSmallIcon(iconRes)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(mainPendingIntent())
            .build()
    }
}
