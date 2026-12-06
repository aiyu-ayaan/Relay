package com.aiyu.relay.feature.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Base64
import com.aiyu.relay.core.link.FeatureLink
import com.aiyu.relay.core.link.frame
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** A player on a computer, as its last `media.players` described it. */
data class RemotePlayer(
    val id: String,
    val name: String,
    val playing: Boolean,
    val title: String,
    val artist: String,
    val album: String,
    /** Milliseconds at [at] (`elapsedRealtime`); the screen moves on by [rate] from there. */
    val pos: Long,
    val len: Long,
    val rate: Double,
    val canNext: Boolean,
    val canPrev: Boolean,
    val canSeek: Boolean,
    val art: Bitmap?,
    val at: Long,
) {
    fun positionAt(now: Long): Long {
        val p = pos + ((now - at) * rate).toLong()
        return if (len > 0) p.coerceIn(0, len) else p.coerceAtLeast(0)
    }
}

/**
 * The computers' players (`media.players` from the desktop) and the way back
 * (`media.cmd`). Everything a computer sends is cleaned here: it is untrusted.
 */
@Singleton
class RemoteMedia @Inject constructor() {
    private val links = ConcurrentHashMap<String, FeatureLink>()
    private val art = ConcurrentHashMap<String, Bitmap>()
    private val _players = MutableStateFlow<Map<String, List<RemotePlayer>>>(emptyMap())
    val players: StateFlow<Map<String, List<RemotePlayer>>> = _players.asStateFlow()

    fun name(computerId: String): String = links[computerId]?.computerName.orEmpty()

    internal fun connected(link: FeatureLink) {
        links[link.computerId] = link
    }

    internal fun disconnected(link: FeatureLink) {
        if (links.remove(link.computerId, link)) _players.update { it - link.computerId }
    }

    internal fun received(link: FeatureLink, body: JsonObject) {
        val list = runCatching { body["players"]?.jsonArray }.getOrNull().orEmpty()
            .take(MAX_PLAYERS)
            .mapNotNull { runCatching { parse(it.jsonObject) }.getOrNull() }
        _players.update { it + (link.computerId to list) }
    }

    /** `play`, `pause`, `next`, `prev`, or `seek` with [value] in ms. */
    fun command(computerId: String, player: String, cmd: String, value: Long? = null): Boolean {
        val body = mutableMapOf<String, JsonElement>("player" to JsonPrimitive(player), "cmd" to JsonPrimitive(cmd))
        if (value != null) body["value"] = JsonPrimitive(value.coerceAtLeast(0))
        return links[computerId]?.send(frame("media.cmd", JsonObject(body))) ?: false
    }

    private fun parse(o: JsonObject): RemotePlayer? {
        fun str(k: String, max: Int) = clean(o[k]?.jsonPrimitive?.contentOrNull.orEmpty(), max)
        fun bool(k: String) = o[k]?.jsonPrimitive?.booleanOrNull ?: false
        val id = str("id", 128).ifEmpty { return null }
        val len = (o["len"]?.jsonPrimitive?.longOrNull ?: 0).coerceIn(0, DAY_MS)
        val rate = o["rate"]?.jsonPrimitive?.doubleOrNull?.takeIf { it.isFinite() }?.coerceIn(0.0, 4.0) ?: 0.0
        val artId = str("artId", 64)
        o["art"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() && artId.isNotEmpty() }?.let { b64 ->
            decodeArt(b64)?.let {
                if (art.size >= MAX_ART) art.clear()
                art[artId] = it
            }
        }
        return RemotePlayer(
            id = id,
            name = str("name", 64),
            playing = bool("playing"),
            title = str("title", 128),
            artist = str("artist", 128),
            album = str("album", 128),
            pos = (o["pos"]?.jsonPrimitive?.longOrNull ?: 0).coerceIn(0, len.takeIf { it > 0 } ?: DAY_MS),
            len = len,
            rate = rate,
            canNext = bool("canNext"),
            canPrev = bool("canPrev"),
            canSeek = bool("canSeek") && len > 0,
            art = art[artId],
            at = SystemClock.elapsedRealtime(),
        )
    }

    /** A small JPEG or PNG, refused when the data or its pixel size is larger than artwork needs. */
    private fun decodeArt(b64: String): Bitmap? {
        if (b64.length > MAX_ART_B64) return null
        val bytes = runCatching { Base64.decode(b64, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP) }.getOrNull() ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth !in 1..MAX_ART_PX || bounds.outHeight !in 1..MAX_ART_PX) return null
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }

    private fun clean(s: String, max: Int) = s.filterNot { it.isISOControl() }.take(max).trim()

    private companion object {
        const val MAX_PLAYERS = 8
        const val MAX_ART = 16
        const val MAX_ART_B64 = 256 * 1024
        const val MAX_ART_PX = 1024
        const val DAY_MS = 24L * 3600 * 1000
    }
}
