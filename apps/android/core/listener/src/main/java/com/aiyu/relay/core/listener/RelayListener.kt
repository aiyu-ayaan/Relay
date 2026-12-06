package com.aiyu.relay.core.listener

import android.content.ComponentName
import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationManagerCompat
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Relay's notification listener. The system binds it once the user turns on
 * notification access; features (notifications, media) hear about it through
 * [Listener] and never depend on each other.
 */
class RelayListener : NotificationListenerService() {
    override fun onListenerConnected() = Listener.attach(this)
    override fun onListenerDisconnected() = Listener.detach(this)
    override fun onNotificationPosted(sbn: StatusBarNotification) = Listener.each { it.onPosted(sbn) }
    override fun onNotificationRemoved(sbn: StatusBarNotification) = Listener.each { it.onRemoved(sbn) }
}

object Listener {
    interface Callback {
        /** Access was granted or the system (re)bound the listener: resend everything. */
        fun onListenerConnected() {}
        fun onPosted(sbn: StatusBarNotification) {}
        fun onRemoved(sbn: StatusBarNotification) {}
    }

    @Volatile private var service: RelayListener? = null
    private val callbacks = CopyOnWriteArraySet<Callback>()

    fun add(cb: Callback) = callbacks.add(cb)
    fun remove(cb: Callback) = callbacks.remove(cb)

    fun component(context: Context) = ComponentName(context, RelayListener::class.java)

    /** The user turned on notification access for Relay. */
    fun enabled(context: Context) = context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)

    /** Bound and ready: [active] and [cancel] work. */
    val connected get() = service != null

    fun active(): List<StatusBarNotification> = runCatching { service?.activeNotifications?.toList() }.getOrNull().orEmpty()

    fun cancel(key: String) {
        runCatching { service?.cancelNotification(key) }
    }

    internal fun attach(s: RelayListener) {
        service = s
        each { it.onListenerConnected() }
    }

    internal fun detach(s: RelayListener) {
        if (service === s) service = null
    }

    internal fun each(f: (Callback) -> Unit) = callbacks.forEach { runCatching { f(it) } }
}
