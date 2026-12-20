package com.local.statusmark

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch

class MainActivity : AppCompatActivity() {

    private lateinit var tvServiceState: TextView
    private lateinit var ivIconA: ImageView
    private lateinit var tvStatusA: TextView
    private lateinit var ivIconB: ImageView
    private lateinit var tvStatusB: TextView
    private lateinit var tvRawDebug: TextView
    private lateinit var swMonitor: MaterialSwitch
    private lateinit var swHideAWhenB: MaterialSwitch
    private lateinit var tvRuleDesc: TextView
    private lateinit var swAutoBoot: MaterialSwitch
    private lateinit var btnRefresh: MaterialButton
    private lateinit var btnNotifSettings: MaterialButton
    private lateinit var btnBatterySettings: MaterialButton

    private var updatingUi = false

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            enableMonitoring()
        } else {
            Prefs.setMonitorEnabled(this, false)
            refreshUi()
            Toast.makeText(this, "未授予通知权限，无法显示状态栏图标", Toast.LENGTH_SHORT).show()
        }
    }

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            refreshUi()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvServiceState = findViewById(R.id.tvServiceState)
        ivIconA = findViewById(R.id.ivIconA)
        tvStatusA = findViewById(R.id.tvStatusA)
        ivIconB = findViewById(R.id.ivIconB)
        tvStatusB = findViewById(R.id.tvStatusB)
        tvRawDebug = findViewById(R.id.tvRawDebug)
        swMonitor = findViewById(R.id.swMonitor)
        swHideAWhenB = findViewById(R.id.swHideAWhenB)
        tvRuleDesc = findViewById(R.id.tvRuleDesc)
        swAutoBoot = findViewById(R.id.swAutoBoot)
        btnRefresh = findViewById(R.id.btnRefresh)
        btnNotifSettings = findViewById(R.id.btnNotifSettings)
        btnBatterySettings = findViewById(R.id.btnBatterySettings)

        swMonitor.setOnCheckedChangeListener { _, isChecked ->
            if (updatingUi) return@setOnCheckedChangeListener
            if (isChecked) {
                requestNotificationAndStart()
            } else {
                Prefs.setMonitorEnabled(this, false)
                StatusMonitorService.stop(this)
                refreshUi()
            }
        }

        swHideAWhenB.setOnCheckedChangeListener { _, isChecked ->
            if (updatingUi) return@setOnCheckedChangeListener
            Prefs.setHideAWhenBActive(this, isChecked)
            StatusMonitorService.refresh(this)
            refreshUi()
        }

        swAutoBoot.setOnCheckedChangeListener { _, isChecked ->
            if (updatingUi) return@setOnCheckedChangeListener
            Prefs.setAutoBootEnabled(this, isChecked)
        }

        btnRefresh.setOnClickListener {
            StatusMonitorService.refresh(this)
            refreshUi()
        }

        btnNotifSettings.setOnClickListener {
            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            }
            runCatching { startActivity(intent) }.onFailure {
                Toast.makeText(this, "无法打开通知设置", Toast.LENGTH_SHORT).show()
            }
        }

        btnBatterySettings.setOnClickListener {
            val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            runCatching { startActivity(intent) }.onFailure {
                Toast.makeText(this, "请在系统应用管理中关闭耗电限制", Toast.LENGTH_SHORT).show()
            }
        }

        if (Prefs.isMonitorEnabled(this) && !StatusMonitorService.isRunning) {
            if (hasNotificationPermission()) {
                StatusMonitorService.start(this)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        ContextCompat.registerReceiver(
            this,
            stateReceiver,
            IntentFilter(StatusMonitorService.ACTION_STATE_UPDATED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        StatusMonitorService.refresh(this)
        refreshUi()
    }

    override fun onPause() {
        runCatching { unregisterReceiver(stateReceiver) }
        super.onPause()
    }

    private fun hasNotificationPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun requestNotificationAndStart() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasNotificationPermission()) {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            enableMonitoring()
        }
    }

    private fun enableMonitoring() {
        Prefs.setMonitorEnabled(this, true)
        StatusMonitorService.start(this)
        refreshUi()
    }

    private fun refreshUi() {
        val snap = StatusProbe.snapshot(this)
        val hideAWhenB = Prefs.isHideAWhenBActive(this)
        val running = StatusMonitorService.isRunning
        val showB = snap.isLockdownActive
        val showA = snap.isVpnActive && !(hideAWhenB && snap.isLockdownActive)

        val activeColor = ContextCompat.getColor(this, R.color.accent_active)
        val inactiveColor = ContextCompat.getColor(this, R.color.icon_inactive)

        updatingUi = true
        swMonitor.isChecked = running || Prefs.isMonitorEnabled(this)
        swHideAWhenB.isChecked = hideAWhenB
        swAutoBoot.isChecked = Prefs.isAutoBootEnabled(this)
        updatingUi = false

        tvServiceState.text = if (running) "监测服务：运行中（纯离线）" else "监测服务：未运行"

        ivIconA.imageTintList = ColorStateList.valueOf(if (showA) activeColor else inactiveColor)
        tvStatusA.text = when {
            !snap.isVpnActive -> "未连接（状态栏不显示）"
            hideAWhenB && snap.isLockdownActive -> "已连接（因开启 B 已被规则隐藏）"
            else -> "已连接（状态栏显示空心圆环）"
        }

        ivIconB.imageTintList = ColorStateList.valueOf(if (showB) activeColor else inactiveColor)
        tvStatusB.text = if (showB) {
            "已开启（状态栏显示双竖线）"
        } else {
            "未开启（状态栏不显示）"
        }

        tvRuleDesc.text = if (hideAWhenB) {
            "当前策略：开启 B 时隐藏 A（仅保留双竖线）"
        } else {
            "当前策略：A 与 B 独立并存（可同时显示）"
        }

        tvRawDebug.text = if (snap.lockdownError != null) {
            "键值读取异常：${snap.lockdownError}"
        } else {
            "系统键值 always_on_vpn_lockdown = ${snap.rawLockdownValue}"
        }
    }
}
