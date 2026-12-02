package com.tracerplay

import android.content.Context
import android.os.Build
import android.os.Process
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Keeps this app's whole log (the ride, the dash link, DiPlay's CarPlay) on the phone's storage, so a
 * ride can be read afterwards and nothing is lost when the app restarts or logcat's buffer wraps.
 *
 * Android's own `logcat` writes it, filtered to this process and rotated by size: [FILE_KB] per file,
 * [FILES] files (about a day of riding). Each app start opens a new set, stamped with its start time,
 * and sets older than [KEEP_DAYS] are deleted. Files: `Android/data/com.tracerplay.next/files/logs/`
 * (`adb pull`, or the Mac over a USB file-transfer connection).
 */
object RideLog {
    private const val TAG = "TracerPlay"
    private const val FILE_KB = 4096
    private const val FILES = 12
    private const val KEEP_DAYS = 7

    @Volatile var dir: File? = null
        private set

    fun start(context: Context) {
        val logs = context.getExternalFilesDir("logs") ?: File(context.filesDir, "logs")
        logs.mkdirs()
        dir = logs
        val cutoff = System.currentTimeMillis() - KEEP_DAYS * 24 * 3600_000L
        logs.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val file = File(logs, "tracerplay-$stamp.log")
        val pid = Process.myPid()
        val started = runCatching {
            ProcessBuilder("logcat", "-v", "threadtime", "--pid=$pid", "-f", file.absolutePath,
                "-r", FILE_KB.toString(), "-n", FILES.toString())
                .redirectErrorStream(true).start()
        }
        started.onSuccess {
            Log.i(TAG, "log: writing to ${file.absolutePath} (app ${runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()}, ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE})")
        }.onFailure { Log.e(TAG, "log: could not start writing it to storage", it) }
    }
}
