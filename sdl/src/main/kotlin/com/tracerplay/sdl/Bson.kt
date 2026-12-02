package com.tracerplay.sdl

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The BSON subset SDL control payloads use: int32, int64, double, bool, string, document, array.
 * Values are Int, Long, Double, Boolean, String, Map<String, Any?> and List<Any?>.
 */
object Bson {
    fun encode(doc: Map<String, Any?>): ByteArray {
        val body = ByteArrayOutputStream()
        for ((key, value) in doc) {
            if (value == null) continue
            val tag = when (value) {
                is Boolean -> 0x08
                is Int -> 0x10
                is Long -> 0x12
                is Double -> 0x01
                is String -> 0x02
                is Map<*, *> -> 0x03
                is List<*> -> 0x04
                else -> throw IllegalArgumentException("BSON cannot hold ${value::class}")
            }
            body.write(tag)
            body.write(key.toByteArray()); body.write(0)
            when (value) {
                is Boolean -> body.write(if (value) 1 else 0)
                is Int -> body.write(le(4).putInt(value).array())
                is Long -> body.write(le(8).putLong(value).array())
                is Double -> body.write(le(8).putDouble(value).array())
                is String -> {
                    val s = value.toByteArray()
                    body.write(le(4).putInt(s.size + 1).array()); body.write(s); body.write(0)
                }
                is Map<*, *> -> @Suppress("UNCHECKED_CAST") body.write(encode(value as Map<String, Any?>))
                is List<*> -> body.write(encode(value.withIndex().associate { it.index.toString() to it.value }))
            }
        }
        val out = ByteArrayOutputStream()
        out.write(le(4).putInt(body.size() + 5).array()); out.write(body.toByteArray()); out.write(0)
        return out.toByteArray()
    }

    fun decode(bytes: ByteArray): Map<String, Any?> = Reader(ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)).document()

    private fun le(n: Int) = ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN)

    private class Reader(val b: ByteBuffer) {
        fun document(): Map<String, Any?> {
            val start = b.position()
            val size = b.int
            if (size < 5 || start + size > b.limit()) throw ProtocolException("BSON size $size")
            val end = start + size - 1
            val out = LinkedHashMap<String, Any?>()
            while (b.position() < end) {
                val tag = b.get().toInt()
                val key = cstring()
                out[key] = when (tag) {
                    0x01 -> b.double
                    0x02 -> string()
                    0x03 -> document()
                    0x04 -> document().values.toList()
                    0x08 -> b.get().toInt() != 0
                    0x10 -> b.int
                    0x12 -> b.long
                    else -> throw ProtocolException("BSON type 0x${tag.toString(16)}")
                }
            }
            b.position(end + 1)
            return out
        }

        fun cstring(): String {
            val start = b.position()
            while (b.get().toInt() != 0) Unit
            return String(b.array(), start, b.position() - 1 - start)
        }

        fun string(): String {
            val n = b.int
            val s = String(b.array(), b.position(), n - 1)
            b.position(b.position() + n)
            return s
        }
    }
}
