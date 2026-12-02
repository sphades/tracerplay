package com.tracerplay.bike

import android.content.Context

/**
 * What the bike path remembers (own preferences file). The SDL identity (app name and ID) is the
 * dash session's business and lives with it, not here.
 */
class BikeSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** A fixed dash address to try first; blank = find it (last address, gateway, DHCP, 192.168.0.1). */
    var wifiHost: String
        get() = prefs.getString(KEY_WIFI_HOST, "") ?: ""
        set(value) = prefs.edit().putString(KEY_WIFI_HOST, value.trim()).apply()

    var wifiPort: Int
        get() = prefs.getInt(KEY_WIFI_PORT, DEFAULT_SDL_PORT)
        set(value) = prefs.edit().putInt(KEY_WIFI_PORT, value).apply()

    /** The bike's Wi-Fi password (the dash shows it); blank = join the network in Android settings. */
    var wifiPassword: String
        get() = prefs.getString(KEY_WIFI_PASSWORD, "") ?: ""
        set(value) = prefs.edit().putString(KEY_WIFI_PASSWORD, value).apply()

    /** The bike's full Wi-Fi name, if known; blank = any name starting LB#. */
    var wifiSsid: String
        get() = prefs.getString(KEY_WIFI_SSID, "") ?: ""
        set(value) = prefs.edit().putString(KEY_WIFI_SSID, value.trim()).apply()

    /** The join way that worked last time ("ssid|wpa3"), tried first next time. */
    var wifiMethod: String
        get() = prefs.getString(KEY_WIFI_METHOD, "") ?: ""
        set(value) = prefs.edit().putString(KEY_WIFI_METHOD, value).apply()

    /**
     * The bike network's exact name and access point ("ssid|bssid") from the last join: asking for
     * exactly that one access point lets Android join it without its dialog once approved.
     */
    var wifiAccessPoint: String
        get() = prefs.getString(KEY_WIFI_ACCESS_POINT, "") ?: ""
        set(value) = prefs.edit().putString(KEY_WIFI_ACCESS_POINT, value).apply()

    /** The dash address an SDL session last registered over. */
    var wifiLastHost: String
        get() = prefs.getString(KEY_WIFI_LAST_HOST, "") ?: ""
        set(value) = prefs.edit().putString(KEY_WIFI_LAST_HOST, value).apply()

    /** Set by Start, cleared by Stop: boot restarts the ride only if the rider started it once. */
    var autoStart: Boolean
        get() = prefs.getBoolean(KEY_AUTO_START, false)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_START, value).apply()

    /** Set by Stop: the rider's deliberate opt-out. Nothing automatic clears it; only Start. */
    var riderStopped: Boolean
        get() = prefs.getBoolean(KEY_RIDER_STOPPED, false)
        set(value) = prefs.edit().putBoolean(KEY_RIDER_STOPPED, value).apply()

    companion object {
        private const val PREFS = "bike"
        private const val KEY_WIFI_HOST = "wifi_host"
        private const val KEY_WIFI_PORT = "wifi_port"
        private const val KEY_WIFI_PASSWORD = "wifi_password"
        private const val KEY_WIFI_SSID = "wifi_ssid"
        private const val KEY_WIFI_METHOD = "wifi_method"
        private const val KEY_WIFI_LAST_HOST = "wifi_last_host"
        private const val KEY_WIFI_ACCESS_POINT = "wifi_access_point"
        private const val KEY_RIDER_STOPPED = "user_stopped"
        private const val KEY_AUTO_START = "auto_start"

        /** SDL Core's default TCP port; the Tracer 9 GT (2026) hotspot dash listens on it. */
        const val DEFAULT_SDL_PORT = 12345
    }
}
