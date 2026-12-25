package com.tracerplay.sdl

import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer

/** The dash broke the SDL framing rules; the session cannot go on. */
class ProtocolException(message: String) : Exception(message)

enum class FrameType(val code: Int) {
    CONTROL(0), SINGLE(1), FIRST(2), CONSECUTIVE(3);

    companion object {
        fun of(code: Int): FrameType = entries.firstOrNull { it.code == code } ?: throw ProtocolException("frame type $code")
    }
}

/** Service type byte. Kept as an Int so a service the dash invents does not break decoding. */
object Service {
    const val CONTROL = 0
    const val RPC = 7
    const val PCM = 10
    const val VIDEO = 11
    const val BULK = 15
}

/** Frame info of CONTROL frames. */
object ControlInfo {
    const val HEARTBEAT = 0x00
    const val START_SERVICE = 0x01
    const val START_SERVICE_ACK = 0x02
    const val START_SERVICE_NAK = 0x03
    const val END_SERVICE = 0x04
    const val END_SERVICE_ACK = 0x05
    const val END_SERVICE_NAK = 0x06
    const val HEARTBEAT_ACK = 0xFF
}

/** One SDL v5 frame: 12-byte header, then [data]. */
class Frame(
    val type: FrameType,
    val service: Int,
    val info: Int,
    val sessionId: Int,
    val messageId: Int,
    val data: ByteArray = ByteArray(0),
    val version: Int = FrameCodec.VERSION,
    val encrypted: Boolean = false,
) {
    override fun toString() = "Frame($type service=$service info=$info session=$sessionId msg=$messageId ${data.size}B)"
}

/** A whole message once its frames are put together: an RPC, or one video access unit. */
class Message(val service: Int, val sessionId: Int, val data: ByteArray)

object FrameCodec {
    const val VERSION = 5
    const val HEADER_SIZE = 12
    private const val MAX_PAYLOAD = 16 * 1024 * 1024

    fun encode(frame: Frame): ByteArray {
        val out = ByteArray(HEADER_SIZE + frame.data.size)
        writeHeader(out, frame.type.code, frame.service, frame.info, frame.sessionId, frame.data.size, frame.messageId, frame.version, frame.encrypted)
        if (frame.data.isNotEmpty()) System.arraycopy(frame.data, 0, out, HEADER_SIZE, frame.data.size)
        return out
    }

    /** Writes one frame using [header] without allocating a combined array. */
    fun writeFrame(frame: Frame, output: OutputStream, header: ByteArray = ByteArray(HEADER_SIZE)) {
        writeHeader(header, frame.type.code, frame.service, frame.info, frame.sessionId, frame.data.size, frame.messageId, frame.version, frame.encrypted)
        output.write(header, 0, HEADER_SIZE)
        if (frame.data.isNotEmpty()) output.write(frame.data)
    }

    /**
     * Streams a message as SINGLE or FIRST+CONSECUTIVE frames without copying the payload or
     * allocating per-chunk [Frame] objects. [betweenChunks] runs before each chunk so control
     * frames can overtake a large video message.
     */
    fun writeMessage(
        service: Int,
        sessionId: Int,
        messageId: Int,
        data: ByteArray,
        mtu: Int,
        output: OutputStream,
        header: ByteArray = ByteArray(HEADER_SIZE + 8),
        betweenChunks: () -> Unit = {},
    ) {
        val room = mtu - HEADER_SIZE
        require(room > 8) { "mtu $mtu too small" }
        if (data.size <= room) {
            betweenChunks()
            writeHeader(header, FrameType.SINGLE.code, service, 0, sessionId, data.size, messageId)
            output.write(header, 0, HEADER_SIZE)
            if (data.isNotEmpty()) output.write(data)
            return
        }
        val count = (data.size + room - 1) / room
        betweenChunks()
        writeHeader(header, FrameType.FIRST.code, service, 0, sessionId, 8, messageId)
        putInt(header, HEADER_SIZE, data.size)
        putInt(header, HEADER_SIZE + 4, count)
        output.write(header, 0, HEADER_SIZE + 8)
        var counter = 0
        for (i in 0 until count) {
            betweenChunks()
            counter = if (counter == 255) 1 else counter + 1
            val info = if (i == count - 1) 0 else counter
            val off = i * room
            val len = minOf(room, data.size - off)
            writeHeader(header, FrameType.CONSECUTIVE.code, service, info, sessionId, len, messageId)
            output.write(header, 0, HEADER_SIZE)
            output.write(data, off, len)
        }
    }

    private fun writeHeader(
        buf: ByteArray,
        typeCode: Int,
        service: Int,
        info: Int,
        sessionId: Int,
        size: Int,
        messageId: Int,
        version: Int = VERSION,
        encrypted: Boolean = false,
    ) {
        buf[0] = ((version shl 4) or (if (encrypted) 8 else 0) or typeCode).toByte()
        buf[1] = service.toByte()
        buf[2] = info.toByte()
        buf[3] = sessionId.toByte()
        putInt(buf, 4, size)
        putInt(buf, 8, messageId)
    }

    private fun putInt(buf: ByteArray, off: Int, value: Int) {
        buf[off] = (value ushr 24).toByte()
        buf[off + 1] = (value ushr 16).toByte()
        buf[off + 2] = (value ushr 8).toByte()
        buf[off + 3] = value.toByte()
    }

    private fun getInt(buf: ByteArray, off: Int): Int =
        ((buf[off].toInt() and 0xFF) shl 24) or
            ((buf[off + 1].toInt() and 0xFF) shl 16) or
            ((buf[off + 2].toInt() and 0xFF) shl 8) or
            (buf[off + 3].toInt() and 0xFF)

    private fun readFully(input: InputStream, buf: ByteArray, offset: Int, length: Int) {
        var pos = offset
        val end = offset + length
        while (pos < end) {
            val n = input.read(buf, pos, end - pos)
            if (n < 0) throw EOFException("stream ended inside a frame")
            pos += n
        }
    }

    /** Reads one frame; null if the stream ended cleanly between frames. */
    fun read(input: InputStream, header: ByteArray = ByteArray(HEADER_SIZE)): Frame? {
        var got = input.read(header, 0, HEADER_SIZE)
        if (got < 0) return null
        while (got < HEADER_SIZE) {
            if (got >= 1 && ((header[0].toInt() ushr 4) and 0xF) < 2) {
                throw ProtocolException("protocol version ${(header[0].toInt() ushr 4) and 0xF} has no 12-byte header")
            }
            val n = input.read(header, got, HEADER_SIZE - got)
            if (n < 0) throw EOFException("stream ended inside a frame")
            got += n
        }
        val first = header[0].toInt() and 0xFF
        val version = (first ushr 4) and 0xF
        if (version < 2) throw ProtocolException("protocol version $version has no 12-byte header")
        val size = getInt(header, 4)
        val messageId = getInt(header, 8)
        if (size < 0 || size > MAX_PAYLOAD) throw ProtocolException("frame data size $size")
        val data = if (size == 0) ByteArray(0) else ByteArray(size).also { readFully(input, it, 0, size) }
        return Frame(
            FrameType.of(first and 7), header[1].toInt() and 0xFF, header[2].toInt() and 0xFF,
            header[3].toInt() and 0xFF, messageId, data, version, (first and 8) != 0,
        )
    }

    /**
     * Cuts one message into frames that fit [mtu] (the dash's value in StartServiceACK; it counts
     * the header, as sdl_android does): one SINGLE frame, or FIRST (total size, frame count) plus
     * CONSECUTIVE frames numbered 1..255, then 1 again, and 0 on the last.
     */
    fun split(service: Int, sessionId: Int, messageId: Int, data: ByteArray, mtu: Int): List<Frame> {
        val room = mtu - HEADER_SIZE
        require(room > 8) { "mtu $mtu too small" }
        if (data.size <= room) return listOf(Frame(FrameType.SINGLE, service, 0, sessionId, messageId, data))
        val count = (data.size + room - 1) / room
        val head = ByteBuffer.allocate(8).putInt(data.size).putInt(count).array()
        val frames = ArrayList<Frame>(count + 1)
        frames += Frame(FrameType.FIRST, service, 0, sessionId, messageId, head)
        var counter = 0
        for (i in 0 until count) {
            counter = if (counter == 255) 1 else counter + 1
            val info = if (i == count - 1) 0 else counter
            val chunk = data.copyOfRange(i * room, minOf(data.size, (i + 1) * room))
            frames += Frame(FrameType.CONSECUTIVE, service, info, sessionId, messageId, chunk)
        }
        return frames
    }

    /** Puts frames of messages back together. Frames of different messages may interleave. */
    class Reassembler {
        private class Partial(val key: Long, val total: Int, val count: Int) {
            val bytes = ByteArray(total)
            var pos = 0
            var frames = 0
        }

        private val partial = HashMap<Long, Partial>()
        private var last: Partial? = null

        private fun keyOf(service: Int, messageId: Int): Long =
            (service.toLong() shl 32) or (messageId.toLong() and 0xFFFFFFFFL)

        /** The finished message if [frame] completes one, else null. CONTROL frames are not messages. */
        fun accept(frame: Frame): Message? {
            when (frame.type) {
                FrameType.CONTROL -> return null
                FrameType.SINGLE -> return Message(frame.service, frame.sessionId, frame.data)
                FrameType.FIRST -> {
                    if (frame.data.size != 8) throw ProtocolException("first frame data is ${frame.data.size} bytes, not 8")
                    val total = getInt(frame.data, 0)
                    if (total < 0 || total > MAX_PAYLOAD) throw ProtocolException("multi-frame size $total")
                    val key = keyOf(frame.service, frame.messageId)
                    val p = Partial(key, total, getInt(frame.data, 4))
                    partial[key] = p
                    last = p
                    return null
                }
                FrameType.CONSECUTIVE -> {
                    val key = keyOf(frame.service, frame.messageId)
                    val p = last?.takeIf { it.key == key } ?: partial[key]
                        ?: throw ProtocolException("consecutive frame without a first frame (${frame.service to frame.messageId})")
                    val len = frame.data.size
                    if (p.pos + len > p.total) {
                        partial.remove(key)
                        if (last === p) last = null
                        throw ProtocolException("multi-frame message: overflow past ${p.total}B")
                    }
                    System.arraycopy(frame.data, 0, p.bytes, p.pos, len)
                    p.pos += len
                    p.frames++
                    if (frame.info != 0) return null
                    partial.remove(key)
                    if (last === p) last = null
                    if (p.pos != p.total || p.frames != p.count) {
                        throw ProtocolException("multi-frame message: expected ${p.total}B/${p.count} frames, got ${p.pos}B/${p.frames}")
                    }
                    return Message(frame.service, frame.sessionId, p.bytes)
                }
            }
        }
    }
}
