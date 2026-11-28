package com.ns125la.carwith.config

import android.content.Context

class AppPrefs(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var dashboardIp: String
        get() = prefs.getString(KEY_DASHBOARD_IP, DEFAULT_DASHBOARD_IP).orEmpty().ifBlank { DEFAULT_DASHBOARD_IP }
        set(value) = prefs.edit().putString(KEY_DASHBOARD_IP, value.trim().ifBlank { DEFAULT_DASHBOARD_IP }).apply()

    var ssid: String
        get() = prefs.getString(KEY_SSID, DEFAULT_SSID).orEmpty()
        set(value) = prefs.edit().putString(KEY_SSID, value.trim()).apply()

    var passphrase: String
        get() = prefs.getString(KEY_PASSPHRASE, DEFAULT_PASSPHRASE).orEmpty()
        set(value) = prefs.edit().putString(KEY_PASSPHRASE, value.trim()).apply()

    companion object {
        private const val PREFS_NAME = "ns125la_carwith_prefs"
        private const val KEY_DASHBOARD_IP = "dashboard_ip"
        private const val KEY_SSID = "ssid"
        private const val KEY_PASSPHRASE = "passphrase"

        const val DEFAULT_DASHBOARD_IP = "192.168.13.1"
        const val DEFAULT_SSID = "DIRECT-LA-016700"
        const val DEFAULT_PASSPHRASE = "12345678"
    }
}
