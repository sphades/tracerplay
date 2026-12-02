package com.tracerplay.sdl

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream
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
        val buf = ByteBuffer.allocate(HEADER_SIZE + frame.data.size)
        buf.put(((frame.version shl 4) or (if (frame.encrypted) 8 else 0) or frame.type.code).toByte())
        buf.put(frame.service.toByte()).put(frame.info.toByte()).put(frame.sessionId.toByte())
        buf.putInt(frame.data.size).putInt(frame.messageId).put(frame.data)
        return buf.array()
    }

    /** Reads one frame; null if the stream ended cleanly between frames. */
    fun read(input: InputStream): Frame? {
        val header = ByteArray(HEADER_SIZE)
        val first = input.read()
        if (first < 0) return null
        header[0] = first.toByte()
        val din = DataInputStream(input)
        din.readFully(header, 1, 7)
        val version = (first shr 4) and 0xF
        if (version < 2) throw ProtocolException("protocol version $version has no 12-byte header")
        din.readFully(header, 8, 4)
        val b = ByteBuffer.wrap(header)
        b.position(4)
        val size = b.int
        val messageId = b.int
        if (size < 0 || size > MAX_PAYLOAD) throw ProtocolException("frame data size $size")
        val data = ByteArray(size)
        try {
            din.readFully(data)
        } catch (e: EOFException) {
            throw EOFException("stream ended inside a frame")
        }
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
        private class Partial(val total: Int, val count: Int) {
            val bytes = ByteArrayOutputStream(total)
            var frames = 0
        }

        private val partial = HashMap<Pair<Int, Int>, Partial>()

        /** The finished message if [frame] completes one, else null. CONTROL frames are not messages. */
        fun accept(frame: Frame): Message? {
            val key = frame.service to frame.messageId
            when (frame.type) {
                FrameType.CONTROL -> return null
                FrameType.SINGLE -> return Message(frame.service, frame.sessionId, frame.data)
                FrameType.FIRST -> {
                    if (frame.data.size != 8) throw ProtocolException("first frame data is ${frame.data.size} bytes, not 8")
                    val b = ByteBuffer.wrap(frame.data)
                    val total = b.int
                    if (total < 0 || total > MAX_PAYLOAD) throw ProtocolException("multi-frame size $total")
                    partial[key] = Partial(total, b.int)
                    return null
                }
                FrameType.CONSECUTIVE -> {
                    val p = partial[key] ?: throw ProtocolException("consecutive frame without a first frame ($key)")
                    p.bytes.write(frame.data)
                    p.frames++
                    if (frame.info != 0) return null
                    partial.remove(key)
                    if (p.bytes.size() != p.total || p.frames != p.count) {
                        throw ProtocolException("multi-frame message: expected ${p.total}B/${p.count} frames, got ${p.bytes.size()}B/${p.frames}")
                    }
                    return Message(frame.service, frame.sessionId, p.bytes.toByteArray())
                }
            }
        }
    }
}
