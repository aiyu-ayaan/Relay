package com.aiyu.relay.core.link

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

// Mirrors crates/relay-core/src/protocol.rs; keep the two in step when a field changes.

internal val WireJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

@Serializable
internal data class ClientHello(
    val v: Int,
    val mode: String,
    @SerialName("device_id") val deviceId: String,
    @SerialName("device_name") val deviceName: String,
    @SerialName("static_pk") val staticPk: String,
    @SerialName("eph_pk") val ephPk: String,
)

internal sealed interface ServerHello {
    data class Accept(val hostId: String, val hostName: String, val ephPk: String) : ServerHello
    data class Reject(val reason: String) : ServerHello
}

internal fun parseServerHello(text: String): ServerHello? = runCatching {
    val o = WireJson.parseToJsonElement(text).jsonObject
    fun s(k: String) = o[k]?.jsonPrimitive?.contentOrNull
    when (s("type")) {
        "accept" -> ServerHello.Accept(s("host_id")!!, s("host_name").orEmpty(), s("eph_pk")!!)
        "reject" -> ServerHello.Reject(s("reason").orEmpty())
        else -> null
    }
}.getOrNull()

/** One control frame: `{"t":"battery.state","id":1,"b":{…}}`. */
data class Frame(val t: String, val b: JsonObject = JsonObject(emptyMap()), val id: Long? = null, val re: Long? = null) {
    internal fun encode(): ByteArray = JsonObject(
        buildMap {
            put("t", JsonPrimitive(t))
            id?.let { put("id", JsonPrimitive(it)) }
            re?.let { put("re", JsonPrimitive(it)) }
            put("b", b)
        },
    ).toString().encodeToByteArray()

    companion object {
        internal fun decode(bytes: ByteArray): Frame? = runCatching {
            val o = WireJson.parseToJsonElement(bytes.decodeToString()).jsonObject
            Frame(
                t = o["t"]!!.jsonPrimitive.content,
                b = (o["b"] as? JsonObject) ?: JsonObject(emptyMap()),
                id = o["id"]?.jsonPrimitive?.longOrNull,
                re = o["re"]?.jsonPrimitive?.longOrNull,
            )
        }.getOrNull()
    }
}

/**
 * Binary chunk cleartext (doc 05 §3): kind, 16-byte transfer id, little-endian
 * offset, then at most [MAX_CHUNK] bytes. Sealed like any frame.
 */
class Chunk(val kind: Int, val xfer: ByteArray, val offset: Long, val data: ByteArray) {
    internal fun encode(len: Int = data.size): ByteArray {
        val out = ByteArray(HEADER + len)
        out[0] = kind.toByte()
        xfer.copyInto(out, 1)
        for (i in 0 until 8) out[17 + i] = (offset ushr (8 * i)).toByte()
        data.copyInto(out, HEADER, 0, len)
        return out
    }

    companion object {
        const val HEADER = 25
        const val MAX_CHUNK = 256 * 1024

        /** A chunk, or null when too short, too long or not a chunk (a frame starts with `{`). */
        internal fun decode(b: ByteArray): Chunk? {
            if (b.size < HEADER || b.size - HEADER > MAX_CHUNK || b[0] == '{'.code.toByte()) return null
            var off = 0L
            for (i in 0 until 8) off = off or ((b[17 + i].toLong() and 0xFF) shl (8 * i))
            if (off < 0) return null
            return Chunk(b[0].toInt() and 0xFF, b.copyOfRange(1, 17), off, b.copyOfRange(HEADER, b.size))
        }
    }
}

/** `namespace.verb` → `namespace`. */
internal fun namespace(t: String) = t.substringBefore('.')

internal fun JsonObject.str(k: String): String? = (this[k] as? JsonElement)?.jsonPrimitive?.contentOrNull

internal object T {
    const val HELLO = "hello"
    const val PING = "ping"
    const val PONG = "pong"
    const val UNPAIR = "unpair"
    const val REVOKED = "revoked"
    const val PAUSED = "paused"
}
