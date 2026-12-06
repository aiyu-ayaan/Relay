package com.aiyu.relay.feature.media

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Base64
import com.aiyu.relay.core.link.FeatureHandler
import com.aiyu.relay.core.link.FeatureLink
import com.aiyu.relay.core.link.Frame
import com.aiyu.relay.core.link.frame
import com.aiyu.relay.core.listener.Listener
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.CRC32
import javax.inject.Inject
import javax.inject.Singleton

/**
 * `media.players` / `media.cmd` (doc 05): the phone's media sessions, read
 * through the notification listener. Pushed on every playback or metadata
 * change (debounced); the computer moves the position bar itself between them.
 */
@Singleton
class MediaHandler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val remote: RemoteMedia,
) : FeatureHandler, Listener.Callback {
    override val cap = "media"

    private val links = ConcurrentHashMap<String, FeatureLink>()
    /** Art ids each computer already has, so artwork crosses the link once per connection. */
    private val sentArt = ConcurrentHashMap<FeatureLink, MutableSet<String>>()
    private val thread = HandlerThread("relay-media").apply { start() }
    private val handler = Handler(thread.looper)
    private val sessions = context.getSystemService(MediaSessionManager::class.java)
    private var controllers = emptyList<MediaController>()
    private var watching = false
    /** Last artwork, by bitmap identity: compressing on every position update would waste battery. */
    private var artCache: Triple<Bitmap, String, String>? = null

    private val callback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = schedule()
        override fun onMetadataChanged(metadata: MediaMetadata?) = schedule()
        override fun onSessionDestroyed() = schedule()
    }
    private val sessionsChanged = MediaSessionManager.OnActiveSessionsChangedListener { list -> rebind(list.orEmpty()); schedule() }
    private val sendAll = Runnable { links.values.forEach { send(it) } }

    init {
        Listener.add(this)
    }

    override fun onConnected(link: FeatureLink) {
        links[link.computerId] = link
        sentArt[link] = mutableSetOf()
        remote.connected(link)
        handler.post {
            watch()
            send(link)
        }
    }

    override fun onDisconnected(link: FeatureLink) {
        sentArt.remove(link)
        remote.disconnected(link)
        if (links.remove(link.computerId, link) && links.isEmpty()) handler.post { unwatch() }
    }

    override fun onAppForeground() = refresh()

    override fun onListenerConnected() = refresh()

    override fun onFrame(link: FeatureLink, frame: Frame) {
        if (frame.t == "media.players") return remote.received(link, frame.b)
        if (frame.t != "media.cmd") return
        val player = frame.b["player"]?.jsonPrimitive?.contentOrNull ?: return
        val cmd = frame.b["cmd"]?.jsonPrimitive?.contentOrNull ?: return
        val value = frame.b["value"]?.jsonPrimitive?.longOrNull
        handler.post {
            val c = controllers.firstOrNull { it.packageName == player }?.transportControls ?: return@post
            when (cmd) {
                "play" -> c.play()
                "pause" -> c.pause()
                "next" -> c.skipToNext()
                "prev" -> c.skipToPrevious()
                "seek" -> value?.let { c.seekTo(it.coerceAtLeast(0)) }
            }
        }
    }

    private fun refresh() {
        if (links.isEmpty()) return
        handler.post {
            watch()
            sendAll.run()
        }
    }

    private fun schedule() {
        handler.removeCallbacks(sendAll)
        handler.postDelayed(sendAll, DEBOUNCE_MS)
    }

    private fun watch() {
        if (watching || !Listener.enabled(context) && !Listener.connected) return
        val component = Listener.component(context)
        runCatching {
            sessions.addOnActiveSessionsChangedListener(sessionsChanged, component, handler)
            rebind(sessions.getActiveSessions(component))
            watching = true
        }
    }

    private fun unwatch() {
        runCatching { sessions.removeOnActiveSessionsChangedListener(sessionsChanged) }
        rebind(emptyList())
        watching = false
    }

    private fun rebind(list: List<MediaController>) {
        controllers.forEach { runCatching { it.unregisterCallback(callback) } }
        controllers = list
        list.forEach { runCatching { it.registerCallback(callback, handler) } }
    }

    private fun send(link: FeatureLink) {
        val denied = !watching
        val sent = sentArt[link] ?: return
        val players = if (denied) emptyList() else controllers.mapNotNull { player(it, sent) }
        link.send(frame("media.players", JsonObject(mapOf("players" to JsonArray(players), "denied" to JsonPrimitive(denied)))))
    }

    private fun player(c: MediaController, sent: MutableSet<String>): JsonObject? {
        val state = c.playbackState ?: return null
        if (state.state == PlaybackState.STATE_NONE || state.state == PlaybackState.STATE_STOPPED) return null
        val meta = c.metadata
        val playing = state.state == PlaybackState.STATE_PLAYING
        val len = meta?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.coerceAtLeast(0) ?: 0
        // Position now, so the computer needs no clock in common with the phone.
        var pos = state.position
        if (playing && state.lastPositionUpdateTime > 0) {
            pos += ((SystemClock.elapsedRealtime() - state.lastPositionUpdateTime) * state.playbackSpeed).toLong()
        }
        if (len > 0) pos = pos.coerceIn(0, len)
        val (artId, art) = art(meta)
        val fields = mutableMapOf(
            "id" to JsonPrimitive(c.packageName),
            "name" to JsonPrimitive(label(c.packageName)),
            "playing" to JsonPrimitive(playing),
            "title" to JsonPrimitive(meta?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()),
            "artist" to JsonPrimitive((meta?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)).orEmpty()),
            "album" to JsonPrimitive(meta?.getString(MediaMetadata.METADATA_KEY_ALBUM).orEmpty()),
            "pos" to JsonPrimitive(pos.coerceAtLeast(0)),
            "len" to JsonPrimitive(len),
            "rate" to JsonPrimitive(if (playing) state.playbackSpeed.toDouble() else 0.0),
            "canNext" to JsonPrimitive(state.actions and PlaybackState.ACTION_SKIP_TO_NEXT != 0L),
            "canPrev" to JsonPrimitive(state.actions and PlaybackState.ACTION_SKIP_TO_PREVIOUS != 0L),
            "canSeek" to JsonPrimitive(state.actions and PlaybackState.ACTION_SEEK_TO != 0L),
            "artId" to JsonPrimitive(artId),
        )
        if (artId.isNotEmpty() && sent.add(artId)) fields["art"] = JsonPrimitive(art)
        return JsonObject(fields)
    }

    /** `(id, base64 JPEG)` of the session artwork, at most [ART_PX] square. */
    private fun art(meta: MediaMetadata?): Pair<String, String> {
        val bmp = meta?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
            ?: return "" to ""
        artCache?.let { (b, id, data) -> if (b === bmp) return id to data }
        val scale = minOf(1f, ART_PX.toFloat() / maxOf(bmp.width, bmp.height))
        val small = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt().coerceAtLeast(1), (bmp.height * scale).toInt().coerceAtLeast(1), true) else bmp
        val bytes = ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
        val id = CRC32().apply { update(bytes) }.value.toString(16)
        val data = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        artCache = Triple(bmp, id, data)
        return id to data
    }

    private val labels = HashMap<String, String>()
    private fun label(pkg: String) = labels.getOrPut(pkg) {
        runCatching { context.packageManager.run { getApplicationLabel(getApplicationInfo(pkg, 0)).toString() } }.getOrDefault(pkg)
    }

    private companion object {
        const val DEBOUNCE_MS = 200L
        const val ART_PX = 256
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class MediaModule {
    @Binds @IntoSet
    abstract fun handler(h: MediaHandler): FeatureHandler
}
