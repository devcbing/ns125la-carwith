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

    val hasVehicleConfig: Boolean
        get() = ssid.isNotBlank()

    var pushWechatNotify: Boolean
        get() = prefs.getBoolean(KEY_PUSH_WECHAT, true)
        set(value) = prefs.edit().putBoolean(KEY_PUSH_WECHAT, value).apply()

    var pushCallNotify: Boolean
        get() = prefs.getBoolean(KEY_PUSH_CALL, true)
        set(value) = prefs.edit().putBoolean(KEY_PUSH_CALL, value).apply()

    // BLE auto-preconnect and native Wi-Fi Direct P2P are always enabled by default
    val autoPreConnect: Boolean
        get() = true

    val preferWifiP2p: Boolean
        get() = true

    var hasSeenGuide: Boolean
        get() = prefs.getBoolean(KEY_HAS_SEEN_GUIDE, false)
        set(value) = prefs.edit().putBoolean(KEY_HAS_SEEN_GUIDE, value).apply()

    var navAppPackage: String
        get() = prefs.getString(KEY_NAV_APP_PACKAGE, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_NAV_APP_PACKAGE, value.trim()).apply()

    /** Empty means follow the dashboard's reported size. Otherwise a [TestDashboard.id]. */
    var testDashboardId: String
        get() = prefs.getString(KEY_TEST_DASHBOARD, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_TEST_DASHBOARD, value.trim()).apply()

    /** Landscape virtual-display scale in tenths. 20 is 2x, 25 is 2.5x. */
    var renderScaleTenths: Int
        get() = prefs.getInt(KEY_RENDER_SCALE_TENTHS, RENDER_SCALE_2X).let { stored ->
            if (stored >= RENDER_SCALE_2_5X) RENDER_SCALE_2_5X else RENDER_SCALE_2X
        }
        set(value) = prefs.edit().putInt(
            KEY_RENDER_SCALE_TENTHS,
            if (value >= RENDER_SCALE_2_5X) RENDER_SCALE_2_5X else RENDER_SCALE_2X
        ).apply()

    companion object {
        private const val PREFS_NAME = "ns125la_carwith_prefs"
        private const val KEY_DASHBOARD_IP = "dashboard_ip"
        private const val KEY_SSID = "ssid"
        private const val KEY_PASSPHRASE = "passphrase"
        private const val KEY_PUSH_WECHAT = "push_wechat_notify"
        private const val KEY_PUSH_CALL = "push_call_notify"
        private const val KEY_AUTO_PRE_CONNECT = "auto_pre_connect"
        private const val KEY_PREFER_WIFI_P2P = "prefer_wifi_p2p"
        private const val KEY_HAS_SEEN_GUIDE = "has_seen_guide"
        private const val KEY_NAV_APP_PACKAGE = "nav_app_package"
        private const val KEY_TEST_DASHBOARD = "test_dashboard_id"
        private const val KEY_RENDER_SCALE_TENTHS = "render_scale_tenths"

        const val RENDER_SCALE_2X = 20
        const val RENDER_SCALE_2_5X = 25

        const val DEFAULT_DASHBOARD_IP = "192.168.13.1"
        const val DEFAULT_SSID = ""
        const val DEFAULT_PASSPHRASE = ""
    }
}
