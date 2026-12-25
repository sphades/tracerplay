package com.tracerplay.sdl

import java.io.ByteArrayInputStream
import java.io.EOFException
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class CodecTest {
    private fun roundTrip(frame: Frame): Frame = FrameCodec.read(ByteArrayInputStream(FrameCodec.encode(frame)))!!

    @Test fun frameHeaderIsTwelveBytesInSdlOrder() {
        val bytes = FrameCodec.encode(Frame(FrameType.SINGLE, Service.RPC, 0, 3, 0x01020304, byteArrayOf(9, 8)))
        assertContentEquals(byteArrayOf(0x51, 7, 0, 3, 0, 0, 0, 2, 1, 2, 3, 4, 9, 8), bytes)
    }

    @Test fun frameRoundTrip() {
        val f = roundTrip(Frame(FrameType.CONTROL, Service.VIDEO, ControlInfo.START_SERVICE_ACK, 200, -5, byteArrayOf(1, 2, 3)))
        assertEquals(FrameType.CONTROL, f.type)
        assertEquals(Service.VIDEO, f.service)
        assertEquals(ControlInfo.START_SERVICE_ACK, f.info)
        assertEquals(200, f.sessionId)
        assertEquals(-5, f.messageId)
        assertContentEquals(byteArrayOf(1, 2, 3), f.data)
    }

    @Test fun cleanEndOfStreamIsNullButCutFrameIsAnError() {
        assertNull(FrameCodec.read(ByteArrayInputStream(ByteArray(0))))
        val cut = FrameCodec.encode(Frame(FrameType.SINGLE, 7, 0, 1, 1, ByteArray(10))).copyOf(15)
        assertFailsWith<EOFException> { FrameCodec.read(ByteArrayInputStream(cut)) }
    }

    @Test fun smallMessageIsOneSingleFrame() {
        val frames = FrameCodec.split(Service.RPC, 1, 7, ByteArray(100), mtu = 112)
        assertEquals(listOf(FrameType.SINGLE), frames.map { it.type })
    }

    @Test fun bigMessageSplitsToTheMtuAndComesBack() {
        for (size in listOf(1, 99, 100, 101, 5_000, 200_000)) {
            val data = Random(size).nextBytes(size)
            val frames = FrameCodec.split(Service.VIDEO, 2, 11, data, mtu = 112)
            assertEquals(true, frames.all { FrameCodec.encode(it).size <= 112 }, "size $size")
            val r = FrameCodec.Reassembler()
            val done = frames.mapNotNull { r.accept(roundTrip(it)) }
            assertEquals(1, done.size, "size $size")
            assertContentEquals(data, done[0].data)
            assertEquals(Service.VIDEO, done[0].service)
        }
    }

    @Test fun writeMessageMatchesSplitAndEncode() {
        for (size in listOf(0, 1, 99, 100, 101, 5_000, 131_072)) {
            val data = Random(size + 99).nextBytes(size)
            val expected = java.io.ByteArrayOutputStream()
            FrameCodec.split(Service.VIDEO, 3, 21, data, mtu = 112).forEach { expected.write(FrameCodec.encode(it)) }

            val actual = java.io.ByteArrayOutputStream()
            var chunks = 0
            FrameCodec.writeMessage(Service.VIDEO, 3, 21, data, mtu = 112, output = actual) { chunks++ }
            assertContentEquals(expected.toByteArray(), actual.toByteArray(), "size $size")
            assertEquals(true, chunks >= 1, "size $size")
        }
    }

    @Test fun writeMessageAllowsControlFrameWithSharedHeaderBetweenChunks() {
        val data = Random(123).nextBytes(400)
        val out = java.io.ByteArrayOutputStream()
        val header = ByteArray(FrameCodec.HEADER_SIZE + 8)
        val control = Frame(FrameType.CONTROL, Service.RPC, ControlInfo.HEARTBEAT_ACK, 1, 99)
        var injected = false
        FrameCodec.writeMessage(Service.VIDEO, 1, 7, data, mtu = 112, output = out, header = header) {
            if (!injected) {
                injected = true
                FrameCodec.writeFrame(control, out, header)
            }
        }
        val input = java.io.ByteArrayInputStream(out.toByteArray())
        val reassembler = FrameCodec.Reassembler()
        var sawControl = false
        var video: Message? = null
        while (true) {
            val f = FrameCodec.read(input) ?: break
            if (f.type == FrameType.CONTROL) sawControl = true
            reassembler.accept(f)?.let { video = it }
        }
        assertEquals(true, sawControl)
        assertContentEquals(data, video!!.data)
    }

    @Test fun readHandlesOneByteChunksAndRejectsVersion1() {
        val encoded = FrameCodec.encode(Frame(FrameType.SINGLE, Service.RPC, 0, 0xF0, 42, byteArrayOf(1, 2, 3)))
        val oneByte = object : java.io.InputStream() {
            var pos = 0
            override fun read(): Int = if (pos < encoded.size) encoded[pos++].toInt() and 0xFF else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (pos >= encoded.size) return -1
                b[off] = encoded[pos++]
                return 1
            }
        }
        val frame = FrameCodec.read(oneByte)!!
        assertEquals(0xF0, frame.sessionId)
        assertEquals(42, frame.messageId)
        assertContentEquals(byteArrayOf(1, 2, 3), frame.data)

        assertFailsWith<ProtocolException> {
            FrameCodec.read(ByteArrayInputStream(byteArrayOf(0x10)))
        }
    }

    @Test fun consecutiveCountersWrapTo1AndTheLastIsZero() {
        val frames = FrameCodec.split(Service.VIDEO, 1, 1, ByteArray(100 * 600), mtu = 112)
        val infos = frames.filter { it.type == FrameType.CONSECUTIVE }.map { it.info }
        assertEquals(1, infos[0])
        assertEquals(255, infos[254])
        assertEquals(1, infos[255])
        assertEquals(0, infos.last())
        assertEquals(true, infos.dropLast(1).none { it == 0 })
    }

    @Test fun interleavedMessagesStaySeparate() {
        val a = Random(1).nextBytes(500)
        val b = Random(2).nextBytes(700)
        val fa = FrameCodec.split(Service.VIDEO, 1, 10, a, 112)
        val fb = FrameCodec.split(Service.RPC, 1, 11, b, 112)
        val r = FrameCodec.Reassembler()
        val out = ArrayList<Message>()
        for (i in 0 until maxOf(fa.size, fb.size)) {
            fa.getOrNull(i)?.let { r.accept(it)?.let(out::add) }
            fb.getOrNull(i)?.let { r.accept(it)?.let(out::add) }
        }
        assertEquals(2, out.size)
        assertContentEquals(a, out.first { it.service == Service.VIDEO }.data)
        assertContentEquals(b, out.first { it.service == Service.RPC }.data)
    }

    @Test fun brokenMultiFrameMessagesAreRejected() {
        val frames = FrameCodec.split(Service.RPC, 1, 1, ByteArray(500), 112)
        assertFailsWith<ProtocolException> { FrameCodec.Reassembler().accept(frames[1]) } // no first frame
        val r = FrameCodec.Reassembler()
        r.accept(frames[0])
        frames.drop(1).dropLast(2).forEach { r.accept(it) }
        assertFailsWith<ProtocolException> { r.accept(frames.last()) } // a middle frame is missing
    }

    @Test fun bsonRoundTrip() {
        val doc = mapOf(
            "mtu" to 131072L, "protocolVersion" to "5.4.1", "hashId" to 7, "ok" to true, "ratio" to 1.5,
            "secondaryTransports" to listOf("TCP_WIFI", "IAP_USB"), "nested" to mapOf("a" to 1, "b" to listOf(1, 2)),
        )
        assertEquals(doc, Bson.decode(Bson.encode(doc)))
    }

    @Test fun bsonMatchesTheSpecExample() {
        // {"hello": "world"} from bsonspec.org
        val expected = "160000000268656c6c6f0006000000776f726c640000".chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        assertContentEquals(expected, Bson.encode(mapOf("hello" to "world")))
    }

    @Test fun bsonStartServiceVideoParams() {
        val p = Bson.decode(Bson.encode(mapOf("width" to 640, "height" to 360, "videoProtocol" to "RAW", "videoCodec" to "H264")))
        assertEquals(640, p["width"]); assertEquals("RAW", p["videoProtocol"]); assertEquals("H264", p["videoCodec"])
    }

    @Test fun rpcRoundTripWithBulk() {
        val rpc = Rpc(RpcType.NOTIFICATION, FunctionId.ON_HMI_STATUS, 0, mapOf("hmiLevel" to "FULL", "n" to listOf(1, "two\n\"q\"", null)), byteArrayOf(5, 6))
        val back = RpcCodec.decode(RpcCodec.encode(rpc))
        assertEquals(RpcType.NOTIFICATION, back.type)
        assertEquals(FunctionId.ON_HMI_STATUS, back.functionId)
        assertEquals(rpc.params, back.params)
        assertContentEquals(byteArrayOf(5, 6), back.bulk)
    }

    @Test fun rpcHeaderPacksTypeAndFunctionIdInOneWord() {
        val bytes = RpcCodec.encode(Rpc(RpcType.RESPONSE, 18, 42, emptyMap()))
        assertContentEquals(byteArrayOf(0x10, 0, 0, 18, 0, 0, 0, 42, 0, 0, 0, 2), bytes.copyOf(12))
        assertEquals("{}", String(bytes, 12, 2))
    }

    @Test fun jsonParsesRealDashShapes() {
        val j = Json.parseObject("""{"success":true,"resultCode":"SUCCESS","systemCapability":{"videoStreamingCapability":{"maxBitrate":512000,"preferredResolution":{"resolutionWidth":640,"resolutionHeight":360},"supportedFormats":[{"codec":"H264","protocol":"RAW"}]}}}""")
        val res = ((j["systemCapability"] as Map<*, *>)["videoStreamingCapability"] as Map<*, *>)["preferredResolution"] as Map<*, *>
        assertEquals(640, res["resolutionWidth"])
        assertEquals(true, j["success"])
    }
}
