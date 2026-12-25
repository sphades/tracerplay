package com.tracerplay.dash

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import com.shilapi.xcertplay.CarPlayHostIntegration
import com.tracerplay.CarPlay
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicLong

/** What the video pipeline can be tuned by. */
data class DashVideoConfig(
    val bitrate: Int = 450_000,
    val maxFps: Int = 30,
    /** Redraw the last picture at least this often so a static CarPlay screen still sends frames. */
    val minFps: Int = 4,
    val keyframeEveryMs: Long = 2_000,
    /** The CarPlay main screen's size (1280x720, see DashScreen.kt); only its aspect is used, to letterbox. */
    val sourceWidth: Int = 1280,
    val sourceHeight: Int = 720,
    val mirrorKey: String = "bike-dash",
)

/**
 * CarPlay's main screen -> the dash's H.264 stream, with nothing on Android's main thread:
 *
 *  - "dash-gl": a HandlerThread owning an EGL context. DiPlay decodes the CarPlay screen a second time
 *    into this thread's SurfaceTexture ([CarPlayHostIntegration.setMainScreenMirror]); each frame is drawn,
 *    scaled to [width]x[height] keeping aspect, into the encoder's input surface. With no CarPlay
 *    picture a "Waiting for CarPlay" pattern is drawn instead.
 *  - "dash-enc": a HandlerThread for MediaCodec's callbacks; every access unit goes to [sink].
 *
 * [start] and [stop] only post to those threads and return at once; call them from any thread.
 */
class DashVideo(
    private val width: Int,
    private val height: Int,
    private val config: DashVideoConfig = DashVideoConfig(),
    private val sink: (annexB: ByteArray, ptsUs: Long) -> Unit,
) {
    private val glThread = HandlerThread("dash-gl").apply { start() }
    private val gl = Handler(glThread.looper)
    private val encThread = HandlerThread("dash-enc").apply { start() }
    private val enc = Handler(encThread.looper)

    @Volatile private var stopped = false

    /** Encoded pictures handed to the sink; read by anyone. */
    val framesOut = AtomicLong()
    val framesDrawn = AtomicLong()

    // GL thread only.
    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var inputSurface: Surface? = null
    private var mirrorTexture: SurfaceTexture? = null
    private var mirrorSurface: Surface? = null
    private var oesTex = 0
    private var patternTex = 0
    private class GlProgram(val id: Int, val texLoc: Int, val matLoc: Int, val posLoc: Int)

    private var oesProgram: GlProgram? = null
    private var flatProgram: GlProgram? = null
    private var patternBitmap: Bitmap? = null
    private var patternCanvas: Canvas? = null
    private val patternPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val patternBars = intArrayOf(Color.WHITE, Color.YELLOW, Color.CYAN, Color.GREEN, Color.MAGENTA, Color.RED, Color.BLUE)
    private val patternFlip = floatArrayOf(1f, 0f, 0f, 0f, 0f, -1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 1f, 0f, 1f)
    private var lastDrawMs = 0L
    private var lastFrameMs = 0L
    private var lastKeyMs = 0L
    private var drawQueued = false
    private val matrix = FloatArray(16)

    // Encoder thread; the codec itself is also touched on the GL thread only to be created and released.
    @Volatile private var codec: MediaCodec? = null
    private var config0: ByteArray? = null

    fun start() {
        gl.post { runCatching { init() }.onFailure { Log.e(TAG, "dash video: start failed", it); release() } }
    }

    /** Asks the encoder for a sync frame now. Any thread. */
    fun requestKeyframe() {
        enc.post {
            runCatching {
                codec?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
            }
        }
    }

    fun stop() {
        stopped = true
        gl.removeCallbacksAndMessages(null)
        gl.post {
            release()
            glThread.quitSafely()
            encThread.quitSafely()
        }
    }

    // ---- GL thread ----

    private fun init() {
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY) }
        enc.post { runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY) } }
        val (encoder, surface) = openEncoder()
        codec = encoder
        inputSurface = surface

        initEgl(surface)
        oesProgram = program(VERTEX, FRAGMENT_OES)
        flatProgram = program(VERTEX, FRAGMENT_FLAT)
        oesTex = newTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
        patternTex = newTexture(GLES20.GL_TEXTURE_2D)
        patternBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { patternCanvas = Canvas(it) }

        val texture = SurfaceTexture(oesTex).apply {
            setDefaultBufferSize(config.sourceWidth, config.sourceHeight)
            setOnFrameAvailableListener({ onFrame() }, gl)
        }
        mirrorTexture = texture
        mirrorSurface = Surface(texture).also { CarPlayHostIntegration.setMainScreenMirror(config.mirrorKey, it) }

        lastKeyMs = SystemClock.uptimeMillis()
        Log.i(TAG, "dash video: ${width}x$height, ${config.bitrate / 1000} kbit/s, mirror '${config.mirrorKey}' registered")
        scheduleDraw(0)
        gl.postDelayed(heartbeat, HEARTBEAT_MS)
    }

    /**
     * Baseline, constant bit rate, low latency, as the dash's slow link wants. Probes the default
     * encoder once so Qualcomm vendor keys are only attempted on Qualcomm codecs, and runs
     * createInputSurface() and start() inside the retry block so late rejections fall back cleanly.
     */
    private fun openEncoder(): Pair<MediaCodec, Surface> {
        data class Attempt(val profile: Boolean, val cbr: Boolean, val lowLatency: Boolean, val vendorKey: Boolean)
        val firstCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        val firstName = runCatching { firstCodec.name }.getOrNull().orEmpty()
        val qcom = firstName.startsWith("c2.qti.") || firstName.startsWith("OMX.qcom.")
        val attempts = buildList {
            if (qcom) add(Attempt(profile = true, cbr = true, lowLatency = true, vendorKey = true))
            add(Attempt(profile = true, cbr = true, lowLatency = true, vendorKey = false))
            add(Attempt(profile = true, cbr = true, lowLatency = false, vendorKey = false))
            add(Attempt(profile = false, cbr = true, lowLatency = false, vendorKey = false))
            add(Attempt(profile = false, cbr = false, lowLatency = false, vendorKey = false))
        }
        val iFrameSeconds = (config.keyframeEveryMs / 1000L).toInt().coerceAtLeast(1)
        var lastError: Exception? = null
        var candidate: MediaCodec? = firstCodec
        for (attempt in attempts) {
            val codec = candidate ?: MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            candidate = null
            val codecName = runCatching { codec.name }.getOrNull().orEmpty()
            var surface: Surface? = null
            try {
                val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                    setInteger(MediaFormat.KEY_BIT_RATE, config.bitrate)
                    setInteger(MediaFormat.KEY_FRAME_RATE, config.maxFps)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, iFrameSeconds)
                    if (attempt.cbr) setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
                    if (attempt.profile) {
                        setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
                        setInteger(MediaFormat.KEY_LEVEL, MediaCodecInfo.CodecProfileLevel.AVCLevel31)
                    }
                    if (attempt.lowLatency) {
                        setInteger(MediaFormat.KEY_PRIORITY, 0)
                        setInteger(MediaFormat.KEY_OPERATING_RATE, config.maxFps)
                        setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                            runCatching { codec.codecInfo.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).isFeatureSupported("low-latency") }.getOrDefault(false)
                        ) {
                            setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                        }
                        if (attempt.vendorKey && qcom) {
                            setInteger("vendor.qti-ext-enc-low-latency.enable", 1)
                        }
                    }
                }
                codec.setCallback(callback, enc)
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                surface = codec.createInputSurface()
                codec.start()
                Log.i(TAG, "dash video: encoder configured ($codecName, $attempt)")
                return codec to surface
            } catch (e: Exception) {
                Log.w(TAG, "dash video: encoder refused $codecName $attempt: $e")
                lastError = e
                runCatching { surface?.release() }
                runCatching { codec.release() }
            }
        }
        throw lastError!!
    }

    private val callback = object : MediaCodec.Callback() {
        override fun onInputBufferAvailable(c: MediaCodec, index: Int) = Unit
        override fun onOutputBufferAvailable(c: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
            runCatching {
                val buf = c.getOutputBuffer(index)
                if (buf != null && info.size > 0 && !stopped) {
                    buf.position(info.offset).limit(info.offset + info.size)
                    val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    val isKey = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                    val cfg = config0
                    if (isConfig) {
                        config0 = ByteArray(info.size).also { buf.get(it) }
                    } else {
                        val out = if (isKey && cfg != null) {
                            ByteArray(cfg.size + info.size).also {
                                System.arraycopy(cfg, 0, it, 0, cfg.size)
                                buf.get(it, cfg.size, info.size)
                            }
                        } else {
                            ByteArray(info.size).also { buf.get(it) }
                        }
                        framesOut.incrementAndGet()
                        sink(out, info.presentationTimeUs)
                    }
                }
            }.onFailure { Log.w(TAG, "dash video: output failed", it) }
            runCatching { c.releaseOutputBuffer(index, false) }
        }
        override fun onError(c: MediaCodec, e: MediaCodec.CodecException) { Log.e(TAG, "dash video: encoder error", e) }
        override fun onOutputFormatChanged(c: MediaCodec, format: MediaFormat) = Unit
    }

    private val heartbeat = object : Runnable {
        override fun run() {
            if (stopped) return
            val now = SystemClock.uptimeMillis()
            if (now - lastDrawMs >= 1000L / config.minFps) draw()
            gl.postDelayed(this, 1000L / config.minFps / 2)
        }
    }

    private fun onFrame() {
        if (stopped) return
        runCatching {
            makeCurrent()
            mirrorTexture?.updateTexImage()
            lastFrameMs = SystemClock.uptimeMillis()
        }.onFailure { Log.w(TAG, "dash video: updateTexImage failed", it) }
        scheduleDraw(lastDrawMs + 1000L / config.maxFps - SystemClock.uptimeMillis())
    }

    private fun scheduleDraw(delayMs: Long) {
        if (drawQueued) return
        if (delayMs <= 0) { draw(); return }
        drawQueued = true
        gl.postDelayed({ drawQueued = false; draw() }, delayMs)
    }

    private fun draw() {
        if (stopped || display == EGL14.EGL_NO_DISPLAY) return
        val now = SystemClock.uptimeMillis()
        lastDrawMs = now
        runCatching {
            makeCurrent()
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            // CarPlay sends no frames while its screen is still: the last frame stays valid for as long as
            // the session is projecting. (A "no frame for 2 s" rule showed the pattern on every still screen.)
            val live = lastFrameMs > 0 && CarPlay.live && CarPlayHostIntegration.hasRunningSession()
            if (live) drawMirror() else drawPattern(now)
            EGLExt.eglPresentationTimeANDROID(display, eglSurface, System.nanoTime())
            EGL14.eglSwapBuffers(display, eglSurface)
            framesDrawn.incrementAndGet()
            if (now - lastKeyMs >= config.keyframeEveryMs) {
                lastKeyMs = now
                requestKeyframe()
            }
        }.onFailure { Log.w(TAG, "dash video: draw failed", it) }
    }

    private fun drawMirror() {
        val prog = oesProgram ?: return
        val source = config.sourceWidth.toFloat() / config.sourceHeight
        val target = width.toFloat() / height
        val (w, h) = if (source > target) width to (width / source).toInt() else (height * source).toInt() to height
        GLES20.glViewport((width - w) / 2, (height - h) / 2, w, h)
        mirrorTexture?.getTransformMatrix(matrix)
        quad(prog, GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex, matrix)
    }

    private fun drawPattern(now: Long) {
        val prog = flatProgram ?: return
        val bitmap = patternBitmap ?: return
        val canvas = patternCanvas ?: return
        canvas.drawColor(Color.rgb(20, 24, 40))
        val barWidth = width / patternBars.size.toFloat()
        patternBars.forEachIndexed { i, color ->
            patternPaint.color = color
            canvas.drawRect(i * barWidth, height * 0.62f, (i + 1) * barWidth, height * 0.8f, patternPaint)
        }
        patternPaint.color = Color.WHITE
        patternPaint.textSize = height / 8f
        patternPaint.textAlign = Paint.Align.CENTER
        canvas.drawText("Waiting for CarPlay", width / 2f, height * 0.38f, patternPaint)
        patternPaint.textSize = height / 14f
        canvas.drawText("${(now / 1000) % 1000} s", width / 2f, height * 0.52f, patternPaint)
        // A square sweeping across keeps the picture changing, so the dash can see the stream is alive.
        val x = (now / 8 % (width - 40)).toFloat()
        patternPaint.color = Color.rgb(255, 140, 0)
        canvas.drawRect(x, height * 0.88f, x + 40, height * 0.88f + 24, patternPaint)
        GLES20.glViewport(0, 0, width, height)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, patternTex)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
        // Bitmaps are top-down; GL's texture origin is bottom-left.
        quad(prog, GLES20.GL_TEXTURE_2D, patternTex, patternFlip)
    }

    private val quadBuffer = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0)
    }

    private fun quad(program: GlProgram, target: Int, texture: Int, texMatrix: FloatArray) {
        GLES20.glUseProgram(program.id)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(target, texture)
        GLES20.glUniform1i(program.texLoc, 0)
        GLES20.glUniformMatrix4fv(program.matLoc, 1, false, texMatrix, 0)
        GLES20.glEnableVertexAttribArray(program.posLoc)
        GLES20.glVertexAttribPointer(program.posLoc, 2, GLES20.GL_FLOAT, false, 8, quadBuffer)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(program.posLoc)
    }

    private fun initEgl(surface: Surface) {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1)) { "eglInitialize" }
        val attribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL_RECORDABLE_ANDROID, 1, EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val n = IntArray(1)
        check(EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, n, 0) && n[0] > 0) { "eglChooseConfig" }
        context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        eglSurface = EGL14.eglCreateWindowSurface(display, configs[0], surface, intArrayOf(EGL14.EGL_NONE), 0)
        makeCurrent()
    }

    private fun makeCurrent() {
        check(EGL14.eglMakeCurrent(display, eglSurface, eglSurface, context)) { "eglMakeCurrent" }
    }

    private fun release() {
        stopped = true
        runCatching { CarPlayHostIntegration.setMainScreenMirror(config.mirrorKey, null) }
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        codec = null
        runCatching { mirrorSurface?.release() }
        runCatching { mirrorTexture?.release() }
        runCatching { inputSurface?.release() }
        patternBitmap?.recycle()
        if (display != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, eglSurface)
            if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
            EGL14.eglTerminate(display)
        }
        display = EGL14.EGL_NO_DISPLAY
        Log.i(TAG, "dash video: stopped (${framesDrawn.get()} drawn, ${framesOut.get()} encoded)")
    }

    private fun newTexture(target: Int): Int {
        val id = IntArray(1)
        GLES20.glGenTextures(1, id, 0)
        GLES20.glBindTexture(target, id[0])
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        return id[0]
    }

    private fun program(vertex: String, fragment: String): GlProgram {
        fun shader(type: Int, source: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, source)
            GLES20.glCompileShader(s)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "shader: " + GLES20.glGetShaderInfoLog(s) }
            return s
        }
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, shader(GLES20.GL_VERTEX_SHADER, vertex))
        GLES20.glAttachShader(p, shader(GLES20.GL_FRAGMENT_SHADER, fragment))
        GLES20.glLinkProgram(p)
        return GlProgram(
            id = p,
            texLoc = GLES20.glGetUniformLocation(p, "sTexture"),
            matLoc = GLES20.glGetUniformLocation(p, "uTexMatrix"),
            posLoc = GLES20.glGetAttribLocation(p, "aPosition"),
        )
    }

    private companion object {
        const val TAG = "TracerPlay"
        const val EGL_RECORDABLE_ANDROID = 0x3142
        const val HEARTBEAT_MS = 100L

        const val VERTEX = """
            attribute vec4 aPosition;
            uniform mat4 uTexMatrix;
            varying vec2 vTex;
            void main() {
                gl_Position = aPosition;
                vTex = (uTexMatrix * vec4(aPosition.xy * 0.5 + 0.5, 0.0, 1.0)).xy;
            }"""
        const val FRAGMENT_OES = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTex;
            uniform samplerExternalOES sTexture;
            void main() { gl_FragColor = texture2D(sTexture, vTex); }"""
        const val FRAGMENT_FLAT = """
            precision mediump float;
            varying vec2 vTex;
            uniform sampler2D sTexture;
            void main() { gl_FragColor = texture2D(sTexture, vTex); }"""
    }
}
