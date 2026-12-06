package com.aiyu.relay.feature.clipboard

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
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
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * `clip.set {text}` (doc 05): a computer's copy lands on this phone's clipboard
 * at once. The other way needs Relay in the foreground (Android 10+), so
 * [SendClipboardActivity] reads it and calls [send].
 */
@Singleton
class ClipboardHandler @Inject constructor(@ApplicationContext private val context: Context) : FeatureHandler {
    override val cap = "clip"
    private val links = ConcurrentHashMap<String, FeatureLink>()
    private val main = Handler(Looper.getMainLooper())

    override fun onConnected(link: FeatureLink) {
        links[link.computerId] = link
    }

    override fun onDisconnected(link: FeatureLink) {
        links.remove(link.computerId, link)
    }

    override fun onFrame(link: FeatureLink, frame: Frame) {
        if (frame.t != SET) return
        val text = frame.b["text"]?.jsonPrimitive?.contentOrNull?.takeIf(::fits) ?: return
        main.post {
            val label = context.applicationInfo.loadLabel(context.packageManager)
            runCatching { context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(label, text)) }
        }
    }

    /** Sends [text] to every connected computer; returns how many took it. */
    fun send(text: String): Int {
        if (!fits(text)) return 0
        val f = frame(SET, JsonObject(mapOf("text" to JsonPrimitive(text))))
        return links.values.count { it.send(f) }
    }

    val connected get() = links.isNotEmpty()

    companion object {
        const val SET = "clip.set"
        private const val MAX_BYTES = 256 * 1024

        fun fits(text: String) = text.isNotEmpty() && text.toByteArray().size <= MAX_BYTES
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface ClipboardEntryPoint {
    fun clipboard(): ClipboardHandler
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class ClipboardModule {
    @Binds @IntoSet
    abstract fun handler(h: ClipboardHandler): FeatureHandler
}
