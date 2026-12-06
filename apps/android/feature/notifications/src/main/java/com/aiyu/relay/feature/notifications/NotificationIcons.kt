package com.aiyu.relay.feature.notifications

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.service.notification.StatusBarNotification
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

/** Encoded notification icon ready for `notif.posted` / `notif.snapshot`. */
internal data class EncodedIcon(val id: String, val base64: String)

/**
 * Extracts, downscales, encodes (PNG), hashes, and caches notification icons.
 *
 * Called strictly on the `relay-notif` background [android.os.HandlerThread] —
 * never on the main thread.
 */
internal class NotificationIcons {
    /** Bounded insertion-order LRU cache of encoded app icons keyed by package name. */
    private val appCache = object : LinkedHashMap<String, EncodedIcon?>(MAX_CACHE_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, EncodedIcon?>): Boolean =
            size > MAX_CACHE_ENTRIES
    }

    fun extract(context: Context, sbn: StatusBarNotification): EncodedIcon? {
        // Prefer a notification's explicit large icon (e.g. contact avatar); fall back to cached app icon.
        val large = runCatching { sbn.notification.getLargeIcon()?.loadDrawable(context) }.getOrNull()
        if (large != null) {
            encodeDrawable(large)?.let { return it }
        }
        return appIcon(context, sbn.packageName)
    }

    private fun appIcon(context: Context, pkg: String): EncodedIcon? {
        if (appCache.containsKey(pkg)) return appCache[pkg]
        val drawable = runCatching { context.packageManager.getApplicationIcon(pkg) }.getOrNull()
        val encoded = drawable?.let(::encodeDrawable)
        appCache[pkg] = encoded
        return encoded
    }

    private fun encodeDrawable(drawable: Drawable): EncodedIcon? {
        val bytes = renderPng(drawable, ICON_PX)?.takeIf { it.size <= MAX_ICON_BYTES }
            ?: renderPng(drawable, FALLBACK_ICON_PX)?.takeIf { it.size <= MAX_ICON_BYTES }
            ?: return null
        val id = iconHash(bytes)
        val b64 = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        return EncodedIcon(id, b64)
    }

    private fun renderPng(drawable: Drawable, sizePx: Int): ByteArray? = runCatching {
        val copy = drawable.constantState?.newDrawable()?.mutate() ?: drawable
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            val prevLeft = copy.bounds.left
            val prevTop = copy.bounds.top
            val prevRight = copy.bounds.right
            val prevBottom = copy.bounds.bottom
            copy.setBounds(0, 0, sizePx, sizePx)
            copy.draw(canvas)
            copy.setBounds(prevLeft, prevTop, prevRight, prevBottom)
            ByteArrayOutputStream().use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) return@runCatching null
                out.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }.getOrNull()

    companion object {
        const val ICON_PX = 64
        const val FALLBACK_ICON_PX = 36
        const val MAX_ICON_BYTES = 36 * 1024
        const val MAX_CACHE_ENTRIES = 64

        /** Short deterministic content id (first 8 bytes of SHA-256 as lowercase hex). */
        internal fun iconHash(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            val sb = StringBuilder(16)
            for (i in 0 until 8) {
                val b = digest[i].toInt() and 0xFF
                sb.append(HEX[b ushr 4]).append(HEX[b and 0x0F])
            }
            return sb.toString()
        }

        private val HEX = "0123456789abcdef".toCharArray()
    }
}
