package com.tracerplay.sdl

/** One encoded picture (an Annex-B access unit) waiting to go to the dash. */
class VideoUnit(val data: ByteArray, val ptsUs: Long, val keyframe: Boolean)

/**
 * Between the encoder and the writer thread. Bounded: when it is full the new frame is dropped, and
 * so is every later one until the next IDR, because frames after a gap cannot be decoded. The IDR
 * replaces whatever is still queued. Every IDR that lacks SPS/PPS gets the cached ones in front, and
 * a closed queue drops everything, so the first frame of a new video service is always an IDR with SPS/PPS.
 * Thread-safe; never blocks.
 */
class VideoQueue(private val capacity: Int = 30) {
    private val lock = Any()
    private val units = ArrayDeque<VideoUnit>()
    private var params: ByteArray? = null
    private var open = false
    private var waitingForIdr = true

    /** Frames dropped since creation (full queue, closed queue, or waiting for an IDR). */
    @Volatile var dropped = 0L
        private set

    /** Starts accepting frames; the first one kept is an IDR. */
    fun open() = synchronized(lock) { units.clear(); open = true; waitingForIdr = true }

    fun close() = synchronized(lock) { units.clear(); open = false }

    /** Whether something is waiting. */
    fun isEmpty(): Boolean = synchronized(lock) { units.isEmpty() }

    fun size(): Int = synchronized(lock) { units.size }

    fun offer(data: ByteArray, ptsUs: Long) {
        val flags = scanNals(data)
        val hasSps = flags and FLAG_SPS != 0
        val hasPps = flags and FLAG_PPS != 0
        val onlyParams = flags and FLAG_NON_PARAM == 0
        val idr = flags and FLAG_IDR != 0
        synchronized(lock) {
            if (hasSps && hasPps) params = parameterSets(data)
            if (onlyParams) return // parameter sets alone (or empty/no-start-code buffer): nothing to show
            if (!open) { dropped++; return }
            if (waitingForIdr && !idr) { dropped++; return }
            if (idr) {
                units.clear()
                waitingForIdr = false
                val p = params
                val unit = if (p != null && !hasSps) p + data else data
                units.addLast(VideoUnit(unit, ptsUs, true))
            } else if (units.size >= capacity) {
                waitingForIdr = true
                dropped++
            } else {
                units.addLast(VideoUnit(data, ptsUs, false))
            }
        }
    }

    fun poll(): VideoUnit? = synchronized(lock) { units.removeFirstOrNull() }

    companion object {
        private const val FLAG_SPS = 1
        private const val FLAG_PPS = 2
        private const val FLAG_IDR = 4
        private const val FLAG_NON_PARAM = 8

        /** Iterates every Annex-B NAL unit (3- or 4-byte start code) with zero allocation. */
        private inline fun forEachNal(data: ByteArray, body: (codeStart: Int, nalPos: Int, type: Int) -> Unit) {
            val limit = data.size - 3
            var i = 0
            while (i < limit) {
                if (data[i + 1].toInt() != 0) {
                    i += 2
                    continue
                }
                if (data[i].toInt() == 0) {
                    val b2 = data[i + 2].toInt()
                    val nalPos = when {
                        b2 == 1 -> i + 3
                        b2 == 0 && i + 4 < data.size && data[i + 3].toInt() == 1 -> i + 4
                        else -> { i++; continue }
                    }
                    body(i, nalPos, data[nalPos].toInt() and 0x1F)
                    i = nalPos + 1
                } else {
                    i++
                }
            }
        }

        /** Zero-allocation NAL presence scan over an Annex-B buffer. */
        internal fun scanNals(data: ByteArray): Int {
            var flags = 0
            forEachNal(data) { _, _, type ->
                flags = flags or when (type) {
                    7 -> FLAG_SPS
                    8 -> FLAG_PPS
                    5 -> FLAG_IDR or FLAG_NON_PARAM
                    else -> FLAG_NON_PARAM
                }
            }
            return flags
        }

        /** NAL unit types in an Annex-B buffer (start code 00 00 01 or 00 00 00 01). */
        fun nalTypes(data: ByteArray): List<Int> {
            val out = ArrayList<Int>(4)
            forEachNal(data) { _, _, type -> out += type }
            return out
        }

        /** SPS and PPS NAL units of [data], each with its start code, joined. */
        fun parameterSets(data: ByteArray): ByteArray {
            val out = java.io.ByteArrayOutputStream(64)
            var paramStart = -1
            forEachNal(data) { codeStart, _, type ->
                if (paramStart >= 0) {
                    out.write(data, paramStart, codeStart - paramStart)
                    paramStart = -1
                }
                if (type == 7 || type == 8) paramStart = codeStart
            }
            if (paramStart >= 0) out.write(data, paramStart, data.size - paramStart)
            return out.toByteArray()
        }
    }
}
