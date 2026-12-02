package com.tracerplay.usb

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import android.os.Bundle
import android.util.Log

/**
 * Takes USB_ACCESSORY_ATTACHED. Android grants this app the accessory permission because this
 * activity was started for it (a receiver would not get it), so the dash layer can open it without
 * a dialog. Forwards the accessory to the foreground service named by the `com.tracerplay.usb.TARGET_SERVICE`
 * meta-data, as an intent with action [ACTION_ATTACHED] and the UsbAccessory extra, then finishes.
 */
class UsbAttachActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val accessory = intent.getParcelableExtra(UsbManager.EXTRA_ACCESSORY, UsbAccessory::class.java)
        if (accessory == null) {
            Log.w(TAG, "attach intent without an accessory")
        } else {
            val target = packageManager.getActivityInfo(componentName, PackageManager.GET_META_DATA)
                .metaData?.getString(TARGET_META)
            Log.i(TAG, "accessory attached: $accessory -> $target")
            if (target != null) {
                startForegroundService(
                    Intent(ACTION_ATTACHED).setComponent(ComponentName(packageName, target))
                        .putExtra(UsbManager.EXTRA_ACCESSORY, accessory),
                )
            }
        }
        finish()
    }

    companion object {
        const val ACTION_ATTACHED = "com.tracerplay.usb.ACCESSORY_ATTACHED"
        const val TARGET_META = "com.tracerplay.usb.TARGET_SERVICE"
        private const val TAG = "UsbAttach"
    }
}
