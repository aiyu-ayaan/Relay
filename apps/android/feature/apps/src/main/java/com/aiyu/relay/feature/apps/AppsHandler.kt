package com.aiyu.relay.feature.apps

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.os.Handler
import android.os.HandlerThread
import android.provider.Settings
import android.util.Base64
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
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
 * `apps.*` (doc 05, D12): the phone's launcher apps with small icons (each sent
 * once per connection), and `apps.open` to start one on the phone. Starting an
 * activity from the background needs the "Display over other apps" grant (S6).
 */
@Singleton
class AppsHandler @Inject constructor(@ApplicationContext private val context: Context) : FeatureHandler {
    override val cap = "apps"

    private val links = ConcurrentHashMap<String, FeatureLink>()
    private val sentIcons = ConcurrentHashMap<FeatureLink, MutableSet<String>>()
    private val handler = Handler(HandlerThread("relay-apps").apply { start() }.looper)
    @Volatile private var launchable: Set<String> = emptySet()
    private val sendAll = Runnable { links.values.forEach { push(it) } }
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            handler.removeCallbacks(sendAll)
            handler.postDelayed(sendAll, DEBOUNCE_MS)
        }
    }
    private var watching = false

    override fun onConnected(link: FeatureLink) {
        links[link.computerId] = link
        sentIcons[link] = mutableSetOf()
        handler.post {
            watch(true)
            push(link)
        }
    }

    override fun onDisconnected(link: FeatureLink) {
        sentIcons.remove(link)
        if (links.remove(link.computerId, link) && links.isEmpty()) handler.post { watch(false) }
    }

    /** The overlay grant may have changed in Settings. */
    override fun onAppForeground() {
        if (links.isNotEmpty()) handler.post(sendAll)
    }

    override fun onFrame(link: FeatureLink, frame: Frame) {
        if (frame.t != "apps.open") return
        val pkg = frame.b["pkg"]?.jsonPrimitive?.contentOrNull ?: return
        handler.post { open(link, pkg) }
    }

    private fun canOpen() = Settings.canDrawOverlays(context)

    private fun open(link: FeatureLink, pkg: String) {
        // Only an app from the list this phone sent: the computer never names an arbitrary component.
        val reason = when {
            pkg !in launchable -> "gone"
            !canOpen() -> "overlay"
            else -> runCatching {
                val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: return@runCatching "gone"
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
                null
            }.getOrElse { "blocked" }
        } ?: return
        link.send(frame("apps.failed", JsonObject(mapOf("pkg" to JsonPrimitive(pkg), "reason" to JsonPrimitive(reason)))))
    }

    private fun watch(on: Boolean) {
        if (on == watching) return
        watching = on
        runCatching {
            if (on) {
                val filter = IntentFilter().apply {
                    addAction(Intent.ACTION_PACKAGE_ADDED)
                    addAction(Intent.ACTION_PACKAGE_REMOVED)
                    addAction(Intent.ACTION_PACKAGE_CHANGED)
                    addDataScheme("package")
                }
                ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            } else {
                context.unregisterReceiver(receiver)
            }
        }
    }

    private data class App(val pkg: String, val label: String)

    private fun query(): List<App> {
        val pm = context.packageManager
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return runCatching { pm.queryIntentActivities(main, 0) }.getOrDefault(emptyList())
            .filter { it.activityInfo.packageName != context.packageName }
            .distinctBy { it.activityInfo.packageName }
            .map { App(it.activityInfo.packageName, it.loadLabel(pm).toString()) }
            .sortedBy { it.label.lowercase() }
            .take(MAX_APPS)
    }

    /** The list first (fast), then icons this computer does not have yet, paced by the socket queue. */
    private fun push(link: FeatureLink) {
        val sent = sentIcons[link] ?: return
        val apps = query()
        launchable = apps.mapTo(HashSet()) { it.pkg }
        val list = apps.map { JsonObject(mapOf("pkg" to JsonPrimitive(it.pkg), "label" to JsonPrimitive(it.label))) }
        link.send(frame("apps.list", JsonObject(mapOf("apps" to JsonArray(list), "canOpen" to JsonPrimitive(canOpen())))))
        for (a in apps) {
            if (a.pkg in sent) continue
            while (link.queuedBytes > MAX_QUEUED) Thread.sleep(20)
            val data = icon(a.pkg) ?: continue
            if (link.send(frame("apps.icon", JsonObject(mapOf("pkg" to JsonPrimitive(a.pkg), "data" to JsonPrimitive(data)))))) sent += a.pkg
        }
    }

    private fun icon(pkg: String): String? = runCatching {
        val bmp = context.packageManager.getApplicationIcon(pkg).toBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
        val bytes = ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    }.getOrNull()

    private companion object {
        const val MAX_APPS = 500
        const val ICON_PX = 96
        const val DEBOUNCE_MS = 1_000L
        const val MAX_QUEUED = 1L shl 20
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class AppsModule {
    @Binds @IntoSet
    abstract fun handler(h: AppsHandler): FeatureHandler
}
