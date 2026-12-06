package com.aiyu.relay.feature.notifications

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.service.notification.StatusBarNotification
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
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * `notif.*` (doc 05): the phone's notifications on the computer. A snapshot on
 * connect (and when access is granted), then each post and removal as it
 * happens. The computer may dismiss, press an action, or reply.
 */
@Singleton
class NotificationsHandler @Inject constructor(@ApplicationContext private val context: Context) : FeatureHandler, Listener.Callback {
    override val cap = "notif"

    private val links = ConcurrentHashMap<String, FeatureLink>()
    private val thread = HandlerThread("relay-notif").apply { start() }
    private val handler = Handler(thread.looper)
    private val labels = HashMap<String, String>()

    init {
        Listener.add(this)
    }

    override fun onConnected(link: FeatureLink) {
        links[link.computerId] = link
        handler.post { link.send(snapshot()) }
    }

    override fun onDisconnected(link: FeatureLink) {
        links.remove(link.computerId, link)
    }

    override fun onAppForeground() = sendAll { snapshot() }

    override fun onListenerConnected() = sendAll { snapshot() }

    override fun onPosted(sbn: StatusBarNotification) {
        if (links.isEmpty()) return
        handler.post { item(sbn)?.let { i -> links.values.forEach { it.send(frame("notif.posted", i)) } } }
    }

    override fun onRemoved(sbn: StatusBarNotification) {
        if (links.isEmpty() || !keep(sbn)) return
        val f = frame("notif.removed", JsonObject(mapOf("key" to JsonPrimitive(sbn.key))))
        links.values.forEach { it.send(f) }
    }

    override fun onFrame(link: FeatureLink, frame: Frame) {
        val key = frame.b["key"]?.jsonPrimitive?.contentOrNull ?: return
        when (frame.t) {
            "notif.removed" -> handler.post { Listener.cancel(key) }
            "notif.action" -> {
                val id = frame.b["action"]?.jsonPrimitive?.intOrNull ?: return
                val reply = frame.b["reply"]?.jsonPrimitive?.contentOrNull
                handler.post { act(key, id, reply) }
            }
        }
    }

    private fun sendAll(build: () -> Frame) {
        if (links.isEmpty()) return
        handler.post { val f = build(); links.values.forEach { it.send(f) } }
    }

    private fun snapshot(): Frame {
        // Bound means allowed; the settings check can lag right after the user turns access on.
        val denied = !Listener.connected && !Listener.enabled(context)
        val items = if (denied) emptyList() else Listener.active().mapNotNull(::item)
        return frame("notif.snapshot", JsonObject(mapOf("items" to JsonArray(items), "denied" to JsonPrimitive(denied))))
    }

    /** Only what a person would want on the computer: no ongoing, service, group-summary or Relay's own. */
    private fun keep(sbn: StatusBarNotification): Boolean {
        val n = sbn.notification
        return sbn.packageName != context.packageName &&
            !sbn.isOngoing &&
            n.flags and Notification.FLAG_GROUP_SUMMARY == 0 &&
            n.flags and Notification.FLAG_FOREGROUND_SERVICE == 0
    }

    private fun item(sbn: StatusBarNotification): JsonObject? {
        if (!keep(sbn)) return null
        val n = sbn.notification
        val x = n.extras
        val title = x.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (x.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: x.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty()
        if (title.isBlank() && text.isBlank()) return null
        val actions = n.actions.orEmpty().mapIndexedNotNull { i, a ->
            val label = a.title?.toString().orEmpty()
            // Activity actions (Call back, Open) are blocked from the background (BAL, seen on API 37): only offer
            // what works without opening an app: broadcasts and services such as Reply and Mark as read.
            if (label.isBlank() || a.actionIntent?.isActivity != false) return@mapIndexedNotNull null
            JsonObject(mapOf("id" to JsonPrimitive(i), "title" to JsonPrimitive(label), "reply" to JsonPrimitive(a.remoteInputs.orEmpty().any { it.allowFreeFormInput })))
        }
        return JsonObject(
            mapOf(
                "key" to JsonPrimitive(sbn.key),
                "app" to JsonPrimitive(sbn.packageName),
                "appName" to JsonPrimitive(label(sbn.packageName)),
                "title" to JsonPrimitive(title.take(MAX_TITLE)),
                "text" to JsonPrimitive(text.take(MAX_TEXT)),
                "time" to JsonPrimitive(sbn.postTime),
                "actions" to JsonArray(actions.take(3)),
                "silent" to JsonPrimitive(n.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0),
            ),
        )
    }

    private fun label(pkg: String) = labels.getOrPut(pkg) {
        runCatching { context.packageManager.run { getApplicationLabel(getApplicationInfo(pkg, 0)).toString() } }.getOrDefault(pkg)
    }

    /** *verify* (S9): broadcast/service actions and replies from the background on real phones and OEM apps. */
    private fun act(key: String, id: Int, reply: String?) {
        val sbn = Listener.active().firstOrNull { it.key == key } ?: return
        val action = sbn.notification.actions?.getOrNull(id) ?: return
        val inputs = action.remoteInputs.orEmpty().filter { it.allowFreeFormInput }
        runCatching {
            if (reply != null && inputs.isNotEmpty()) {
                val fill = Intent()
                RemoteInput.addResultsToIntent(inputs.toTypedArray(), fill, Bundle().apply { inputs.forEach { putCharSequence(it.resultKey, reply) } })
                action.actionIntent.send(context, 0, fill)
            } else if (reply == null) {
                action.actionIntent.send()
            }
        }.onFailure { if (it !is PendingIntent.CanceledException) throw it }
    }

    private companion object {
        const val MAX_TITLE = 128
        const val MAX_TEXT = 1024
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class NotificationsModule {
    @Binds @IntoSet
    abstract fun handler(h: NotificationsHandler): FeatureHandler
}
