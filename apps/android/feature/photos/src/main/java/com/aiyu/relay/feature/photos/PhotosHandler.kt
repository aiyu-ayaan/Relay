package com.aiyu.relay.feature.photos

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.provider.MediaStore
import android.util.Base64
import android.util.LruCache
import android.util.Size
import androidx.core.content.ContextCompat
import com.aiyu.relay.core.link.FeatureHandler
import com.aiyu.relay.core.link.FeatureLink
import com.aiyu.relay.core.link.Frame
import com.aiyu.relay.core.link.frame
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
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * `photos.*` (doc 05): the latest [LIMIT] photos as a list, then one small
 * thumbnail per frame (each sent once per connection); `photos.get` sends the
 * original in chunks, paced by the socket's send queue.
 */
@Singleton
class PhotosHandler @Inject constructor(@ApplicationContext private val context: Context) : FeatureHandler {
    override val cap = "photos"
    override val permissions = listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)

    private val links = ConcurrentHashMap<String, FeatureLink>()
    private val sentThumbs = ConcurrentHashMap<FeatureLink, MutableSet<Long>>()
    private val thread = HandlerThread("relay-photos").apply { start() }
    private val handler = Handler(thread.looper)
    /** Full photos go on their own thread so a big one never delays the list. */
    private val sender = Handler(HandlerThread("relay-photos-send").apply { start() }.looper)
    private val thumbs = LruCache<Long, String>(LIMIT * 2)
    private val sendAll = Runnable { links.values.forEach { push(it) } }
    private val observer = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) {
            handler.removeCallbacks(sendAll)
            handler.postDelayed(sendAll, DEBOUNCE_MS)
        }
    }
    @Volatile private var observing = false

    override fun onConnected(link: FeatureLink) {
        links[link.computerId] = link
        sentThumbs[link] = mutableSetOf()
        handler.post {
            observe()
            push(link)
        }
    }

    override fun onDisconnected(link: FeatureLink) {
        sentThumbs.remove(link)
        if (links.remove(link.computerId, link) && links.isEmpty()) handler.post { unobserve() }
    }

    override fun onAppForeground() {
        if (links.isEmpty()) return
        handler.post {
            observe()
            sendAll.run()
        }
    }

    override fun onFrame(link: FeatureLink, frame: Frame) {
        if (frame.t != "photos.get") return
        val id = frame.b["id"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: return
        sender.post { sendPhoto(link, id) }
    }

    private fun granted(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED
    private val full get() = granted(Manifest.permission.READ_MEDIA_IMAGES)
    private val partial get() = !full && granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)

    private fun observe() {
        if (observing || !(full || partial)) return
        observing = runCatching {
            context.contentResolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, observer)
        }.isSuccess
    }

    private fun unobserve() {
        if (!observing) return
        runCatching { context.contentResolver.unregisterContentObserver(observer) }
        observing = false
    }

    private data class Photo(val id: Long, val name: String, val time: Long)

    private fun query(): List<Photo> {
        val out = mutableListOf<Photo>()
        val args = Bundle().apply {
            putStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS, arrayOf(MediaStore.Images.Media.DATE_ADDED))
            putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION, ContentResolver.QUERY_SORT_DIRECTION_DESCENDING)
            putInt(ContentResolver.QUERY_ARG_LIMIT, LIMIT)
        }
        val cols = arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.DATE_ADDED)
        runCatching {
            context.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cols, args, null)?.use { c ->
                while (c.moveToNext()) out += Photo(c.getLong(0), c.getString(1).orEmpty(), c.getLong(2) * 1000)
            }
        }
        return out
    }

    /** The list first (fast), then thumbnails this computer does not have yet. */
    private fun push(link: FeatureLink) {
        val sent = sentThumbs[link] ?: return
        val denied = !(full || partial)
        val photos = if (denied) emptyList() else query()
        val list = photos.map { JsonObject(mapOf("id" to JsonPrimitive(it.id.toString()), "name" to JsonPrimitive(it.name), "time" to JsonPrimitive(it.time))) }
        link.send(frame("photos.recent", JsonObject(mapOf("photos" to JsonArray(list), "denied" to JsonPrimitive(denied), "partial" to JsonPrimitive(partial)))))
        for (p in photos) {
            if (p.id in sent) continue
            val data = thumb(p.id) ?: continue
            if (link.send(frame("photos.thumb", JsonObject(mapOf("id" to JsonPrimitive(p.id.toString()), "data" to JsonPrimitive(data)))))) sent += p.id
        }
    }

    private fun thumb(id: Long): String? = thumbs.get(id) ?: runCatching {
        val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
        val bmp = context.contentResolver.loadThumbnail(uri, Size(THUMB_PX, THUMB_PX), null)
        val bytes = ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 70, it) }.toByteArray()
        b64(bytes).also { thumbs.put(id, it) }
    }.getOrNull()

    private fun sendPhoto(link: FeatureLink, id: Long) {
        val failed = { link.send(frame("photos.failed", JsonObject(mapOf("id" to JsonPrimitive(id.toString()))))) }
        // Only a photo this app may read (MediaStore enforces full or partial access).
        val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
        val name = runCatching {
            context.contentResolver.query(uri, arrayOf(MediaStore.Images.Media.DISPLAY_NAME), null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull() ?: return run { failed() }
        val ok = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                // Read one chunk ahead so the frame that ends the file says `last`.
                var cur = ByteArray(CHUNK)
                var next = ByteArray(CHUNK)
                var n = input.readNBytes(cur, 0, CHUNK)
                var seq = 0
                var total = 0L
                while (true) {
                    val m = if (n == CHUNK) input.readNBytes(next, 0, CHUNK) else 0
                    val last = m <= 0
                    total += n
                    if (total > MAX_PHOTO) return@use false
                    // Wait while the socket is busy instead of queueing the whole file in memory.
                    while (link.queuedBytes > MAX_QUEUED) Thread.sleep(20)
                    val body = mutableMapOf(
                        "id" to JsonPrimitive(id.toString()),
                        "seq" to JsonPrimitive(seq),
                        "data" to JsonPrimitive(b64(cur.copyOf(n))),
                        "last" to JsonPrimitive(last),
                    )
                    if (seq == 0) body["name"] = JsonPrimitive(name)
                    if (!link.send(frame("photos.part", JsonObject(body)))) return@use false
                    if (last) return@use true
                    cur = next.also { next = cur }
                    n = m
                    seq++
                }
                @Suppress("UNREACHABLE_CODE")
                false
            } ?: false
        }.getOrDefault(false)
        if (!ok) failed()
    }

    private fun b64(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

    private companion object {
        const val LIMIT = 30
        const val THUMB_PX = 256
        const val DEBOUNCE_MS = 1_000L
        const val CHUNK = 256 * 1024
        const val MAX_PHOTO = 100L shl 20
        const val MAX_QUEUED = 2L shl 20
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class PhotosModule {
    @Binds @IntoSet
    abstract fun handler(h: PhotosHandler): FeatureHandler
}
