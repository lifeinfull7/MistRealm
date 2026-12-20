package com.local.statusmark

import android.content.Context

object Prefs {
    private const val PREF_NAME = "status_mark_prefs"
    private const val KEY_MONITOR_ENABLED = "monitor_enabled"
    private const val KEY_HIDE_A_WHEN_B = "hide_a_when_b"
    private const val KEY_AUTO_BOOT = "auto_boot"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun isMonitorEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_MONITOR_ENABLED, false)

    fun setMonitorEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_MONITOR_ENABLED, enabled).apply()
    }

    fun isHideAWhenBActive(context: Context): Boolean =
        prefs(context).getBoolean(KEY_HIDE_A_WHEN_B, false)

    fun setHideAWhenBActive(context: Context, hide: Boolean) {
        prefs(context).edit().putBoolean(KEY_HIDE_A_WHEN_B, hide).apply()
    }

    fun isAutoBootEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_BOOT, true)

    fun setAutoBootEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_BOOT, enabled).apply()
    }
}
