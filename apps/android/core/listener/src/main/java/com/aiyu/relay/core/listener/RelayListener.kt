package com.aiyu.relay.core.listener

import android.content.ComponentName
import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationManagerCompat
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Relay's notification listener. The system binds it once the user turns on
 * notification access; features (notifications, media) hear about it through
 * [Listener] and never depend on each other.
 */
class RelayListener : NotificationListenerService() {
    override fun onListenerConnected() = Listener.attach(this)
    override fun onListenerDisconnected() = Listener.detach(this)
    override fun onNotificationPosted(sbn: StatusBarNotification) = Listener.dispatchPosted(sbn)
    override fun onNotificationRemoved(sbn: StatusBarNotification) = Listener.dispatchRemoved(sbn)
}

object Listener {
    interface Callback {
        /** Access was granted or the system (re)bound the listener: resend everything. */
        fun onListenerConnected() {}
        fun onPosted(sbn: StatusBarNotification) {}
        fun onRemoved(sbn: StatusBarNotification) {}

        /** Hears every app, past the notification allow-list (calls are not forwarded notifications). */
        val unfiltered: Boolean get() = false
    }

    private const val MAX_SEEN_PACKAGES = 512

    @Volatile private var service: RelayListener? = null
    @Volatile private var packageFilter: (String) -> Boolean = { true }
    private val callbacks = CopyOnWriteArraySet<Callback>()
    private val seen = ConcurrentHashMap.newKeySet<String>()

    fun add(cb: Callback) = callbacks.add(cb)
    fun remove(cb: Callback) = callbacks.remove(cb)

    /** Sets the per-package allow-list predicate applied before dispatching notification events. */
    fun setPackageFilter(filter: (String) -> Boolean) {
        packageFilter = filter
    }

    /** Returns true when notifications from [packageName] are allowed to be forwarded. */
    fun isPackageAllowed(packageName: String): Boolean =
        packageName.isNotBlank() && runCatching { packageFilter(packageName) }.getOrDefault(true)

    /** Packages observed posting notifications during this process lifetime (includes non-launcher apps). */
    fun seenPackages(): Set<String> = seen.toSet()

    fun component(context: Context) = ComponentName(context, RelayListener::class.java)

    /** The user turned on notification access for Relay. */
    fun enabled(context: Context) = context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)

    /** Bound and ready: [active] and [cancel] work. */
    val connected get() = service != null

    fun active(): List<StatusBarNotification> = runCatching { service?.activeNotifications?.toList() }.getOrNull().orEmpty()

    fun cancel(key: String) {
        runCatching { service?.cancelNotification(key) }
    }

    internal fun recordSeen(packageName: String) {
        if (packageName.isNotBlank() && seen.size < MAX_SEEN_PACKAGES) {
            seen.add(packageName)
        }
    }

    internal fun dispatchPosted(sbn: StatusBarNotification) {
        recordSeen(sbn.packageName)
        val allowed = isPackageAllowed(sbn.packageName)
        each { if (allowed || it.unfiltered) it.onPosted(sbn) }
    }

    internal fun dispatchRemoved(sbn: StatusBarNotification) {
        val allowed = isPackageAllowed(sbn.packageName)
        each { if (allowed || it.unfiltered) it.onRemoved(sbn) }
    }

    internal fun attach(s: RelayListener) {
        service = s
        runCatching { s.activeNotifications?.forEach { recordSeen(it.packageName) } }
        each { it.onListenerConnected() }
    }

    internal fun detach(s: RelayListener) {
        if (service === s) service = null
    }

    internal fun each(f: (Callback) -> Unit) = callbacks.forEach { runCatching { f(it) } }

    /** Test hook to reset in-memory state between unit tests. */
    internal fun resetForTest() {
        packageFilter = { true }
        seen.clear()
        callbacks.clear()
        service = null
    }
}
