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
        val nals = nalTypes(data)
        synchronized(lock) {
            if (7 in nals && 8 in nals) params = parameterSets(data)
            if (nals.all { it == 7 || it == 8 }) return // parameter sets alone: cached, nothing to show
            val idr = 5 in nals
            if (!open) { dropped++; return }
            if (waitingForIdr && !idr) { dropped++; return }
            if (idr) {
                units.clear()
                waitingForIdr = false
                val p = params
                val unit = if (p != null && 7 !in nals) p + data else data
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
        /** NAL unit types in an Annex-B buffer (start code 00 00 01 or 00 00 00 01). */
        fun nalTypes(data: ByteArray): List<Int> = nalStarts(data).map { data[it].toInt() and 0x1F }

        /** SPS and PPS NAL units of [data], each with its start code, joined. */
        fun parameterSets(data: ByteArray): ByteArray {
            val starts = nalStarts(data)
            val out = java.io.ByteArrayOutputStream()
            for ((i, s) in starts.withIndex()) {
                val type = data[s].toInt() and 0x1F
                if (type != 7 && type != 8) continue
                val from = codeStart(data, s)
                val to = if (i + 1 < starts.size) codeStart(data, starts[i + 1]) else data.size
                out.write(data, from, to - from)
            }
            return out.toByteArray()
        }

        /** Indexes of the first byte after each start code. */
        private fun nalStarts(data: ByteArray): List<Int> {
            val out = ArrayList<Int>()
            var i = 0
            while (i + 3 < data.size) {
                if (data[i].toInt() == 0 && data[i + 1].toInt() == 0 && data[i + 2].toInt() == 1) { out += i + 3; i += 3 } else i++
            }
            return out
        }

        private fun codeStart(data: ByteArray, nalStart: Int): Int =
            if (nalStart >= 4 && data[nalStart - 4].toInt() == 0) nalStart - 4 else nalStart - 3
    }
}
