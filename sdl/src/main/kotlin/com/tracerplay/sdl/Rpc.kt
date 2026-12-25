package com.tracerplay.sdl

import java.nio.ByteBuffer

enum class RpcType(val code: Int) { REQUEST(0), RESPONSE(1), NOTIFICATION(2) }

/** The function ids this module sends or reads. */
object FunctionId {
    const val REGISTER_APP_INTERFACE = 1
    const val UNREGISTER_APP_INTERFACE = 2
    const val SHOW = 13
    const val SUBSCRIBE_BUTTON = 18
    const val GET_SYSTEM_CAPABILITY = 48
    const val ON_HMI_STATUS = 32768
    const val ON_APP_INTERFACE_UNREGISTERED = 32769
    const val ON_BUTTON_EVENT = 32770
    const val ON_BUTTON_PRESS = 32771
}

/** One RPC: binary header, JSON [params], optional [bulk] bytes. */
class Rpc(
    val type: RpcType,
    val functionId: Int,
    val correlationId: Int,
    val params: Map<String, Any?> = emptyMap(),
    val bulk: ByteArray = ByteArray(0),
) {
    val success: Boolean get() = params["success"] == true
    val resultCode: String? get() = params["resultCode"] as? String
    override fun toString() = "Rpc($type fn=$functionId corr=$correlationId ${Json.write(params).take(200)})"
}

object RpcCodec {
    private const val HEADER = 12

    /** 4 bits type + 28 bits function id, 32-bit correlation id, 32-bit JSON size; then JSON, then bulk. */
    fun encode(rpc: Rpc): ByteArray {
        val json = Json.write(rpc.params).toByteArray()
        return ByteBuffer.allocate(HEADER + json.size + rpc.bulk.size)
            .putInt((rpc.type.code shl 28) or rpc.functionId).putInt(rpc.correlationId).putInt(json.size)
            .put(json).put(rpc.bulk).array()
    }

    fun decode(data: ByteArray): Rpc {
        if (data.size < HEADER) throw ProtocolException("RPC of ${data.size} bytes")
        val b = ByteBuffer.wrap(data)
        val word = b.int
        val corr = b.int
        val jsonSize = b.int
        if (jsonSize < 0 || jsonSize > data.size - HEADER) throw ProtocolException("RPC json size $jsonSize of ${data.size}")
        val type = RpcType.entries.firstOrNull { it.code == (word ushr 28) } ?: throw ProtocolException("RPC type ${word ushr 28}")
        val params = Json.parseObject(String(data, HEADER, jsonSize))
        return Rpc(type, word and 0x0FFFFFFF, corr, params, data.copyOfRange(HEADER + jsonSize, data.size))
    }
}
