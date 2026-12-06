package com.aiyu.relay.core.data

import com.aiyu.relay.core.model.PairSecret
import com.aiyu.relay.core.model.PairTarget
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.Base64

const val PROTOCOL_VERSION = 1

object B64 {
    private val enc = Base64.getUrlEncoder().withoutPadding()
    private val dec = Base64.getUrlDecoder()
    fun encode(b: ByteArray): String = enc.encodeToString(b)
    fun decode(s: String): ByteArray? = runCatching { dec.decode(s.trim()) }.getOrNull()
}

/** The short key fingerprint both apps show, e.g. `D009 71DB 4803` (relay-core `fingerprint`). */
fun fingerprint(pk: ByteArray): String {
    val h = MessageDigest.getInstance("SHA-256").digest(pk)
    return (0 until 6).joinToString("") { i -> (if (i > 0 && i % 2 == 0) " " else "") + "%02X".format(h[i]) }
}

fun fingerprint(pkB64: String): String = B64.decode(pkB64)?.let(::fingerprint) ?: "—"

data class PairOffer(val target: PairTarget, val secret: PairSecret.Token)

/**
 * `relay://pair?v=1&id=…&n=…&k=…&t=…&a=ip1,ip2&p=9437`, built by relay-link
 * `pair_uri`. Null for anything else. Every field is untrusted (hard rule 3).
 */
fun parsePairUri(raw: String): PairOffer? {
    val s = raw.trim()
    if (!s.startsWith("relay://pair?")) return null
    val q = s.substringAfter('?').split('&').mapNotNull {
        val k = it.substringBefore('=', "")
        if (k.isEmpty()) null else k to runCatching { URLDecoder.decode(it.substringAfter('='), "UTF-8") }.getOrDefault("")
    }.toMap()
    if (q["v"] != PROTOCOL_VERSION.toString()) return null
    val id = q["id"]?.takeIf { it.isNotBlank() && it.length <= 64 } ?: return null
    val pk = q["k"]?.takeIf { B64.decode(it)?.size == 32 } ?: return null
    val token = q["t"]?.let(B64::decode)?.takeIf { it.size == 32 } ?: return null
    val port = q["p"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
    val addrs = q["a"].orEmpty().split(',').map { it.trim() }.filter(::plausibleHost).take(8)
    if (addrs.isEmpty()) return null
    return PairOffer(PairTarget(id, cleanName(q["n"]), pk, addrs, port), PairSecret.Token(token))
}

/** A peer-supplied name, cleaned for display (hard rule 3). */
fun cleanName(raw: String?): String =
    raw.orEmpty().filter { !it.isISOControl() }.trim().take(64).ifEmpty { "Computer" }

/** IPv4, IPv6 or a host name; nothing that could smuggle a path or a port into a URL. */
fun plausibleHost(h: String): Boolean =
    h.isNotEmpty() && h.length <= 253 && h.all { it.isLetterOrDigit() || it in ".-:" }

/** Characters in a typed code; the computer shows them as three groups of four. */
const val CODE_LENGTH = 12
const val CODE_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"

fun normaliseCode(input: String): String = input.uppercase().filter { it in CODE_ALPHABET }.take(CODE_LENGTH)
