package com.aiyu.relay.feature.share

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.aiyu.relay.core.link.Chunk
import com.aiyu.relay.core.link.FeatureHandler
import com.aiyu.relay.core.link.FeatureLink
import com.aiyu.relay.core.link.Frame
import com.aiyu.relay.core.link.frame
import dagger.Binds
import dagger.Module
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.FileInputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import com.aiyu.relay.core.link.R as L
import com.aiyu.relay.core.strings.R as S

/**
 * `share.*` (doc 05 §5–6), the phone side. Files go out as sealed binary chunks,
 * at most [WINDOW] ahead of the computer's last `share.progress`; files come in
 * as pending Downloads entries (never overwriting, MediaStore picks a free name)
 * that are published once complete. A file offered again after a drop resumes,
 * also after the app restarts: [Transfers] keeps the partial entry's uri.
 */
@Singleton
class ShareHandler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val transfers: Transfers,
) : FeatureHandler {
    override val cap = "share"
    override val chunkKind = KIND
    private val links = ConcurrentHashMap<String, FeatureLink>()
    private val outgoing = ConcurrentHashMap<String, Out>()
    private val incoming = ConcurrentHashMap<String, In>()
    private val notes by lazy { Notes(context) }

    private class Out(val computer: String, val name: String, val size: Long, val pfd: ParcelFileDescriptor, val note: Int) {
        val lock = Object()

        @Volatile var acked = 0L
        val run = AtomicInteger()
        val channel: FileChannel by lazy { FileInputStream(pfd.fileDescriptor).channel }
    }

    private class Partial(val uri: Uri, var bytes: Long)

    private class In(val link: FeatureLink, val x: String, val name: String, val size: Long, val partial: Partial, val out: OutputStream, val note: Int) {
        var acked = partial.bytes
    }

    /** Computers online now, for the share sheet. */
    fun connected(): List<FeatureLink> = links.values.toList()

    override fun onConnected(link: FeatureLink) {
        links[link.computerId] = link
        publishTargets()
        // Files that did not finish are offered again; the computer answers with what it already has.
        outgoing.forEach { (x, o) ->
            if (o.computer == link.computerId) {
                transfers.state(x, TransferState.Active)
                link.send(offer(x, o))
            }
        }
    }

    override fun onDisconnected(link: FeatureLink) {
        links.remove(link.computerId, link)
        outgoing.filter { it.value.computer == link.computerId }.forEach { (x, o) ->
            stop(o)
            transfers.state(x, TransferState.Waiting)
        }
        incoming.entries.filter { it.value.link === link }.forEach { (k, i) ->
            incoming.remove(k)
            runCatching { i.out.close() }
            // The partial stays for resume; its next offer gets a fresh notification.
            notes.cancel(i.note)
            transfers.update(i.x) { it.copy(state = TransferState.Waiting, bytes = i.partial.bytes) }
        }
        publishTargets()
    }

    /** Offers [uris] to [link]; returns how many could be read. Call while the share grant is alive. */
    fun sendFiles(link: FeatureLink, uris: List<Uri>): Int = uris.count { uri ->
        val pfd = runCatching { context.contentResolver.openFileDescriptor(uri, "r") }.getOrNull() ?: return@count false
        val (name, size) = describe(uri, pfd)
        if (size < 0) {
            pfd.close()
            return@count false
        }
        val x = newXfer()
        val o = Out(link.computerId, name, size, pfd, notes.next())
        outgoing[x] = o
        transfers.add(Transfer(x, link.computerId, link.computerName, outgoing = true, name = name, size = size))
        notes.progress(o.note, S.string.share_progress_send, name, link.computerName, 0, size)
        link.send(offer(x, o))
        true
    }

    fun sendUrl(link: FeatureLink, url: String) = link.send(offerOf(newXfer(), "kind" to "url", "url" to url))

    fun sendText(link: FeatureLink, text: String) = link.send(offerOf(newXfer(), "kind" to "text", "text" to text))

    override fun onFrame(link: FeatureLink, frame: Frame) {
        val x = frame.b["xfer"]?.jsonPrimitive?.contentOrNull?.takeIf { unhex(it) != null } ?: return
        when (frame.t) {
            OFFER -> when (frame.b["kind"]?.jsonPrimitive?.contentOrNull) {
                "file" -> receive(
                    link,
                    x,
                    frame.b["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    frame.b["size"]?.jsonPrimitive?.longOrNull ?: -1,
                )
                else -> link.send(ref(DECLINE, x))
            }
            ACCEPT -> {
                val o = outgoing[x] ?: return
                val from = frame.b["from"]?.jsonPrimitive?.longOrNull ?: 0
                if (from in 0..o.size) stream(link, x, o, from)
            }
            PROGRESS -> {
                val o = outgoing[x] ?: return
                val bytes = (frame.b["bytes"]?.jsonPrimitive?.longOrNull ?: 0).coerceIn(0, o.size)
                synchronized(o.lock) {
                    o.acked = bytes
                    o.lock.notifyAll()
                }
                transfers.progress(x, bytes)
                notes.progress(o.note, S.string.share_progress_send, o.name, link.computerName, bytes, o.size)
            }
            DONE -> outgoing.remove(x)?.let {
                stop(it)
                it.pfd.close()
                transfers.update(x) { t -> t.copy(state = TransferState.Done, bytes = t.size) }
                notes.done(it.note, context.getString(S.string.share_sent, it.name, link.computerName), null, null)
            }
            DECLINE, CANCEL -> {
                outgoing.remove(x)?.let {
                    stop(it)
                    it.pfd.close()
                    failed(it.note, it.name, link)
                    transfers.state(x, TransferState.Failed)
                }
                incoming.remove("${link.computerId}/$x")?.let { drop(it) }
            }
        }
    }

    override fun onChunk(link: FeatureLink, chunk: Chunk) {
        val x = chunk.xfer.hex()
        val i = incoming["${link.computerId}/$x"] ?: return
        val p = i.partial
        val ok = chunk.offset == p.bytes && p.bytes + chunk.data.size <= i.size &&
            runCatching { i.out.write(chunk.data) }.isSuccess
        if (!ok) {
            // A cancel from this phone may have closed the stream already; it said so itself.
            if (incoming.remove("${link.computerId}/$x") != null) {
                drop(i)
                link.send(ref(CANCEL, x))
            }
            return
        }
        p.bytes += chunk.data.size
        val done = p.bytes == i.size
        if (done || p.bytes - i.acked >= ACK_EVERY) {
            i.acked = p.bytes
            link.send(ref(PROGRESS, x, "bytes" to p.bytes))
            transfers.progress(x, p.bytes)
            notes.progress(i.note, S.string.share_progress_receive, i.name, link.computerName, p.bytes, i.size)
        }
        if (done) finish(link, x, i)
    }

    private fun receive(link: FeatureLink, x: String, rawName: String, size: Long) {
        if (size < 0) {
            link.send(ref(DECLINE, x))
            return
        }
        // Cancelled here while the computer was away: it re-offers under the same id on reconnect.
        if (transfers.get(x)?.state == TransferState.Cancelled) {
            link.send(ref(DECLINE, x))
            return
        }
        val name = safeName(rawName) ?: "file"
        val p = resume(link, x, name, size) ?: pending(name)?.let { uri ->
            transfers.add(Transfer(x, link.computerId, link.computerName, outgoing = false, name = name, size = size, uri = uri.toString()))
            Partial(uri, 0)
        }
        val out = p?.let { runCatching { context.contentResolver.openOutputStream(it.uri, "wa") }.getOrNull() }
        if (p == null || out == null) {
            if (p != null) transfers.state(x, TransferState.Failed)
            link.send(ref(DECLINE, x))
            return
        }
        val i = In(link, x, name, size, p, out, notes.next())
        incoming["${link.computerId}/$x"] = i
        link.send(ref(ACCEPT, x, "from" to p.bytes))
        notes.progress(i.note, S.string.share_progress_receive, name, link.computerName, p.bytes, size)
        if (p.bytes == size) finish(link, x, i)
    }

    /** The partial entry of an earlier offer of this file, under the new transfer id [x]; null to start over. */
    private fun resume(link: FeatureLink, x: String, name: String, size: Long): Partial? {
        val t = transfers.resumable(link.computerId, name, size) ?: return null
        if (incoming.values.any { it.x == t.id }) return null
        val uri = Uri.parse(t.uri)
        // MediaStore drops pending entries after a week; a missing or larger file starts over.
        val bytes = runCatching { context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } }.getOrNull()
        if (bytes == null || bytes !in 0..size) {
            transfers.state(t.id, TransferState.Failed)
            return null
        }
        transfers.update(t.id) { it.copy(id = x, computerName = link.computerName, bytes = bytes, state = TransferState.Active) }
        return Partial(uri, bytes)
    }

    private fun finish(link: FeatureLink, x: String, i: In) {
        incoming.remove("${link.computerId}/$x")
        val published = runCatching {
            i.out.close()
            context.contentResolver.update(i.partial.uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        }.isSuccess
        if (!published) {
            drop(i)
            link.send(ref(CANCEL, x))
            return
        }
        link.send(ref(DONE, x))
        transfers.update(x) { it.copy(state = TransferState.Done, bytes = it.size) }
        val open = Intent(Intent.ACTION_VIEW)
            .setDataAndType(i.partial.uri, context.contentResolver.getType(i.partial.uri))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        notes.done(
            i.note,
            context.getString(S.string.share_received, i.name, link.computerName),
            context.getString(S.string.share_received_detail),
            PendingIntent.getActivity(context, i.note, open, PendingIntent.FLAG_IMMUTABLE),
        )
    }

    /** Gives up an incoming file: its pending entry is deleted. */
    private fun drop(i: In, state: TransferState = TransferState.Failed) {
        runCatching { i.out.close() }
        runCatching { context.contentResolver.delete(i.partial.uri, null, null) }
        if (state == TransferState.Failed) failed(i.note, i.name, i.link) else notes.cancel(i.note)
        transfers.state(i.x, state)
    }

    /**
     * Stops a transfer from this phone and tells the computer; a waiting receive loses its partial file.
     * Closes files and deletes from MediaStore: call off the main thread.
     */
    fun cancel(id: String) {
        outgoing.remove(id)?.let { o ->
            stop(o)
            runCatching { o.pfd.close() }
            links[o.computer]?.send(ref(CANCEL, id))
            notes.cancel(o.note)
            transfers.state(id, TransferState.Cancelled)
            return
        }
        incoming.entries.firstOrNull { it.value.x == id }?.let { (k, i) ->
            if (incoming.remove(k) == null) return
            i.link.send(ref(CANCEL, id))
            drop(i, TransferState.Cancelled)
            return
        }
        val t = transfers.get(id) ?: return
        if (t.finished) return
        if (!t.outgoing) t.uri?.let { runCatching { context.contentResolver.delete(Uri.parse(it), null, null) } }
        transfers.state(id, TransferState.Cancelled)
    }

    private fun failed(note: Int, name: String, link: FeatureLink) = notes.done(
        note,
        context.getString(S.string.share_failed, name),
        context.getString(S.string.share_failed_detail, link.computerName),
        null,
    )

    private fun stop(o: Out) = synchronized(o.lock) {
        o.run.incrementAndGet()
        o.lock.notifyAll()
    }

    /** Streams [o] from [from] on its own thread until done, superseded or the link drops. */
    private fun stream(link: FeatureLink, x: String, o: Out, from: Long) {
        val run = o.run.incrementAndGet()
        synchronized(o.lock) {
            o.acked = from
            o.lock.notifyAll()
        }
        val xfer = unhex(x) ?: return
        Thread({
            try {
                val buf = ByteArray(Chunk.MAX_CHUNK)
                var off = from
                synchronized(o) { o.channel.position(from) }
                while (off < o.size) {
                    synchronized(o.lock) {
                        while (off - o.acked >= WINDOW && o.run.get() == run) o.lock.wait(1000)
                    }
                    // OkHttp closes a socket whose queue passes 16 MiB: wait while it drains.
                    while (link.queuedBytes > MAX_QUEUED && o.run.get() == run) Thread.sleep(20)
                    if (o.run.get() != run) return@Thread
                    val want = minOf(Chunk.MAX_CHUNK.toLong(), o.size - off).toInt()
                    val n = synchronized(o) { o.channel.read(ByteBuffer.wrap(buf, 0, want)) }
                    if (n <= 0) throw IOException("file shrank while sending")
                    if (!link.sendChunk(KIND, xfer, off, buf, n)) return@Thread
                    off += n
                }
            } catch (e: Exception) {
                if (outgoing.remove(x) != null) {
                    link.send(ref(CANCEL, x))
                    runCatching { o.pfd.close() }
                    failed(o.note, o.name, link)
                    transfers.state(x, TransferState.Failed)
                }
            }
        }, "share-send").start()
    }

    private fun describe(uri: Uri, pfd: ParcelFileDescriptor): Pair<String, Long> {
        var name: String? = null
        var size = -1L
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    name = c.getString(0)
                    if (!c.isNull(1)) size = c.getLong(1)
                }
            }
        }
        if (size < 0) size = pfd.statSize
        return (name ?: uri.lastPathSegment ?: "file") to size
    }

    /** A new pending entry in Downloads/<app name>; MediaStore picks a free name when it is taken. */
    private fun pending(name: String): Uri? = runCatching {
        val ext = name.substringAfterLast('.', "").lowercase()
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/${context.applicationInfo.loadLabel(context.packageManager)}")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)?.let { put(MediaStore.MediaColumns.MIME_TYPE, it) }
        }
        context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
    }.getOrNull()

    /** One direct-share shortcut per connected computer (doc 08 §6). */
    private fun publishTargets() {
        val icon = IconCompat.createWithResource(context, context.applicationInfo.icon)
        val shortcuts = links.values.take(4).map { l ->
            ShortcutInfoCompat.Builder(context, SHORTCUT_PREFIX + l.computerId)
                .setShortLabel(l.computerName.ifBlank { context.getString(S.string.share_to_computer) })
                .setIcon(icon)
                .setLongLived(true)
                .setCategories(setOf(SHARE_CATEGORY))
                .setIntent(Intent(Intent.ACTION_SEND).setClass(context, ShareActivity::class.java))
                .build()
        }
        runCatching { ShortcutManagerCompat.setDynamicShortcuts(context, shortcuts) }
    }

    private fun offer(x: String, o: Out) = offerOf(x, "kind" to "file", "name" to o.name, "size" to o.size)

    private fun offerOf(x: String, vararg fields: Pair<String, Any>) = ref(OFFER, x, *fields)

    private fun ref(t: String, x: String, vararg fields: Pair<String, Any>) = frame(
        t,
        JsonObject(
            mapOf("xfer" to JsonPrimitive(x)) + fields.associate { (k, v) ->
                k to when (v) {
                    is Number -> JsonPrimitive(v)
                    else -> JsonPrimitive(v.toString())
                }
            },
        ),
    )

    private fun newXfer() = ByteArray(16).also { random.nextBytes(it) }.hex()

    /** Transfer notifications on their own channel; progress updates at most twice a second. */
    private class Notes(private val context: Context) {
        private val nm = context.getSystemService(NotificationManager::class.java)
        private val ids = AtomicInteger(5000)
        private val last = ConcurrentHashMap<Int, Long>()

        init {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, context.getString(S.string.channel_share), NotificationManager.IMPORTANCE_LOW)
                    .apply { description = context.getString(S.string.channel_share_detail) },
            )
        }

        fun next() = ids.incrementAndGet()

        fun progress(id: Int, title: Int, name: String, computer: String, bytes: Long, size: Long) {
            val now = SystemClock.elapsedRealtime()
            if (bytes in 1 until size && now - (last[id] ?: 0) < 500) return
            last[id] = now
            val pct = if (size <= 0) 0 else (bytes * 100 / size).toInt()
            post(
                id,
                base().setContentTitle(context.getString(title, name, computer))
                    .setProgress(100, pct, false)
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .build(),
            )
        }

        fun done(id: Int, title: String, text: String?, tap: PendingIntent?) {
            last.remove(id)
            post(id, base().setContentTitle(title).setContentText(text).setContentIntent(tap).setAutoCancel(true).build())
        }

        fun cancel(id: Int) {
            last.remove(id)
            nm.cancel(id)
        }

        private fun base() = Notification.Builder(context, CHANNEL).setSmallIcon(L.drawable.ic_stat_relay)

        private fun post(id: Int, n: Notification) {
            runCatching { nm.notify(id, n) }
        }
    }

    companion object {
        const val KIND = 1
        const val OFFER = "share.offer"
        const val ACCEPT = "share.accept"
        const val DECLINE = "share.decline"
        const val PROGRESS = "share.progress"
        const val DONE = "share.done"
        const val CANCEL = "share.cancel"
        const val WINDOW = 8L shl 20
        const val ACK_EVERY = 1L shl 20
        const val MAX_QUEUED = 4L shl 20
        const val CHANNEL = "relay.share"
        const val SHORTCUT_PREFIX = "computer:"
        const val SHARE_CATEGORY = "com.aiyu.relay.category.SHARE_TO_COMPUTER"
        private val random = SecureRandom()
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface ShareEntryPoint {
    fun share(): ShareHandler
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class ShareModule {
    @Binds @IntoSet
    abstract fun handler(h: ShareHandler): FeatureHandler
}
