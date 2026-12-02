package com.tracerplay

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings

/**
 * What Android must allow before the ride runs on its own, in the order Start asks for it. The Start
 * flow and the screen's checklist both read this table. A need is either a group of runtime
 * permissions (Android's dialog) or a settings page that has no dialog.
 */
enum class Need(val title: String, val why: String, val required: Boolean = true) {
    Location("Location", "Android shows Wi-Fi network names only to apps with location access."),
    Nearby("Nearby devices", "Finds your iPhone over Bluetooth and Wi-Fi."),
    LocalNetwork("Local network", "Talks to the dash and the iPhone on the bike's Wi-Fi."),
    Notifications("Notifications", "Shows that the ride is running.", required = false),
    BackgroundLocation("Location: Allow all the time", "Sees the bike's Wi-Fi while the phone is locked."),
    Overlay("Display over other apps", "Opens CarPlay while the phone is locked."),
    Battery("Battery: Unrestricted", "Keeps waiting for the bike with the screen off.");

    /** The runtime permissions behind this need on this Android release; empty for a settings page. */
    val permissions: List<String>
        get() = when (this) {
            Location -> listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            Nearby -> listOfNotNull(
                Manifest.permission.BLUETOOTH_CONNECT.takeIf { SDK >= Build.VERSION_CODES.S },
                Manifest.permission.NEARBY_WIFI_DEVICES.takeIf { SDK >= Build.VERSION_CODES.TIRAMISU },
            )
            LocalNetwork -> listOfNotNull(Manifest.permission.ACCESS_LOCAL_NETWORK.takeIf { SDK >= Build.VERSION_CODES.CINNAMON_BUN })
            Notifications -> listOfNotNull(Manifest.permission.POST_NOTIFICATIONS.takeIf { SDK >= Build.VERSION_CODES.TIRAMISU })
            BackgroundLocation -> listOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            Overlay, Battery -> emptyList()
        }

    /** Applies on this phone at all: a runtime need with no permission on this release does not. */
    val applies: Boolean get() = permissions.isNotEmpty() || this == Overlay || this == Battery

    fun granted(context: Context): Boolean = when (this) {
        Overlay -> Settings.canDrawOverlays(context)
        Battery -> context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
        else -> permissions.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    }

    /** The settings page for a need without a dialog. */
    @android.annotation.SuppressLint("BatteryLife")
    fun settingsPage(context: Context): Intent? = when (this) {
        Overlay -> Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
        Battery -> Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
        else -> null
    }

    companion object {
        private val SDK = Build.VERSION.SDK_INT

        fun missing(context: Context): List<Need> = entries.filter { it.applies && !it.granted(context) }

        /**
         * Phone makers that stop background apps from restarting on their own (seen on a OnePlus 7T:
         * the restart after an update was blocked). Android cannot tell whether it is allowed.
         */
        val autoLaunchSetting: Boolean
            get() = Build.MANUFACTURER.lowercase() in setOf("oneplus", "oppo", "realme", "xiaomi", "redmi", "poco", "huawei", "honor", "vivo", "iqoo")

        fun appSettings(context: Context) =
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
    }
}
