package com.tracerplay.sdl

import java.io.File
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.test.fail

class SessionTest {
    private val cleanup = ArrayList<() -> Unit>()
    @AfterTest fun tearDown() = cleanup.reversed().forEach { runCatching(it) }

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }

    /** Events as the listener saw them, with the thread each came on. */
    private class Seen {
        val queue = LinkedBlockingQueue<DashEvent>()
        val threads = LinkedBlockingQueue<String>()
        fun on(e: DashEvent) { threads.add(Thread.currentThread().name); queue.add(e) }
        fun next(ms: Long = 10_000): DashEvent = queue.poll(ms, TimeUnit.MILLISECONDS) ?: fail("no event within ${ms} ms")
        inline fun <reified T : DashEvent> expect(ms: Long = 10_000): T {
            val e = next(ms)
            assertIs<T>(e, "got $e")
            return e
        }
    }

    /** Splits an Annex-B stream into access units (a new one starts at SPS/SEI/AUD or at a slice after a slice). */
    private fun accessUnits(stream: ByteArray): List<ByteArray> {
        val starts = ArrayList<Int>()
        var i = 0
        while (i + 3 < stream.size) {
            if (stream[i].toInt() == 0 && stream[i + 1].toInt() == 0 && stream[i + 2].toInt() == 1) { starts += i + 3; i += 3 } else i++
        }
        fun codeStart(s: Int) = if (s >= 4 && stream[s - 4].toInt() == 0) s - 4 else s - 3
        val units = ArrayList<Pair<Int, Int>>() // (from, to)
        var from = -1
        var hasSlice = false
        for ((n, s) in starts.withIndex()) {
            val type = stream[s].toInt() and 0x1F
            val isSlice = type == 1 || type == 5
            if (from < 0 || hasSlice) {
                if (from >= 0) units += from to codeStart(s)
                from = codeStart(s); hasSlice = false
            }
            if (isSlice) hasSlice = true
            if (n == starts.lastIndex) units += from to stream.size
        }
        return units.map { stream.copyOfRange(it.first, it.second) }
    }

    @Test fun wholeSessionAgainstMockDash() = wholeSession(mtu = 131072)

    /** A small MTU makes every picture and the RPCs travel as multi-frame messages. */
    @Test fun wholeSessionWithASmallMtu() = wholeSession(mtu = 1024)

    private fun wholeSession(mtu: Int) {
        val mockdash = System.getProperty("mockdash") ?: fail("system property mockdash")
        val out = Files.createTempDirectory("mockdash").toFile()
        val port = freePort()
        val controlPort = freePort()
        val proc = ProcessBuilder(
            "python3", mockdash, "--port", "$port", "--control-port", "$controlPort", "--full-after", "0.5", "--mtu", "$mtu", "--out", out.path,
        ).redirectErrorStream(true).redirectOutput(File(out, "stdout.txt")).start()
        cleanup += { proc.destroyForcibly() }

        val socket = connectWithRetry(port)
        cleanup += { socket.close() }
        val seen = Seen()
        val session = SdlSession(socket.getInputStream(), socket.getOutputStream(), log = { println("sdl: $it") }, listener = seen::on)
        session.start()

        seen.expect<DashEvent.Registered>()
        assertEquals("NONE", seen.expect<DashEvent.HmiLevel>().level)
        val full = seen.expect<DashEvent.HmiLevel>()
        assertTrue(full.isFull)
        val video = seen.expect<DashEvent.VideoStart>()
        assertEquals(640 to 360, video.width to video.height)
        assertEquals(mtu, video.mtu)

        // Real H.264, one access unit per message, at the clip's 30 fps.
        val clip = javaClass.getResourceAsStream("/clip.h264")!!.readBytes()
        val units = accessUnits(clip)
        assertEquals(30, units.size)
        units.forEachIndexed { i, au -> session.sendVideo(au, i * 33_333L); Thread.sleep(5) }
        assertTrue(session.show("TracerPlay"))

        val videoFile = File(out, "video.h264")
        waitFor("the mock to hold the whole clip") { videoFile.length() == clip.size.toLong() }
        assertEquals(clip.toList(), videoFile.readBytes().toList())

        // A button press through the mock's control port arrives as an event.
        Socket("127.0.0.1", controlPort).use { c ->
            c.getOutputStream().write("press OK SHORT\n".toByteArray())
            assertEquals("ok", c.getInputStream().bufferedReader().readLine())
        }
        assertEquals(DashEvent.ButtonEdge("OK", down = true), seen.expect<DashEvent.ButtonEdge>())
        assertEquals(DashEvent.ButtonEdge("OK", down = false), seen.expect<DashEvent.ButtonEdge>())
        assertEquals(DashEvent.Button("OK", "SHORT"), seen.expect<DashEvent.Button>())

        session.stop()
        assertEquals(DashEvent.VideoStop, seen.expect<DashEvent.VideoStop>())
        val ended = seen.expect<DashEvent.Ended>()
        assertEquals("stopped", ended.reason)

        // Every event came on the session's own event thread.
        val callers = generateSequence { seen.threads.poll() }.toSet()
        assertEquals(setOf("sdl-event"), callers)

        val probe = ProcessBuilder("ffprobe", "-v", "error", "-select_streams", "v:0", "-show_entries", "stream=width,height", "-of", "csv=p=0", videoFile.path)
            .redirectErrorStream(true).start()
        val probed = probe.inputStream.bufferedReader().readText().trim()
        probe.waitFor(30, TimeUnit.SECONDS)
        println("ffprobe: $probed")
        assertEquals("640,360", probed)

        val log = File(out, "mockdash.log").readText()
        assertTrue("StartService NAV(video)" in log && "RegisterAppInterface" in log, log)
        assertTrue(Regex("SubscribeButton").findAll(log).count() >= 21, "all buttons subscribed")
        assertTrue("RPC request Show" in log && "TracerPlay" in log)
    }

    @Test fun silentDashEndsTheSessionWithAReason() {
        val toSession = PipedOutputStream()
        val fromDash = PipedInputStream(toSession)
        val fromSession = PipedInputStream()
        val sink = PipedOutputStream(fromSession)
        val seen = Seen()
        val session = SdlSession(fromDash, sink, SdlConfig(answerTimeoutMs = 300), listener = seen::on)
        session.start()
        val ended = seen.expect<DashEvent.Ended>(5_000)
        assertTrue("StartServiceACK" in ended.reason && "timed out" in ended.reason, ended.reason)
    }

    @Test fun dashClosingTheConnectionEndsTheSession() {
        val server = ServerSocket(0)
        cleanup += { server.close() }
        val client = Socket("127.0.0.1", server.localPort)
        cleanup += { client.close() }
        val seen = Seen()
        SdlSession(client.getInputStream(), client.getOutputStream(), listener = seen::on).start()
        server.accept().close()
        // The reader or the writer may notice first, and the OS may report a reset instead of an end of stream.
        val reason = seen.expect<DashEvent.Ended>().reason
        assertTrue(listOf("closed", "connection lost", "write failed").any { it in reason }, reason)
    }

    @Test fun slowListenerDoesNotStopTheSessionFromEnding() {
        val server = ServerSocket(0)
        cleanup += { server.close() }
        val client = Socket("127.0.0.1", server.localPort)
        cleanup += { client.close() }
        val release = java.util.concurrent.CountDownLatch(1)
        val session = SdlSession(client.getInputStream(), client.getOutputStream()) { release.await() }
        session.start()
        val t0 = System.nanoTime()
        server.accept().close() // the reader ends the session while the listener sleeps
        session.stop()          // returns at once
        session.sendVideo(ByteArray(10), 0)
        assertTrue(System.nanoTime() - t0 < 2_000_000_000L)
        release.countDown()
    }

    private fun connectWithRetry(port: Int): Socket {
        val end = System.nanoTime() + 15_000_000_000L
        while (true) {
            try { return Socket("127.0.0.1", port).also { it.tcpNoDelay = true } } catch (e: java.io.IOException) {
                if (System.nanoTime() > end) fail("mockdash did not listen on $port")
                Thread.sleep(100)
            }
        }
    }

    private fun waitFor(what: String, ms: Long = 10_000, cond: () -> Boolean) {
        val end = System.nanoTime() + ms * 1_000_000
        while (!cond()) {
            if (System.nanoTime() > end) fail("timed out waiting for $what")
            Thread.sleep(20)
        }
    }
}
