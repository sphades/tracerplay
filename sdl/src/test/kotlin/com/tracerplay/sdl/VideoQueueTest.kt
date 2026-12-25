package com.tracerplay.sdl

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

class VideoQueueTest {
    private val sc = byteArrayOf(0, 0, 0, 1)
    private val sps = sc + byteArrayOf(0x67, 1, 2)
    private val pps = sc + byteArrayOf(0x68, 3)
    private fun idr(tag: Int) = sc + byteArrayOf(0x65, tag.toByte())
    private fun p(tag: Int) = sc + byteArrayOf(0x41, tag.toByte())

    private fun VideoQueue.drain(): List<ByteArray> = generateSequence { poll() }.map { it.data }.toList()

    @Test fun closedQueueDropsEverythingButRemembersParameterSets() {
        val q = VideoQueue()
        q.offer(sps + pps, 0)
        q.offer(idr(1), 1)
        assertNull(q.poll())
        q.open()
        q.offer(idr(2), 2)
        assertContentEquals(sps + pps + idr(2), q.poll()!!.data) // first frame of a new service has SPS/PPS
    }

    @Test fun firstFrameOfAServiceWaitsForAnIdr() {
        val q = VideoQueue().also { it.open() }
        q.offer(p(1), 0)
        q.offer(idr(2), 1)
        q.offer(p(3), 2)
        assertEquals(2, q.drain().size)
    }

    @Test fun overflowDropsUntilTheNextIdrAndResendsParameterSets() {
        val q = VideoQueue(capacity = 3).also { it.open() }
        val first = sps + pps + idr(0)
        q.offer(first, 0)
        for (i in 1..2) q.offer(p(i), i.toLong())      // queue now full (3)
        q.offer(p(3), 3)                               // overflow: dropped, and so are the following
        q.offer(p(4), 4)
        assertEquals(3, q.drain().size)
        q.offer(p(5), 5)                               // still waiting for an IDR
        assertNull(q.poll())
        q.offer(idr(6), 6)                             // bare IDR: cached SPS/PPS go in front
        q.offer(p(7), 7)
        val out = q.drain()
        assertContentEquals(sps + pps + idr(6), out[0])
        assertContentEquals(p(7), out[1])
        assertEquals(2, out.size)
        assertEquals(3, q.dropped) // p3 (full), p4 and p5 (waiting for the IDR)
    }

    @Test fun anIdrDuringBackupReplacesTheStaleQueue() {
        val q = VideoQueue(capacity = 2).also { it.open() }
        q.offer(sps + pps + idr(0), 0)
        q.offer(p(1), 1)
        q.offer(p(2), 2) // dropped, waiting for IDR
        q.offer(sps + pps + idr(3), 3)
        assertEquals(listOf(sps + pps + idr(3)).map { it.toList() }, q.drain().map { it.toList() })
    }

    @Test fun parameterSetsExtraction() {
        val au = sc.copyOfRange(1, 4) + byteArrayOf(0x67, 1, 2) + pps + idr(9)
        assertEquals(listOf(7, 8, 5), VideoQueue.nalTypes(au))
        assertContentEquals(byteArrayOf(0, 0, 1, 0x67, 1, 2) + pps, VideoQueue.parameterSets(au))
    }

    @Test fun emptyAndTruncatedBuffersAreIgnored() {
        val q = VideoQueue().also { it.open() }
        q.offer(sps + pps + idr(1), 0)
        q.offer(ByteArray(0), 1)
        q.offer(sc, 2)
        q.offer(byteArrayOf(1, 2, 3, 4, 5), 3)
        assertEquals(1, q.drain().size)
        assertEquals(0, q.dropped)
    }

    @Test fun scanNalsMatchesNalTypesAcrossStartCodePatterns() {
        val cases = listOf(
            ByteArray(0),
            sc,
            sps,
            pps,
            sps + pps,
            idr(1),
            p(2),
            byteArrayOf(0, 1) + byteArrayOf(0, 0, 1, 0x65, 9),
            byteArrayOf(1, 0, 0, 1, 0x41, 7),
        )
        for (buf in cases) {
            val types = VideoQueue.nalTypes(buf)
            val flags = VideoQueue.scanNals(buf)
            assertEquals(7 in types, flags and 1 != 0)
            assertEquals(8 in types, flags and 2 != 0)
            assertEquals(5 in types, flags and 4 != 0)
            assertEquals(types.any { it != 7 && it != 8 }, flags and 8 != 0)
        }
    }
}
