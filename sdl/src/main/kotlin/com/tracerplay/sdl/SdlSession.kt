package com.tracerplay.sdl

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Who the app is to the dash, and how long the session waits on it. Defaults are what the old app sent. */
data class SdlConfig(
    val appName: String = "Motorize",
    /** The fullAppID the Tracer's policy table accepts (Garmin Motorize's). */
    val fullAppId: String = "7a5f3f25-8b82-4e0f-a173-80aefee79897",
    val deviceInfo: Map<String, Any?> = mapOf("os" to "Android"),
    /** Subscribed once, when the dash first gives the app HMI FULL. */
    val buttons: List<String> = listOf(
        "PRESET_0", "PRESET_1", "PRESET_2", "PRESET_3", "PRESET_4", "PRESET_5", "PRESET_6",
        "OK", "TUNEUP", "TUNEDOWN", "SEEKLEFT", "SEEKRIGHT", "CUSTOM_BUTTON", "SEARCH",
        "NAV_CENTER_LOCATION", "NAV_ZOOM_IN", "NAV_ZOOM_OUT",
        "NAV_PAN_UP", "NAV_PAN_DOWN", "NAV_PAN_LEFT", "NAV_PAN_RIGHT",
    ),
    /** Used only when the dash states no video size anywhere (the Tracer asks for 640x360). */
    val fallbackWidth: Int = 640,
    val fallbackHeight: Int = 360,
    /** How long the dash may take to answer StartService, RegisterAppInterface or GetSystemCapability. */
    val answerTimeoutMs: Long = 5_000,
    /** Bounded to ~0.5 s at 30 fps so brief Wi-Fi stalls recover quickly instead of playing stale video. */
    val videoQueueCapacity: Int = 15,
)

/**
 * One SDL session with the dash over plain streams.
 *
 * Three threads of its own: a reader (frames in, protocol logic), a writer (control and RPC frames
 * first, then video, between the frames of a video message too) and an event thread that calls
 * [listener]. Nothing here runs on, or waits for, the caller's thread, and a slow listener holds
 * up only later events. Every way the session can stop ends in exactly one [DashEvent.Ended].
 *
 * Flow: StartService(RPC), RegisterAppInterface, [DashEvent.Registered]; at the first HMI FULL
 * SubscribeButton for [SdlConfig.buttons] and the video service, sized by the dash's
 * VIDEO_STREAMING capability; EndService(video) whenever the dash leaves FULL.
 */
class SdlSession(
    private val input: InputStream,
    private val output: OutputStream,
    private val config: SdlConfig = SdlConfig(),
    private val log: (String) -> Unit = {},
    private val listener: (DashEvent) -> Unit,
) {
    private enum class VideoPhase { OFF, STARTING, ON }

    private class Deadline(val atNanos: Long, val reason: String)

    private val events = LinkedBlockingQueue<DashEvent>()
    private val ended = AtomicBoolean()
    private val started = AtomicBoolean()
    private val videoQueue = VideoQueue(config.videoQueueCapacity)

    // Outgoing control and RPC frames; the writer sends them before any video.
    private val lock = ReentrantLock()
    private val wake = lock.newCondition()
    private val control = ArrayDeque<Frame>()
    @Volatile private var controlPending = false
    @Volatile private var writerWaiting = false
    @Volatile private var closing = false

    private val deadlines = ConcurrentHashMap<String, Deadline>()
    private val pending = ConcurrentHashMap<Int, (Rpc) -> Unit>()
    private val messageIds = AtomicInteger()
    private val correlationIds = AtomicInteger()
    private val mtus = ConcurrentHashMap<Int, Int>()

    @Volatile private var sessionId = 0
    @Volatile private var registered = false
    @Volatile private var videoPhase = VideoPhase.OFF

    // Reader thread only.
    private val reassembler = FrameCodec.Reassembler()
    private val readHeader = ByteArray(FrameCodec.HEADER_SIZE)
    private val bufferedInput: InputStream = if (input is BufferedInputStream) input else BufferedInputStream(input, 8192)
    private var hmiFull = false
    private var buttonsSubscribed = false
    private var dashVideoSize: Pair<Int, Int>? = null
    private var displaySize: Pair<Int, Int>? = null

    // Writer thread only.
    private val writeHeader = ByteArray(FrameCodec.HEADER_SIZE + 8)
    // Coalesces header + payload so tcpNoDelay sockets send one packet per frame instead of two.
    private val bufferedOutput: OutputStream = if (output is BufferedOutputStream) output else BufferedOutputStream(output, 65_536)

    /** Starts the three threads and opens the RPC service. Call once. */
    fun start() {
        check(started.compareAndSet(false, true)) { "already started" }
        thread("sdl-event") { eventLoop() }
        thread("sdl-writer", priority = Thread.NORM_PRIORITY + 2) { writeLoop() }
        thread("sdl-reader", priority = Thread.NORM_PRIORITY + 2) { readLoop() }
        arm("StartService RPC", "no StartServiceACK for the RPC service")
        sendControl(Service.RPC, ControlInfo.START_SERVICE, 0, Bson.encode(mapOf("protocolVersion" to "5.4.1")))
    }

    /**
     * Hands one encoded picture (Annex-B NAL units, SPS/PPS included or not) to the writer. Never
     * blocks; drops the picture when the video service is not open or the queue is behind.
     */
    /** Encoded pictures waiting for the link to the dash. */
    val videoQueued: Int get() = videoQueue.size()

    fun sendVideo(nalUnits: ByteArray, ptsUs: Long) {
        videoQueue.offer(nalUnits, ptsUs)
        signal()
    }

    /** Shows [text] on the dash's main line. False if the session is not registered. */
    fun show(text: String): Boolean {
        if (!registered || ended.get()) return false
        sendRpc(FunctionId.SHOW, mapOf("mainField1" to text)) { if (!it.success) log("Show refused: ${it.resultCode}") }
        return true
    }

    /** Ends the video and RPC services and closes the streams; [DashEvent.Ended] follows. Never blocks. */
    fun stop() {
        if (ended.get()) return
        if (!started.get()) return end("stopped")
        endVideo("stopping")
        sendControl(Service.RPC, ControlInfo.END_SERVICE, 0)
        arm("stop", "stopped", 2_000)
        closing = true
        signal()
    }

    // ---- reader ----

    private fun readLoop() {
        try {
            while (!ended.get()) {
                val frame = FrameCodec.read(bufferedInput, readHeader) ?: return end("the dash closed the connection")
                handle(frame)
            }
        } catch (e: ProtocolException) {
            end("protocol error: ${e.message}")
        } catch (e: IOException) {
            end("connection lost: ${e.message ?: e.javaClass.simpleName}")
        } catch (e: RuntimeException) {
            end("bug in the reader: $e")
        }
    }

    private fun handle(frame: Frame) {
        if (frame.type == FrameType.CONTROL) return handleControl(frame)
        val message = reassembler.accept(frame) ?: return
        if (message.service == Service.RPC || message.service == Service.BULK) handleRpc(RpcCodec.decode(message.data))
    }

    private fun handleControl(frame: Frame) {
        val params = if (frame.data.isEmpty()) emptyMap() else Bson.decode(frame.data)
        when (frame.info) {
            ControlInfo.HEARTBEAT -> sendControl(frame.service, ControlInfo.HEARTBEAT_ACK, frame.messageId)
            ControlInfo.START_SERVICE_ACK -> when (frame.service) {
                Service.RPC -> onRpcServiceStarted(frame, params)
                Service.VIDEO -> onVideoServiceStarted(params)
            }
            ControlInfo.START_SERVICE_NAK -> end("the dash refused the ${serviceName(frame.service)} service: $params")
            ControlInfo.END_SERVICE -> {
                sendControl(frame.service, ControlInfo.END_SERVICE_ACK, frame.messageId)
                if (frame.service == Service.VIDEO) videoGone("the dash ended the video service")
                if (frame.service == Service.RPC) end("the dash ended the RPC service")
            }
        }
    }

    private fun onRpcServiceStarted(frame: Frame, params: Map<String, Any?>) {
        disarm("StartService RPC")
        sessionId = frame.sessionId
        mtus[Service.RPC] = (params["mtu"] as? Number)?.toInt() ?: DEFAULT_MTU
        log("RPC service up: session ${frame.sessionId}, ${params}")
        arm("RegisterAppInterface", "no RegisterAppInterface response")
        val id = config.fullAppId
        sendRpc(
            FunctionId.REGISTER_APP_INTERFACE,
            mapOf(
                "syncMsgVersion" to mapOf("majorVersion" to 8, "minorVersion" to 0, "patchVersion" to 0),
                "appName" to config.appName,
                "ngnMediaScreenAppName" to config.appName,
                "isMediaApplication" to false,
                "languageDesired" to "EN-US",
                "hmiDisplayLanguageDesired" to "EN-US",
                "appHMIType" to listOf("NAVIGATION"),
                "appID" to id.replace("-", "").take(10),
                "fullAppID" to id,
                "deviceInfo" to config.deviceInfo,
            ),
        ) { onRegistered(it) }
    }

    private fun onRegistered(response: Rpc) {
        disarm("RegisterAppInterface")
        if (!response.success) return end("RegisterAppInterface refused: ${response.resultCode} ${response.params["info"] ?: ""}".trim())
        displaySize = resolution(response.params["displayCapabilities"].asMap()?.get("screenParams").asMap()?.get("resolution"))
        registered = true
        emit(DashEvent.Registered)
    }

    private fun handleRpc(rpc: Rpc) {
        when (rpc.type) {
            RpcType.RESPONSE -> pending.remove(rpc.correlationId)?.invoke(rpc)
            RpcType.NOTIFICATION -> when (rpc.functionId) {
                FunctionId.ON_HMI_STATUS -> {
                    val level = rpc.params["hmiLevel"] as? String ?: return
                    hmiFull = level == "FULL"
                    emit(DashEvent.HmiLevel(level, rpc.params["videoStreamingState"] as? String))
                    if (hmiFull) onFull() else endVideo("the dash left FULL ($level)")
                }
                FunctionId.ON_BUTTON_EVENT -> {
                    val name = rpc.params["buttonName"] as? String ?: return
                    when (rpc.params["buttonEventMode"]) {
                        "BUTTONDOWN" -> emit(DashEvent.ButtonEdge(name, down = true))
                        "BUTTONUP" -> emit(DashEvent.ButtonEdge(name, down = false))
                    }
                }
                FunctionId.ON_BUTTON_PRESS -> {
                    val name = rpc.params["buttonName"] as? String ?: return
                    emit(DashEvent.Button(name, rpc.params["buttonPressMode"] as? String ?: "SHORT"))
                }
                FunctionId.ON_APP_INTERFACE_UNREGISTERED -> end("the dash unregistered the app: ${rpc.params["reason"]}")
            }
            RpcType.REQUEST -> Unit
        }
    }

    private fun onFull() {
        if (!buttonsSubscribed) {
            buttonsSubscribed = true
            for (name in config.buttons) {
                sendRpc(FunctionId.SUBSCRIBE_BUTTON, mapOf("buttonName" to name)) { if (!it.success) log("button $name refused: ${it.resultCode}") }
            }
        }
        if (videoPhase != VideoPhase.OFF) return
        videoPhase = VideoPhase.STARTING
        val known = dashVideoSize
        if (known != null) return openVideoService(known)
        arm("GetSystemCapability", "no GetSystemCapability response")
        sendRpc(FunctionId.GET_SYSTEM_CAPABILITY, mapOf("systemCapabilityType" to "VIDEO_STREAMING")) { response ->
            disarm("GetSystemCapability")
            val capability = response.params["systemCapability"].asMap()?.get("videoStreamingCapability").asMap()
            val size = resolution(capability?.get("preferredResolution")) ?: displaySize ?: (config.fallbackWidth to config.fallbackHeight)
            log("dash video size $size (capability success=${response.success})")
            dashVideoSize = size
            if (videoPhase == VideoPhase.STARTING && hmiFull) openVideoService(size) else videoPhase = VideoPhase.OFF
        }
    }

    private fun openVideoService(size: Pair<Int, Int>) {
        arm("StartService video", "no StartServiceACK for the video service")
        sendControl(
            Service.VIDEO, ControlInfo.START_SERVICE, 0,
            Bson.encode(mapOf("width" to size.first, "height" to size.second, "videoCodec" to "H264", "videoProtocol" to "RAW")),
        )
    }

    private fun onVideoServiceStarted(params: Map<String, Any?>) {
        disarm("StartService video")
        if (videoPhase != VideoPhase.STARTING || !hmiFull) {
            videoPhase = VideoPhase.OFF
            return sendControl(Service.VIDEO, ControlInfo.END_SERVICE, 0)
        }
        val size = dashVideoSize!!
        val mtu = (params["mtu"] as? Number)?.toInt() ?: DEFAULT_MTU
        mtus[Service.VIDEO] = mtu
        videoQueue.open()
        videoPhase = VideoPhase.ON
        emit(DashEvent.VideoStart((params["width"] as? Number)?.toInt() ?: size.first, (params["height"] as? Number)?.toInt() ?: size.second, mtu))
    }

    /** Closes our end of the video service (the old app does this whenever the dash leaves FULL). */
    private fun endVideo(why: String) {
        if (videoPhase == VideoPhase.OFF) return
        log("ending video: $why")
        val wasOn = videoPhase == VideoPhase.ON
        videoPhase = VideoPhase.OFF
        disarm("StartService video")
        videoQueue.close()
        sendControl(Service.VIDEO, ControlInfo.END_SERVICE, 0)
        if (wasOn) emit(DashEvent.VideoStop)
    }

    private fun videoGone(why: String) {
        log(why)
        val wasOn = videoPhase == VideoPhase.ON
        videoPhase = VideoPhase.OFF
        disarm("StartService video")
        videoQueue.close()
        if (wasOn) emit(DashEvent.VideoStop)
    }

    // ---- sending ----

    private fun sendRpc(functionId: Int, params: Map<String, Any?>, onResponse: (Rpc) -> Unit) {
        val corr = correlationIds.incrementAndGet()
        pending[corr] = onResponse
        val payload = RpcCodec.encode(Rpc(RpcType.REQUEST, functionId, corr, params))
        val frames = FrameCodec.split(Service.RPC, sessionId, messageIds.incrementAndGet(), payload, mtus[Service.RPC] ?: DEFAULT_MTU)
        lock.withLock {
            control.addAll(frames)
            controlPending = true
            wake.signalAll()
        }
    }

    private fun sendControl(service: Int, info: Int, messageId: Int, data: ByteArray = ByteArray(0)) {
        val id = if (messageId != 0) messageId else messageIds.incrementAndGet()
        lock.withLock {
            control.addLast(Frame(FrameType.CONTROL, service, info, sessionId, id, data))
            controlPending = true
            wake.signalAll()
        }
    }

    private fun signal() {
        if (!writerWaiting) return
        lock.withLock { wake.signalAll() }
    }

    private fun writeLoop() {
        try {
            while (!ended.get()) {
                tick()
                val worked = drainControl() or sendOneVideo()
                if (closing && !controlPending && lock.withLock { control.isEmpty() }) return end("stopped")
                if (worked) continue
                lock.withLock {
                    // Store writerWaiting before checking the queue so signal() cannot miss a wakeup.
                    writerWaiting = true
                    try {
                        if (control.isEmpty() && videoQueue.isEmpty() && !closing && !ended.get()) {
                            wake.await(TICK_MS, TimeUnit.MILLISECONDS)
                        }
                    } finally {
                        writerWaiting = false
                    }
                }
            }
        } catch (e: IOException) {
            end("write failed: ${e.message ?: e.javaClass.simpleName}")
        } catch (e: RuntimeException) {
            end("bug in the writer: $e")
        }
    }

    private fun drainControl(): Boolean {
        if (!controlPending) return false
        var any = false
        while (true) {
            val frame = lock.withLock {
                val next = control.removeFirstOrNull()
                if (next == null) controlPending = false
                next
            } ?: break
            FrameCodec.writeFrame(frame, bufferedOutput, writeHeader)
            any = true
        }
        if (any) bufferedOutput.flush()
        return any
    }

    private fun sendOneVideo(): Boolean {
        val unit = videoQueue.poll() ?: return false
        if (videoPhase != VideoPhase.ON) return true
        FrameCodec.writeMessage(
            Service.VIDEO,
            sessionId,
            messageIds.incrementAndGet(),
            unit.data,
            mtus[Service.VIDEO] ?: DEFAULT_MTU,
            bufferedOutput,
            writeHeader,
            betweenChunks = { drainControl() }, // control and RPC frames overtake the rest of a big video message
        )
        bufferedOutput.flush()
        return true
    }

    // ---- events, deadlines, end ----

    private fun eventLoop() {
        while (true) {
            tick()
            val event = events.poll(TICK_MS, TimeUnit.MILLISECONDS)
            if (event == null) {
                if (ended.get() && events.isEmpty()) return
                continue
            }
            try {
                listener(event)
            } catch (e: Throwable) {
                log("listener threw on $event: $e")
            }
            if (event is DashEvent.Ended) return
        }
    }

    private fun emit(event: DashEvent) {
        if (ended.get()) return
        if (event is DashEvent.Button && events.size > MAX_QUEUED_BUTTONS) return // listener is far behind
        events.add(event)
    }

    private fun arm(key: String, reason: String, ms: Long = config.answerTimeoutMs) {
        deadlines[key] = Deadline(System.nanoTime() + ms * 1_000_000, reason)
    }

    private fun disarm(key: String) { deadlines.remove(key) }

    /** Ends the session if any answer is overdue. Called by the writer and the event thread. */
    private fun tick() {
        if (deadlines.isEmpty()) return
        val now = System.nanoTime()
        for ((key, d) in deadlines) if (now - d.atNanos > 0 && deadlines.remove(key, d)) end(if (key == "stop") d.reason else "timed out: ${d.reason}")
    }

    /** The one way out: queue [DashEvent.Ended] once, then close the streams to free the other threads. */
    private fun end(reason: String) {
        if (!ended.compareAndSet(false, true)) return
        log("session ended: $reason")
        videoQueue.close()
        videoPhase = VideoPhase.OFF
        events.add(DashEvent.Ended(reason))
        lock.withLock { wake.signalAll() }
        runCatching { input.close() }
        runCatching { output.close() }
    }

    private fun thread(name: String, priority: Int = Thread.NORM_PRIORITY, body: () -> Unit) =
        Thread(body, name).apply { isDaemon = true; this.priority = priority; start() }

    private fun serviceName(service: Int) = when (service) {
        Service.RPC -> "RPC"; Service.VIDEO -> "video"; Service.PCM -> "audio"; else -> "service $service"
    }

    @Suppress("UNCHECKED_CAST")
    private fun Any?.asMap(): Map<String, Any?>? = this as? Map<String, Any?>

    private fun resolution(value: Any?): Pair<Int, Int>? {
        val m = value.asMap() ?: return null
        val w = (m["resolutionWidth"] as? Number)?.toInt() ?: return null
        val h = (m["resolutionHeight"] as? Number)?.toInt() ?: return null
        return if (w > 0 && h > 0) w to h else null
    }

    private companion object {
        const val DEFAULT_MTU = 1500
        const val TICK_MS = 100L
        const val MAX_QUEUED_BUTTONS = 256
    }
}
