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
        const val CHANNEL_ICON_A = "ch_icon_a"
        const val CHANNEL_ICON_B = "ch_icon_b"

        const val NOTIF_ID_KEEPALIVE = 1001
        const val NOTIF_ID_ICON_A = 2001
        const val NOTIF_ID_ICON_B = 2002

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

        val showB = lockdownActive
        val showA = vpnActive && !(hideAWhenB && lockdownActive)

        val nm = getSystemService(NotificationManager::class.java)
        if (nm != null) {
            if (showA) {
                nm.notify(NOTIF_ID_ICON_A, buildIconANotification())
            } else {
                nm.cancel(NOTIF_ID_ICON_A)
            }

            if (showB) {
                nm.notify(NOTIF_ID_ICON_B, buildIconBNotification())
            } else {
                nm.cancel(NOTIF_ID_ICON_B)
            }
        }

        sendStateBroadcast()
    }

    private fun cancelStatusIcons() {
        val nm = getSystemService(NotificationManager::class.java)
        nm?.cancel(NOTIF_ID_ICON_A)
        nm?.cancel(NOTIF_ID_ICON_B)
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
            description = "维持后台状态监测运行（可在系统通知中关闭其状态栏显示）"
            setShowBadge(false)
            enableLights(false)
            enableVibration(false)
            setSound(null, null)
        }

        val chIconA = NotificationChannel(
            CHANNEL_ICON_A,
            "图标 A（空心圆环）",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "通道激活时在状态栏显示空心圆环"
            setShowBadge(false)
            enableLights(false)
            enableVibration(false)
            setSound(null, null)
        }

        val chIconB = NotificationChannel(
            CHANNEL_ICON_B,
            "图标 B（双竖线）",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "阻断开启时在状态栏显示双竖线"
            setShowBadge(false)
            enableLights(false)
            enableVibration(false)
            setSound(null, null)
        }

        nm.createNotificationChannel(chKeepalive)
        nm.createNotificationChannel(chIconA)
        nm.createNotificationChannel(chIconB)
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
            .setGroup("grp_keepalive")
            .setSortKey("9")
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setContentIntent(mainPendingIntent())
            .build()
    }

    private fun buildIconANotification(): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ICON_A)
            .setSmallIcon(R.drawable.ic_stat_ring)
            .setContentTitle("状态 A")
            .setContentText("已激活")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setGroup("grp_state_a")
            .setSortKey("1")
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(mainPendingIntent())
            .build()
    }

    private fun buildIconBNotification(): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ICON_B)
            .setSmallIcon(R.drawable.ic_stat_bars)
            .setContentTitle("状态 B")
            .setContentText("已锁定")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setGroup("grp_state_b")
            .setSortKey("2")
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(mainPendingIntent())
            .build()
    }
}
