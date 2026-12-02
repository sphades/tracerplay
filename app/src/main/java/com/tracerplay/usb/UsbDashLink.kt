package com.tracerplay.usb

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import android.os.ParcelFileDescriptor
import java.io.Closeable
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The dash's USB accessory (AOA) as plain streams. The wire carries SDL frames exactly as TCP does
 * (no multiplexing, no handshake: sdl_android's MultiplexUsbTransport feeds the fd straight to
 * SdlPsm), so `SdlSession(link.input, link.output, ...)` runs over it unchanged.
 *
 * The fd is read on a pump thread of ours in 16 KB reads (AOA fails smaller reads) and [input]
 * serves from a queue, so [close] unblocks a waiting reader at once and detach shows up both as a
 * read error and as [onDetached]. Both fire at most once.
 */
class UsbDashLink private constructor(
    private val context: Context,
    val accessory: UsbAccessory,
    private val pfd: ParcelFileDescriptor,
    private val onDetached: () -> Unit,
) : Closeable {
    private val closed = AtomicBoolean()
    private val chunks = LinkedBlockingQueue<ByteArray>(64)
    private val fdIn = FileInputStream(pfd.fileDescriptor)
    private val fdOut = FileOutputStream(pfd.fileDescriptor)

    private val detachReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            val gone = intent.getParcelableExtra(UsbManager.EXTRA_ACCESSORY, UsbAccessory::class.java)
            if (gone == null || gone == accessory) {
                close()
                onDetached()
            }
        }
    }

    val input: InputStream = object : InputStream() {
        private var current = EMPTY
        private var pos = 0

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xff
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (pos >= current.size) {
                if (closed.get() && chunks.isEmpty()) return -1
                val next = chunks.poll(100, java.util.concurrent.TimeUnit.MILLISECONDS) ?: continue
                if (next === EOF) { chunks.offer(EOF); return -1 }
                current = next; pos = 0
            }
            val n = minOf(len, current.size - pos)
            System.arraycopy(current, pos, b, off, n)
            pos += n
            return n
        }
    }

    val output: OutputStream = object : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
        override fun write(b: ByteArray, off: Int, len: Int) {
            if (closed.get()) throw IOException("the USB link is closed")
            fdOut.write(b, off, len)
        }
    }

    private fun start() {
        val filter = IntentFilter(UsbManager.ACTION_USB_ACCESSORY_DETACHED)
        context.registerReceiver(detachReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        Thread({
            val buf = ByteArray(READ_SIZE)
            try {
                while (!closed.get()) {
                    val n = fdIn.read(buf)
                    if (n < 0) break
                    if (n > 0) chunks.put(buf.copyOf(n))
                }
            } catch (_: IOException) {
            } finally {
                chunks.offer(EOF) // wakes the reader; harmless if the queue is closed
                close()
            }
        }, "usb-dash-in").apply { isDaemon = true }.start()
    }

    /** Closes the fd and wakes the reader. Safe to call twice and from any thread. */
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { context.unregisterReceiver(detachReceiver) }
        runCatching { pfd.close() }
        chunks.offer(EOF)
    }

    companion object {
        private const val READ_SIZE = 16384
        private val EMPTY = ByteArray(0)
        private val EOF = ByteArray(0)

        /**
         * Opens [accessory]; call off the main thread. The attach activity's start grants the
         * permission, so no dialog. [onDetached] runs when the cable is pulled. Throws [IOException]
         * if Android refuses (permission missing, accessory already gone).
         */
        fun open(context: Context, accessory: UsbAccessory, onDetached: () -> Unit = {}): UsbDashLink {
            val app = context.applicationContext
            val manager = app.getSystemService(UsbManager::class.java)
            if (!manager.hasPermission(accessory)) throw IOException("no permission for $accessory")
            val pfd = manager.openAccessory(accessory) ?: throw IOException("Android did not open $accessory")
            return UsbDashLink(app, accessory, pfd, onDetached).also { it.start() }
        }
    }
}
